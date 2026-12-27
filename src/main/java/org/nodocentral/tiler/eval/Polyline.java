package org.nodocentral.tiler.eval;

/** Distancias de punto a línea sobre coordenadas planas {@code x0, y0, x1, y1...}. */
final class Polyline {
  private Polyline() {}

  /** Distancia a los segmentos cuya caja toca la tesela con su margen; a todos si ninguno la toca. */
  static double distance(double x, double y, double[] line, double margin, int extent) {
    double best = distance(x, y, line, true, -margin, extent + margin);
    return best == Double.POSITIVE_INFINITY ? distance(x, y, line, false, 0, 0) : best;
  }

  private static double distance(double x, double y, double[] line, boolean near, double low, double high) {
    double best = Double.POSITIVE_INFINITY;
    for (int i = 0; i + 3 < line.length; i += 2) {
      double ax = line[i], ay = line[i + 1], bx = line[i + 2], by = line[i + 3];
      if (near && (Math.max(ax, bx) < low || Math.min(ax, bx) > high || Math.max(ay, by) < low ||
        Math.min(ay, by) > high)) {
        continue;
      }
      double dx = bx - ax, dy = by - ay, squared = dx * dx + dy * dy;
      double t = squared == 0 ? 0 : Math.clamp(((x - ax) * dx + (y - ay) * dy) / squared, 0d, 1d);
      double ex = ax + t * dx - x, ey = ay + t * dy - y;
      best = Math.min(best, ex * ex + ey * ey);
    }
    return best == Double.POSITIVE_INFINITY ? best : Math.sqrt(best);
  }
}
