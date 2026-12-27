package org.nodocentral.tiler.eval;

import com.onthegomap.planetiler.VectorTile;
import com.onthegomap.planetiler.geo.GeoUtils;
import com.onthegomap.planetiler.geo.GeometryType;
import com.onthegomap.planetiler.geo.TileCoord;
import com.onthegomap.planetiler.pmtiles.ReadablePmtiles;
import com.onthegomap.planetiler.util.Gzip;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.locationtech.jts.geom.Coordinate;
import org.nodocentral.tiler.build.Simplification;
import org.nodocentral.tiler.config.ExperimentConfig;
import org.nodocentral.tiler.config.LayerConfig;
import org.nodocentral.tiler.schema.Mapped;
import org.nodocentral.tiler.schema.Schema;

/**
 * Compara un PMTiles con el PBF del que salió, leyendo todas las teselas de cada zoom.
 * <p>
 * Tres distancias, siempre en metros sobre el terreno:
 * <ul>
 * <li><b>simplificación</b>: de cada vértice original a la geometría simplificada sin redondear;</li>
 * <li><b>cuantización</b>: de cada vértice guardado en la tesela a esa misma geometría simplificada;</li>
 * <li><b>total</b>: de cada vértice original a lo que la tesela dibuja, y de cada vértice de la tesela al original.</li>
 * </ul>
 */
public final class Evaluate {
  static final int EXTENT = 4096;
  private static final double EQUATOR = 40_075_016.686;
  /** Lo que leen los algoritmos: si uno de estos cambia, cambia una ruta. */
  static final List<String> CRITICAL = List.of("oneway", "access", "motor_vehicle", "vehicle", "bus", "psv", "foot",
    "bicycle", "wheelchair", "layer", "junction", "service", "railway", "highway", "name");

  private final Reference reference;
  private final ExperimentConfig config;
  private final int threads;
  /** Vértices de la costa por tesela del zoom máximo. */
  private final Map<TileCoord, List<double[]>> coast = new HashMap<>();

  Evaluate(Reference reference, ExperimentConfig config, int threads) {
    this.reference = reference;
    this.config = config;
    this.threads = threads;
    double tiles = 1 << config.maxZoom();
    for (double[] point : reference.coast) {
      coast.computeIfAbsent(TileCoord.ofXYZ((int) (point[0] * tiles), (int) (point[1] * tiles), config.maxZoom()),
        c -> new ArrayList<>()).add(point);
    }
  }

  private record Key(String layer, long id) {}

  static final class LayerStats {
    final Set<Long> ids = new HashSet<>();
    long features;
    long vertices;
    long originalVertices;
    long keptVertices;
    long fusedVertices;
    final Histogram simplification = new Histogram();
    final Histogram quantization = new Histogram();
    final Histogram total = new Histogram();

    void merge(LayerStats o) {
      ids.addAll(o.ids);
      features += o.features;
      vertices += o.vertices;
      originalVertices += o.originalVertices;
      keptVertices += o.keptVertices;
      fusedVertices += o.fusedVertices;
      simplification.merge(o.simplification);
      quantization.merge(o.quantization);
      total.merge(o.total);
    }
  }

  private static final class ZoomStats {
    final Map<String, LayerStats> layers = new TreeMap<>();
    long tiles;
    long compressed;
    long largest;
    long orderViolations;
    long unknownIds;
    long coastKept;
    final Histogram coastError = new Histogram();
    final Map<Key, Map<String, Object>> attributes = new HashMap<>();

    LayerStats layer(String name) {
      return layers.computeIfAbsent(name, n -> new LayerStats());
    }

    void merge(ZoomStats o) {
      o.layers.forEach((name, stats) -> layer(name).merge(stats));
      tiles += o.tiles;
      compressed += o.compressed;
      largest = Math.max(largest, o.largest);
      orderViolations += o.orderViolations;
      unknownIds += o.unknownIds;
      coastKept += o.coastKept;
      coastError.merge(o.coastError);
      attributes.putAll(o.attributes);
    }
  }

