package org.nodocentral.tiler;

import com.onthegomap.planetiler.VectorTile;
import com.onthegomap.planetiler.geo.TileCoord;
import com.onthegomap.planetiler.pmtiles.ReadablePmtiles;
import com.onthegomap.planetiler.util.FileUtils;
import com.onthegomap.planetiler.util.Gzip;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.nodocentral.tiler.build.Generate;
import org.nodocentral.tiler.build.Ocean;
import org.nodocentral.tiler.build.Region;
import org.nodocentral.tiler.build.Simplification;
import org.nodocentral.tiler.config.ExperimentConfig;
import org.nodocentral.tiler.eval.EvalTests;
import org.nodocentral.tiler.eval.Report;
import org.nodocentral.tiler.schema.Element;
import org.nodocentral.tiler.schema.Mapped;
import org.nodocentral.tiler.schema.Schema;

/** Pruebas sin marco externo: {@code bin/tiler test}. */
public final class Tests {
  private static int checks;
  private static int failures;

  private Tests() {}

  public static void check(String what, Object expected, Object actual) {
    checks++;
    if (!Objects.equals(expected, actual)) {
      failures++;
      System.err.println("✗ " + what + "\n    esperado: " + expected + "\n    obtenido: " + actual);
    }
  }

  /** Directorio que se borra al terminar la JVM. */
  private static Path temporary() throws IOException {
    Path dir = Files.createTempDirectory("tiler-test");
    Runtime.getRuntime().addShutdownHook(new Thread(() -> FileUtils.delete(dir)));
    return dir;
  }

  static void rejects(String what, String yaml) {
    checks++;
    try {
      ExperimentConfig.parse(yaml);
      failures++;
      System.err.println("✗ " + what + ": se aceptó");
    } catch (IllegalArgumentException expected) {
      // correcto
    }
  }

  public static void main(String[] args) throws Exception {
    schema();
    configuration(Path.of(args[0]));
    simplification();
    region();
    EvalTests.run();
    endToEnd(Path.of(args[0]));
    System.out.println(failures == 0 ? "✓ " + checks + " comprobaciones" : failures + " fallas de " + checks);
    System.exit(failures == 0 ? 0 : 1);
  }

  private static List<Mapped> map(Element.Type type, boolean areal, Object... tags) {
    var map = new java.util.HashMap<String, Object>();
    for (int i = 0; i < tags.length; i += 2) {
      map.put(tags[i].toString(), tags[i + 1]);
    }
    return Schema.map(new Element(type, 1, map, type == Element.Type.WAY, areal, -1));
  }

  private static List<String> layers(List<Mapped> mapped) {
    return mapped.stream().map(m -> m.layer() + ":" + m.kind() + ":" + m.shape()).toList();
  }

