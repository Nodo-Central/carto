package org.nodocentral.tiler.schema;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.nodocentral.tiler.schema.Mapped.Shape;

/**
 * El esquema de capas de Nodo Central: qué elementos OSM entran, en qué capa y con qué clasificación.
 * <p>
 * Los nombres {@code roads}, {@code kind}, {@code kind_detail}, {@code is_bridge}, etc. coinciden con los de Protomaps
 * porque el editor GTFS y Mi Viaje ya los leen. Es un contrato de nombres, no una dependencia: ver docs/esquema.md.
 */
public final class Schema {
  public static final String VERSION = "1.2.0";
  /** El mar, calculado con la línea de costa. Va debajo del resto del agua. */
  public static final Mapped OCEAN = new Mapped("water", Mapped.Shape.POLYGON, "ocean", null, Map.of(), 0, -1);

  /** Capas de fondo: no salen de elementos de OSM y no se configuran como las demás. */
  public static final String EARTH = "earth";
  public static final String LANDCOVER = "landcover";

  private static final Set<String> MAJOR = Set.of("trunk", "trunk_link", "primary", "primary_link", "secondary",
    "secondary_link", "tertiary", "tertiary_link");
  private static final Set<String> MINOR = Set.of("unclassified", "residential", "living_street", "service", "road",
    "raceway", "busway", "bus_guideway");
  private static final Set<String> PATHS = Set.of("pedestrian", "track", "path", "cycleway", "bridleway", "footway",
    "steps", "corridor");
  /** Todavía no existen o ya no existen: no deben pasar por calles transitables. */
  private static final Set<String> INACTIVE_ROADS = Set.of("construction", "proposed", "planned", "abandoned",
    "disused", "razed", "demolished");
  private static final Set<String> TRACKS = Set.of("rail", "light_rail", "subway", "tram", "narrow_gauge", "monorail",
    "funicular", "preserved", "miniature", "construction", "proposed", "disused", "abandoned", "razed", "yard");
  private static final Set<String> RAIL_POINTS = Set.of("station", "halt", "tram_stop", "stop", "subway_entrance",
    "train_station_entrance", "platform", "buffer_stop");
  private static final Set<String> ROAD_RAIL_POINTS = Set.of("level_crossing", "crossing", "tram_level_crossing",
    "tram_crossing", "switch", "railway_crossing", "signal");
  private static final Set<String> ROAD_POINTS = Set.of("crossing", "traffic_signals", "stop", "give_way",
    "mini_roundabout", "turning_circle", "turning_loop", "motorway_junction", "elevator", "speed_camera", "toll_gantry");
  private static final Set<String> AREA_AMENITIES = Set.of("school", "university", "college", "kindergarten",
    "hospital", "clinic", "parking", "marketplace", "grave_yard", "prison", "place_of_worship", "bus_station");
  private static final Set<String> SQUARES = Set.of("pedestrian", "footway", "path", "service", "living_street",
    "residential", "platform", "corridor");
  private static final List<String> POI_KEYS = List.of("amenity", "shop", "tourism", "leisure", "healthcare", "office",
    "historic", "craft", "emergency", "aeroway");
  /** Lugares que orientan por sí mismos. */
  private static final Set<String> LANDMARK_POIS = Set.of("hospital", "university", "college", "townhall", "stadium",
    "museum", "theatre", "library", "zoo", "aerodrome", "terminal", "marketplace", "mall", "department_store",
    "supermarket", "park", "nature_reserve", "peak", "volcano", "beach", "attraction");
  /** Mobiliario tan abundante que sólo tiene sentido en el zoom de mayor detalle. */
  private static final Set<String> MINOR_POIS = Set.of("bench", "waste_basket", "parking_space", "vending_machine",
    "bicycle_parking", "recycling", "fire_hydrant", "swimming_pool", "pitch", "garden", "information", "picnic_table",
    "yes");

  private Schema() {}

