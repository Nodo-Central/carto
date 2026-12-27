package org.nodocentral.tiler.eval;

import java.util.LinkedHashMap;
import java.util.Map;

/** Distribución de distancias en metros: máximo exacto y percentiles con menos de 1 % de error. */
final class Histogram {
  private static final double SMALLEST = 1e-4;
  private static final double GROWTH = Math.log(1.01);
  private final long[] bins = new long[2400];
  private long count;
  private double sum;
  private double max;

  void add(double metres) {
    int bin = metres <= SMALLEST ? 0 : Math.min(bins.length - 1, 1 + (int) (Math.log(metres / SMALLEST) / GROWTH));
    bins[bin]++;
    count++;
    sum += metres;
    max = Math.max(max, metres);
  }

  void merge(Histogram other) {
    for (int i = 0; i < bins.length; i++) {
      bins[i] += other.bins[i];
    }
    count += other.count;
    sum += other.sum;
    max = Math.max(max, other.max);
  }

  double percentile(double p) {
    long target = (long) Math.ceil(count * p);
    long seen = 0;
    for (int i = 0; i < bins.length; i++) {
      seen += bins[i];
      if (seen >= target && seen > 0) {
        return i == 0 ? 0 : Math.min(max, SMALLEST * Math.exp((i - 0.5) * GROWTH));
      }
    }
    return 0;
  }

  Map<String, Object> summary() {
    var result = new LinkedHashMap<String, Object>();
    result.put("samples", count);
    result.put("mean_m", count == 0 ? 0 : sum / count);
    result.put("p50_m", percentile(0.5));
    result.put("p95_m", percentile(0.95));
    result.put("p99_m", percentile(0.99));
    result.put("max_m", max);
    return result;
  }
}
