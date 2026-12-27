package org.nodocentral.tiler.build;

import com.onthegomap.planetiler.FeatureCollector;
import com.onthegomap.planetiler.FeatureMerge;
import com.onthegomap.planetiler.Profile;
import com.onthegomap.planetiler.VectorTile;
import com.onthegomap.planetiler.geo.GeometryException;
import com.onthegomap.planetiler.geo.GeometryType;
import com.onthegomap.planetiler.geo.TileCoord;
import com.onthegomap.planetiler.reader.SourceFeature;
import com.onthegomap.planetiler.reader.osm.OsmElement;
import com.onthegomap.planetiler.reader.osm.OsmRelationInfo;
import com.onthegomap.planetiler.reader.osm.OsmSourceFeature;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.nodocentral.tiler.config.ExperimentConfig;
import org.nodocentral.tiler.config.LayerConfig;
import org.nodocentral.tiler.schema.Element;
import org.nodocentral.tiler.schema.Mapped;
import org.nodocentral.tiler.schema.Schema;

/**
 * Une el esquema con Planetiler. En el zoom máximo cada elemento OSM es una sola entidad con sus vértices en orden:
 * de ahí leen los algoritmos. Sólo se fusiona en los zooms que un perfil declara como {@code overview}.
 */
public final class TilerProfile implements Profile {
  static final String OCEAN_SOURCE = "ocean";
  static final String LAND_SOURCE = "land";
  private final ExperimentConfig config;
  private final Junctions junctions = new Junctions();
  private final boolean needsJunctions;
  private final Surroundings surroundings;