  public static List<Mapped> map(Element e) {
    if (e.tags().isEmpty()) {
      return List.of();
    }
    List<Mapped> out = new ArrayList<>(2);
    transit(e, out);
    if (e.type() == Element.Type.NODE) {
      roadPoint(e, out);
      place(e, out);
      address(e, out);
    } else {
      roads(e, out);
      boundary(e, out);
      water(e, out);
      building(e, out);
      landuse(e, out);
    }
    poi(e, out);
    return out;
  }

  /** Lo que orienta fuera de la región: carreteras, ciudades, límites estatales y agua. */
  public static boolean isContext(Element e, Mapped mapped) {
    return switch (mapped.layer()) {
      case "roads" -> mapped.kind().equals("highway") || mapped.kindDetail() != null &&
        Set.of("trunk", "trunk_link", "primary").contains(mapped.kindDetail());
      case "boundaries" -> Set.of("country", "region").contains(mapped.kind()) && !e.affirms("maritime");
      case "places" -> Set.of("country", "region", "locality").contains(mapped.kind());
      case "water" -> true;
      default -> false;
    };
  }

  // --- roads ---------------------------------------------------------------------------------------------------

  /** Indica si sus vértices compartidos son cruces de la red vial o ferroviaria. */
  public static boolean isNetworkWay(Map<String, Object> tags) {
    return tags.containsKey("highway") || tags.containsKey("railway");
  }

  private static void roads(Element e, List<Mapped> out) {
    if (!e.lineal()) {
      return;
    }
    String highway = e.get("highway");
    // area=yes es una plaza: va como polígono en landuse, no como un anillo transitable.
    if (highway != null && !(e.areal() && e.is("area", "yes"))) {
      road(e, highway, out);
    }
    String railway = e.get("railway");
    if (railway != null && TRACKS.contains(railway)) {
      Map<String, Object> attrs = lineAttrs(e);
      copy(e, attrs, "service");
      int zoom = e.has("service") || railway.equals("yard") ? 12 : INACTIVE_ROADS.contains(railway) ? 13 :
        railway.equals("rail") ? 7 : 9;
      out.add(new Mapped("roads", Shape.LINE, "rail", railway, attrs, zoom, 60 + level(e) * 100));
    }
    String aeroway = e.get("aeroway");
    if (aeroway != null && Set.of("runway", "taxiway").contains(aeroway)) {
      out.add(new Mapped("roads", Shape.LINE, "aeroway", aeroway, lineAttrs(e), aeroway.equals("runway") ? 9 : 11, 5));
    }
    if (e.is("route", "ferry")) {
      out.add(new Mapped("roads", Shape.LINE, "ferry", "ferry", lineAttrs(e), 10, 4));
    }
    if (e.has("aerialway") && !e.is("aerialway", "station", "pylon")) {
      out.add(new Mapped("roads", Shape.LINE, "aerialway", e.get("aerialway"), lineAttrs(e), 11, 99));
    }
  }

  private static void road(Element e, String highway, List<Mapped> out) {
    if (highway.equals("platform") || highway.equals("bus_stop") || highway.equals("rest_area") ||
      highway.equals("services")) {
      return;
    }
    String base = highway.endsWith("_link") ? highway.substring(0, highway.length() - 5) : highway;
    String kind;
    int zoom;
    int rank;
    if (base.equals("motorway")) {
      kind = "highway";
      zoom = 5;
      rank = 50;
    } else if (MAJOR.contains(highway)) {
      kind = "major_road";
      zoom = switch (base) {
        case "trunk" -> 6;
        case "primary" -> 7;
        case "secondary" -> 9;
        default -> 10;
      };
      rank = 52 - zoom;
    } else if (MINOR.contains(highway)) {
      kind = "minor_road";
      zoom = highway.equals("service") ? 13 : highway.equals("busway") || highway.equals("bus_guideway") ? 10 : 12;
      rank = highway.equals("service") ? 30 : 35;
    } else if (PATHS.contains(highway)) {
      kind = "path";
      zoom = 13;
      rank = 20;
    } else if (INACTIVE_ROADS.contains(highway)) {
      kind = "inactive";
      zoom = 13;
      rank = 10;
    } else {
      kind = "other";
      zoom = 13;
      rank = 15;
    }
    Map<String, Object> attrs = lineAttrs(e);
    copy(e, attrs, "service");
    if (highway.endsWith("_link")) {
      attrs.put("is_link", true);
      zoom = Math.max(zoom, 9);
    }
    impliedOneway(e, highway, attrs);
    if (e.has("ref") && !kind.equals("path")) {
      attrs.put("shield_text", e.get("ref").split(";")[0].trim());
    }
    out.add(new Mapped("roads", Shape.LINE, kind, highway, attrs, zoom, rank + level(e) * 100));
  }

