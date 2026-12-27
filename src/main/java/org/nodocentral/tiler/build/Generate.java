package org.nodocentral.tiler.build;

import com.onthegomap.planetiler.Planetiler;
import com.onthegomap.planetiler.config.Arguments;
import com.onthegomap.planetiler.util.BuildInfo;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import org.nodocentral.tiler.Json;
import org.nodocentral.tiler.config.ExperimentConfig;
import org.nodocentral.tiler.schema.Schema;

/** Genera un PMTiles con una configuración y deja junto a él un JSON con lo que costó. */
public final class Generate {
  private Generate() {}

  /**
   * @param clip       directorio del recorte: {@code extract.osm.pbf}, {@code region.geojson}, {@code region.poly} y, si
   *                   el perfil dibuja alrededores, {@code surroundings.osm.pbf}
   * @param background PMTiles con el fondo de los zooms bajos
   */
  public static void run(Path clip, Path experiment, Path output, Path tmp, int threads, Path background)
    throws IOException {
    ExperimentConfig config = ExperimentConfig.load(experiment);
    Path pbf = clip.resolve(config.backdrop() == null ? "extract.osm.pbf" : "surroundings.osm.pbf");
    Surroundings surroundings = config.backdrop() == null ? null :
      new Surroundings(clip, pbf, background, config.backdrop(), config.maxZoom());
    var region = Json.read(clip.resolve("region.geojson")).path("properties");
    // Un archivo a medias nunca debe ocupar el lugar del anterior.
    Path partial = output.resolveSibling(output.getFileName().toString().replace(".pmtiles", ".partial.pmtiles"));
    Files.createDirectories(output.toAbsolutePath().getParent());

    Map<String, String> args = new HashMap<>();
    args.put("minzoom", "" + config.minZoom());
    args.put("maxzoom", "" + config.maxZoom());
    args.put("render_maxzoom", "" + config.maxZoom());
    args.put("bounds", region.path("bounds").asText());
    if (surroundings == null && !region.path("bbox").asBoolean()) {
      args.put("polygon", clip.resolve("region.poly").toString());
    }
    args.put("tmpdir", tmp.toString());
    args.put("threads", "" + threads);
    args.put("force", "true");
    args.put("tile_warning_size_mb", "2");

    try (var meter = new ResourceMeter()) {
      var planetiler = Planetiler.create(Arguments.of(args))
        .setProfile(new TilerProfile(config, surroundings))
        .addOsmSource("osm", pbf);
      Path ocean = surroundings == null ? Ocean.file(clip) : surroundings.sea;
      if (surroundings != null) {
        planetiler.addGeoJsonSource(TilerProfile.LAND_SOURCE, surroundings.land);
      }
      // Planetiler no acepta un GeoJSON vacío, y una región tierra adentro no tiene mar.
      if (ocean != null && !Json.read(ocean).path("features").isEmpty()) {
        planetiler.addGeoJsonSource(TilerProfile.OCEAN_SOURCE, ocean);
      }
      planetiler.overwriteOutput(partial).run();
      var info = new LinkedHashMap<String, Object>();
      info.put("experiment", config.name());
      info.put("title", config.title());
      info.put("description", config.description());
      info.put("region", region.path("name").asText());
      info.put("generated_at", Instant.now().toString());
      info.put("schema_version", Schema.VERSION);
      info.put("planetiler_version", BuildInfo.get() == null ? "desconocida" : BuildInfo.get().version());
      info.put("java_version", Runtime.version().toString());
      info.put("threads", threads);
      info.put("input_bytes", Files.size(pbf));
      info.put("output_bytes", Files.size(partial));
      info.put("resources", meter.snapshot());
      info.put("config", Files.readString(experiment));
      Files.move(partial, output, StandardCopyOption.REPLACE_EXISTING);
      Json.write(output.resolveSibling(output.getFileName().toString().replace(".pmtiles", ".json")), info);
    }
  }
}
