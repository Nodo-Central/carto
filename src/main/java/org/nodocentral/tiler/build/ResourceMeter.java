package org.nodocentral.tiler.build;

import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/** Tiempo y memoria de este proceso, leídos del propio sistema (Linux). */
final class ResourceMeter implements AutoCloseable {
  private static final Path STATUS = Path.of("/proc/self/status");
  private final long start = System.nanoTime();
  private volatile long peakAnonKb;
  private volatile boolean running = true;
  private final Thread sampler = Thread.ofPlatform().daemon().name("memoria").start(() -> {
    while (running) {
      peakAnonKb = Math.max(peakAnonKb, statusKb("RssAnon:"));
      try {
        Thread.sleep(200);
      } catch (InterruptedException e) {
        return;
      }
    }
  });

  Map<String, Object> snapshot() {
    var result = new LinkedHashMap<String, Object>();
    result.put("wall_seconds", (System.nanoTime() - start) / 1e9);
    var os = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
    result.put("cpu_seconds", os.getProcessCpuTime() / 1e9);
    result.put("gc_seconds", ManagementFactory.getGarbageCollectorMXBeans().stream()
      .mapToLong(GarbageCollectorMXBean::getCollectionTime).sum() / 1e3);
    // RSS incluye páginas de archivos mapeados, que el sistema puede recuperar; la anónima es la que hace falta.
    result.put("peak_rss_bytes", statusKb("VmHWM:") * 1024);
    result.put("peak_anonymous_bytes", Math.max(peakAnonKb, statusKb("RssAnon:")) * 1024);
    result.put("peak_heap_bytes", ManagementFactory.getMemoryPoolMXBeans().stream()
      .filter(pool -> pool.getType() == MemoryType.HEAP).mapToLong(pool -> pool.getPeakUsage().getUsed()).sum());
    result.put("max_heap_bytes", Runtime.getRuntime().maxMemory());
    return result;
  }

  private static long statusKb(String field) {
    try {
      for (String line : Files.readAllLines(STATUS)) {
        if (line.startsWith(field)) {
          return Long.parseLong(line.replaceAll("\\D", ""));
        }
      }
    } catch (IOException e) {
      // fuera de Linux no hay /proc: se informa 0
    }
    return 0;
  }

  @Override
  public void close() {
    running = false;
    sampler.interrupt();
  }
}