  /**
   * En OSM una glorieta o una autopista son de un solo sentido aunque nadie lo escriba. Los consumidores sólo leen
   * {@code oneway}, así que se hace explícito y {@code oneway_implied} avisa que no estaba en los datos.
   */
  private static void impliedOneway(Element e, String highway, Map<String, Object> attrs) {
    if (e.has("oneway")) {
      attrs.put("oneway", e.get("oneway"));
    } else if (e.is("junction", "roundabout", "circular") || highway.equals("motorway")) {
      attrs.put("oneway", "yes");
      attrs.put("oneway_implied", true);
    }
  }

  private static Map<String, Object> lineAttrs(Element e) {
    Map<String, Object> attrs = named(e);
    copy(e, attrs, "ref", "network", "layer", "access");
    // Sólo se escriben cuando son ciertos: los estilos preguntan si el atributo existe.
    if (e.affirms("bridge")) {
      attrs.put("is_bridge", true);
    }
    if (e.affirms("tunnel")) {
      attrs.put("is_tunnel", true);
    }
    return attrs;
  }

  private static int level(Element e) {
    int level = 0;
    try {
      level = e.has("layer") ? (int) Double.parseDouble(e.get("layer")) : 0;
    } catch (NumberFormatException ignored) {
      // layer con texto libre: se trata como superficie
    }
    if (level == 0) {
      level = e.affirms("bridge") ? 1 : e.affirms("tunnel") ? -1 : 0;
    }
    return Math.clamp(level, -9, 9);
  }

  // --- transit ---------------------------------------------------------------------------------------------------

  private static void transit(Element e, List<Mapped> out) {
    if (TransitStops.isConventionalBusStop(e)) {
      return;
    }
    boolean node = e.type() == Element.Type.NODE;
    if (e.is("railway", "platform") || e.is("public_transport", "platform") || e.is("highway", "platform") ||
      (!node && e.is("highway", "bus_stop"))) {
      add(e, out, "transit", "platform", platformMode(e), node ? 14 : 13, 10, false);
    } else if (e.is("railway", "platform_edge")) {
      add(e, out, "transit", "platform_edge", platformMode(e), 14, 20, false);
    } else if (e.has("railway") && RAIL_POINTS.contains(e.get("railway"))) {
      String railway = e.get("railway");
      String kind = railway.contains("entrance") ? "entrance" : railway.contains("stop") ? "stop" : "station";
      add(e, out, "transit", kind, railway, kind.equals("station") ? 10 : 13, 30, true);
    } else if (e.is("public_transport", "station") || e.is("amenity", "bus_station")) {
      add(e, out, "transit", "station", e.is("amenity", "bus_station") ? "bus_station" : platformMode(e), 11, 30, true);
    } else if (e.is("public_transport", "stop_position")) {
      add(e, out, "transit", "stop", platformMode(e), 14, 25, false);
    } else if (e.is("amenity", "shelter") && e.is("shelter_type", "public_transport")) {
      add(e, out, "transit", "shelter", "public_transport", 14, 22, false);
    } else if (e.is("amenity", "ferry_terminal") || e.is("aerialway", "station")) {
      add(e, out, "transit", "station", e.has("aerialway") ? "aerialway" : "ferry_terminal", 11, 30, true);
    }
  }