  private static void schema() {
    var node = Element.Type.NODE;
    var way = Element.Type.WAY;
    check("parada de autobús", List.of(), map(node, false, "highway", "bus_stop", "name", "X", "shelter", "yes"));
    check("andén puntual de autobús", List.of(), map(node, false, "public_transport", "platform", "bus", "yes"));
    check("posición de parada", List.of(), map(node, false, "public_transport", "stop_position"));
    check("parada de tren ligero", List.of("transit:stop:POINT"),
      layers(map(node, false, "railway", "tram_stop", "public_transport", "stop_position")));
    check("andén dibujado de autobús", List.of("transit:platform:POLYGON"),
      layers(map(way, true, "public_transport", "platform", "bus", "yes", "area", "yes")));
    check("andén lineal con highway=bus_stop", List.of("transit:platform:LINE"),
      layers(map(way, false, "highway", "bus_stop")));
    check("parabús", List.of("transit:shelter:POINT"),
      layers(map(node, false, "amenity", "shelter", "shelter_type", "public_transport")));

    var roundabout = map(way, true, "highway", "primary", "junction", "roundabout").getFirst();
    check("glorieta es línea", Mapped.Shape.LINE, roundabout.shape());
    check("glorieta de un sentido", "yes", roundabout.attrs().get("oneway"));
    check("sentido inferido marcado", true, roundabout.attrs().get("oneway_implied"));
    var reverse = map(way, false, "highway", "primary", "junction", "roundabout", "oneway", "-1").getFirst();
    check("oneway explícito gana", "-1", reverse.attrs().get("oneway"));
    check("vía normal sin oneway", null, map(way, false, "highway", "primary").getFirst().attrs().get("oneway"));
    check("puente negado", null, map(way, false, "highway", "primary", "bridge", "no").getFirst().attrs().get("is_bridge"));
    check("obra no transitable", "inactive", map(way, false, "highway", "construction").getFirst().kind());
    check("tranvía sobre calle", List.of("roads:minor_road:LINE", "roads:rail:LINE"),
      layers(map(way, false, "highway", "residential", "railway", "tram")));
    check("plaza", List.of("landuse:pedestrian:POLYGON"),
      layers(map(way, true, "highway", "pedestrian", "area", "yes")));
    // El valor real de la Farmacia 1 en un archivo de Protomaps: tipo 1 en los bits altos.
    check("identificador compatible", 17595863189079L, Element.encodeId(node, 17595863189079L & ((1L << 44) - 1)));
  }

  private static void configuration(Path root) throws IOException {
    for (String name : List.of("fidelity", "hybrid", "balanced", "compact")) {
      check("perfil " + name, name, ExperimentConfig.load(root.resolve("experiments/" + name + ".yml")).name());
    }
    var config = ExperimentConfig.parse("""
      name: x
      defaults: {simplify: {method: visvalingam, tolerance_px: {5: 2, 10: 1}}}
      layers: {roads: {simplify: {tolerance_px: {0: 3}}, exclude: {tags: ["highway=track"], attributes: ["addr:*"]}}}
      """);
    var roads = config.layers().get("roads");
    check("hereda el método", "VISVALINGAM", roads.method().name());
    check("reemplaza la tabla entera", 3d, roads.tolerancePx().at(12));
    var water = config.layers().get("water").tolerancePx();
    check("tabla por zoom", List.of(2d, 2d, 2d, 1d, 1d), List.of(water.at(0), water.at(5), water.at(9), water.at(10),
      water.at(15)));
    check("excluye por prefijo", false, roads.keepsTag("roads", "addr:street"));
    rejects("clave mal escrita", "name: x\ndefaults: {simplfy: {}}");
    rejects("capa inexistente", "name: x\nlayers: {road: {}}");
    rejects("método inexistente", "name: x\ndefaults: {simplify: {method: magia}}");
    rejects("zoom fuera de rango", "name: x\nmax_zoom: 20");
    rejects("zooms de dibujo hasta el máximo", "name: x\ndefaults: {overview: {max_zoom: 15, attributes: [kind]}}");
    rejects("zooms de dibujo sin kind", "name: x\ndefaults: {overview: {attributes: [name]}}");
    rejects("alrededores hasta el zoom máximo", "name: x\nbackdrop: {context_max_zoom: 15}");
    rejects("tolerancia negativa", "name: x\ndefaults: {simplify: {tolerance_px: -1}}");
  }

  private static void simplification() {
    var config = ExperimentConfig.parse("name: x\ndefaults: {simplify: {method: douglas_peucker, tolerance_px: {0: 256, 15: 0}}}")
      .layers().get("roads");
    var line = new GeometryFactory().createLineString(new Coordinate[]{new Coordinate(0, 0), new Coordinate(1, 0),
      new Coordinate(2, 0.1), new Coordinate(3, 0)});
    check("simplifica", 2, Simplification.apply(line, config, 10, null).getNumPoints());
    check("respeta el cruce", "LINESTRING (0 0, 2 0.1, 3 0)",
      Simplification.apply(line, config, 10, new boolean[]{false, false, true, false}).toText());
    check("tolerancia 0 no quita colineales", 4, Simplification.apply(line, config, 15, null).getNumPoints());
  }

