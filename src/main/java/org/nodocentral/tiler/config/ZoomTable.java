package org.nodocentral.tiler.config;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.TreeMap;

/** Un número por nivel de zoom: cada entrada rige desde su zoom hasta la siguiente. */
public record ZoomTable(TreeMap<Integer, Double> steps) {

  static ZoomTable parse(JsonNode node, String where) {
    var steps = new TreeMap<Integer, Double>();
    if (node.isNumber()) {
      steps.put(0, node.doubleValue());
    } else if (node.isObject()) {
      node.properties().forEach(entry -> {
        if (!entry.getKey().matches("\\d{1,2}") || !entry.getValue().isNumber()) {
          throw new IllegalArgumentException(where + ": se esperaba zoom: número, no " + entry);
        }
        steps.put(Integer.parseInt(entry.getKey()), entry.getValue().doubleValue());
      });
    } else {
      throw new IllegalArgumentException(where + ": se esperaba un número o una tabla por zoom");
    }
    if (steps.values().stream().anyMatch(v -> !(v >= 0) || v > 4096)) {
      throw new IllegalArgumentException(where + ": los valores deben estar entre 0 y 4096");
    }
    return new ZoomTable(steps);
  }

  /** Por debajo de la primera entrada vale esa misma entrada: 0 sería «sin simplificar», justo lo contrario. */
  public double at(int zoom) {
    var entry = steps.floorEntry(zoom);
    return entry != null ? entry.getValue() : steps.firstEntry().getValue();
  }
}