  private static String platformMode(Element e) {
    for (String mode : List.of("subway", "light_rail", "tram", "train", "monorail", "funicular", "aerialway", "ferry",
      "bus", "trolleybus")) {
      if (e.is(mode, "yes", "designated")) {
        return mode;
      }
    }
    return e.has("railway") ? "rail" : e.is("highway", "bus_stop") ? "bus" : "unspecified";
  }

  // --- puntos sobre la red ---------------------------------------------------------------------------------------

  private static void roadPoint(Element e, List<Mapped> out) {
    String highway = e.get("highway");
    String railway = e.get("railway");
    String kind;
    String detail;
    if (highway != null && ROAD_POINTS.contains(highway)) {
      kind = highway;
      detail = highway.equals("crossing") ? e.get("crossing") : null;
    } else if (railway != null && ROAD_RAIL_POINTS.contains(railway)) {
      kind = "railway_point";
      detail = railway;
    } else if (e.has("barrier")) {
      kind = "barrier";
      detail = e.get("barrier");
    } else if (e.has("kerb")) {
      kind = "kerb";
      detail = e.get("kerb");
    } else if (e.has("traffic_calming")) {
      kind = "traffic_calming";
      detail = e.get("traffic_calming");
    } else if (e.has("entrance")) {
      kind = "entrance";
      detail = e.get("entrance");
    } else {
      return;
    }
    out.add(new Mapped("road_points", Shape.POINT, kind, detail, named(e), 14, 0));
  }

  // --- superficies -----------------------------------------------------------------------------------------------

  private static void building(Element e, List<Mapped> out) {
    if (!e.areal()) {
      return;
    }
    boolean part = e.affirms("building:part");
    if (!part && !e.affirms("building")) {
      return;
    }
    Map<String, Object> attrs = named(e);
    metres(e, attrs, "height");
    metres(e, attrs, "min_height");
    String detail = e.get(part ? "building:part" : "building");
    out.add(new Mapped("buildings", Shape.POLYGON, part ? "building_part" : "building", detail, attrs, 13, 0));
  }

  private static void address(Element e, List<Mapped> out) {
    if (e.has("addr:housenumber")) {
      Map<String, Object> attrs = new TreeMap<>();
      attrs.put("addr_housenumber", e.get("addr:housenumber"));
      out.add(new Mapped("buildings", Shape.POINT, "address", null, attrs, 15, 1));
    }
  }

  private static void metres(Element e, Map<String, Object> attrs, String key) {
    if (e.has(key)) {
      try {
        attrs.put(key, Double.parseDouble(e.get(key).replace("m", "").trim()));
      } catch (NumberFormatException ignored) {
        // unidades distintas de metros: queda la etiqueta original
      }
    }
  }

  private static void water(Element e, List<Mapped> out) {
    String waterway = e.get("waterway");
    boolean surface = e.is("natural", "water") || e.is("landuse", "reservoir", "basin") ||
      e.is("waterway", "riverbank", "dock", "boatyard");
    if (surface && e.areal()) {
      String kind = e.is("water", "lake", "river", "canal", "reservoir", "pond", "basin") ? e.get("water") : "water";
      out.add(new Mapped("water", Shape.POLYGON, kind, e.get("water"), named(e), 6, 0));
    } else if (waterway != null && e.lineal()) {
      int zoom = switch (waterway) {
        case "river" -> 8;
        case "canal" -> 10;
        case "stream" -> 12;
        case "drain", "ditch" -> 13;
        default -> -1;
      };
      if (zoom > 0) {
        Map<String, Object> attrs = lineAttrs(e);
        out.add(new Mapped("water", Shape.LINE, waterway, waterway, attrs, zoom, 1));
      }
    }
  }