  Map<String, Object> run(Path archive) throws IOException {
    var byZoom = new TreeMap<Integer, List<TileCoord>>();
    try (var tiles = ReadablePmtiles.newReadFromFile(archive); var coords = tiles.getAllTileCoords()) {
      coords.forEachRemaining(c -> byZoom.computeIfAbsent(c.z(), z -> new ArrayList<>()).add(c));
    }
    var zooms = new LinkedHashMap<String, Object>();
    ZoomStats deepest = null;
    try (var pool = Executors.newFixedThreadPool(threads)) {
      for (var entry : byZoom.entrySet()) {
        deepest = zoom(archive, entry.getKey(), entry.getValue(), pool);
        zooms.put("" + entry.getKey(), describe(deepest, entry.getKey()));
      }
    } catch (InterruptedException | ExecutionException e) {
      throw new IOException("Falló la evaluación de " + archive, e);
    }
    var result = new LinkedHashMap<String, Object>();
    result.put("experiment", config.name());
    result.put("archive_bytes", Files.size(archive));
    result.put("max_zoom", config.maxZoom());
    result.put("conservation", conservation(deepest));
    result.put("integrity", integrity(deepest));
    result.put("coastline", Map.of("source_vertices", reference.coast.size(), "kept_vertices", deepest.coastKept,
      "total", deepest.coastError.summary()));
    result.put("zooms", zooms);
    return result;
  }

  private ZoomStats zoom(Path archive, int zoom, List<TileCoord> coords, java.util.concurrent.ExecutorService pool)
    throws InterruptedException, ExecutionException {
    var simplified = new ConcurrentHashMap<Key, double[]>();
    var jobs = new ArrayList<Future<ZoomStats>>();
    int chunk = Math.max(1, coords.size() / (threads * 8) + 1);
    for (int from = 0; from < coords.size(); from += chunk) {
      var part = coords.subList(from, Math.min(coords.size(), from + chunk));
      jobs.add(pool.submit(() -> {
        var stats = new ZoomStats();
        try (var reader = ReadablePmtiles.newReadFromFile(archive)) {
          for (TileCoord coord : part) {
            tile(coord, reader.getTile(coord), stats, simplified);
          }
        }
        return stats;
      }));
    }
    var result = new ZoomStats();
    for (var job : jobs) {
      result.merge(job.get());
    }
    return result;
  }

  private void tile(TileCoord coord, byte[] data, ZoomStats stats, Map<Key, double[]> simplified) throws IOException {
    stats.tiles++;
    stats.compressed += data.length;
    stats.largest = Math.max(stats.largest, data.length);
    byte[] raw = data.length > 1 && data[0] == 0x1f && data[1] == (byte) 0x8b ? Gzip.gunzip(data) : data;
    var outlines = new HashMap<Key, List<double[]>>();
    var ocean = new ArrayList<double[]>();
    for (VectorTile.Feature feature : VectorTile.decode(raw)) {
      if (!config.layers().containsKey(feature.layer())) {
        continue; // el fondo no viene de OSM
      }
      LayerStats layer = stats.layer(feature.layer());
      layer.features++;
      List<double[]> parts = decode(feature.geometry().commands(), feature.geometry().geomType());
      parts.forEach(p -> layer.vertices += p.length / 2);
      if (feature.layer().equals(Schema.OCEAN.layer()) && Schema.OCEAN.kind().equals(feature.tags().get("kind"))) {
        ocean.addAll(parts);
        continue;
      }
      if (feature.geometry().geomType() != GeometryType.POINT &&
        config.layers().get(feature.layer()).mergesAt(coord.z())) {
        continue; // reúne muchos elementos: no hay uno con el que compararla
      }
      layer.ids.add(feature.id());
      Reference.Item item = reference.byId.get(feature.id());
      if (item == null) {
        // Las relaciones multipolígono se cuentan, pero no tienen una vía única con la que compararse.
        if (feature.id() >>> 44 != 3) {
          stats.unknownIds++;
        }
        continue;
      }
      if (coord.z() == config.maxZoom() && feature.layer().equals("roads")) {
        stats.attributes.merge(new Key("roads", feature.id()), feature.tags(), (a, b) -> {
          var both = new HashMap<>(a);
          both.putAll(b);
          return both;
        });
      }
      GeometryType type = feature.geometry().geomType();
      if (type == GeometryType.POINT) {
        if (item.xy().length == 2) {
          point(coord, layer, item, parts.getFirst());
        }
      } else {
        outlines.computeIfAbsent(new Key(feature.layer(), feature.id()), k -> new ArrayList<>()).addAll(parts);
      }
    }
    outlines.forEach((key, parts) -> outline(coord, key, parts, reference.byId.get(key.id()), stats, simplified));
    if (coord.z() == config.maxZoom() && !ocean.isEmpty()) {
      coast(coord, ocean, stats);
    }
  }

