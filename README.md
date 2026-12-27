# carto

Genera y publica los mapas vectoriales de [Nodo Central](https://nodocentral.org) en formato PMTiles, desde OpenStreetMap, con Planetiler y un perfil propio en Java. También mide qué se pierde respecto a los datos originales. La prioridad es la fidelidad geométrica y semántica.

| Mapa | Cobertura |
|---|---|
| `jalisco-plus` | Jalisco, el municipio de Bahía de Banderas (Nayarit) y 15 km de mar |
| `amg` | Guadalajara, Zapopan, San Pedro Tlaquepaque, Tonalá, Tlajomulco de Zúñiga, El Salto, Juanacatlán, Ixtlahuacán de los Membrillos y Zapotlanejo |

Se publican con el perfil `hybrid`:

- **z15** lleva todo: cada vía de OSM por separado, sin simplificar y con todas sus etiquetas. Lo único que la separa de la original es la rejilla de las teselas, 0.20 m como máximo. Los cálculos deben leer este zoom.
- **z14 y menores** son sólo para dibujar: las vías iguales van unidas, con los atributos que usa el estilo. La simplificación no pasa de un cuarto de píxel.
- **Alrededores:** hasta z10 se ven las carreteras, ciudades, límites estatales y agua de fuera de la región, y hasta z9 la cobertura del suelo. Tierra y mar van en todos los zooms.

Los archivos se descargan de [Releases](https://github.com/Nodo-Central/carto/releases). El manifiesto, los canales y la compatibilidad están en [docs/versiones.md](docs/versiones.md).

## Generar los mapas

El mismo script funciona en una laptop, en un servidor y en GitHub Actions.

Requiere Java 25, Osmium 1.19 o posterior, `jq`, `curl` y `git`. Node 22 sólo hace falta para el visualizador y `gh` sólo para publicar. En Debian:

```bash
sudo apt install openjdk-25-jre-headless osmium-tool jq curl git
```

```bash
bin/tiler setup
```

```bash
bin/tiler release
```

`release` descarga el PBF de México más reciente de Geofabrik (unos 650 MB) si no lo tienes, genera los mapas, los compara con OSM, los valida y los deja en `dist/<versión>/`. No publica nada. Usa unos 2 GB de memoria. Lo ya descargado, recortado o generado se reutiliza mientras no cambie.

```bash
bin/tiler release --maps amg --source mexico-261226.osm.pbf
```

### Publicar

**Desde GitHub:** *Actions → Generar mapas → Run workflow*. Permite elegir el canal, o desmarcar la publicación y descargar el resultado como artefacto.

**Desde tu equipo**, con `gh` autenticado y el commit ya subido:

```bash
bin/tiler release --channel experimental
```

```bash
bin/tiler publish dist/2026.12.27.1
```

## Mapas y regiones

Un mapa es un archivo de `maps/`: región, perfil, fuente y límites de validación. Para agregar otro basta crear el suyo.

Las regiones están en `regions/`, como `.geojson` o `.bbox` (`oeste,sur,este,norte`). Las que siguen límites administrativos tienen una receta en `regions/recipes/` con las relaciones de OSM que las forman y los kilómetros de mar. El resultado se guarda en el repositorio, para que un cambio de límites en OSM no altere un mapa sin que nadie lo revise. Para rehacerlo:

```bash
bin/tiler region amg
```

`amg-caja` y `jalisco-caja` son rectángulos para comparar con mapas anteriores, y `centro` es una zona pequeña para pruebas rápidas.

## Experimentar

```bash
bin/tiler run centro
```

```bash
bin/tiler serve
```

`run` genera los tres perfiles de `experiments/` y escribe el informe en `data/reports/centro/latest/report.md`. `serve` abre en <http://localhost:8090> un visualizador que compara dos archivos lado a lado. También acepta un GeoJSON o un bbox:

```bash
bin/tiler run --bbox=-103.40,20.64,-103.31,20.71 --only balanced
```

Los parámetros y el método de medición están en [docs/experimentos.md](docs/experimentos.md); las capas y atributos, en [docs/esquema.md](docs/esquema.md). `bin/tiler help` lista todas las órdenes.

## Organización

| Ruta | Responsabilidad |
|---|---|
| `maps/`, `regions/`, `sources/` | Qué se publica, con qué cobertura y desde qué datos. |
| `src/main/java/.../schema/` | Perfil cartográfico: qué entra, en qué capa y con qué atributos. No depende de Planetiler. |
| `experiments/*.yml`, `src/main/java/.../config/` | Simplificación, filtros y zooms de cada perfil. |
| `src/main/java/.../build/` | Generación: Planetiler, simplificación, océano, regiones, medición de recursos. |
| `src/main/java/.../eval/` | Comparación con el PBF e informe. |
| `viewer/` | Visualizador y banco de pruebas de ajuste a calles. |
| `bin/`, `versions.env` | Orquestación y versiones fijadas. |
| `.github/` | Actions: sólo instala herramientas y llama a `bin/tiler`. |

No usa Maven: se compila con el propio Java y la única dependencia es el jar de Planetiler, fijado con su SHA-256 en `versions.env`. Para actualizarlo, cambia versión y suma, ejecuta `bin/tiler setup` y compara los informes.

```bash
bin/tiler test
```

Las pruebas cubren el esquema, la configuración, la simplificación, las regiones, el océano, el medidor y una generación completa con un PBF sintético.

## Licencias

- **Código:** [Apache 2.0](LICENSE).
- **Fondo** (`background/`): © [Protomaps](https://protomaps.com), extraído de sus mapas, con datos de OpenStreetMap, Natural Earth y ESA WorldCover.
- **Cobertura del suelo** (capa `landcover`): [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Quien la muestre debe agregar «© ESA WorldCover project 2020 / Contains modified Copernicus Sentinel data (2020) processed by ESA WorldCover consortium». El detalle está en [NOTICE](NOTICE).
- **Datos derivados de OpenStreetMap:** [ODbL 1.0](LICENSE-DATA). Cubre los GeoJSON de `regions/` y los PMTiles de cada release. Quien los use debe mostrar «© colaboradores de OpenStreetMap», y quien publique una base de datos derivada debe hacerlo con la misma licencia.