  private static void landuse(Element e, List<Mapped> out) {
    if (!e.areal()) {
      return;
    }
    String kind = null;
    String key = null;
    int zoom = 10;
    if (e.has("aeroway") && e.is("aeroway", "aerodrome", "runway", "taxiway", "apron", "helipad", "terminal")) {
      key = "aeroway";
    } else if (e.is("area", "yes") && e.has("highway") && SQUARES.contains(e.get("highway"))) {
      key = "highway";
      zoom = 13;
    } else if (e.has("landuse") && !e.is("landuse", "reservoir", "basin")) {
      key = "landuse";
    } else if (e.is("leisure", "park", "golf_course", "nature_reserve", "playground", "pitch", "stadium", "garden",
      "sports_centre", "dog_park", "marina", "track", "swimming_pool", "common", "recreation_ground")) {
      key = "leisure";
      zoom = e.is("leisure", "park", "golf_course", "nature_reserve") ? 9 : 13;
    } else if (e.has("natural") && !e.is("natural", "water", "coastline", "bay", "strait")) {
      key = "natural";
    } else if (e.has("amenity") && AREA_AMENITIES.contains(e.get("amenity"))) {
      key = "amenity";
      zoom = 12;
    } else if (e.is("tourism", "zoo", "theme_park")) {
      key = "tourism";
    } else if (e.is("boundary", "national_park", "protected_area")) {
      key = "boundary";
      zoom = 8;
    } else if (e.is("man_made", "pier", "bridge")) {
      key = "man_made";
      zoom = 13;
    } else if (e.is("place", "square", "islet", "island")) {
      key = "place";
      zoom = 13;
    } else if (e.has("military")) {
      key = "military";
    }
    if (key == null) {
      return;
    }
    kind = e.get(key);
    if (Set.of("grass", "farmyard", "greenhouse_horticulture", "tree_row", "flowerbed").contains(kind)) {
      zoom = 13;
    }
    if (key.equals("highway") && !kind.equals("platform")) {
      // Los estilos existentes pintan toda superficie peatonal con este nombre.
      kind = "pedestrian";
    } else if (kind.equals("platform")) {
      return; // ya está en transit
    }
    out.add(new Mapped("landuse", Shape.POLYGON, kind, key, named(e), zoom, 0));
  }

  // --- límites, lugares y puntos de interés ------------------------------------------------------------------------

  private static void boundary(Element e, List<Mapped> out) {
    if (e.type() != Element.Type.WAY || !e.lineal() || e.adminLevel() < 0) {
      return;
    }
    int level = e.adminLevel();
    String kind = level <= 2 ? "country" : level <= 4 ? "region" : level <= 6 ? "county" : "locality";
    Map<String, Object> attrs = new TreeMap<>();
    attrs.put("kind_detail", level);
    out.add(new Mapped("boundaries", Shape.LINE, kind, null, attrs, level <= 4 ? 0 : level <= 6 ? 8 : 10, -level));
  }

  private static void place(Element e, List<Mapped> out) {
    String place = e.get("place");
    if (place == null || !e.has("name")) {
      return;
    }
    String kind;
    int zoom;
    switch (place) {
      case "country" -> { kind = "country"; zoom = 1; }
      case "state", "province" -> { kind = "region"; zoom = 4; }
      case "city" -> { kind = "locality"; zoom = 5; }
      case "town" -> { kind = "locality"; zoom = 7; }
      case "village" -> { kind = "locality"; zoom = 10; }
      case "hamlet", "isolated_dwelling" -> { kind = "locality"; zoom = 12; }
      case "borough", "suburb" -> { kind = "macrohood"; zoom = 11; }
      case "neighbourhood", "quarter" -> { kind = "neighbourhood"; zoom = 12; }
      default -> { return; }
    }
    Map<String, Object> attrs = named(e);
    long population = 0;
    try {
      population = e.has("population") ? Long.parseLong(e.get("population").replaceAll("[,. ]", "")) : 0;
    } catch (NumberFormatException ignored) {
      // sin población utilizable
    }
    if (population > 0) {
      attrs.put("population", population);
    }
    int rank = populationRank(population);
    attrs.put("population_rank", rank);
    attrs.put("min_zoom", zoom);
    attrs.put("sort_key", zoom * 100 - rank);
    copy(e, attrs, "capital");
    out.add(new Mapped("places", Shape.POINT, kind, place, attrs, zoom, rank - zoom * 20));
  }