  /** De cada vértice de la costa al borde del mar que dibuja su tesela. */
  private void coast(TileCoord coord, List<double[]> ocean, ZoomStats stats) {
    var stored = new HashSet<Long>();
    for (double[] part : ocean) {
      for (int i = 0; i < part.length; i += 2) {
        stored.add(cell(part[i], part[i + 1]));
      }
    }
    for (double[] point : coast.getOrDefault(coord, List.of())) {
      double[] at = toTile(point, coord);
      stats.coastKept += stores(stored, at[0], at[1]) ? 1 : 0;
      double nearest = Double.POSITIVE_INFINITY;
      for (double[] part : ocean) {
        nearest = Math.min(nearest, Polyline.distance(at[0], at[1], part, EXTENT, EXTENT));
      }
      stats.coastError.add(nearest * metresPerUnit(coord.z(), point[1]));
    }
  }

  private void point(TileCoord coord, LayerStats layer, Reference.Item item, double[] drawn) {
    double x = (Math.scalb(item.xy()[0], coord.z()) - coord.x()) * EXTENT;
    double y = (Math.scalb(item.xy()[1], coord.z()) - coord.y()) * EXTENT;
    if (owns(x, y) && item.inside()[0]) {
      double error = Math.hypot(drawn[0] - x, drawn[1] - y) * metresPerUnit(coord.z(), item.xy()[1]);
      layer.originalVertices++;
      layer.keptVertices++;
      layer.simplification.add(0);
      layer.quantization.add(error);
      layer.total.add(error);
    }
  }

  private void outline(TileCoord coord, Key key, List<double[]> parts, Reference.Item item, ZoomStats stats,
    Map<Key, double[]> simplified) {
    LayerStats layer = stats.layer(key.layer());
    LayerConfig settings = config.layers().get(key.layer());
    double margin = settings.bufferPx() * EXTENT / 256 + 1;
    double[] original = toTile(item.xy(), coord);
    double[] expected = settings.methodAt(coord.z()) == LayerConfig.Method.NONE ? original :
      toTile(simplified.computeIfAbsent(key, k -> simplify(item, key.layer(), settings, coord.z())), coord);
    double scale = metresPerUnit(coord.z(), (coord.y() + 0.5) / (1 << coord.z()));

    var stored = new HashSet<Long>();
    for (double[] part : parts) {
      for (int i = 0; i < part.length; i += 2) {
        stored.add(cell(part[i], part[i + 1]));
        // En el borde del margen los vértices los pone el recorte, no la geometría.
        if (inner(part[i], part[i + 1], margin)) {
          layer.quantization.add(Polyline.distance(part[i], part[i + 1], expected, margin, EXTENT) * scale);
          layer.total.add(Polyline.distance(part[i], part[i + 1], original, margin, EXTENT) * scale);
        }
      }
    }
    long previous = Long.MIN_VALUE;
    boolean closed = original.length > 2 && original[0] == original[original.length - 2] &&
      original[1] == original[original.length - 1];
    for (int i = 0; i < original.length - (closed ? 2 : 0); i += 2) {
      double x = original[i];
      double y = original[i + 1];
      long cell = cell(Math.round(x), Math.round(y));
      if (owns(x, y) && item.inside()[i / 2]) {
        layer.originalVertices++;
        if (stores(stored, x, y)) {
          layer.keptVertices++;
          layer.fusedVertices += cell == previous ? 1 : 0;
        }
        layer.simplification.add(Polyline.distance(x, y, expected, margin, EXTENT) * scale);
        double nearest = Double.POSITIVE_INFINITY;
        for (double[] part : parts) {
          nearest = Math.min(nearest, Polyline.distance(x, y, part, margin, EXTENT));
        }
        if (nearest < Double.POSITIVE_INFINITY) {
          layer.total.add(nearest * scale);
        }
      }
      previous = cell;
    }
    if (item.mapped().stream().anyMatch(m -> m.layer().equals(key.layer()) && m.shape() == Mapped.Shape.LINE)) {
      stats.orderViolations += parts.stream().filter(part -> !inOrder(part, expected)).count();
    }
  }