  private static void region() throws IOException {
    Path dir = temporary();
    Path file = dir.resolve("in.geojson");
    Files.writeString(file, """
      {"type":"FeatureCollection","features":[
        {"type":"Feature","properties":{},"geometry":{"type":"Polygon","coordinates":[[[0,0],[1,0],[1,1],[0,0]]]}},
        {"type":"Feature","properties":{},"geometry":{"type":"Polygon","coordinates":[[[5,5],[6,5],[6,6],[5,5]]]}}]}""");
    Region region = Region.parse("x", file.toString());
    check("une todas las entidades", 2, region.geometry().getNumGeometries());
    check("límites", "0.0000000,0.0000000,6.0000000,6.0000000", region.bounds());
    region.write(dir);
    check("poly", 2L, Files.readAllLines(dir.resolve("region.poly")).stream().filter(l -> l.startsWith("  0.0") ||
      l.startsWith("  0.0000000")).count());
    try {
      Region.parse("x", "10,0,5,5");
      check("bbox invertido", "error", "aceptado");
    } catch (IllegalArgumentException e) {
      check("bbox invertido", true, true);
    }
  }

  // --- de extremo a extremo ----------------------------------------------------------------------------------------

  private static void endToEnd(Path root) throws Exception {
    Path dir = temporary();
    int exit = new ProcessBuilder("osmium", "cat", "-o", dir.resolve("extract.osm.pbf").toString(),
      root.resolve("src/test/fixtures/cruce.osm").toString()).inheritIO().start().waitFor();
    check("osmium cat", 0, exit);
    check("osmium merge", 0, new ProcessBuilder("osmium", "merge", "-o", dir.resolve("surroundings.osm.pbf").toString(),
      root.resolve("src/test/fixtures/cruce.osm").toString(), root.resolve("src/test/fixtures/alrededores.osm").toString())
      .inheritIO().start().waitFor());
    Region.parse("cruce", "-103.36,20.66,-103.34,20.68").write(dir);
    var archives = new ArrayList<Path>();
    for (String name : List.of("fidelity", "compact", "hybrid")) {
      Path output = dir.resolve(name + ".pmtiles");
      Generate.run(dir, root.resolve("experiments/" + name + ".yml"), output, dir.resolve("tmp"), 2, root.resolve("background/fondo-z7.pmtiles"));
      archives.add(output);
    }
    var features = features(archives.getFirst(), 15);
    var first = find(features, "roads", 2, 100);
    var second = find(features, "roads", 2, 101);
    check("vías iguales y contiguas siguen separadas", true, first != null && second != null);
    // Cuatro vértices casi alineados, en el orden de OSM aunque oneway sea -1.
    double[] points = EvalTests.decode(first);
    check("conserva los colineales", 4, points.length / 2);
    check("conserva el orden", true, points[0] < points[2] && points[2] < points[4] && points[4] < points[6]);
    double[] next = EvalTests.decode(second);
    check("comparten el vértice de unión", List.of(points[6], points[7]), List.of(next[0], next[1]));
    check("atributos originales", List.of("-1", "limited", "both", "Calle Uno", "residential", 100L, "way"),
      attrs(first, "oneway", "wheelchair", "sidewalk", "name", "kind_detail", "osm_id", "osm_type"));
    check("vía férrea", List.of("rail", "light_rail", "1435", "contact_line"),
      attrs(find(features, "roads", 2, 105), "kind", "kind_detail", "gauge", "electrified"));
    check("cruce accesible", List.of("lowered", "yes", "marked"),
      attrs(find(features, "road_points", 1, 13), "kerb", "tactile_paving", "crossing"));
    check("sin paradas de autobús", 0L, features.stream().filter(f -> f.id() == Element.encodeId(Element.Type.NODE, 10) ||
      f.id() == Element.encodeId(Element.Type.NODE, 11)).count());
    check("andén de autobús dibujado", "platform", find(features, "transit", 2, 104).tags().get("kind"));
    check("andén lineal", "platform", find(features, "transit", 2, 106).tags().get("kind"));
    check("edificio de estación", "train_station", find(features, "buildings", 2, 103).tags().get("kind_detail"));
    check("lugar", "pharmacy", find(features, "pois", 1, 15).tags().get("kind"));
    check("lugar común visible desde z16", 16L, ((Number) find(features, "pois", 1, 15).tags().get("min_zoom")).longValue());

    overview(archives.getFirst(), archives.getLast());

    // Costa de norte a sur, con el mar al oeste, y una isla en el mar.
    var sea = Ocean.build(Region.parse("x", "-103.36,20.66,-103.34,20.68").geometry(),
      Ocean.coastline(dir.resolve("extract.osm.pbf")));
    check("el mar es un polígono con una isla", List.of(1, 1), List.of(sea.size(), sea.getFirst().getNumInteriorRing()));
    check("mar, tierra e isla", List.of(true, false, false), java.util.stream.Stream.of(new Coordinate(-103.3595, 20.665),
      new Coordinate(-103.345, 20.665), new Coordinate(-103.35825, 20.66975))
      .map(c -> sea.getFirst().contains(new GeometryFactory().createPoint(c))).toList());
    check("sin costa no hay mar", 0, Ocean.build(Region.parse("x", "0,0,1,1").geometry(), List.of()).size());
    check("mar en la capa water, sin id", true, features.stream().anyMatch(f -> f.layer().equals("water") && f.id() == 0 &&
      "ocean".equals(f.tags().get("kind"))));

    Report.run(dir, dir.resolve("report"), 2, archives);
    var report = Json.read(dir.resolve("report/report.json"));
    var fidelity = report.at("/runs/0/evaluation");
    for (String layer : List.of("roads", "buildings", "transit", "pois", "road_points")) {
      var kept = fidelity.at("/conservation/" + layer);
      check("fidelity conserva " + layer, List.of(kept.path("source_elements").asInt(), kept.path("source_vertices").asInt()),
        List.of(kept.path("kept_elements").asInt(), kept.path("kept_vertices").asInt()));
    }
    check("costa completa", List.of(6, 6), List.of(fidelity.at("/coastline/source_vertices").asInt(),
      fidelity.at("/coastline/kept_vertices").asInt()));
    check("nada sin origen", 0, fidelity.at("/integrity/ids_without_source").asInt());
    check("sin vértices fuera de orden", 0, fidelity.at("/integrity/order_violations").asInt());
    check("sin atributos alterados", 0, fidelity.at("/integrity/critical_attributes_altered").size());
    check("sin simplificación en z15", 0d, fidelity.at("/zooms/15/layers/roads/simplification/max_m").asDouble());
    double grid = fidelity.at("/zooms/15/layers/roads/quantization/max_m").asDouble();
    check("cuantización bajo media diagonal de celda", true, grid > 0 && grid < 0.22);
    var hybrid = report.at("/runs/2/evaluation");
    check("híbrido conserva lo mismo", fidelity.path("conservation"), hybrid.path("conservation"));
    check("híbrido íntegro", fidelity.path("integrity"), hybrid.path("integrity"));
    var compact = report.at("/runs/1/evaluation/conservation/roads");
    check("compact sí pierde vértices", true,
      compact.path("kept_vertices").asInt() < compact.path("source_vertices").asInt());
  }

