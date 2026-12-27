package org.nodocentral.tiler.eval;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.LinearRing;
import org.locationtech.jts.geom.Polygon;
import org.nodocentral.tiler.Json;
import org.nodocentral.tiler.config.ExperimentConfig;

/** Evalúa varios PMTiles de un mismo recorte y escribe {@code report.json} y {@code report.md}. */
public final class Report {
  private Report() {}

  public static void run(Path clip, Path output, int threads, List<Path> archives) throws IOException {
    long start = System.nanoTime();
    Reference reference = Reference.load(clip.resolve("extract.osm.pbf"), region(clip));
    System.err.printf("Referencia: %,d elementos del PBF en %.1f s%n", reference.byId.size(),
      (System.nanoTime() - start) / 1e9);
    var runs = new ArrayList<Object>();
    for (Path archive : archives) {
      long began = System.nanoTime();
      JsonNode build = Json.read(archive.resolveSibling(archive.getFileName().toString().replace(".pmtiles", ".json")));
      if (build.path("output_bytes").asLong() != Files.size(archive)) {
        throw new IOException(archive + " no corresponde a su JSON: vuelve a generarlo");
      }
      // La configuración con la que se generó, no la que haya hoy en experiments/.
      var config = ExperimentConfig.parse(build.path("config").asText());
      var run = new LinkedHashMap<String, Object>();
      run.put("file", archive.getFileName().toString());
      run.put("build", build);
      run.put("evaluation", new Evaluate(reference, config, threads).run(archive));
      runs.add(run);
      System.err.printf("Evaluado %s en %.1f s%n", config.name(), (System.nanoTime() - began) / 1e9);
    }
    var report = new LinkedHashMap<String, Object>();
    report.put("region", Json.read(clip.resolve("region.geojson")).path("properties"));
    report.put("created_at", LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")));
    report.put("source_bytes", Files.size(clip.resolve("extract.osm.pbf")));
    report.put("runs", runs);
    Json.write(output.resolve("report.json"), report);
    Files.writeString(output.resolve("report.md"), markdown(Json.MAPPER.valueToTree(report)));
  }

  private static Geometry region(Path clip) throws IOException {
    var factory = new GeometryFactory();
    var polygons = new ArrayList<Polygon>();
    for (JsonNode rings : Json.read(clip.resolve("region.geojson")).at("/geometry/coordinates")) {
      var all = new ArrayList<LinearRing>();
      for (JsonNode ring : rings) {
        var points = new ArrayList<Coordinate>();
        ring.forEach(p -> points.add(new Coordinate(p.get(0).asDouble(), p.get(1).asDouble())));
        all.add(factory.createLinearRing(points.toArray(Coordinate[]::new)));
      }
      polygons.add(factory.createPolygon(all.getFirst(), all.subList(1, all.size()).toArray(LinearRing[]::new)));
    }
    return factory.createMultiPolygon(polygons.toArray(Polygon[]::new));
  }

  // --- Markdown ----------------------------------------------------------------------------------------------------

  static String markdown(JsonNode report) {
    var out = new StringBuilder();
    List<JsonNode> runs = new ArrayList<>();
    report.path("runs").forEach(runs::add);
    out.append("# Comparación de perfiles: ").append(report.at("/region/name").asText()).append("\n\n")
      .append(report.path("created_at").asText()).append(" · región ").append(report.at("/region/bounds").asText())
      .append(" · PBF recortado de ").append(megabytes(report.path("source_bytes"))).append("\n\n");

    out.append("## Costo\n\n");
    header(out, "", runs);
    row(out, "Tamaño del PMTiles", runs, r -> megabytes(r.at("/build/output_bytes")));
    double first = runs.getFirst().at("/build/output_bytes").asDouble();
    row(out, "Respecto al primero", runs,
      r -> number(100 * r.at("/build/output_bytes").asDouble() / first, 0) + " %");
    row(out, "Tiempo real", runs, r -> number(r.at("/build/resources/wall_seconds").asDouble(), 1) + " s");
    row(out, "Tiempo de CPU", runs, r -> number(r.at("/build/resources/cpu_seconds").asDouble(), 1) + " s");
    row(out, "Memoria anónima máxima", runs, r -> megabytes(r.at("/build/resources/peak_anonymous_bytes")));
    row(out, "RSS máximo (con archivos mapeados)", runs, r -> megabytes(r.at("/build/resources/peak_rss_bytes")));
    row(out, "Heap máximo usado", runs, r -> megabytes(r.at("/build/resources/peak_heap_bytes")));
    row(out, "Tesela más pesada", runs, r -> {
      long largest = 0;
      for (JsonNode zoom : r.at("/evaluation/zooms")) {
        largest = Math.max(largest, zoom.path("largest_tile_bytes").asLong());
      }
      return number(largest / 1024d, 0) + " KiB";
    });

    row(out, "Tesela más pesada antes del zoom máximo", runs, r -> number(overview(r) / 1024d, 0) + " KiB");

    out.append("\n## Elementos y vértices en el zoom máximo\n\n")
      .append("Conservados / existentes en el PBF dentro de la región. Un vértice cuenta como conservado si la tesela ")
      .append("guarda uno en su misma celda de la rejilla. Las relaciones multipolígono no entran en estas cuentas.\n\n");
    header(out, "Capa", runs);
    for (String layer : layers(runs)) {
      row(out, layer + ", elementos", runs, r -> ratio(r, layer, "elements"));
      row(out, layer + ", vértices", runs, r -> ratio(r, layer, "vertices"));
    }

    out.append("\n## Desviación geométrica de `roads`\n\n")
      .append("Metros sobre el terreno, como mediana / p99 / máximo. *Simplificación*: vértice original → geometría ")
      .append("simplificada sin redondear. *Cuantización*: vértice de la tesela → esa geometría simplificada. ")
      .append("*Total*: en ambos sentidos entre la tesela y OSM; no es la suma de las otras dos. Un guion indica que ahí las ")
      .append("vías van fusionadas y no hay una de OSM con la cual comparar.\n\n");
    deviation(out, runs, "roads", new int[]{15, 14, 13, 12, 10, 8});

    out.append("\n## Desviación en el zoom máximo, por capa (total)\n\n");
    header(out, "Capa", runs);
    for (String layer : layers(runs)) {
      row(out, layer, runs, r -> distances(r, r.at("/evaluation/max_zoom").asInt(), layer, "total"));
    }

    if (runs.getFirst().at("/evaluation/coastline/source_vertices").asLong() > 0) {
      out.append("\n## Línea de costa en el zoom máximo\n\n")
        .append("De cada vértice de `natural=coastline` dentro de la región al borde del polígono `ocean`.\n\n");
      header(out, "", runs);
      row(out, "Vértices conservados", runs, r -> kept(r.at("/evaluation/coastline"), "vertices"));
      row(out, "Desviación mediana / p99 / máximo", runs, r -> distances(r.at("/evaluation/coastline/total")));
    }

    out.append("\n## Integridad en el zoom máximo\n\n");
    header(out, "", runs);
    row(out, "Fragmentos con vértices fuera de orden", runs, r -> r.at("/evaluation/integrity/order_violations").asText());
    row(out, "Entidades sin elemento OSM de origen", runs,
      r -> r.at("/evaluation/integrity/ids_without_source").asText());
    row(out, "Atributos críticos comprobados", runs,
      r -> number(sum(r.at("/evaluation/integrity/critical_attributes_checked")), 0));
    row(out, "Atributos críticos alterados o ausentes", runs, r -> {
      JsonNode altered = r.at("/evaluation/integrity/critical_attributes_altered");
      return altered.isEmpty() ? "0" : altered.toString().replaceAll("[{}\"]", "").replace(",", ", ");
    });
    out.append("\nCada perfil se generó una sola vez: el tiempo y la memoria varían entre corridas y dependen de lo ")
      .append("que haya en la caché de disco.\n");
    return out.toString();
  }

  /** La tesela más pesada de los zooms que sólo sirven para dibujar. */
  private static long overview(JsonNode run) {
    long largest = 0;
    for (var zoom : run.at("/evaluation/zooms").properties()) {
      if (Integer.parseInt(zoom.getKey()) < run.at("/evaluation/max_zoom").asInt()) {
        largest = Math.max(largest, zoom.getValue().path("largest_tile_bytes").asLong());
      }
    }
    return largest;
  }

  private static void deviation(StringBuilder out, List<JsonNode> runs, String layer, int[] zooms) {
    header(out, "Zoom", runs);
    for (int zoom : zooms) {
      row(out, "z" + zoom + " simplificación", runs, r -> distances(r, zoom, layer, "simplification"));
      row(out, "z" + zoom + " cuantización", runs, r -> distances(r, zoom, layer, "quantization"));
      row(out, "z" + zoom + " total", runs, r -> distances(r, zoom, layer, "total"));
    }
  }

  private static String distances(JsonNode run, int zoom, String layer, String metric) {
    return distances(run.at("/evaluation/zooms/" + zoom + "/layers/" + layer + "/" + metric));
  }

  private static String distances(JsonNode d) {
    return d.path("samples").asLong() == 0 ? "—" : number(d.path("p50_m").asDouble(), 2) + " / " +
      number(d.path("p99_m").asDouble(), 2) + " / " + number(d.path("max_m").asDouble(), 2);
  }

  private static String ratio(JsonNode run, String layer, String what) {
    return kept(run.at("/evaluation/conservation/" + layer), what);
  }

  private static String kept(JsonNode n, String what) {
    double source = n.path("source_" + what).asDouble();
    double kept = n.path("kept_" + what).asDouble();
    return source == 0 ? "—" : number(kept, 0) + " / " + number(source, 0) + " (" +
      number(Math.floor(kept / source * 10_000) / 100, 2) + " %)";
  }

  private static List<String> layers(List<JsonNode> runs) {
    var names = new ArrayList<String>();
    runs.getFirst().at("/evaluation/conservation").fieldNames().forEachRemaining(names::add);
    return names;
  }

  private static void header(StringBuilder out, String corner, List<JsonNode> runs) {
    out.append("| ").append(corner).append(" |");
    runs.forEach(r -> out.append(' ').append(r.at("/build/title").asText()).append(" |"));
    out.append("\n|---|").append("---:|".repeat(runs.size())).append('\n');
  }

  private static void row(StringBuilder out, String label, List<JsonNode> runs, Function<JsonNode, String> cell) {
    out.append("| ").append(label).append(" |");
    runs.forEach(r -> out.append(' ').append(cell.apply(r)).append(" |"));
    out.append('\n');
  }

  private static double sum(JsonNode counts) {
    double total = 0;
    for (JsonNode count : counts) {
      total += count.asDouble();
    }
    return total;
  }

  private static String megabytes(JsonNode bytes) {
    return number(bytes.asDouble() / (1 << 20), 1) + " MiB";
  }

  private static String number(double value, int decimals) {
    return String.format(Locale.US, "%,." + decimals + "f", value);
  }
}