  /** Los vértices interiores del fragmento deben ser una subsecuencia de los de la vía, en su mismo sentido. */
  static boolean inOrder(double[] part, double[] expected) {
    int next = 0;
    for (int i = 0; i < part.length; i += 2) {
      if (part[i] <= 0 || part[i] >= EXTENT || part[i + 1] <= 0 || part[i + 1] >= EXTENT) {
        continue;
      }
      int found = next;
      while (found < expected.length &&
        (Math.abs(expected[found] - part[i]) > 0.6 || Math.abs(expected[found + 1] - part[i + 1]) > 0.6)) {
        found += 2;
      }
      if (found >= expected.length) {
        return false;
      }
      next = found;
    }
    return true;
  }

  private static double[] simplify(Reference.Item item, String layer, LayerConfig settings, int zoom) {
    double scale = 1 << zoom;
    var points = new Coordinate[item.xy().length / 2];
    for (int i = 0; i < points.length; i++) {
      points[i] = new Coordinate(item.rounded()[2 * i] * scale, item.rounded()[2 * i + 1] * scale);
    }
    boolean line = item.mapped().stream().anyMatch(m -> m.layer().equals(layer) && m.shape() == Mapped.Shape.LINE);
    var geometry = line ? GeoUtils.JTS_FACTORY.createLineString(points) : GeoUtils.JTS_FACTORY.createPolygon(points);
    Coordinate[] kept = Simplification.apply(geometry, settings, zoom, settings.preserveJunctions() ? item.pinned() :
      null).getCoordinates();
    double[] result = new double[kept.length * 2];
    for (int i = 0; i < kept.length; i++) {
      result[2 * i] = kept[i].x / scale;
      result[2 * i + 1] = kept[i].y / scale;
    }
    return result;
  }

  // --- resumen -----------------------------------------------------------------------------------------------------

  private Map<String, Object> describe(ZoomStats stats, int zoom) {
    var result = new LinkedHashMap<String, Object>();
    result.put("tiles", stats.tiles);
    result.put("tile_bytes", stats.compressed);
    result.put("largest_tile_bytes", stats.largest);
    result.put("order_violations", stats.orderViolations);
    var layers = new LinkedHashMap<String, Object>();
    stats.layers.forEach((name, layer) -> {
      var out = new LinkedHashMap<String, Object>();
      out.put("merged", config.layers().get(name).mergesAt(zoom));
      out.put("elements", layer.ids.size());
      out.put("features", layer.features);
      out.put("vertices", layer.vertices);
      out.put("tolerance_px", config.layers().get(name).tolerancePx().at(zoom));
      out.put("simplification", layer.simplification.summary());
      out.put("quantization", layer.quantization.summary());
      out.put("total", layer.total.summary());
      layers.put(name, out);
    });
    result.put("layers", layers);
    return result;
  }

  /** Elementos y vértices del zoom máximo frente a todo lo que el esquema reconoce en el PBF. */
  private Map<String, Object> conservation(ZoomStats deepest) {
    var expectedIds = new TreeMap<String, Set<Long>>();
    var expectedVertices = new TreeMap<String, Long>();
    reference.byId.forEach((id, item) -> {
      if (!item.anyInside()) {
        return;
      }
      item.mapped().stream().map(Mapped::layer).distinct()
        .forEach(layer -> expectedIds.computeIfAbsent(layer, l -> new HashSet<>()).add(id));
      item.mapped().stream().filter(m -> m.shape() != Mapped.Shape.LABEL).map(Mapped::layer).distinct()
        .forEach(layer -> expectedVertices.merge(layer, insideVertices(item), Long::sum));
    });
    var result = new LinkedHashMap<String, Object>();
    expectedIds.forEach((layer, ids) -> {
      LayerStats stats = deepest.layers.getOrDefault(layer, new LayerStats());
      long kept = ids.stream().filter(stats.ids::contains).count();
      var out = new LinkedHashMap<String, Object>();
      out.put("source_elements", ids.size());
      out.put("kept_elements", kept);
      out.put("relation_elements", stats.ids.stream().filter(id -> id >>> 44 == 3).count());
      out.put("source_vertices", expectedVertices.getOrDefault(layer, 0L));
      out.put("kept_vertices", stats.keptVertices);
      out.put("fused_by_grid", stats.fusedVertices);
      out.put("missing_examples", ids.stream().filter(id -> !stats.ids.contains(id)).sorted().limit(5)
        .map(id -> (id >>> 44 == 1 ? "node/" : "way/") + (id & ((1L << 44) - 1))).toList());
      result.put(layer, out);
    });
    return result;
  }

