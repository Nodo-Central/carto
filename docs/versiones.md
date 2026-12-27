# Versiones publicadas

Cada versión es una release de [Nodo-Central/carto](https://github.com/Nodo-Central/carto/releases) con todos los mapas de `maps/`:

```
jalisco-plus.pmtiles   jalisco-plus.manifest.json
amg.pmtiles            amg.manifest.json
SHA256SUMS
```

La etiqueta es `AAAA.MM.DD.N`: la fecha en UTC y un contador que empieza en 1 cada día. Una versión publicada no se reemplaza; una corrección lleva un número nuevo.

## Canales

| Canal | En GitHub | Para qué |
|---|---|---|
| `stable` | release normal, marcada como la más reciente | consumo en producción |
| `experimental` | prerelease | probar datos, perfiles o esquemas antes de promoverlos |

GitHub excluye las prereleases de `latest`, así que estas direcciones siempre dan la última versión estable:

```
https://github.com/Nodo-Central/carto/releases/latest/download/jalisco-plus.manifest.json
https://github.com/Nodo-Central/carto/releases/latest/download/jalisco-plus.pmtiles
```

Entre dos descargas puede salir una versión nueva. Para obtener el manifiesto y el mapa de la misma versión, lee `version` y usa `releases/download/<version>/...`.

**No sirven como origen directo de un mapa web.** GitHub acepta peticiones por rangos pero no envía cabeceras CORS, y el navegador las bloquea. Un sitio debe copiar el archivo a su propio servidor. Una aplicación nativa puede descargarlo de aquí.

## Manifiesto

| Campo | Uso |
|---|---|
| `schema_version` | Versión del formato del manifiesto. Si no la conoces, no interpretes el resto. |
| `map_id`, `version`, `channel` | Qué mapa es y cuál versión. |
| `tile_schema_version` | Entero. Cambia sólo cuando un consumidor puede romperse. |
| `tile_schema` | Versión completa del esquema, por ejemplo `1.2.0`. |
| `profile.name` | Perfil de `experiments/` con el que se generó. |
| `profile.fingerprint` | Huella del esquema, la configuración y el generador. Si cambia, el contenido puede haber cambiado aunque los datos de OSM sean los mismos. |
| `bounds`, `min_zoom`, `max_zoom` | Cobertura: `oeste, sur, este, norte`. |
| `source` | Archivo de Geofabrik, su MD5 y hasta qué momento llegan los datos de OSM. |
| `build` | Commit y versiones con que se generó. |
| `asset` | Nombre, tamaño en bytes y SHA-256 del PMTiles. |

### Compatibilidad del esquema

La versión está en [Schema.java](../src/main/java/org/nodocentral/tiler/schema/Schema.java):

- **Mayor** (`tile_schema_version`): se quita o renombra una capa o un atributo, cambia el significado de un valor o la codificación del `id`.
- **Menor:** se agregan capas, atributos o valores de `kind`. Un consumidor debe ignorar lo que no conoce.
- **Parche:** correcciones que no cambian lo que un consumidor puede esperar.

El contrato completo rige en `max_zoom`. Lo que traen los zooms menores depende del perfil: ver [esquema.md](esquema.md#zooms-menores-al-máximo).

Lo que debería hacer un consumidor como Mi Viaje:

1. Leer el manifiesto antes de descargar el mapa.
2. Rechazar la versión si no conoce `schema_version` o `tile_schema_version`, y conservar el mapa que ya tiene.
3. Comprobar `size` y `sha256` antes de reemplazar el archivo.

## Validación

`bin/tiler release` se detiene, y no hay nada que publicar, si un mapa incumple `checks` en `maps/<mapa>.json` o la comparación con el PBF encuentra vías perdidas, vértices fuera de orden, entidades sin origen o atributos alterados. Los valores de `warnings` (peso del archivo y, en `max_overview_tile_kib`, de cualquier tesela por debajo del zoom máximo) sólo producen un aviso: un mapa puede crecer por buenas razones.

`bin/tiler publish` exige además que:

- estén todos los mapas y coincidan sus sumas;
- el commit ya esté en GitHub y no hubiera cambios sin confirmar al generar;
- la etiqueta no exista.

La release se crea como borrador y se hace visible cuando ya tiene todos sus archivos.