  /** El perfil que se publica: z15 intacto y, más lejos, vías unidas con sólo lo que se dibuja. */
  private static void overview(Path fidelity, Path hybrid) throws IOException {
    var near = features(hybrid, 15);
    check("híbrido idéntico en z15", contents(features(fidelity, 15), "earth", "water"), contents(near, "earth", "water"));
    check("no pierde teselas en z15", true, tiles(hybrid, 15).containsAll(tiles(fidelity, 15)));
    check("tierra en z15", true, near.stream().anyMatch(f -> f.layer().equals("earth")));
    var far = features(hybrid, 10);
    check("carretera y pueblo vecinos", List.of(true, true), List.of("motorway", "town").stream()
      .map(detail -> far.stream().anyMatch(f -> detail.equals(f.tags().get("kind_detail")))).toList());
    check("calles vecinas no", true, features(hybrid, 14).stream().noneMatch(f -> f.layer().equals("roads") &&
      "motorway".equals(f.tags().get("kind_detail"))));
    check("cobertura del suelo hasta z9", List.of(true, true, true, false), java.util.stream.Stream.of(6, 7, 9, 10)
      .map(zoom -> {
        try {
          return features(hybrid, zoom).stream().anyMatch(f -> f.layer().equals("landcover"));
        } catch (IOException e) {
          throw new java.io.UncheckedIOException(e);
        }
      }).toList());
    var before = features(fidelity, 14).stream().filter(f -> f.layer().equals("roads")).toList();
    var after = features(hybrid, 14);
    var roads = after.stream().filter(f -> f.layer().equals("roads")).toList();
    check("une vías en z14", true, !roads.isEmpty() && roads.size() < before.size());
    check("vías unidas sin id", true, roads.stream().allMatch(f -> f.id() == 0));
    check("sólo atributos de dibujo", true, after.stream().noneMatch(f -> f.tags().containsKey("osm_id") ||
      f.tags().containsKey("highway") || f.tags().containsKey("oneway")));
    check("nombre de calle desde z14", List.of(true, false), java.util.stream.Stream.of(14, 13).map(zoom -> {
      try {
        return features(hybrid, zoom).stream().anyMatch(f -> "Calle Uno".equals(f.tags().get("name")));
      } catch (IOException e) {
        throw new java.io.UncheckedIOException(e);
      }
    }).toList());
    check("los lugares empiezan en z15", List.of(false, true), List.of(after, near).stream()
      .map(tile -> tile.stream().anyMatch(f -> f.layer().equals("pois"))).toList());
  }

