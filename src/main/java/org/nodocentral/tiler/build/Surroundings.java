package org.nodocentral.tiler.build;

import com.onthegomap.planetiler.geo.GeoUtils;
import com.onthegomap.planetiler.geo.TileCoord;
import com.onthegomap.planetiler.geo.TileExtents;
import com.onthegomap.planetiler.reader.osm.OsmElement;
import com.onthegomap.planetiler.reader.osm.OsmInputFile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.nodocentral.tiler.config.Backdrop;
import org.nodocentral.tiler.schema.Element;
import org.roaringbitmap.longlong.Roaring64Bitmap;

/** Lo necesario para dibujar los alrededores de una región sin confundirlos con ella. */
final class Surroundings {
  /** Cambiarlo invalida la tierra y el mar ya calculados. */
  private static final int REVISION = 1;
  final Backdrop settings;
  final Background background;
  final Path land;
  final Path sea;
  private final Roaring64Bitmap inside = new Roaring64Bitmap();
  private final TileExtents region;
  private final int maxZoom;

  /** @param merged el recorte de la región junto con las carreteras, ciudades y límites del resto de la fuente */
  Surroundings(Path clip, Path merged, Path archive, Backdrop settings, int maxZoom) throws IOException {
    this.settings = settings;
    this.maxZoom = maxZoom;
    background = Background.load(archive);
    Geometry shape = Region.parse("", clip.resolve("region.geojson").toString()).geometry();
    region = TileExtents.computeFromWorldBounds(maxZoom, GeoUtils.latLonToWorldCoords(shape).getEnvelopeInternal(), shape);
    try (var blocks = new OsmInputFile(clip.resolve("extract.osm.pbf")).get()) {
      blocks.forEachBlock(block -> block.decodeElements().forEach(e -> {
        if (!e.tags().isEmpty()) {
          inside.addLong(key(e));
        }
      }));
    }
    land = clip.resolve("land-" + REVISION + ".geojson");
    sea = clip.resolve("sea-" + REVISION + ".geojson");
    if (!Files.exists(land) || !Files.exists(sea)) {
      Geometry frame = frame(shape.getEnvelopeInternal());
      var coast = Ocean.coastline(merged).stream()
        .filter(line -> GeoUtils.JTS_FACTORY.createLineString(line).getEnvelopeInternal()
          .intersects(frame.getEnvelopeInternal())).toList();
      var surfaces = Ocean.split(frame, coast);
      Ocean.write(surfaces.sea(), sea);
      Ocean.write(surfaces.land(), land);
    }
  }

  /** El rectángulo de teselas enteras que cubre la región donde se acaba el fondo guardado. */
  private static Geometry frame(Envelope bounds) {
    Envelope world = GeoUtils.latLonToWorldCoords(new GeometryFactory().toGeometry(bounds)).getEnvelopeInternal();
    double n = 1 << Background.MAX_ZOOM;
    return new GeometryFactory().toGeometry(GeoUtils.toLatLonBoundsBounds(new Envelope(
      Math.floor(world.getMinX() * n) / n, Math.ceil(world.getMaxX() * n) / n,
      Math.floor(world.getMinY() * n) / n, Math.ceil(world.getMaxY() * n) / n)));
  }

  private static long key(OsmElement e) {
    return Element.encodeId(switch (e) {
      case OsmElement.Node ignored -> Element.Type.NODE;
      case OsmElement.Way ignored -> Element.Type.WAY;
      default -> Element.Type.RELATION;
    }, e.id());
  }

  boolean isOutside(OsmElement element) {
    return !inside.contains(key(element));
  }

  /** En el zoom máximo sólo hay teselas de la región: es el que recorren los algoritmos. */
  boolean publishes(TileCoord coord) {
    return coord.z() < maxZoom || region.test(coord);
  }
}
