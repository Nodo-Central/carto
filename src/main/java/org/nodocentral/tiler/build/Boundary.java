package org.nodocentral.tiler.build;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.LinearRing;
import org.locationtech.jts.geom.Polygon;
import org.locationtech.jts.geom.util.AffineTransformation;
import org.locationtech.jts.io.ParseException;
import org.locationtech.jts.io.geojson.GeoJsonReader;
import org.locationtech.jts.io.geojson.GeoJsonWriter;
import org.locationtech.jts.operation.union.UnaryUnionOp;
import org.nodocentral.tiler.Json;

/**
 * Construye el GeoJSON de una región desde una receta: la unión de unos límites administrativos de OSM y, si se pide, una
 * franja de mar frente a su costa. La franja no entra en la tierra de otros estados.
 */
public final class Boundary {
  private static final double METERS_PER_DEGREE = 111_195;

  private Boundary() {}

  /**
   * @param areas polígonos administrativos exportados por Osmium, con su identificador en {@code @id}
   * @param coast líneas {@code natural=coastline}
   */
  public static void build(Path recipeFile, Path areas, Path coastFile, Path output) throws IOException {
    JsonNode recipe = Json.read(recipeFile);
    double width = recipe.path("sea_km").asDouble() * 1000;
    var byId = new HashMap<Long, JsonNode>();
    features(areas).forEach(f -> byId.put(f.at("/properties/@id").asLong(), f));

    List<Geometry> parts = new ArrayList<>();
    var wanted = new ArrayList<Long>();
    for (var entry : recipe.path("relations").properties()) {
      long id = entry.getValue().asLong();
      JsonNode feature = byId.get(id);
      String name = feature == null ? null : feature.at("/properties/name").asText();
      // Un límite que cambió de nombre o de identificador debe revisarse, no aceptarse en silencio.
      if (!entry.getKey().equals(name)) {
        throw new IllegalArgumentException("relation/" + id + " debería ser " + entry.getKey() + " y es " +
          (name == null ? "inexistente o incompleta en la fuente" : name));
      }
      wanted.add(id);
      parts.add(geometry(feature));
    }
    if (parts.isEmpty()) {
      throw new IllegalArgumentException(recipeFile + " no lista ninguna relación");
    }
    Geometry degrees = UnaryUnionOp.union(parts);
    // Metros aproximados con la latitud media de la región.
    double x = METERS_PER_DEGREE * Math.cos(Math.toRadians(degrees.getEnvelopeInternal().centre().y));
    var toMeters = AffineTransformation.scaleInstance(x, METERS_PER_DEGREE);
    var toDegrees = AffineTransformation.scaleInstance(1 / x, 1 / METERS_PER_DEGREE);
    Geometry land = toMeters.transform(degrees);
    Geometry region = land;
    if (width > 0) {
      List<Geometry> others = new ArrayList<>();
      for (JsonNode feature : byId.values()) {
        JsonNode tags = feature.path("properties");
        if (tags.path("admin_level").asText().equals("4") && tags.has("ISO3166-2") &&
          !wanted.contains(tags.path("@id").asLong())) {
          others.add(toMeters.transform(geometry(feature)));
        }
      }
      region = land.union(sea(land, coastFile, toMeters, width).difference(UnaryUnionOp.union(others)));
    }
    region = withoutSlivers(region);
    System.err.printf("%s: %,.0f km², %d polígonos, %,d vértices%n", recipe.path("title").asText(),
      region.getArea() / 1e6, region.getNumGeometries(), region.getNumPoints());

    var writer = new GeoJsonWriter(7);
    writer.setEncodeCRS(false);
    ObjectNode out = Json.MAPPER.createObjectNode().put("type", "Feature");
    out.putObject("properties").put("name", recipe.path("title").asText())
      .put("license", "ODbL-1.0").put("attribution", "© colaboradores de OpenStreetMap");
    out.set("geometry", Json.MAPPER.readTree(writer.write(toDegrees.transform(region))));
    Files.writeString(output, out + "\n");
  }

  private static Geometry sea(Geometry land, Path coastFile, AffineTransformation toMeters, double width)
    throws IOException {
    Geometry near = land.buffer(200);
    List<Geometry> coast = new ArrayList<>();
    for (JsonNode feature : features(coastFile)) {
      Geometry line = toMeters.transform(geometry(feature));
      if (line.getEnvelopeInternal().intersects(near.getEnvelopeInternal())) {
        coast.add((line instanceof Polygon ? line.getBoundary() : line).intersection(near));
      }
    }
    if (coast.isEmpty()) {
      throw new IllegalArgumentException("La receta pide mar, pero la región no tiene costa");
    }
    return UnaryUnionOp.union(coast).buffer(width);
  }

  /** Quita huecos y fragmentos menores de 1 km² que dejan las diferencias entre costa y límites. */
  private static Geometry withoutSlivers(Geometry region) {
    GeometryFactory factory = region.getFactory();
    List<Geometry> kept = new ArrayList<>();
    for (int i = 0; i < region.getNumGeometries(); i++) {
      Polygon polygon = (Polygon) region.getGeometryN(i);
      if (polygon.getArea() < 1e6) {
        continue;
      }
      List<LinearRing> holes = new ArrayList<>();
      for (int j = 0; j < polygon.getNumInteriorRing(); j++) {
        if (factory.createPolygon(polygon.getInteriorRingN(j)).getArea() >= 1e6) {
          holes.add(polygon.getInteriorRingN(j));
        }
      }
      kept.add(factory.createPolygon(polygon.getExteriorRing(), holes.toArray(LinearRing[]::new)));
    }
    return factory.buildGeometry(kept);
  }

  private static JsonNode features(Path file) throws IOException {
    return Json.read(file).path("features");
  }

  private static Geometry geometry(JsonNode feature) throws IOException {
    try {
      return new GeoJsonReader().read(feature.path("geometry").toString());
    } catch (ParseException e) {
      throw new IOException("Geometría ilegible en " + feature.path("properties"), e);
    }
  }
}