  /** @param surroundings los alrededores de la región, o null si el perfil no los dibuja */
  TilerProfile(ExperimentConfig config, Surroundings surroundings) {
    this.config = config;
    this.surroundings = surroundings;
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
    if (LAND_SOURCE.equals(source.getSource())) {
      LayerConfig water = config.layers().get(Schema.OCEAN.layer()); // la costa debe coincidir con la del mar
      features.polygon(Schema.EARTH)
        .setId(VectorTile.NO_FEATURE_ID)
        .setZoomRange(config.minZoom(), config.maxZoom())
        .setBufferPixels(water.bufferPx())
        .setMinPixelSizeOverrides(zoom -> water.minSizePx().at(zoom))
        .setMinPixelSizeAtMaxZoom(water.minSizePx().at(config.maxZoom()))
        .transformScaledGeometryByZoom(zoom -> geometry -> Simplification.apply(geometry, water, zoom, null))
        .setAttr("kind", Schema.EARTH);
      return;
    }
    if (!(source instanceof OsmSourceFeature<?> osm)) {
      return;
    }
    Element element = toElement(source, osm.originalElement());
    boolean outside = surroundings != null && surroundings.isOutside(osm.originalElement());
    for (Mapped mapped : Schema.map(element)) {
      LayerConfig layer = config.layers().get(mapped.layer());
      if (layer.accepts(element, mapped) && (!outside || Schema.isContext(element, mapped))) {
        emit(element, osm.originalElement(), mapped, layer, features,
          outside ? Math.min(layer.maxZoom(), surroundings.settings.contextMaxZoom()) : layer.maxZoom());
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

  private void emit(Element element, OsmElement original, Mapped mapped, LayerConfig layer, FeatureCollector features,
    int maxZoom) {
    int minZoom = layer.startZoom(mapped);
    if (minZoom > maxZoom) {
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
      .setMaxZoom(maxZoom)
      .setBufferPixels(layer.bufferPx())
      .setSortKey(mapped.rank());

    boolean outline = mapped.shape() == Mapped.Shape.LINE || mapped.shape() == Mapped.Shape.POLYGON;
    if (outline) {
      // Planetiler trata aparte el zoom máximo e ignora ahí la tabla por zoom, así que se fijan los dos.
      feature.setMinPixelSizeOverrides(zoom -> layer.minSizePx().at(zoom))
        .setMinPixelSizeAtMaxZoom(layer.minSizePx().at(config.maxZoom()));
      boolean[] pinned = layer.preserveJunctions() && mapped.shape() == Mapped.Shape.LINE &&
        original instanceof OsmElement.Way way && Schema.isNetworkWay(way.tags()) ? junctions.pinned(way.nodes()) : null;
      feature.transformScaledGeometryByZoom(zoom -> geometry ->
        // Si se van a unir, se simplifican después: así desaparecen también los puntos donde OSM corta la calle.
        mapped.shape() == Mapped.Shape.LINE && layer.mergesAt(zoom) ? geometry :
          Simplification.apply(geometry, layer, zoom, pinned));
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
        feature.setAttrWithMinzoom(key, value, layer.attributeZoom(key, mapped.kind()));
      }
    });
    feature.setAttr("kind", mapped.kind());
    if (mapped.kindDetail() != null) {
      feature.setAttrWithMinzoom("kind_detail", mapped.kindDetail(), layer.attributeZoom("kind_detail", mapped.kind()));
    }
    if (!layer.excludedAttributes().matches("osm_id")) {
      feature.setAttrWithMinzoom("osm_id", element.id(), layer.attributeZoom("osm_id", mapped.kind()));
    }
    if (!layer.excludedAttributes().matches("osm_type")) {
      feature.setAttrWithMinzoom("osm_type", element.type().label, layer.attributeZoom("osm_type", mapped.kind()));
    }
  }

  @Override
  public boolean postProcessEveryTile() {
    return surroundings != null; // el fondo depende de dónde está la tesela
  }

  @Override
  public Map<String, List<VectorTile.Feature>> postProcessTileFeatures(TileCoord coord,
    Map<String, List<VectorTile.Feature>> layers) throws GeometryException {
    if (surroundings == null) {
      return layers;
    }
    if (!surroundings.publishes(coord)) {
      return Map.of();
    }
    var result = new HashMap<>(layers);
    var background = surroundings.background.at(coord);
    if (!background.isEmpty()) {
      // El fondo guardado cubre la tesela entera; lo calculado con el PBF, sólo los alrededores de la región.
      result.put(Schema.EARTH, background.getOrDefault(Schema.EARTH, List.of()));
      var water = new ArrayList<>(background.getOrDefault(Schema.OCEAN.layer(), List.of()));
      layers.getOrDefault(Schema.OCEAN.layer(), List.of()).stream()
        .filter(f -> !Schema.OCEAN.kind().equals(f.tags().get("kind"))).forEach(water::add);
      result.put(Schema.OCEAN.layer(), water);
    }
    if (coord.z() <= surroundings.settings.landcoverMaxZoom()) {
      result.put(Schema.LANDCOVER, surroundings.background.landcover(coord));
    }
    result.values().removeIf(List::isEmpty);
    return result;
  }

  @Override
  public List<VectorTile.Feature> postProcessLayerFeatures(String name, int zoom, List<VectorTile.Feature> items) {
    LayerConfig layer = config.layers().get(name);
    if (layer == null || !layer.mergesAt(zoom)) {
      return items;
    }
    // Los puntos no se unen y conservan su identificador.
    var anonymous = items.stream().map(f -> f.geometry().geomType() == GeometryType.POINT ? f :
      f.copyWithIdAndGeometry(VectorTile.NO_FEATURE_ID, f.geometry())).toList();
    boolean simplifies = layer.methodAt(zoom) != LayerConfig.Method.NONE;
    var lines = FeatureMerge.mergeLineStrings(anonymous, attrs -> 0d, -1, -1, simplifies,
      simplifies ? geometry -> Simplification.merged(geometry, layer, zoom) : null);
    return FeatureMerge.mergeMultiPolygon(lines);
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
    var credits = new ArrayList<>(List.of(OSM_ATTRIBUTION));
    if (surroundings != null) {
      credits.add(credit("https://esa-worldcover.org", "&copy; ESA WorldCover 2020") + " (" +
        credit("https://creativecommons.org/licenses/by/4.0/", "CC BY 4.0") + ")");
      credits.add(credit("https://protomaps.com", "&copy; Protomaps"));
    }
    return String.join(", ", credits);
  }

  private static String credit(String url, String text) {
    return "<a href=\"" + url + "\" target=\"_blank\">" + text + "</a>";
  }

  @Override
  public Map<String, String> extraArchiveMetadata() {
    return Map.of("tiler:experiment", config.name(), "tiler:schema", Schema.VERSION);
  }
}