  private static List<String> contents(List<VectorTile.Feature> features, String... except) {
    return features.stream().filter(f -> !List.of(except).contains(f.layer())).map(f -> f.layer() + f.id() +
      new java.util.TreeMap<>(f.tags()) + Arrays.toString(f.geometry().commands())).sorted().toList();
  }

  private static java.util.Set<TileCoord> tiles(Path archive, int zoom) throws IOException {
    var result = new java.util.HashSet<TileCoord>();
    try (var reader = ReadablePmtiles.newReadFromFile(archive); var coords = reader.getAllTileCoords()) {
      while (coords.hasNext()) {
        TileCoord coord = coords.next();
        if (coord.z() == zoom) {
          result.add(coord);
        }
      }
    }
    return result;
  }

  private static List<VectorTile.Feature> features(Path archive, int zoom) throws IOException {
    var result = new ArrayList<VectorTile.Feature>();
    try (var reader = ReadablePmtiles.newReadFromFile(archive); var coords = reader.getAllTileCoords()) {
      while (coords.hasNext()) {
        TileCoord coord = coords.next();
        if (coord.z() == zoom) {
          result.addAll(VectorTile.decode(Gzip.gunzip(reader.getTile(coord))));
        }
      }
    }
    return result;
  }

  private static VectorTile.Feature find(List<VectorTile.Feature> features, String layer, int type, long id) {
    var types = Map.of(1, Element.Type.NODE, 2, Element.Type.WAY);
    return features.stream().filter(f -> f.layer().equals(layer) && f.id() == Element.encodeId(types.get(type), id))
      .findFirst().orElseThrow(() -> new AssertionError("falta " + layer + " " + type + "/" + id));
  }

  private static List<Object> attrs(VectorTile.Feature feature, String... keys) {
    return Arrays.stream(keys).map(k -> feature.tags().get(k)).toList();
  }
}
