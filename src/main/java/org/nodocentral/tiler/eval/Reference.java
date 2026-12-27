package org.nodocentral.tiler.eval;

import com.carrotsearch.hppc.LongIntHashMap;
import com.carrotsearch.hppc.LongObjectHashMap;
import com.onthegomap.planetiler.geo.GeoUtils;
import com.onthegomap.planetiler.reader.osm.OsmElement;
import com.onthegomap.planetiler.reader.osm.OsmInputFile;
import com.onthegomap.planetiler.reader.osm.OsmReader;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.locationtech.jts.algorithm.locate.IndexedPointInAreaLocator;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.Location;
import org.nodocentral.tiler.build.Junctions;
import org.nodocentral.tiler.build.Ocean;
import org.nodocentral.tiler.build.TilerProfile;
import org.nodocentral.tiler.schema.Element;
import org.nodocentral.tiler.schema.Mapped;
import org.nodocentral.tiler.schema.Schema;

/**
 * Las geometrías originales, leídas del PBF por un camino propio: sólo comparte con la generación el decodificador del
 * formato y el esquema, no la reconstrucción de vías ni el corte en teselas.
 */
final class Reference {

  /**
   * @param xy      coordenadas Web Mercator normalizadas a [0, 1], en el orden de los nodos de la vía
   * @param rounded las mismas con los milímetros de redondeo con que Planetiler guarda los nodos. Sólo sirven para
   *                repetir la simplificación: ante un empate, esos milímetros deciden qué vértice se conserva
   */
  record Item(Element element, List<Mapped> mapped, double[] xy, double[] rounded, boolean[] pinned,
    boolean[] inside) {
    boolean anyInside() {
      for (boolean value : inside) {
        if (value) {
          return true;
        }
      }
      return false;
    }
  }

  final Map<Long, Item> byId = new HashMap<>();
  int relations;
  /** Vértices de la costa dentro de la región, en Web Mercator normalizado. */
  final List<double[]> coast = new ArrayList<>();

  static Reference load(Path pbf, Geometry region) throws IOException {
    var reference = new Reference();
    var levels = new LongIntHashMap();
    var input = new OsmInputFile(pbf);
    // Primero las relaciones: dan su nivel administrativo a las vías que forman los límites.
    each(input, e -> {
      if (e instanceof OsmElement.Relation relation) {
        int level = TilerProfile.adminLevel(relation.tags());
        if (level >= 0) {
          relation.members().stream().filter(m -> m.type() == OsmElement.Type.WAY)
            .forEach(m -> levels.put(m.ref(), Math.min(level, levels.getOrDefault(m.ref(), level))));
        }
      }
    });
    var locator = new IndexedPointInAreaLocator(region);
    // Las vías de costa comparten el nodo donde se unen: cada vértice cuenta una vez.
    Ocean.coastline(pbf).stream().flatMap(java.util.Arrays::stream).distinct()
      .filter(c -> locator.locate(c) == Location.INTERIOR)
      .forEach(c -> reference.coast.add(new double[]{(c.x + 180) / 360, mercatorY(c.y)}));
    var junctions = new Junctions();
    var ways = new ArrayList<OsmElement.Way>();
    var elements = new ArrayList<Element>();
    var mappings = new ArrayList<List<Mapped>>();
    var needed = new LongObjectHashMap<double[]>();
    each(input, e -> {
      if (e instanceof OsmElement.Way way) {
        if (Schema.isNetworkWay(way.tags())) {
          junctions.add(way.nodes());
        }
        int size = way.nodes().size();
        boolean closed = size > 1 && way.nodes().get(0) == way.nodes().get(size - 1);
        String area = way.getString("area");
        int level = levels.getOrDefault(way.id(), TilerProfile.adminLevel(way.tags()));
        var element = new Element(Element.Type.WAY, way.id(), way.tags(), OsmReader.canBeLine(closed, area, size),
          OsmReader.canBePolygon(closed, area, size), level);
        List<Mapped> mapped = Schema.map(element);
        if (!mapped.isEmpty()) {
          ways.add(way);
          elements.add(element);
          mappings.add(mapped);
          way.nodes().forEach((com.carrotsearch.hppc.procedures.LongProcedure) node -> needed.put(node, null));
        }
      }
    });
    each(input, e -> {
      if (e instanceof OsmElement.Node node) {
        boolean used = needed.containsKey(node.id());
        List<Mapped> mapped = List.of();
        Element element = null;
        if (!node.tags().isEmpty()) {
          element = new Element(Element.Type.NODE, node.id(), node.tags(), false, false, -1);
          mapped = Schema.map(element);
        }
        if (used || !mapped.isEmpty()) {
          double[] point = {(node.lon() + 180) / 360, mercatorY(node.lat()),
            locator.locate(new Coordinate(node.lon(), node.lat())) == Location.EXTERIOR ? 0 : 1,
            GeoUtils.decodeWorldX(node.encodedLocation()), GeoUtils.decodeWorldY(node.encodedLocation())};
          if (used) {
            needed.put(node.id(), point);
          }
          if (!mapped.isEmpty()) {
            reference.byId.put(element.tileId(),
              new Item(element, mapped, new double[]{point[0], point[1]}, null, null, new boolean[]{point[2] == 1}));
          }
        }
      } else if (e instanceof OsmElement.Relation relation && "multipolygon".equals(relation.tags().get("type")) &&
        !Schema.map(new Element(Element.Type.RELATION, relation.id(), relation.tags(), false, true, -1)).isEmpty()) {
        reference.relations++;
      }
    });
    for (int i = 0; i < ways.size(); i++) {
      var nodes = ways.get(i).nodes();
      double[] xy = new double[nodes.size() * 2];
      double[] rounded = new double[nodes.size() * 2];
      boolean[] inside = new boolean[nodes.size()];
      boolean complete = true;
      for (int n = 0; n < nodes.size() && complete; n++) {
        double[] point = needed.get(nodes.get(n));
        complete = point != null;
        if (complete) {
          xy[2 * n] = point[0];
          xy[2 * n + 1] = point[1];
          inside[n] = point[2] == 1;
          rounded[2 * n] = point[3];
          rounded[2 * n + 1] = point[4];
        }
      }
      if (complete) {
        Element element = elements.get(i);
        boolean[] pinned = Schema.isNetworkWay(element.tags()) ? junctions.pinned(nodes) : null;
        reference.byId.put(element.tileId(), new Item(element, mappings.get(i), xy, rounded, pinned, inside));
      }
    }
    return reference;
  }

  static double mercatorY(double lat) {
    double sin = Math.sin(Math.toRadians(lat));
    return 0.5 - 0.25 * Math.log((1 + sin) / (1 - sin)) / Math.PI;
  }

  private static void each(OsmInputFile input, java.util.function.Consumer<OsmElement> action) {
    try (var blocks = input.get()) {
      blocks.forEachBlock(block -> block.decodeElements().forEach(action));
    }
  }
}
