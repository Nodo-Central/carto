package org.nodocentral.tiler.schema;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** Etiquetas OSM que cada capa conserva con su nombre y valor originales en el modo {@code relevant}. */
public final class Attributes {
  private static final List<String> NAMES = List.of("name", "name:*", "alt_name", "official_name", "short_name",
    "loc_name", "old_name", "ref", "int_ref", "nat_ref", "operator", "network", "wikidata");

  private static final List<String> ACCESS = List.of("access", "access:*", "vehicle", "vehicle:*", "motor_vehicle",
    "motor_vehicle:*", "motorcar", "motorcycle", "bus", "bus:*", "psv", "psv:*", "minibus", "share_taxi", "trolleybus",
    "taxi", "hgv", "hgv:*", "foot", "foot:*", "bicycle", "bicycle:*", "horse", "emergency");

  private static final List<String> ACCESSIBILITY = List.of("wheelchair", "wheelchair:*", "kerb", "kerb:*",
    "tactile_paving", "ramp", "ramp:*", "handrail", "handrail:*", "step_count", "incline", "width", "est_width",
    "surface", "surface:*", "smoothness", "traffic_signals:sound", "traffic_signals:vibration",
    "traffic_signals:button_operated", "automatic_door", "blind", "deaf", "conveying", "elevator", "lit");

  private static final Map<String, List<String>> BY_LAYER = Map.of(
    "roads", List.of("highway", "railway", "route", "aeroway", "aerialway", "construction", "proposed", "service",
      "oneway", "oneway:*", "junction", "layer", "level", "bridge", "bridge:*", "tunnel", "covered", "indoor",
      "embankment", "cutting", "lanes", "lanes:*", "turn", "turn:*", "change:lanes", "change:lanes:*", "maxspeed",
      "maxspeed:*", "maxheight", "maxweight", "maxwidth", "maxlength", "placement", "divider", "overtaking", "toll",
      "toll:*", "motorroad", "dual_carriageway", "sidewalk", "sidewalk:*", "footway", "footway:*", "crossing",
      "crossing:*", "crossing_ref", "path", "segregated", "cycleway", "cycleway:*", "busway", "busway:*", "sac_scale",
      "tracktype", "living_street", "parking:*", "traffic_calming",
      "gauge", "electrified", "voltage", "frequency", "usage", "passenger_lines", "tracks", "railway:*",
      "disused", "abandoned", "disused:*", "abandoned:*", "colour", "branding", "conditional", "destination",
      "destination:*"),
    "transit", List.of("railway", "public_transport", "amenity", "building", "shelter", "shelter_type", "bench",
      "station", "train", "subway", "light_rail", "tram", "monorail", "funicular", "aerialway", "layer", "level",
      "covered", "local_ref", "colour", "highway", "railway:*", "disused:*", "opening_hours", "toilets:wheelchair",
      "door", "entrance", "height", "area"),
    "road_points", List.of("highway", "railway", "barrier", "crossing", "crossing:*", "crossing_ref",
      "traffic_signals", "traffic_signals:*", "traffic_calming", "direction", "stop", "entrance", "door", "level",
      "layer", "locked", "maxwidth:physical", "maxheight", "railway:*", "button_operated", "supervised"),
    "buildings", List.of("building", "building:*", "height", "min_height", "layer", "location", "addr:*", "amenity",
      "public_transport", "railway", "roof:*", "entrance", "historic"),
    "pois", List.of("amenity", "shop", "tourism", "leisure", "office", "healthcare", "healthcare:*", "historic",
      "craft", "cuisine", "religion", "denomination", "sport", "aeroway", "emergency", "brand", "opening_hours",
      "phone", "website", "addr:*", "level", "natural", "man_made", "fee", "toilets:*", "internet_access", "ele"),
    "landuse", List.of("landuse", "leisure", "natural", "amenity", "highway", "area", "area:highway", "aeroway",
      "place", "boundary", "protect_class", "military", "man_made", "tourism", "sport", "leaf_type", "leaf_cycle",
      "layer"),
    "water", List.of("natural", "water", "waterway", "landuse", "intermittent", "seasonal", "tunnel", "bridge",
      "layer", "salt", "width"),
    "boundaries", List.of("boundary", "admin_level", "disputed", "maritime", "border_type"),
    "places", List.of("place", "population", "capital", "is_in:*", "postal_code", "ele"));

  private static final Map<String, Matcher> MATCHERS = buildMatchers();

  private Attributes() {}

  public static boolean isRelevant(String layer, String tag) {
    Matcher matcher = MATCHERS.get(layer);
    return matcher != null && matcher.matches(tag);
  }

  public static Set<String> layers() {
    return BY_LAYER.keySet();
  }

  private static Map<String, Matcher> buildMatchers() {
    var result = new java.util.HashMap<String, Matcher>();
    BY_LAYER.forEach((layer, own) -> {
      var patterns = new java.util.ArrayList<>(own);
      patterns.addAll(NAMES);
      if (!Set.of("boundaries", "places", "water").contains(layer)) {
        patterns.addAll(ACCESS);
        patterns.addAll(ACCESSIBILITY);
      }
      result.put(layer, new Matcher(patterns));
    });
    return Map.copyOf(result);
  }

  /** Nombres exactos, o prefijos cuando terminan en {@code *}. */
  public static final class Matcher {
    private final Set<String> exact;
    private final List<String> prefixes;

    public Matcher(List<String> patterns) {
      exact = Set.copyOf(patterns.stream().filter(p -> !p.endsWith("*")).toList());
      prefixes = patterns.stream().filter(p -> p.endsWith("*")).map(p -> p.substring(0, p.length() - 1)).toList();
    }

    public boolean matches(String key) {
      return exact.contains(key) || prefixes.stream().anyMatch(key::startsWith);
    }
  }
}
