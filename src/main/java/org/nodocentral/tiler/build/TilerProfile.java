package org.nodocentral.tiler.build;

import com.onthegomap.planetiler.FeatureCollector;
import com.onthegomap.planetiler.Profile;
import com.onthegomap.planetiler.VectorTile;
import com.onthegomap.planetiler.reader.SourceFeature;
import com.onthegomap.planetiler.reader.osm.OsmElement;
import com.onthegomap.planetiler.reader.osm.OsmRelationInfo;
import com.onthegomap.planetiler.reader.osm.OsmSourceFeature;
import java.util.List;
import java.util.Map;
import org.nodocentral.tiler.config.ExperimentConfig;
import org.nodocentral.tiler.config.LayerConfig;
import org.nodocentral.tiler.schema.Element;
import org.nodocentral.tiler.schema.Mapped;
import org.nodocentral.tiler.schema.Schema;

/**
 * Une el esquema con Planetiler. No implementa ningún posproceso de capas: ahí es donde otros perfiles fusionan vías,
 * y aquí cada elemento OSM debe seguir siendo una sola entidad con sus vértices en orden.
 */
public final class TilerProfile implements Profile {
  static final String OCEAN_SOURCE = "ocean";
  private final ExperimentConfig config;
  private final Junctions junctions = new Junctions();
  private final boolean needsJunctions;

  public TilerProfile(ExperimentConfig config) {
    this.config = config;
    this.needsJunctions = config.layers().get("roads").preserveJunctions();
  }

  /** Los límites administrativos sólo llevan su nivel en la relación. */
  public record AdminRelation(long id, int level) implements OsmRelationInfo {}

  public static int adminLevel(Map<String, Object> tags) {
    if (!"administrative".equals(tags.get("boundary"))) {
      return -1;
    }
    try {
      return Integer.parseInt(String.valueOf(tags.get("admin_level")));
    } catch (NumberFormatException e) {
      return -1;
    }
  }

  @Override
  public List<OsmRelationInfo> preprocessOsmRelation(OsmElement.Relation relation) {
    int level = adminLevel(relation.tags());
    return level < 0 ? null : List.of(new AdminRelation(relation.id(), level));
  }

  @Override
  public void preprocessOsmWay(OsmElement.Way way) {
    if (needsJunctions && Schema.isNetworkWay(way.tags())) {
      junctions.add(way.nodes());
    }
  }

  @Override
  public void processFeature(SourceFeature source, FeatureCollector features) {
    if (OCEAN_SOURCE.equals(source.getSource())) {
      ocean(features);
      return;
    }
    if (!(source instanceof OsmSourceFeature<?> osm)) {
      return;
    }
    Element element = toElement(source, osm.originalElement());
    for (Mapped mapped : Schema.map(element)) {
      LayerConfig layer = config.layers().get(mapped.layer());
      if (layer.accepts(element, mapped)) {
        emit(element, osm.originalElement(), mapped, layer, features);
      }
    }
  }

  /** El mar reúne muchas vías de costa: no lleva identificador de OSM. */
  private void ocean(FeatureCollector features) {
    LayerConfig layer = config.layers().get(Schema.OCEAN.layer());
    int minZoom = layer.startZoom(Schema.OCEAN);
    if (!layer.enabled() || layer.excludedKinds().contains(Schema.OCEAN.kind()) || minZoom > layer.maxZoom()) {
      return;
    }
    features.polygon(Schema.OCEAN.layer())
      .setId(VectorTile.NO_FEATURE_ID)
      .setMinZoom(minZoom)
      .setMaxZoom(layer.maxZoom())
      .setBufferPixels(layer.bufferPx())
      .setSortKey(Schema.OCEAN.rank())
      .setMinPixelSizeOverrides(zoom -> layer.minSizePx().at(zoom))
      .setMinPixelSizeAtMaxZoom(layer.minSizePx().at(config.maxZoom()))
      .transformScaledGeometryByZoom(zoom -> geometry -> Simplification.apply(geometry, layer, zoom, null))
      .setAttr("kind", Schema.OCEAN.kind());
  }

  private Element toElement(SourceFeature source, OsmElement original) {
    Element.Type type = switch (original) {
      case OsmElement.Node ignored -> Element.Type.NODE;
      case OsmElement.Way ignored -> Element.Type.WAY;
      default -> Element.Type.RELATION;
    };
    int level = source.relationInfo(AdminRelation.class).stream().mapToInt(r -> r.relation().level()).min().orElse(-1);
    if (level < 0 && type == Element.Type.WAY) {
      level = adminLevel(source.tags());
    }
    return new Element(type, source.id(), source.tags(), source.canBeLine(), source.canBePolygon(), level);
  }

  private void emit(Element element, OsmElement original, Mapped mapped, LayerConfig layer, FeatureCollector features) {
    int minZoom = layer.startZoom(mapped);
    if (minZoom > layer.maxZoom()) {
      return;
    }
    var feature = switch (mapped.shape()) {
      case POINT -> features.point(mapped.layer());
      case LINE -> features.line(mapped.layer());
      case POLYGON -> features.polygon(mapped.layer());
      case LABEL -> features.pointOnSurface(mapped.layer());
    };
    feature.setId(element.tileId())
      .setMinZoom(minZoom)
      .setMaxZoom(layer.maxZoom())
      .setBufferPixels(layer.bufferPx())
      .setSortKey(mapped.rank());

    boolean outline = mapped.shape() == Mapped.Shape.LINE || mapped.shape() == Mapped.Shape.POLYGON;
    if (outline) {
      // Planetiler trata aparte el zoom máximo e ignora ahí la tabla por zoom, así que se fijan los dos.
      feature.setMinPixelSizeOverrides(zoom -> layer.minSizePx().at(zoom))
        .setMinPixelSizeAtMaxZoom(layer.minSizePx().at(config.maxZoom()));
      boolean[] pinned = layer.preserveJunctions() && mapped.shape() == Mapped.Shape.LINE &&
        original instanceof OsmElement.Way way && Schema.isNetworkWay(way.tags()) ? junctions.pinned(way.nodes()) : null;
      feature.transformScaledGeometryByZoom(zoom -> geometry -> Simplification.apply(geometry, layer, zoom, pinned));
    } else {
      feature.setMinPixelSize(0).setMinPixelSizeAtMaxZoom(0);
    }

    element.tags().forEach((key, value) -> {
      if (layer.keepsTag(mapped.layer(), key)) {
        feature.setAttrWithMinzoom(key, value, layer.tagsMinZoom());
      }
    });
    mapped.attrs().forEach((key, value) -> {
      if (!layer.excludedAttributes().matches(key)) {
        feature.setAttr(key, value);
      }
    });
    feature.setAttr("kind", mapped.kind());
    if (mapped.kindDetail() != null) {
      feature.setAttr("kind_detail", mapped.kindDetail());
    }
    if (!layer.excludedAttributes().matches("osm_id")) {
      feature.setAttr("osm_id", element.id());
    }
    if (!layer.excludedAttributes().matches("osm_type")) {
      feature.setAttr("osm_type", element.type().label);
    }
  }

  @Override
  public String name() {
    return "Nodo Central: " + config.title();
  }

  @Override
  public String description() {
    return config.description();
  }

  @Override
  public String version() {
    return Schema.VERSION;
  }

  @Override
  public String attribution() {
    return OSM_ATTRIBUTION;
  }

  @Override
  public Map<String, String> extraArchiveMetadata() {
    return Map.of("tiler:experiment", config.name(), "tiler:schema", Schema.VERSION);
  }
}
