package org.nodocentral.tiler.eval;

import com.onthegomap.planetiler.VectorTile;
import org.nodocentral.tiler.Tests;

/** La evaluación también se prueba: un medidor que nunca falla no demuestra nada. */
public final class EvalTests {
  private EvalTests() {}

  public static double[] decode(VectorTile.Feature feature) {
    return Evaluate.decode(feature.geometry().commands(), feature.geometry().geomType()).getFirst();
  }

  public static void run() {
    double[] way = {10, 10, 20.3, 10, 30, 15, 40, 10};
    Tests.check("orden igual", true, Evaluate.inOrder(new double[]{10, 10, 20, 10, 30, 15, 40, 10}, way));
    Tests.check("orden con huecos", true, Evaluate.inOrder(new double[]{10, 10, 40, 10}, way));
    Tests.check("orden invertido", false, Evaluate.inOrder(new double[]{40, 10, 30, 15, 20, 10}, way));
    Tests.check("vértice ajeno", false, Evaluate.inOrder(new double[]{10, 10, 25, 25}, way));
    Tests.check("vértices de recorte", true, Evaluate.inOrder(new double[]{-64, 7, 10, 10, 20, 10}, way));
    Tests.check("distancia al segmento", 5d, Polyline.distance(15, 15, new double[]{10, 10, 20, 10}, 1, 4096));

    var histogram = new Histogram();
    for (int i = 1; i <= 1000; i++) {
      histogram.add(i / 100d);
    }
    Tests.check("mediana", true, Math.abs(histogram.percentile(0.5) - 5) < 0.06);
    Tests.check("p99", true, Math.abs(histogram.percentile(0.99) - 9.9) < 0.1);
    Tests.check("máximo exacto", 10d, histogram.summary().get("max_m"));
    // 40 075 km / 2^15 / 4096 en el ecuador.
    Tests.check("metros por unidad", true, Math.abs(Evaluate.metresPerUnit(15, 0.5) - 0.29858) < 1e-4);
  }
}
