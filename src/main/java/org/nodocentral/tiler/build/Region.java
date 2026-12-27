package org.nodocentral.tiler.build;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.LinearRing;
import org.locationtech.jts.geom.Polygon;
import org.nodocentral.tiler.Json;

/**
 * Una región de recorte. Osmium sólo lee la primera entidad de un GeoJSON y Planetiler quiere un {@code .poly}, así que
 * ambos archivos se derivan aquí de una sola geometría.
 */
public record Region(String name, boolean bbox, Geometry geometry) {
  private static final GeometryFactory FACTORY = new GeometryFactory();

  /** Lee {@code oeste,sur,este,norte}, un archivo .bbox con ese texto, o un GeoJSON. */
  public static Region parse(String name, String spec) throws IOException {
    Path file = Path.of(spec);
    if (spec.endsWith(".bbox")) {
      return box(name, Files.readString(file).strip());
    }
    return spec.matches("[-\\d.,\\s]+") ? box(name, spec) : geojson(name, Json.read(file));
  }

  private static Region box(String name, String text) {
    String[] parts = text.split(",");
    if (parts.length != 4) {
      throw new IllegalArgumentException("El bbox debe ser oeste,sur,este,norte: " + text);
    }
    double[] v = new double[4];
    for (int i = 0; i < 4; i++) {
      v[i] = Double.parseDouble(parts[i].strip());
    }
    if (!(v[0] >= -180 && v[0] < v[2] && v[2] <= 180 && v[1] >= -85.06 && v[1] < v[3] && v[3] <= 85.06)) {
      throw new IllegalArgumentException("Bbox vacío, invertido o fuera de rango: " + text);
    }
    return new Region(name, true, FACTORY.toGeometry(new Envelope(v[0], v[2], v[1], v[3])));
  }

  static Region geojson(String name, JsonNode root) {
    List<Polygon> polygons = new ArrayList<>();
    collect(root, polygons);
    if (polygons.isEmpty()) {
      throw new IllegalArgumentException("El GeoJSON no contiene ningún Polygon ni MultiPolygon");
    }
    Geometry merged = FACTORY.createGeometryCollection(polygons.toArray(Geometry[]::new)).buffer(0);
    if (merged.isEmpty()) {
      throw new IllegalArgumentException("El polígono de la región está vacío");
    }
    return new Region(name, false, merged);
  }

  private static void collect(JsonNode node, List<Polygon> out) {
    switch (node.path("type").asText()) {
      case "FeatureCollection" -> node.path("features").forEach(f -> collect(f, out));
      case "Feature" -> collect(node.path("geometry"), out);
      case "GeometryCollection" -> node.path("geometries").forEach(g -> collect(g, out));
      case "Polygon" -> out.add(polygon(node.path("coordinates")));
      case "MultiPolygon" -> node.path("coordinates").forEach(p -> out.add(polygon(p)));
      default -> { }
    }
  }

  private static Polygon polygon(JsonNode rings) {
    var holes = new ArrayList<LinearRing>();
    for (int i = 1; i < rings.size(); i++) {
      holes.add(ring(rings.get(i)));
    }
    return FACTORY.createPolygon(ring(rings.path(0)), holes.toArray(LinearRing[]::new));
  }

  private static LinearRing ring(JsonNode points) {
    var result = new ArrayList<Coordinate>();
    points.forEach(p -> result.add(new Coordinate(p.get(0).asDouble(), p.get(1).asDouble())));
    return FACTORY.createLinearRing(result.toArray(Coordinate[]::new));
  }

  public String bounds() {
    Envelope e = geometry.getEnvelopeInternal();
    return String.format(Locale.ROOT, "%.7f,%.7f,%.7f,%.7f", e.getMinX(), e.getMinY(), e.getMaxX(), e.getMaxY());
  }

  public void write(Path directory) throws IOException {
    ObjectNode feature = Json.MAPPER.createObjectNode().put("type", "Feature");
    feature.putObject("properties").put("name", name).put("bbox", bbox).put("bounds", bounds());
    ObjectNode shape = feature.putObject("geometry").put("type", "MultiPolygon");
    ArrayNode coordinates = shape.putArray("coordinates");
    var poly = new StringBuilder(name).append('\n');
    int section = 1;
    for (int i = 0; i < geometry.getNumGeometries(); i++) {
      Polygon polygon = (Polygon) geometry.getGeometryN(i);
      ArrayNode rings = coordinates.addArray();
      for (int r = -1; r < polygon.getNumInteriorRing(); r++) {
        LinearRing ring = r < 0 ? polygon.getExteriorRing() : polygon.getInteriorRingN(r);
        ArrayNode points = rings.addArray();
        poly.append(r < 0 ? "" : "!").append(section++).append('\n');
        for (Coordinate c : ring.getCoordinates()) {
          points.addArray().add(c.x).add(c.y);
          poly.append(String.format(Locale.ROOT, "  %.7f %.7f%n", c.x, c.y));
        }
        poly.append("END\n");
      }
    }
    Json.write(directory.resolve("region.geojson"), feature);
    Files.writeString(directory.resolve("region.poly"), poly.append("END\n"));
  }
}
