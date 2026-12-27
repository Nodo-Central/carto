package org.nodocentral.tiler.schema;

/** Distingue las paradas convencionales de autobús de la infraestructura de transporte. */
public final class TransitStops {
  private static final String[] RAIL_MODES =
    {"train", "subway", "light_rail", "tram", "monorail", "funicular", "aerialway", "ferry"};

  private TransitStops() {}

  /**
   * Las paradas de autobús las aporta el GTFS. Sólo se descartan <em>nodos</em>: un andén dibujado como línea o
   * área es infraestructura física y se conserva, aunque lleve {@code highway=bus_stop}.
   */
  public static boolean isConventionalBusStop(Element e) {
    if (e.type() != Element.Type.NODE || servesRail(e)) {
      return false;
    }
    return e.is("highway", "bus_stop") || e.is("public_transport", "platform", "stop_position", "pole") ||
      e.is("highway", "platform");
  }

  static boolean servesRail(Element e) {
    if (e.has("railway") || e.has("aerialway")) {
      return true;
    }
    for (String mode : RAIL_MODES) {
      if (e.is(mode, "yes", "designated")) {
        return true;
      }
    }
    return false;
  }
}
