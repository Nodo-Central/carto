package org.nodocentral.tiler;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import org.nodocentral.tiler.build.Background;
import org.nodocentral.tiler.build.Boundary;
import org.nodocentral.tiler.build.Generate;
import org.nodocentral.tiler.build.Region;
import org.nodocentral.tiler.config.ExperimentConfig;
import org.nodocentral.tiler.eval.Report;

/** Entrada interna; la interfaz de uso es {@code bin/tiler}. */
public final class Main {
  private Main() {}

  public static void main(String[] args) throws Exception {
    List<String> a = Arrays.asList(args);
    try {
      switch (a.getFirst()) {
        case "region" -> Region.parse(a.get(1), a.get(2)).write(Path.of(a.get(3)));
        case "boundary" -> Boundary.build(Path.of(a.get(1)), Path.of(a.get(2)), Path.of(a.get(3)), Path.of(a.get(4)));
        case "check" -> System.out.println(ExperimentConfig.load(Path.of(a.get(1))).name());
        case "generate" -> Generate.run(Path.of(a.get(1)), Path.of(a.get(2)), Path.of(a.get(3)), Path.of(a.get(4)),
          Integer.parseInt(a.get(5)), Path.of(a.get(6)));
        case "background" -> Background.extract(Path.of(a.get(1)), Path.of(a.get(2)));
        case "report" -> Report.run(Path.of(a.get(1)), Path.of(a.get(2)), Integer.parseInt(a.get(3)),
          a.subList(4, a.size()).stream().map(Path::of).toList());
        default -> throw new IllegalArgumentException("Orden desconocida: " + a.getFirst());
      }
    } catch (IllegalArgumentException | java.nio.file.NoSuchFileException e) {
      System.err.println("Error: " + e.getMessage());
      System.exit(2);
    }
  }
}
