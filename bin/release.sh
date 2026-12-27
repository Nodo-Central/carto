# Descarga, versiones y publicación. Lo carga bin/tiler; no se ejecuta solo.

# --- fuentes ------------------------------------------------------------------------------------------------------------

source_field() { jq -er ".$2" "$ROOT/sources/$1.json" 2>/dev/null || die "no existe la fuente $1 en sources/"; }

# Geofabrik redirige "latest" al archivo con fecha: ese nombre identifica los datos y sirve de clave de caché.
source_url() {
  local latest; latest=$(source_field "$1" url)
  curl -fsSL --retry 3 --head -o /dev/null -w '%{url_effective}' "$latest" || die "no se pudo consultar $latest"
}

# Deja SOURCE_FILE. No descarga nada si el PBF más reciente ya está completo.
download() {
  local dataset=$1 url name target expected actual
  url=$(source_url "$dataset"); name=${url##*/}; target=$DATA/sources/$name
  [[ $name == *.osm.pbf ]] || die "nombre inesperado para la fuente: $url"
  expected=$(curl -fsSL --retry 3 "$url.md5" | awk '{print $1}')
  [[ $expected =~ ^[0-9a-f]{32}$ ]] || die "Geofabrik no dio una suma válida para $name"
  mkdir -p "$DATA/sources"
  if [[ -f $target && $(jq -r .md5 "$target.json" 2>/dev/null) == "$expected" ]]; then
    echo "Fuente reutilizada: $name" >&2
  else
    if [[ ! -f $target ]]; then
      echo "Descargando $name..." >&2
      curl -fL --retry 5 --continue-at - -o "$target.partial" "$url"
    else
      mv "$target" "$target.partial"
    fi
    actual=$(md5sum "$target.partial" | awk '{print $1}')
    [[ $actual == "$expected" ]] || die "$name no coincide con su suma MD5; borra $target.partial y vuelve a intentarlo"
    mv "$target.partial" "$target"
    jq --arg url "$url" --arg md5 "$expected" '{provider, dataset, url: $url, md5: $md5}' "$ROOT/sources/$dataset.json" > "$target.json"
  fi
  SOURCE_FILE=$target
}

# --- regiones -----------------------------------------------------------------------------------------------------------

# Rehace regions/NOMBRE.geojson desde su receta.
region() {
  local name=$1 recipe=$ROOT/regions/recipes/$1.json pbf work
  [[ -f $recipe ]] || die "no hay receta para $name. Disponibles: $(ls "$ROOT/regions/recipes" | sed 's/\.json$//' | tr '\n' ' ')"
  pbf=$(source_pbf "${2:-}")
  mkdir -p "$DATA/tmp"; work=$(mktemp -d "$DATA/tmp/region.XXXXXX")
  osmium tags-filter -o "$work/all.osm.pbf" "$pbf" r/admin_level=4,6 w/natural=coastline
  osmium export "$work/all.osm.pbf" --geometry-types=polygon -a type,id -f geojson -o "$work/areas.geojson"
  osmium tags-filter -o "$work/coast.osm.pbf" "$work/all.osm.pbf" w/natural=coastline
  osmium export "$work/coast.osm.pbf" --geometry-types=linestring,polygon -f geojson -o "$work/coast.geojson"
  run_java org.nodocentral.tiler.Main boundary "$recipe" "$work/areas.geojson" "$work/coast.geojson" "$work/region.geojson"
  mv "$work/region.geojson" "$ROOT/regions/$name.geojson"
  rm -rf "$work"
}

# --- versiones ----------------------------------------------------------------------------------------------------------

# AAAA.MM.DD.N en UTC, con N siguiente a la última etiqueta publicada ese día.
next_version() {
  local day tags last
  day=$(date -u +%Y.%m.%d)
  if ! tags=$(git ls-remote --tags "https://github.com/$REPOSITORY.git" "refs/tags/$day.*" 2>/dev/null); then
    echo "Aviso: no se pudo consultar $REPOSITORY; se usa $day.0, que no se puede publicar" >&2
    echo "$day.0"; return
  fi
  last=$(sed -nE "s|.*refs/tags/${day//./\\.}\.([0-9]+)$|\1|p" <<<"$tags" | sort -n | tail -1)
  echo "$day.$(( ${last:-0} + 1 ))"
}

all_maps() { (cd "$ROOT/maps" && ls ./*.json | sed 's|^\./||; s/\.json$//'); }

# Falla si un mapa apunta a algo que no existe. No necesita datos, así que corre en cada cambio.
check_maps() {
  local map file
  for map in $(all_maps); do
    file=$ROOT/maps/$map.json
    jq -e --arg map "$map" '.map_id == $map and (.title and .description and .checks)' "$file" > /dev/null || die "$file: map_id o campos no válidos"
    [[ -f $ROOT/regions/$(jq -r .region "$file").geojson ]] || die "$file: no existe su región"
    [[ -f $ROOT/experiments/$(jq -r .profile "$file").yml ]] || die "$file: no existe su perfil"
    source_field "$(jq -r .source "$file")" url > /dev/null
  done
  echo "✓ mapas: $(all_maps | tr '\n' ' ')"
}

# --- validación ---------------------------------------------------------------------------------------------------------

# En GitHub Actions el aviso aparece también en el resumen de la ejecución.
warn() {
  echo "⚠ $1" >&2
  [[ ${GITHUB_ACTIONS:-} != true ]] || echo "::warning::$1" >&2
}

# Compara el informe con los límites de maps/NOMBRE.json. Los datos dañados o el recorte vacío no deben publicarse.
validate_map() {
  local map=$1 report=$2 problems
  problems=$(jq -r --slurpfile spec "$ROOT/maps/$map.json" '
    $spec[0].checks as $c | .runs[0] as $run | $run.evaluation as $e | ($e.max_zoom | tostring) as $z
    | $e.conservation.roads as $roads
    | [ (if $e.max_zoom != 15 then "el zoom máximo es \($e.max_zoom)" else empty end),
        (["roads", "transit", "road_points", "buildings", "pois", "landuse", "water", "boundaries", "places"][]
          | select($e.zooms[$z].layers[.] == null) | "falta la capa \(.)"),
        (if $roads.source_elements < $c.min_roads then "sólo hay \($roads.source_elements) vías en la fuente" else empty end),
        (if $roads.kept_elements != $roads.source_elements then "se perdieron vías: \($roads.kept_elements) de \($roads.source_elements)" else empty end),
        (if $e.zooms[$z].layers.roads.total.max_m > $c.max_road_deviation_m then "roads se desvía \($e.zooms[$z].layers.roads.total.max_m) m" else empty end),
        (if $e.integrity.order_violations != 0 then "hay vértices fuera de orden" else empty end),
        (if $e.integrity.ids_without_source != 0 then "hay entidades sin origen en OSM" else empty end),
        (if $e.integrity.critical_attributes_altered != {} then "hay atributos alterados: \($e.integrity.critical_attributes_altered)" else empty end),
        (if ($e.integrity.critical_attributes_checked.oneway // 0) == 0 then "no se comprobó ningún oneway" else empty end),
        (if $c.coastline and ($e.coastline.source_vertices == 0 or $e.coastline.kept_vertices != $e.coastline.source_vertices)
          then "costa incompleta: \($e.coastline.kept_vertices) de \($e.coastline.source_vertices)" else empty end) ]
    | .[]' "$report") || die "no se pudo leer $report"
  [[ -z $problems ]] || die "$map no pasa la validación:"$'\n'"$(sed 's/^/  - /' <<<"$problems")"
  echo "✓ $map cumple sus límites" >&2
  # El peso nunca detiene una versión: un mapa puede crecer por buenas razones. Sólo conviene enterarse.
  jq -r --slurpfile spec "$ROOT/maps/$map.json" '
    ($spec[0].warnings // {}) as $w | .runs[0] as $run | $run.evaluation as $e | ($run.build.output_bytes / 1048576) as $mib
    | (if $mib < ($w.min_mib // 0) or $mib > ($w.max_mib // infinite) then "pesa \($mib | floor) MiB; lo habitual es \($w.min_mib)-\($w.max_mib)" else empty end),
      ([$e.zooms | to_entries[] | select((.key | tonumber) < $e.max_zoom) | .value.largest_tile_bytes / 1024] | max
        | select(. > ($w.max_overview_tile_kib // infinite))
        | "su tesela más pesada antes de z\($e.max_zoom) tiene \(floor) KiB; lo habitual es hasta \($w.max_overview_tile_kib)")
    ' "$report" | while read -r problem; do warn "$map: $problem"; done
}

# Comprueba que un directorio de dist/ esté completo y sin cambios.
validate_dist() {
  local dist=$1 manifest file
  [[ -f $dist/SHA256SUMS ]] || die "$dist no es una versión generada"
  (cd "$dist" && sha256sum --check --quiet --strict SHA256SUMS) || die "$dist: los archivos no coinciden con SHA256SUMS"
  for manifest in "$dist"/*.manifest.json; do
    file=$dist/$(jq -r .asset.filename "$manifest")
    [[ $(jq -r .version "$manifest") == "$(basename "$dist")" ]] || die "$manifest: la versión no es la del directorio"
    [[ $(head -c 8 "$file" | od -An -tx1 | tr -d ' \n') == 504d54696c657303 ]] || die "$file no es un PMTiles v3"
    [[ $(jq -r '"\(.asset.size) \(.asset.sha256)"' "$manifest") == "$(stat -c %s "$file") $(sha256sum "$file" | cut -d' ' -f1)" ]] ||
      die "$manifest no describe a $file"
  done
  echo "✓ $(basename "$dist"): archivos y manifiestos coinciden" >&2
}

# --- generación ---------------------------------------------------------------------------------------------------------

manifest() {
  local map=$1 file=$2 info=$3 pbf=$4 profile sidecar=$4.json commit dirty=false
  profile=$(jq -r .profile "$ROOT/maps/$map.json")
  if [[ ! -f $sidecar ]]; then
    # Un PBF importado a mano: no se inventa de dónde salió.
    sidecar=$DATA/tmp/source.json
    jq -n --arg name "$(basename "$pbf")" '{provider: "local", dataset: $name}' > "$sidecar"
  fi
  commit=$(git -C "$ROOT" rev-parse HEAD 2>/dev/null) || commit=
  [[ -z $commit || -z $(git -C "$ROOT" status --porcelain 2>/dev/null) ]] || dirty=true
  jq -n --slurpfile map "$ROOT/maps/$map.json" --slurpfile info "$info" --slurpfile source "$sidecar" \
    --arg version "$VERSION" --arg channel "$CHANNEL" --arg commit "$commit" --argjson dirty $dirty \
    --arg fingerprint "$(generator_key "$profile")" --arg timestamp "$(osmium fileinfo -g header.option.timestamp "$pbf")" \
    --arg filename "$(basename "$file")" --arg sha "$(sha256sum "$file" | cut -d' ' -f1)" --argjson size "$(stat -c %s "$file")" \
    --argjson bounds "[$BOUNDS]" --arg osmium "$(osmium --version | awk 'NR==1 {print $3}')" \
    --arg environment "$([[ ${GITHUB_ACTIONS:-} == true ]] && echo github-actions || echo local)" '
    $info[0] as $info | $map[0] as $map | {
      schema_version: 1,
      map_id: $map.map_id, title: $map.title, description: $map.description,
      version: $version, channel: $channel, format: "pmtiles",
      tile_schema_version: ($info.schema_version | split(".")[0] | tonumber),
      tile_schema: $info.schema_version,
      profile: { name: $map.profile, fingerprint: $fingerprint },
      bounds: $bounds, min_zoom: 0, max_zoom: 15,
      source: ($source[0] + { timestamp: $timestamp }),
      build: { commit: (if $commit == "" then null else $commit end), dirty: $dirty, environment: $environment,
        planetiler_version: $info.planetiler_version, osmium_version: $osmium, generated_at: $info.generated_at },
      asset: { filename: $filename, size: $size, sha256: $sha },
      license: "ODbL-1.0", attribution: "© colaboradores de OpenStreetMap (ODbL 1.0). Cobertura del suelo: © ESA WorldCover project 2020 / Contains modified Copernicus Sentinel data (2020) processed by ESA WorldCover consortium (CC BY 4.0). Fondo: © Protomaps."
    }'
}

notes() {
  local dist=$1
  jq -rs '
    "Datos de OpenStreetMap del \(.[0].source.timestamp) · canal `\(.[0].channel)` · esquema \(.[0].tile_schema)\n",
    "| Mapa | Tamaño | SHA-256 |", "|---|---:|---|",
    (.[] | "| **\(.title)**<br>\(.description) | \(.asset.size / 1048576 * 10 | round / 10) MiB | `\(.asset.sha256)` |"),
    "\nCada mapa tiene su `.manifest.json`. © colaboradores de OpenStreetMap, [ODbL 1.0](https://opendatacommons.org/licenses/odbl/1-0/). Cobertura del suelo: © ESA WorldCover project 2020 / Contains modified Copernicus Sentinel data (2020) processed by ESA WorldCover consortium, [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Fondo: © [Protomaps](https://protomaps.com)."
  ' "$dist"/*.manifest.json
}

# Genera, mide, valida y empaqueta en dist/VERSIÓN. No publica nada.
release() {
  local map dataset pbf dist work previous=
  [[ $CHANNEL == stable || $CHANNEL == experimental ]] || die "el canal es stable o experimental"
  [[ -n $VERSION ]] || VERSION=$(next_version)
  [[ $VERSION =~ ^[0-9]{4}\.[0-9]{2}\.[0-9]{2}\.[0-9]+$ ]] || die "versión no válida: $VERSION"
  dist=$ROOT/dist/$VERSION; work=$dist.partial
  rm -rf "$work"; mkdir -p "$work/reports"
  for map in ${MAPS//,/ }; do
    [[ -f $ROOT/maps/$map.json ]] || die "no existe el mapa $map. Disponibles: $(all_maps | tr '\n' ' ')"
    echo "== $map ($VERSION)" >&2
    if [[ -n ${SOURCE:-} ]]; then pbf=$(source_pbf "$SOURCE")
    else
      dataset=$(jq -r .source "$ROOT/maps/$map.json")
      [[ $dataset == "$previous" ]] || download "$dataset"
      previous=$dataset; pbf=$SOURCE_FILE
    fi
    ONLY=$(jq -r .profile "$ROOT/maps/$map.json"); REUSE=1
    resolve_region "$(jq -r .region "$ROOT/maps/$map.json")"
    clip "$pbf"; build; evaluate
    validate_map "$map" "$REPORT/report.json"
    BOUNDS=$(jq -r .properties.bounds "$CLIP/region.geojson")
    cp "$DATA/tiles/$REGION_NAME/$ONLY.pmtiles" "$work/$map.pmtiles"
    cp "$REPORT/report.md" "$work/reports/$map.md"; cp "$REPORT/report.json" "$work/reports/$map.json"
    manifest "$map" "$work/$map.pmtiles" "$DATA/tiles/$REGION_NAME/$ONLY.json" "$pbf" > "$work/$map.manifest.json"
  done
  notes "$work" > "$work/notes.md"
  (cd "$work" && sha256sum ./*.pmtiles ./*.manifest.json | sed 's|\./||' > SHA256SUMS)
  # Sólo se reemplaza una versión local que nunca se publicó: publish rechaza las etiquetas existentes.
  rm -rf "$dist"; mv "$work" "$dist"
  validate_dist "$dist"
  echo "$dist"
}

# --- publicación --------------------------------------------------------------------------------------------------------

publish() {
  local dist=${1%/} version channel commit map flags
  validate_dist "$dist"
  version=$(basename "$dist")
  # releases/latest/download/... debe servir siempre todos los mapas.
  for map in $(all_maps); do [[ -f $dist/$map.manifest.json ]] || die "falta $map: una versión publicada lleva todos los mapas"; done
  read -r channel commit < <(jq -rs 'map([.channel, (if .build.dirty then "" else .build.commit // "" end)]) | unique | if length == 1 then .[0] | join(" ") else "" end' "$dist"/*.manifest.json) || true
  [[ -n ${channel:-} ]] || die "los manifiestos no coinciden en canal o commit"
  [[ -n ${commit:-} ]] || die "se generó con cambios sin confirmar: haz commit y vuelve a generar para que la versión se pueda rastrear"
  [[ $version != *.0 ]] || die "$version se generó sin conexión con $REPOSITORY; vuelve a generar"
  command -v gh > /dev/null || die "falta gh"
  gh api "repos/$REPOSITORY/commits/$commit" --silent 2> /dev/null || die "el commit $commit no está en $REPOSITORY: súbelo primero"
  [[ -z $(git ls-remote --tags "https://github.com/$REPOSITORY.git" "refs/tags/$version") ]] || die "$version ya está publicada"
  if [[ $channel == stable ]]; then flags=(--latest --prerelease=false); else flags=(--prerelease); fi
  # Como borrador hasta que estén todos los archivos: nadie ve una versión a medias.
  gh release create "$version" --repo "$REPOSITORY" --target "$commit" --title "$version" --notes-file "$dist/notes.md" --draft \
    "$dist"/*.pmtiles "$dist"/*.manifest.json "$dist/SHA256SUMS"
  gh release edit "$version" --repo "$REPOSITORY" --draft=false "${flags[@]}"
}
