package org.nodocentral.tiler.schema;

import java.util.Map;

/**
 * Cómo aparece un elemento en una capa.
 *
 * @param attrs   atributos normalizados del esquema; prevalecen sobre las etiquetas OSM del mismo nombre
 * @param minZoom zoom cartográfico inicial, antes de aplicar la configuración experimental
 * @param rank    orden de dibujo dentro de la capa, de abajo hacia arriba
 */
public record Mapped(String layer, Shape shape, String kind, String kindDetail, Map<String, Object> attrs,
  int minZoom, int rank) {

  public enum Shape {
    POINT, LINE, POLYGON,
    /** Un punto dentro del polígono, para lugares cuyo contorno ya está en otra capa. */
    LABEL
  }
}
