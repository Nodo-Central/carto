package org.nodocentral.tiler.config;

import java.util.List;
import java.util.Map;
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
  Attributes.Matcher excludedAttributes
) {

  public enum Method {
    NONE, DOUGLAS_PEUCKER, VISVALINGAM, VISVALINGAM_WEIGHTED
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

  public Method methodAt(int zoom) {
    return tolerancePx.at(zoom) == 0 ? Method.NONE : method;
  }
}
