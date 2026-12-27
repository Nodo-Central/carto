# Esquema de capas

Versión 1.1.0. Lo define [Schema.java](../src/main/java/org/nodocentral/tiler/schema/Schema.java), sin depender de Planetiler ni del perfil de Protomaps.

Los nombres de capas y de los atributos `kind`, `kind_detail`, `is_bridge`, `is_tunnel`, `is_link` y `shield_text` coinciden con los de Protomaps a propósito: son los que ya leen el editor GTFS (`road-source.js`) y Mi Viaje (`PmtilesWalkwayDecoder`, `PmtilesPoiExtractor`).

## Capas

| Capa | Geometría | Contenido | `kind` |
|---|---|---|---|
| `roads` | línea | calles, senderos, vías férreas, pistas, ferris, teleféricos | `highway`, `major_road`, `minor_road`, `path`, `rail`, `other`, `inactive`, `aeroway`, `ferry`, `aerialway` |
| `transit` | las tres | andenes, estaciones, entradas, parabuses, paradas ferroviarias | `platform`, `platform_edge`, `station`, `entrance`, `stop`, `shelter` |
| `road_points` | punto | cruces, semáforos, bordillos, barreras, elevadores, pasos a nivel | `crossing`, `traffic_signals`, `kerb`, `barrier`, `elevator`, `railway_point`... |
| `buildings` | polígono, punto | edificios, partes de edificio y números de domicilio | `building`, `building_part`, `address` |
| `pois` | punto | comercios y servicios | el valor de OSM: `pharmacy`, `school`... |
| `landuse` | polígono | usos de suelo, parques, plazas | el valor de OSM; las plazas son `pedestrian` |
| `water` | polígono, línea | mar, cuerpos y corrientes de agua | `ocean`, `water`, `lake`, `river`, `stream`, `canal`... |
| `boundaries` | línea | límites administrativos | `country`, `region`, `county`, `locality`; `kind_detail` es el `admin_level` |
| `places` | punto | poblaciones, colonias | `locality`, `macrohood`, `neighbourhood`, `region`, `country` |

En `roads`, `kind_detail` es el valor de `highway` o `railway`. Una calle con tranvía produce dos entidades con el mismo identificador, una por cada `kind`.

## Identidad

- El `id` de cada entidad es `tipo << 44 | id_osm`, con tipo 1 (nodo), 2 (vía) o 3 (relación). Es la codificación de Protomaps. Mi Viaje guarda los lugares favoritos con ese número, así que cambiarla los rompería.
- `osm_id` y `osm_type` repiten lo mismo en claro. El perfil compacto omite `osm_type`.
- Nunca se fusionan vías. Cada fragmento de una tesela viene de una sola vía OSM y conserva el orden de sus nodos.

## Atributos

Las etiquetas OSM conservan nombre y valor originales. En modo `all` pasan todas; en modo `relevant`, las que lista [Attributes.java](../src/main/java/org/nodocentral/tiler/schema/Attributes.java): sentidos, acceso por modo, accesibilidad, carriles, velocidad, ferrocarril, etcétera.

- **`oneway`** se copia tal cual, incluidos `-1`, `reversible` y `alternating`. La geometría **no** se invierte con `-1`.
- **Sentido implícito:** las glorietas (`junction=roundabout` o `circular`) y las autopistas sin `oneway` reciben `oneway=yes` y `oneway_implied=true`. Sin eso, el ajuste a calles las trataría como de doble sentido.
- **`is_bridge`, `is_tunnel` e `is_link`** sólo aparecen cuando son ciertos, porque los estilos preguntan si el atributo existe.
- **`inactive`** agrupa calles en obra, propuestas, abandonadas o en desuso. Su nombre queda fuera de los tipos transitables de ambos consumidores.

## Paradas de autobús

Se descartan los **nodos** `highway=bus_stop` y los nodos `public_transport=platform`, `stop_position` o `pole`, salvo que indiquen un modo ferroviario, teleférico o ferri. Se conservan:

- andenes dibujados como línea o polígono, aunque lleven `highway=bus_stop`;
- parabuses (`amenity=shelter` con `shelter_type=public_transport`);
- terminales, estaciones (incluidas las de BRT) y sus edificios.

## Océano

OSM no tiene un polígono para el mar: sólo la línea de costa (`natural=coastline`), dibujada siempre con el agua a la derecha. [Ocean.java](../src/main/java/org/nodocentral/tiler/build/Ocean.java) corta la región con esas vías y guarda lo que queda a su derecha como `kind=ocean` en `water`, el mismo nombre que usa Protomaps. Las islas quedan como huecos.

Es la única entidad sin `id` ni `osm_id`, porque reúne muchas vías. Conserva los vértices de la costa y se simplifica según lo configurado para `water`. El informe mide aparte cuánto se desvía de la costa original. Para omitirlo, agrega `exclude: {kinds: [ocean]}` a esa capa en el perfil.

## Límites conocidos

- **El mar termina donde termina la región.** Fuera de ella el PBF recortado no tiene costa con qué calcularlo.
- **Sin capa `earth`.** El estilo debe usar un color de fondo de tierra. En `base-style.json`, el fondo quedaría visible donde hoy se pinta `earth`.
- **Sin capa `landcover`** de zooms bajos, porque exige un conjunto de datos aparte.
- **Polígonos inválidos en OSM:** Planetiler los repara antes de guardarlos y puede mover o quitar algún vértice. No afecta a las líneas.
- **Restricciones de giro** (`type=restriction`): son relaciones entre vías y no tienen lugar en una tesela.
- **Rejilla de 4096 unidades por tesela**, fija en Planetiler. En z15 y a la latitud de Guadalajara, una unidad mide 0.28 m.
