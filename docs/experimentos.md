# Configuración experimental y medición

## Perfiles

| Archivo | Idea |
|---|---|
| `fidelity.yml` | Sin simplificación ni filtro por tamaño, con todas las etiquetas. |
| `hybrid.yml` | **El que se publica.** z15 idéntico a `fidelity`; más lejos, vías fusionadas con sólo lo que se dibuja. |
| `balanced.yml` | Simplifica al alejarse, nada en z15; conserva los cruces. |
| `compact.yml` | Simplifica y filtra en todos los zooms. |

Para otro experimento basta agregar `experiments/mi-prueba.yml` con `name: mi-prueba`. Una clave desconocida o un valor fuera de rango detiene la ejecución.

## Parámetros

`defaults` se aplica a todas las capas y `layers.<capa>` lo sobrescribe clave por clave. Las tablas por zoom se reemplazan enteras.

| Clave | Significado |
|---|---|
| `min_zoom`, `max_zoom` | En la raíz, los del archivo (0 a 15); en una capa, los de la capa. |
| `enabled` | `false` omite la capa. |
| `simplify.method` | `none`, `douglas_peucker`, `visvalingam` o `visvalingam_weighted`. |
| `simplify.tolerance_px` | Tolerancia por zoom. `0` conserva incluso los vértices colineales. |
| `simplify.preserve_junctions` | Los nodos compartidos por dos vías de `roads` nunca se eliminan. |
| `min_size_px` | Largo mínimo de las líneas; lado del cuadrado mínimo de los polígonos. |
| `buffer_px` | Margen que cada tesela repite de sus vecinas. |
| `kind_min_zoom` | Zoom inicial por `kind` o `kind_detail`. |
| `backdrop.context_max_zoom` | En la raíz. Hasta dónde se dibujan carreteras, ciudades, límites y agua de fuera de la región. Sin `backdrop` no hay alrededores. |
| `backdrop.landcover_max_zoom` | Hasta dónde se pinta la cobertura del suelo. |
| `tags.mode` | `all` o `relevant`. |
| `tags.min_zoom` | Desde qué zoom van las etiquetas OSM. Los atributos normalizados van siempre. |
| `overview.max_zoom` | Último zoom que sólo sirve para dibujar. Siempre menor que el máximo. |
| `overview.attributes` | Los únicos atributos normalizados que van en esos zooms. |
| `overview.merge` | Une líneas y polígonos de atributos iguales, que pierden su `id`. Las líneas se simplifican después de unirse. |
| `overview.label_min_zoom` | Desde qué zoom va el nombre, por `kind`; `"*"` es el resto. Un nombre que no se rotula sólo impide fusionar. |
| `exclude.kinds` | Valores de `kind` o `kind_detail` que se omiten. |
| `exclude.tags` | Elementos con `clave=valor` o `clave=*`. |
| `exclude.attributes` | Atributos que se omiten; `addr:*` es un prefijo. |

Una tabla como `{0: 1, 13: 0.5, 15: 0}` significa 1 hasta z12, 0.5 en z13 y z14, y 0 en z15. Un píxel es 1/256 de tesela, es decir, 16 unidades MVT. En z15 y a 20.7° de latitud mide 4.5 m.

El editor GTFS une fragmentos de teselas vecinas suponiendo un margen de 4 px (`roadTileBuffer` en `tile-road-continuation.js`). Cambiar `buffer_px` en `roads` obliga a revisar ese valor.

Con `visvalingam`, la tolerancia se eleva al cuadrado para compararla con un área, como hace Planetiler. La misma cifra no elimina lo mismo que en Douglas-Peucker.

## Qué mide el informe

Se leen todas las teselas de todos los zooms y se comparan con las vías del PBF, reconstruidas por separado.

| Medida | De dónde a dónde |
|---|---|
| Simplificación | Vértice original → geometría simplificada, sin redondear. |
| Cuantización | Vértice de la tesela → esa geometría simplificada. |
| Total | Vértice original → línea de la tesela, y vértice de la tesela → línea original. |

Las tres se calculan por separado, así que el total no es su suma. Están en metros sobre el terreno, corregidos por latitud. La cuantización debe quedar por debajo de media diagonal de celda: 0.20 m en z15. Un valor mayor indicaría un error del pipeline, no de la rejilla.

**Conservación.** El denominador es todo lo que el esquema reconoce en el PBF con algún nodo dentro de la región, antes de aplicar exclusiones. Un vértice cuenta como conservado si la tesela que lo contiene guarda uno en su celda; dos vértices que caen en la misma celda cuentan ambos (`fused_by_grid` en el JSON).

**Integridad.** Se comprueba que los vértices de cada fragmento sigan el orden de la vía, que toda entidad exista en OSM y que 15 atributos críticos lleguen sin cambios.

**Costa.** De cada vértice de `natural=coastline` dentro de la región se mide la distancia al borde del polígono `ocean`, y si la tesela lo guarda en su celda.

**Costo.** La memoria anónima es la que el proceso necesita de verdad. El RSS suma los archivos mapeados, que el sistema puede recuperar. El tiempo incluye el arranque de Planetiler, no el recorte.

**Fuera de la medición:** la desviación de los multipolígonos hechos con relaciones, que sólo se cuentan, y la de los puntos `pois` derivados de un polígono.

## Ajuste a calles

```bash
bin/tiler snap amg-caja --with published
```

Toma 150 calles del PBF, les agrega un error de hasta ±4 m por eje y las pasa por el algoritmo real de `nodocentral.org/resources/js/gtfs/road-snap`. Mide cuánto se aleja el resultado de la calle de OSM. `--with published` incluye el PMTiles que hoy usa el editor. Si el repositorio está en otra ruta, define `NODO_CENTRAL_DIR`.

### Resultado en `amg-caja` y efecto de no fusionar vías

| | Fidelidad | Equilibrado | Compacto | Publicado (Protomaps) |
|---|---:|---:|---:|---:|
| Muestras ajustadas | 100 % | 100 % | 99.99 % | 99.98 % |
| Muestras ambiguas | 4.30 % | 4.30 % | 4.41 % | 1.11 % |
| Calle → trazo, p95 | 0.18 m | 0.18 m | 0.98 m | 0.44 m |
| Trazo a menos de 1 m de la calle | 99.34 % | 99.34 % | 99.83 % | 98.59 % |

La posición mejora respecto al archivo publicado, pero hay más muestras ambiguas. No es un error geométrico. Una calle dividida en varias vías de OSM llega aquí como varias entidades; Protomaps las fusiona. En el editor, `isTileRoadContinuation` (`road-snap/tile-road-continuation.js`) sólo reconoce la continuación entre teselas distintas, así que dos tramos consecutivos de la misma calle dentro de una tesela compiten como si fueran calles diferentes.

Al encadenar esos tramos en memoria antes del ajuste, la ambigüedad bajó a 1.13 %. La corrección corresponde al editor: fusionarlos en las teselas perdería los identificadores de OSM.