  private static long insideVertices(Reference.Item item) {
    double[] xy = item.xy();
    boolean closed = xy.length > 2 && xy[0] == xy[xy.length - 2] && xy[1] == xy[xy.length - 1];
    long count = 0;
    for (int i = 0; i < item.inside().length - (closed ? 1 : 0); i++) {
      count += item.inside()[i] ? 1 : 0;
    }
    return count;
  }

  private Map<String, Object> integrity(ZoomStats deepest) {
    var present = new TreeMap<String, Long>();
    var altered = new TreeMap<String, Long>();
    deepest.attributes.forEach((key, attrs) -> {
      var tags = reference.byId.get(key.id()).element().tags();
      for (String name : CRITICAL) {
        Object value = tags.get(name);
        if (value != null) {
          present.merge(name, 1L, Long::sum);
          if (!value.toString().equals(String.valueOf(attrs.get(name)))) {
            altered.merge(name, 1L, Long::sum);
          }
        }
      }
    });
    var result = new LinkedHashMap<String, Object>();
    result.put("order_violations", deepest.orderViolations);
    result.put("ids_without_source", deepest.unknownIds);
    result.put("critical_attributes_checked", present);
    result.put("critical_attributes_altered", altered);
    return result;
  }

  // --- geometría -----------------------------------------------------------------------------------------------------

  static List<double[]> decode(int[] commands, GeometryType type) {
    var parts = new ArrayList<double[]>();
    var current = new ArrayList<double[]>();
    int x = 0;
    int y = 0;
    for (int i = 0; i < commands.length;) {
      int command = commands[i] & 7;
      int count = commands[i++] >> 3;
      if (command == 7) {
        current.add(current.getFirst());
        continue;
      }
      for (int n = 0; n < count; n++) {
        x += (commands[i] >>> 1) ^ -(commands[i] & 1);
        y += (commands[i + 1] >>> 1) ^ -(commands[i + 1] & 1);
        i += 2;
        if (command == 1 && !current.isEmpty()) {
          parts.add(flatten(current));
          current.clear();
        }
        current.add(new double[]{x, y});
      }
    }
    if (!current.isEmpty()) {
      parts.add(flatten(current));
    }
    return parts;
  }

  private static double[] flatten(List<double[]> points) {
    double[] flat = new double[points.size() * 2];
    for (int i = 0; i < points.size(); i++) {
      flat[2 * i] = points.get(i)[0];
      flat[2 * i + 1] = points.get(i)[1];
    }
    return flat;
  }

  private static double[] toTile(double[] world, TileCoord coord) {
    double[] result = new double[world.length];
    double scale = 1 << coord.z();
    for (int i = 0; i < world.length; i += 2) {
      result[i] = (world[i] * scale - coord.x()) * EXTENT;
      result[i + 1] = (world[i + 1] * scale - coord.y()) * EXTENT;
    }
    return result;
  }

  private static boolean owns(double x, double y) {
    return x >= 0 && x < EXTENT && y >= 0 && y < EXTENT;
  }

  private static boolean inner(double x, double y, double margin) {
    double low = Math.min(0, 2 - margin);
    double high = EXTENT - low;
    return x > low && x < high && y > low && y < high;
  }

  /** Planetiler guarda los nodos con unos milímetros de redondeo, que pueden empujar un vértice a la celda vecina. */
  private static boolean stores(Set<Long> stored, double x, double y) {
    double slack = 0.04;
    return stored.contains(cell(Math.round(x - slack), Math.round(y - slack))) ||
      stored.contains(cell(Math.round(x + slack), Math.round(y - slack))) ||
      stored.contains(cell(Math.round(x - slack), Math.round(y + slack))) ||
      stored.contains(cell(Math.round(x + slack), Math.round(y + slack)));
  }

  private static long cell(double x, double y) {
    return ((long) x << 32) ^ ((long) y & 0xffffffffL);
  }

  /** Metros sobre el terreno que mide una unidad MVT a esa altura del mapa. */
  static double metresPerUnit(int zoom, double worldY) {
    double latitude = Math.atan(Math.sinh(Math.PI * (1 - 2 * worldY)));
    return EQUATOR * Math.cos(latitude) / Math.scalb(1d, zoom) / EXTENT;
  }
}
