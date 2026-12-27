package org.nodocentral.tiler.build;

import com.onthegomap.planetiler.geo.DouglasPeuckerSimplifier;
import com.onthegomap.planetiler.geo.GeoUtils;
import com.onthegomap.planetiler.geo.VWSimplifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.LineString;
import org.nodocentral.tiler.config.LayerConfig;

/**
 * La simplificación, en un solo lugar: la usan la generación y la evaluación, que la repite para separar su error del
 * de la cuantización. Las coordenadas vienen en teselas del zoom (una tesela = 1.0 = 256 px).
 */
public final class Simplification {
  private Simplification() {}

  /** @param pinned vértices que no pueden desaparecer, por posición; {@code null} si no hay ninguno */
  public static Geometry apply(Geometry geometry, LayerConfig config, int zoom, boolean[] pinned) {
    LayerConfig.Method method = config.methodAt(zoom);
    // Ni siquiera con tolerancia 0: Douglas-Peucker eliminaría los vértices colineales.
    if (method == LayerConfig.Method.NONE) {
      return geometry;
    }
    double tolerance = config.tolerancePx().at(zoom) / 256d;
    if (pinned == null || !(geometry instanceof LineString line) || line.getNumPoints() != pinned.length) {
      return simplify(geometry, method, tolerance);
    }
    Coordinate[] points = line.getCoordinates();
    List<Coordinate> kept = new ArrayList<>();
    int start = 0;
    for (int i = 1; i < points.length; i++) {
      if (pinned[i] || i == points.length - 1) {
        var piece = GeoUtils.JTS_FACTORY.createLineString(Arrays.copyOfRange(points, start, i + 1));
        Coordinate[] simple = simplify(piece, method, tolerance).getCoordinates();
        kept.addAll(Arrays.asList(simple).subList(start == 0 ? 0 : 1, simple.length));
        start = i;
      }
    }
    return GeoUtils.JTS_FACTORY.createLineString(kept.toArray(Coordinate[]::new));
  }

  /** Para líneas ya unidas, en píxeles de tesela: lo que mide 1.0 en {@link #apply} mide aquí 256. */
  static Geometry merged(Geometry geometry, LayerConfig config, int zoom) {
    return simplify(geometry, config.methodAt(zoom), config.tolerancePx().at(zoom));
  }

  private static Geometry simplify(Geometry geometry, LayerConfig.Method method, double tolerance) {
    return switch (method) {
      case NONE -> geometry;
      case DOUGLAS_PEUCKER -> DouglasPeuckerSimplifier.simplify(geometry, tolerance);
      // Visvalingam mide áreas: se eleva al cuadrado, igual que hace Planetiler, para compartir unidad.
      case VISVALINGAM -> new VWSimplifier().setTolerance(tolerance * tolerance).transform(geometry);
      case VISVALINGAM_WEIGHTED -> new VWSimplifier().setTolerance(tolerance * tolerance).setWeight(0.7)
        .transform(geometry);
    };
  }
}
