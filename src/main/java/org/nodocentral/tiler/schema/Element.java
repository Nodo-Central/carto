package org.nodocentral.tiler.schema;

import java.util.Map;

/**
 * Un elemento OSM tal como lo ve el esquema, sin depender de Planetiler.
 *
 * @param lineal     la vía puede leerse como línea
 * @param areal      la vía cerrada o la relación puede leerse como polígono
 * @param adminLevel menor {@code admin_level} de las relaciones de límites que la contienen, o -1
 */
public record Element(Type type, long id, Map<String, Object> tags, boolean lineal, boolean areal, int adminLevel) {

  public enum Type {
    NODE("node", 1), WAY("way", 2), RELATION("relation", 3);

    public final String label;
    final long code;

    Type(String label, long code) {
      this.label = label;
      this.code = code;
    }
  }

  /**
   * El mismo identificador que asigna Protomaps ({@code tipo << 44 | id}). Mi Viaje guarda los lugares
   * favoritos por este número, así que cambiarlo rompería los ya guardados.
   */
  public static long encodeId(Type type, long id) {
    return type.code << 44 | id;
  }

  public long tileId() {
    return encodeId(type, id);
  }

  public String get(String key) {
    Object value = tags.get(key);
    return value == null ? null : value.toString();
  }

  public boolean has(String key) {
    return tags.containsKey(key);
  }

  public boolean is(String key, String... values) {
    String actual = get(key);
    if (actual == null) {
      return false;
    }
    for (String value : values) {
      if (value.equals(actual)) {
        return true;
      }
    }
    return false;
  }

  /** La etiqueta existe y no la niega un {@code no}. */
  public boolean affirms(String key) {
    String value = get(key);
    return value != null && !value.equals("no");
  }
}