  private static int populationRank(long population) {
    long[] steps = {200, 1000, 2000, 5000, 10_000, 20_000, 50_000, 100_000, 200_000, 500_000, 1_000_000, 5_000_000,
      10_000_000};
    int rank = 0;
    while (rank < steps.length && population >= steps[rank]) {
      rank++;
    }
    return rank;
  }

  private static void poi(Element e, List<Mapped> out) {
    if (e.type() != Element.Type.NODE && !e.areal()) {
      return;
    }
    if (TransitStops.isConventionalBusStop(e) || e.is("amenity", "bus_station", "shelter", "ferry_terminal")) {
      return; // las estaciones y parabuses están en transit
    }
    String key = null;
    for (String candidate : POI_KEYS) {
      if (e.affirms(candidate)) {
        key = candidate;
        break;
      }
    }
    if (key == null && e.is("natural", "peak", "volcano", "spring", "beach", "cave_entrance")) {
      key = "natural";
    }
    if (key == null || (key.equals("aeroway") && !e.is("aeroway", "aerodrome", "terminal", "gate"))) {
      return;
    }
    String kind = e.get(key);
    // Un estacionamiento o jardín sin nombre ya se ve como superficie en landuse.
    if (e.type() != Element.Type.NODE && !e.has("name") &&
      (key.equals("leisure") || e.is("amenity", "parking", "parking_space"))) {
      return;
    }
    Map<String, Object> attrs = named(e);
    // min_zoom dice al estilo desde cuándo dibujarlo; en la tesela está siempre desde z15.
    int zoom = poiZoom(key, kind, e.has("name"));
    attrs.put("min_zoom", zoom);
    out.add(new Mapped("pois", e.type() == Element.Type.NODE ? Shape.POINT : Shape.LABEL, kind, key, attrs, 15, 0));
  }

  /** Antes de z16 se leen los nombres de las calles; ahí sólo estorban los lugares que sirven de referencia. */
  private static int poiZoom(String key, String kind, boolean named) {
    if (!named || MINOR_POIS.contains(kind)) {
      return 17;
    }
    if (LANDMARK_POIS.contains(kind)) {
      return 15;
    }
    return Set.of("shop", "office", "craft").contains(key) ? 17 : 16;
  }

  // --- utilidades ------------------------------------------------------------------------------------------------

  /** Agrega el elemento con la geometría que tenga; {@code label} añade además un punto a las áreas. */
  private static void add(Element e, List<Mapped> out, String layer, String kind, String detail, int zoom, int rank,
    boolean label) {
    Map<String, Object> attrs = named(e);
    copy(e, attrs, "layer", "ref");
    if (e.type() == Element.Type.NODE) {
      out.add(new Mapped(layer, Shape.POINT, kind, detail, attrs, zoom, rank));
    } else if (e.areal()) {
      out.add(new Mapped(layer, Shape.POLYGON, kind, detail, attrs, Math.max(zoom, 12), rank));
      if (label) {
        out.add(new Mapped(layer, Shape.LABEL, kind, detail, attrs, zoom, rank));
      }
    } else if (e.lineal()) {
      out.add(new Mapped(layer, Shape.LINE, kind, detail, attrs, zoom, rank));
    }
  }

  private static Map<String, Object> named(Element e) {
    Map<String, Object> attrs = new TreeMap<>();
    copy(e, attrs, "name", "name:es", "name:en");
    return attrs;
  }

  private static void copy(Element e, Map<String, Object> attrs, String... keys) {
    for (String key : keys) {
      if (e.has(key)) {
        attrs.put(key, e.get(key));
      }
    }
  }
}
