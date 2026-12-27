package org.nodocentral.tiler.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.onthegomap.planetiler.util.YAML;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.nodocentral.tiler.schema.Attributes;

/**
 * Una configuración experimental leída de {@code experiments/*.yml}. Cada capa hereda de {@code defaults}. Una clave
 * desconocida es un error: un parámetro mal escrito daría un experimento distinto del que se cree estar midiendo.
 */
public record ExperimentConfig(String name, String title, String description, int minZoom, int maxZoom,
  Map<String, LayerConfig> layers, Backdrop backdrop) {
  private static final Set<String> ROOT = Set.of("name", "title", "description", "min_zoom", "max_zoom", "defaults",
    "layers", "backdrop");
  private static final Set<String> LAYER = Set.of("enabled", "min_zoom", "max_zoom", "buffer_px", "min_size_px",
    "simplify", "kind_min_zoom", "tags", "exclude", "overview");

  public static ExperimentConfig load(Path file) throws IOException {
    return parse(Files.readString(file));
  }

  public static ExperimentConfig parse(String yaml) {
    JsonNode root = new ObjectMapper().valueToTree(YAML.load(yaml, Map.class));
    checkKeys(root, ROOT, "raíz");
    String name = text(root, "name", null);
    if (name == null || !name.matches("[a-z0-9][a-z0-9-]*")) {
      throw new IllegalArgumentException("name debe usar minúsculas, dígitos y guiones: " + name);
    }
    int minZoom = zoom(root, "min_zoom", 0);
    int maxZoom = zoom(root, "max_zoom", 15);
    if (minZoom > maxZoom) {
      throw new IllegalArgumentException("min_zoom es mayor que max_zoom");
    }
    JsonNode defaults = root.path("defaults");
    JsonNode overrides = root.path("layers");
    checkKeys(overrides, Attributes.layers(), "layers");
    var layers = new HashMap<String, LayerConfig>();
    for (String layer : Attributes.layers()) {
      ObjectNode merged = new ObjectMapper().createObjectNode();
      merge(merged, defaults);
      merge(merged, overrides.path(layer));
      layers.put(layer, layer(merged, layer, minZoom, maxZoom));
    }
    return new ExperimentConfig(name, text(root, "title", name), text(root, "description", ""), minZoom, maxZoom,
      Map.copyOf(layers), backdrop(root.path("backdrop"), maxZoom));
  }

  private static Backdrop backdrop(JsonNode n, int maxZoom) {
    if (n.isMissingNode()) {
      return null;
    }
    checkKeys(n, Set.of("context_max_zoom", "landcover_max_zoom"), "backdrop");
    var result = new Backdrop(zoom(n, "context_max_zoom", 10), zoom(n, "landcover_max_zoom", 7));
    if (result.contextMaxZoom() >= maxZoom || result.landcoverMaxZoom() >= maxZoom) {
      throw new IllegalArgumentException("backdrop debe terminar antes del zoom máximo, que sólo lleva la región");
    }
    return result;
  }

  private static LayerConfig layer(JsonNode n, String layer, int minZoom, int maxZoom) {
    checkKeys(n, LAYER, layer);
    JsonNode simplify = n.path("simplify");
    checkKeys(simplify, Set.of("method", "tolerance_px", "preserve_junctions"), layer + ".simplify");
    JsonNode tags = n.path("tags");
    checkKeys(tags, Set.of("mode", "min_zoom"), layer + ".tags");
    JsonNode exclude = n.path("exclude");
    checkKeys(exclude, Set.of("kinds", "tags", "attributes"), layer + ".exclude");

    LayerConfig.Method method;
    try {
      method = LayerConfig.Method.valueOf(text(simplify, "method", "none").toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException(layer + ".simplify.method: use none, douglas_peucker, visvalingam o " +
        "visvalingam_weighted");
    }
    String mode = text(tags, "mode", "relevant");
    if (!Set.of("all", "relevant").contains(mode)) {
      throw new IllegalArgumentException(layer + ".tags.mode: use all o relevant");
    }
    var kindMinZoom = new HashMap<String, Integer>();
    n.path("kind_min_zoom").fieldNames()
      .forEachRemaining(kind -> kindMinZoom.put(kind, zoom(n.path("kind_min_zoom"), kind, 0)));
    var rules = new ArrayList<LayerConfig.TagRule>();
    for (String rule : strings(exclude, "tags")) {
      int split = rule.indexOf('=');
      if (split < 1) {
        throw new IllegalArgumentException(layer + ".exclude.tags: use clave=valor, no " + rule);
      }
      rules.add(new LayerConfig.TagRule(rule.substring(0, split), rule.substring(split + 1)));
    }
    List<String> attributes = strings(exclude, "attributes");
    if (attributes.contains("kind")) {
      throw new IllegalArgumentException(layer + ".exclude.attributes: kind es obligatorio en el esquema");
    }
    double buffer = n.path("buffer_px").asDouble(4);
    if (!(buffer >= 0 && buffer <= 128)) {
      throw new IllegalArgumentException(layer + ".buffer_px debe estar entre 0 y 128");
    }
    return new LayerConfig(n.path("enabled").asBoolean(true), Math.max(minZoom, zoom(n, "min_zoom", 0)),
      Math.min(maxZoom, zoom(n, "max_zoom", 15)), buffer, table(n, "min_size_px", layer), method,
      table(simplify, "tolerance_px", layer), simplify.path("preserve_junctions").asBoolean(false),
      Map.copyOf(kindMinZoom), mode.equals("all"), zoom(tags, "min_zoom", 0), strings(exclude, "kinds"),
      List.copyOf(rules), new Attributes.Matcher(attributes), overview(n.path("overview"), layer, maxZoom));
  }

  private static LayerConfig.Overview overview(JsonNode n, String layer, int maxZoom) {
    if (n.isMissingNode()) {
      return null;
    }
    checkKeys(n, Set.of("max_zoom", "merge", "attributes", "label_min_zoom"), layer + ".overview");
    int last = zoom(n, "max_zoom", maxZoom - 1);
    if (last >= maxZoom) {
      throw new IllegalArgumentException(layer + ".overview.max_zoom debe ser menor que el zoom máximo, que conserva " +
        "cada elemento de OSM");
    }
    List<String> attributes = strings(n, "attributes");
    if (!attributes.contains("kind")) {
      throw new IllegalArgumentException(layer + ".overview.attributes: kind es obligatorio en el esquema");
    }
    var labels = new HashMap<String, Integer>();
    n.path("label_min_zoom").fieldNames()
      .forEachRemaining(kind -> labels.put(kind, zoom(n.path("label_min_zoom"), kind, 0)));
    return new LayerConfig.Overview(last, n.path("merge").asBoolean(false), new Attributes.Matcher(attributes),
      Map.copyOf(labels));
  }

  private static ZoomTable table(JsonNode n, String key, String layer) {
    JsonNode value = n.path(key);
    return ZoomTable.parse(value.isMissingNode() ? new com.fasterxml.jackson.databind.node.IntNode(0) : value,
      layer + "." + key);
  }

  /** Combina objetos clave por clave, salvo las tablas por zoom, que se reemplazan enteras. */
  private static void merge(ObjectNode target, JsonNode source) {
    source.properties().forEach(entry -> {
      JsonNode existing = target.get(entry.getKey());
      boolean table = entry.getKey().endsWith("_px");
      if (existing instanceof ObjectNode object && entry.getValue().isObject() && !table) {
        merge(object, entry.getValue());
      } else {
        target.set(entry.getKey(), entry.getValue().deepCopy());
      }
    });
  }

  private static void checkKeys(JsonNode n, Set<String> known, String where) {
    n.fieldNames().forEachRemaining(key -> {
      if (!known.contains(key)) {
        throw new IllegalArgumentException("Clave desconocida en " + where + ": " + key + ". Válidas: " +
          known.stream().sorted().toList());
      }
    });
  }

  private static int zoom(JsonNode n, String key, int fallback) {
    JsonNode value = n.path(key);
    if (value.isMissingNode()) {
      return fallback;
    }
    if (!value.isInt() || value.intValue() < 0 || value.intValue() > 15) {
      throw new IllegalArgumentException(key + ": el zoom debe ser un entero entre 0 y 15");
    }
    return value.intValue();
  }

  private static String text(JsonNode n, String key, String fallback) {
    return n.path(key).isMissingNode() ? fallback : n.path(key).asText();
  }

  private static List<String> strings(JsonNode n, String key) {
    var result = new ArrayList<String>();
    n.path(key).forEach(item -> result.add(item.asText()));
    return List.copyOf(result);
  }
}
