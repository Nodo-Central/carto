package org.nodocentral.tiler.build;

import com.carrotsearch.hppc.LongArrayList;
import org.roaringbitmap.longlong.Roaring64Bitmap;

/** Nodos que comparten dos vías de la red, o que una misma vía visita dos veces. */
public final class Junctions {
  private final Roaring64Bitmap seen = new Roaring64Bitmap();
  private final Roaring64Bitmap shared = new Roaring64Bitmap();

  public synchronized void add(LongArrayList nodes) {
    // El cierre de un anillo no es un cruce.
    int size = nodes.size() > 1 && nodes.get(0) == nodes.get(nodes.size() - 1) ? nodes.size() - 1 : nodes.size();
    for (int i = 0; i < size; i++) {
      long node = nodes.get(i);
      if (seen.contains(node)) {
        shared.addLong(node);
      } else {
        seen.addLong(node);
      }
    }
  }

  public boolean[] pinned(LongArrayList nodes) {
    boolean[] result = null;
    for (int i = 0; i < nodes.size(); i++) {
      if (shared.contains(nodes.get(i))) {
        result = result == null ? new boolean[nodes.size()] : result;
        result[i] = true;
      }
    }
    return result;
  }
}
