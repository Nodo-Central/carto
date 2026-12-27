package org.nodocentral.tiler.config;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.nodocentral.tiler.schema.Attributes;
import org.nodocentral.tiler.schema.Element;
import org.nodocentral.tiler.schema.Mapped;

/** Parámetros experimentales de una capa. */
public record LayerConfig(
  boolean enabled,
  int minZoom,
  int maxZoom,
  double bufferPx,
  ZoomTable minSizePx,
  Method method,
  ZoomTable tolerancePx,
  boolean preserveJunctions,
  Map<String, Integer> kindMinZoom,
  boolean allTags,
  int tagsMinZoom,
  List<String> excludedKinds,
  List<TagRule> excludedTags,
  Attributes.Matcher excludedAttributes,
  Overview overview
) {

  public enum Method {
    NONE, DOUGLAS_PEUCKER, VISVALINGAM, VISVALINGAM_WEIGHTED
  }

  /**
   * Los zooms que sólo sirven para dibujar, hasta {@code maxZoom}: llevan nada más los atributos listados y, con
   * {@code merge}, las líneas y polígonos de atributos iguales se unen y pierden su identificador.
   */
  public record Overview(int maxZoom, boolean merge, Attributes.Matcher attributes, Map<String, Integer> labelMinZoom) {
    private static final Set<String> LABELS = Set.of("name", "name:es", "name:en", "ref");

    /** Primer zoom en que un atributo normalizado acompaña a un elemento. */
    int attributeZoom(String key, String kind) {
      if (!attributes.matches(key)) {
        return maxZoom + 1;
      }
      Integer label = LABELS.contains(key) ? labelMinZoom.getOrDefault(kind, labelMinZoom.get("*")) : null;
      return label == null ? 0 : label;
    }
  }

  /** {@code clave=valor}, o {@code clave=*} para cualquier valor. */
  public record TagRule(String key, String value) {
    boolean matches(Element e) {
      return value.equals("*") ? e.has(key) : e.is(key, value);
    }
  }

  public boolean accepts(Element element, Mapped mapped) {
    return enabled && !excludedKinds.contains(mapped.kind()) &&
      (mapped.kindDetail() == null || !excludedKinds.contains(mapped.kindDetail())) &&
      excludedTags.stream().noneMatch(rule -> rule.matches(element));
  }

  public int startZoom(Mapped mapped) {
    Integer own = mapped.kindDetail() == null ? null : kindMinZoom.get(mapped.kindDetail());
    if (own == null) {
      own = kindMinZoom.get(mapped.kind());
    }
    return Math.max(minZoom, own != null ? own : mapped.minZoom());
  }

  public boolean keepsTag(String layer, String tag) {
    return (allTags || Attributes.isRelevant(layer, tag)) && !excludedAttributes.matches(tag);
  }

  public int attributeZoom(String key, String kind) {
    return overview == null ? 0 : overview.attributeZoom(key, kind);
  }

  /** En estos zooms una entidad de la tesela puede reunir muchas de OSM. */
  public boolean mergesAt(int zoom) {
    return overview != null && overview.merge() && zoom <= overview.maxZoom();
  }

  public Method methodAt(int zoom) {
    return tolerancePx.at(zoom) == 0 ? Method.NONE : method;
  }
}
