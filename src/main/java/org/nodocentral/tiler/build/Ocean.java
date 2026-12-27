package org.nodocentral.tiler.build;

import com.carrotsearch.hppc.LongObjectHashMap;
import com.carrotsearch.hppc.procedures.LongProcedure;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.onthegomap.planetiler.reader.osm.OsmElement;
import com.onthegomap.planetiler.reader.osm.OsmInputFile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import org.locationtech.jts.algorithm.Distance;
import org.locationtech.jts.algorithm.locate.IndexedPointInAreaLocator;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.LinearRing;
import org.locationtech.jts.geom.Location;
import org.locationtech.jts.geom.Polygon;
import org.locationtech.jts.index.strtree.STRtree;
import org.locationtech.jts.operation.polygonize.Polygonizer;
import org.locationtech.jts.operation.union.UnaryUnionOp;
import org.nodocentral.tiler.Json;

/**
 * El mar de una región. OSM no lo dibuja como polígono: sólo traza la costa ({@code natural=coastline}), siempre con el
 * agua a la derecha. Aquí se corta la región con esas vías y se queda lo que tiene a su derecha.
 */
public final class Ocean {
  private static final GeometryFactory FACTORY = new GeometryFactory();
  /** Un décimo de milímetro, en grados: sólo absorbe el redondeo al partir la costa en el borde de la región. */
  private static final double ON_LINE = 1e-9;
  /** Va en el nombre del archivo: cambiarlo invalida los ya calculados. */
  private static final int REVISION = 1;

  private Ocean() {}

  /** Devuelve el GeoJSON del mar de un recorte, calculado una sola vez, o null si no hay costa. */
  public static Path file(Path clip) throws IOException {
    Path file = clip.resolve("ocean-" + REVISION + ".geojson");
    if (!Files.exists(file)) {
      Geometry region = Region.parse("", clip.resolve("region.geojson").toString()).geometry();
      write(build(region, coastline(clip.resolve("extract.osm.pbf"))), file);
    }
    return Json.read(file).path("features").isEmpty() ? null : file;
  }

  static void write(List<Polygon> polygons, Path file) throws IOException {
    ObjectNode root = Json.MAPPER.createObjectNode().put("type", "FeatureCollection");
    ArrayNode features = root.putArray("features");
    for (Polygon polygon : polygons) {
      ObjectNode feature = features.addObject().put("type", "Feature");
      feature.putObject("properties");
      ArrayNode rings = feature.putObject("geometry").put("type", "Polygon").putArray("coordinates");
      for (int r = -1; r < polygon.getNumInteriorRing(); r++) {
        ArrayNode points = rings.addArray();
        for (Coordinate c : ring(polygon, r).getCoordinates()) {
          points.addArray().add(c.x).add(c.y);
        }
      }
    }
    Path partial = file.resolveSibling(file.getFileName() + ".partial");
    Files.writeString(partial, Json.MAPPER.writer().without(
      com.fasterxml.jackson.databind.SerializationFeature.INDENT_OUTPUT).writeValueAsString(root));
    Files.move(partial, file, StandardCopyOption.REPLACE_EXISTING);
  }

  /** Las vías de costa completas, en longitud y latitud y en su sentido original. */
  public static List<Coordinate[]> coastline(Path pbf) {
    var input = new OsmInputFile(pbf);
    var ways = new ArrayList<OsmElement.Way>();
    var nodes = new LongObjectHashMap<Coordinate>();
    each(input, e -> {
      if (e instanceof OsmElement.Way way && "coastline".equals(way.tags().get("natural"))) {
        ways.add(way);
        way.nodes().forEach((LongProcedure) node -> nodes.put(node, null));
      }
    });
    if (ways.isEmpty()) {
      return List.of();
    }
    each(input, e -> {
      if (e instanceof OsmElement.Node node && nodes.containsKey(node.id())) {
        nodes.put(node.id(), new Coordinate(node.lon(), node.lat()));
      }
    });
    var result = new ArrayList<Coordinate[]>();
    for (var way : ways) {
      var line = new ArrayList<Coordinate>();
      way.nodes().forEach((LongProcedure) node -> {
        if (nodes.get(node) != null) {
          line.add(nodes.get(node));
        }
      });
      if (line.size() > 1) {
        result.add(line.toArray(Coordinate[]::new));
      }
    }
    return result;
  }

  /** Una región separada en agua y tierra. */
  record Surfaces(List<Polygon> sea, List<Polygon> land) {}

  public static List<Polygon> build(Geometry region, List<Coordinate[]> coastline) {
    return split(region, coastline).sea();
  }

  static Surfaces split(Geometry region, List<Coordinate[]> coastline) {
    if (coastline.isEmpty()) {
      var whole = new ArrayList<Polygon>();
      for (int i = 0; i < region.getNumGeometries(); i++) {
        whole.add((Polygon) region.getGeometryN(i));
      }
      return new Surfaces(List.of(), whole);
    }
    var index = new STRtree();
    var lines = new ArrayList<Geometry>();
    lines.add(region.getBoundary());
    for (Coordinate[] line : coastline) {
      lines.add(FACTORY.createLineString(line));
      for (int i = 1; i < line.length; i++) {
        index.insert(new Envelope(line[i - 1], line[i]), new Coordinate[]{line[i - 1], line[i]});
      }
    }
    var polygonizer = new Polygonizer();
    polygonizer.add(UnaryUnionOp.union(lines));
    var locator = new IndexedPointInAreaLocator(region);
    var sea = new ArrayList<Polygon>();
    var land = new ArrayList<Polygon>();
    for (Object found : polygonizer.getPolygons()) {
      Polygon polygon = (Polygon) found;
      if (locator.locate(polygon.getInteriorPoint().getCoordinate()) == Location.EXTERIOR) {
        continue;
      }
      (seaward(polygon, index) > 0 ? sea : land).add(polygon);
    }
    return new Surfaces(sea, land);
  }

  /** Longitud de costa que deja el polígono a su derecha menos la que lo deja a su izquierda. */
  private static double seaward(Polygon polygon, STRtree coast) {
    // Al normalizar, JTS deja el interior a la derecha tanto en el contorno como en los huecos.
    polygon.normalize();
    double balance = 0;
    for (int r = -1; r < polygon.getNumInteriorRing(); r++) {
      Coordinate[] points = ring(polygon, r).getCoordinates();
      for (int i = 1; i < points.length; i++) {
        Coordinate a = points[i - 1];
        Coordinate b = points[i];
        var middle = new Coordinate((a.x + b.x) / 2, (a.y + b.y) / 2);
        var around = new Envelope(middle);
        around.expandBy(ON_LINE);
        for (Object found : coast.query(around)) {
          Coordinate[] segment = (Coordinate[]) found;
          if (Distance.pointToSegment(middle, segment[0], segment[1]) <= ON_LINE) {
            double along = (b.x - a.x) * (segment[1].x - segment[0].x) + (b.y - a.y) * (segment[1].y - segment[0].y);
            balance += Math.signum(along) * a.distance(b);
            break;
          }
        }
      }
    }
    return balance;
  }

  private static LinearRing ring(Polygon polygon, int index) {
    return index < 0 ? polygon.getExteriorRing() : polygon.getInteriorRingN(index);
  }

  private static void each(OsmInputFile input, java.util.function.Consumer<OsmElement> action) {
    try (var blocks = input.get()) {
      blocks.forEachBlock(block -> block.decodeElements().forEach(action));
    }
  }
}
