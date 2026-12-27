package org.nodocentral.tiler.build;

import com.onthegomap.planetiler.Profile;
import com.onthegomap.planetiler.VectorTile;
import com.onthegomap.planetiler.archive.TileArchiveMetadata;
import com.onthegomap.planetiler.archive.TileEncodingResult;
import com.onthegomap.planetiler.config.Arguments;
import com.onthegomap.planetiler.config.PlanetilerConfig;
import com.onthegomap.planetiler.geo.GeoUtils;
import com.onthegomap.planetiler.geo.GeometryException;
import com.onthegomap.planetiler.geo.GeometryType;
import com.onthegomap.planetiler.geo.TileCoord;
import com.onthegomap.planetiler.pmtiles.ReadablePmtiles;
import com.onthegomap.planetiler.pmtiles.WriteablePmtiles;
import com.onthegomap.planetiler.util.Gzip;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.Polygon;
import org.locationtech.jts.geom.util.AffineTransformation;
import org.nodocentral.tiler.schema.Schema;

/**
 * Tierra, mar y cobertura del suelo de los zooms bajos, que no salen del PBF. Es un PMTiles pequeño guardado en el
 * repositorio ({@code background/}); aquí se lee, y también se rehace desde un archivo de Protomaps.
 */
public final class Background {
  /** Protomaps sólo publica la cobertura del suelo hasta aquí. */
  static final int MAX_ZOOM = 7;
  private final Map<TileCoord, List<VectorTile.Feature>> tiles;

  private Background(Map<TileCoord, List<VectorTile.Feature>> tiles) {
    this.tiles = tiles;
  }

  static Background load(Path archive) throws IOException {
    var tiles = new HashMap<TileCoord, List<VectorTile.Feature>>();
    try (var reader = ReadablePmtiles.newReadFromFile(archive); var coords = reader.getAllTileCoords()) {
      while (coords.hasNext()) {
        TileCoord coord = coords.next();
        tiles.put(coord, VectorTile.decode(Gzip.gunzip(reader.getTile(coord))));
      }
    }
    return new Background(tiles);
  }

  /** Copia de un archivo de Protomaps sólo {@code earth}, {@code landcover} y el agua que no sale del PBF. */
  public static void extract(Path protomaps, Path output) throws IOException {
    var coords = new ArrayList<TileCoord>();
    try (var reader = ReadablePmtiles.newReadFromFile(protomaps); var all = reader.getAllTileCoords()) {
      all.forEachRemaining(c -> {
        if (c.z() <= MAX_ZOOM) {
          coords.add(c);
        }
      });
    }
    var config = PlanetilerConfig.from(Arguments.of("maxzoom", "" + MAX_ZOOM, "render_maxzoom", "" + MAX_ZOOM));
    try (var reader = ReadablePmtiles.newReadFromFile(protomaps); var writer = WriteablePmtiles.newWriteToFile(output)) {
      coords.sort(Comparator.comparingLong(writer.tileOrder()::encode));
      writer.initialize();
      try (var tileWriter = writer.newTileWriter()) {
        for (TileCoord coord : coords) {
          var tile = new VectorTile();
          for (var feature : VectorTile.decode(Gzip.gunzip(reader.getTile(coord)))) {
            Object kind = feature.tags().get("kind");
            boolean ocean = Schema.OCEAN.kind().equals(kind);
            // Los lagos de z6 en adelante ya salen del PBF.
            boolean keep = switch (feature.layer()) {
              case Schema.EARTH, Schema.LANDCOVER -> true;
              case "water" -> ocean || coord.z() < 6;
              default -> false;
            };
            if (keep && kind != null && feature.geometry().geomType() == GeometryType.POLYGON) {
              tile.addLayerFeatures(feature.layer(), List.of(new VectorTile.Feature(feature.layer(),
                VectorTile.NO_FEATURE_ID, feature.geometry(), Map.of("kind", kind))));
            }
          }
          tileWriter.write(new TileEncodingResult(coord, Gzip.gzip(tile.encode()), OptionalLong.empty()));
        }
      }
      writer.finish(new TileArchiveMetadata(new Profile.NullProfile(), config));
    }
  }

  /** El fondo de una tesela por capa, o vacío donde el archivo no llega. */
  Map<String, List<VectorTile.Feature>> at(TileCoord coord) {
    var result = new HashMap<String, List<VectorTile.Feature>>();
    for (var feature : tiles.getOrDefault(coord, List.of())) {
      result.computeIfAbsent(feature.layer(), l -> new ArrayList<>()).add(feature);
    }
    return result;
  }

  /** La cobertura del suelo de un zoom mayor: la parte que le toca de la última tesela disponible, ampliada. */
  List<VectorTile.Feature> landcover(TileCoord coord) throws GeometryException {
    int up = coord.z() - MAX_ZOOM;
    if (up <= 0) {
      return at(coord).getOrDefault(Schema.LANDCOVER, List.of());
    }
    TileCoord parent = TileCoord.ofXYZ(coord.x() >> up, coord.y() >> up, MAX_ZOOM);
    double scale = 1 << up;
    var enlarge = new AffineTransformation(scale, 0, -256d * (coord.x() - (parent.x() << up)),
      0, scale, -256d * (coord.y() - (parent.y() << up)));
    Geometry frame = GeoUtils.JTS_FACTORY.toGeometry(new Envelope(-4, 260, -4, 260));
    var result = new ArrayList<VectorTile.Feature>();
    for (var feature : tiles.getOrDefault(parent, List.of())) {
      if (!feature.layer().equals(Schema.LANDCOVER)) {
        continue;
      }
      var pieces = new ArrayList<Polygon>();
      Geometry whole = feature.geometry().decode();
      for (int i = 0; i < whole.getNumGeometries(); i++) {
        Geometry part = enlarge.transform(whole.getGeometryN(i));
        if (part.getEnvelopeInternal().intersects(frame.getEnvelopeInternal())) {
          Geometry cut = GeoUtils.fixPolygon(part).intersection(frame);
          for (int n = 0; n < cut.getNumGeometries(); n++) {
            if (cut.getGeometryN(n) instanceof Polygon polygon && !polygon.isEmpty()) {
              pieces.add(polygon);
            }
          }
        }
      }
      if (!pieces.isEmpty()) {
        result.add(feature.copyWithNewGeometry(GeoUtils.combinePolygons(pieces)));
      }
    }
    return result;
  }
}
