// Dos estilos propios sobre el mismo esquema: uno legible como mapa y otro que muestra cada geometría tal cual.
const width = (...stops) => ['interpolate', ['exponential', 1.6], ['zoom'], ...stops];
const kind = (...values) => ['in', ['get', 'kind'], ['literal', values]];
const line = (id, filter, color, size, extra = {}) => ({
    id, type: 'line', source: 'tiles', 'source-layer': 'roads', filter,
    layout: { 'line-cap': 'round', 'line-join': 'round' }, paint: { 'line-color': color, 'line-width': size, ...extra },
});
const base = (id, layer, type, rest) => ({ id, type, source: 'tiles', 'source-layer': layer, ...rest });
const polygon = ['==', ['geometry-type'], 'Polygon'];

const oneway = [
    base('oneway', 'roads', 'symbol', {
        minzoom: 15, filter: ['in', ['get', 'oneway'], ['literal', ['yes', '-1', 'true', '1']]],
        layout: {
            'symbol-placement': 'line', 'symbol-spacing': 90, 'icon-image': 'arrow', 'icon-size': 0.6, 'icon-allow-overlap': true,
            'icon-rotate': ['case', ['==', ['get', 'oneway'], '-1'], 180, 0],
        },
    }),
];

const mapLayers = () => [
    { id: 'background', type: 'background', paint: { 'background-color': '#f3f1ec' } },
    base('landuse', 'landuse', 'fill', {
        filter: polygon,
        paint: {
            'fill-color': ['match', ['get', 'kind'],
                ['park', 'garden', 'grass', 'forest', 'wood', 'scrub', 'golf_course', 'nature_reserve', 'protected_area', 'national_park', 'recreation_ground', 'pitch', 'playground', 'village_green', 'cemetery', 'meadow'], '#d5e5c8',
                ['school', 'university', 'college', 'kindergarten', 'hospital', 'clinic'], '#ebe3f0',
                ['industrial', 'aerodrome', 'railway'], '#e4e4e6',
                ['pedestrian', 'square'], '#fbfaf7', '#ece8df'],
        },
    }),
    base('water', 'water', 'fill', { filter: polygon, paint: { 'fill-color': '#a9cde0' } }),
    base('waterway', 'water', 'line', { filter: ['==', ['geometry-type'], 'LineString'], paint: { 'line-color': '#8fbcd4', 'line-width': width(8, 0.5, 16, 3) } }),
    base('boundaries', 'boundaries', 'line', { paint: { 'line-color': '#94879c', 'line-dasharray': [4, 2], 'line-width': 1 } }),
    base('buildings', 'buildings', 'fill', { minzoom: 13, filter: polygon, paint: { 'fill-color': '#ddd5ca', 'fill-outline-color': '#c2b8aa' } }),
    line('paths', kind('path', 'other'), '#9a7b62', width(13, 0.5, 18, 3), { 'line-dasharray': [2, 1.5] }),
    line('inactive', kind('inactive'), '#a8a8a8', width(13, 0.5, 18, 4), { 'line-dasharray': [1, 2] }),
    line('minor-casing', kind('minor_road'), '#c3bfb7', width(12, 0.8, 15, 5, 20, 40)),
    line('minor', kind('minor_road'), ['match', ['get', 'kind_detail'], ['busway', 'bus_guideway'], '#eab6c4', '#ffffff'], width(12, 0.3, 15, 3.4, 20, 36)),
    line('major-casing', kind('major_road', 'highway'), '#a5834a', width(6, 0.6, 12, 3, 15, 9, 20, 60)),
    line('major', kind('major_road', 'highway'), ['match', ['get', 'kind_detail'],
        ['motorway', 'motorway_link', 'trunk', 'trunk_link'], '#f0a860', ['primary', 'primary_link'], '#f7cd7e', '#fdf0b8'], width(6, 0.4, 12, 2, 15, 7, 20, 55)),
    line('rail', kind('rail', 'aerialway', 'ferry'), ['match', ['get', 'kind_detail'], ['light_rail', 'subway', 'tram'], '#a01c4b', '#5c5c60'], width(8, 0.6, 15, 2, 20, 5)),
    base('platforms', 'transit', 'fill', { filter: polygon, paint: { 'fill-color': '#c9b3d9', 'fill-outline-color': '#6f4a8c' } }),
    base('platform-lines', 'transit', 'line', { filter: ['==', ['geometry-type'], 'LineString'], paint: { 'line-color': '#6f4a8c', 'line-width': 3 } }),
    ...oneway,
    base('road-points', 'road_points', 'circle', { minzoom: 16, paint: { 'circle-radius': 3, 'circle-color': '#44545c', 'circle-stroke-color': '#fff', 'circle-stroke-width': 1 } }),
    base('pois', 'pois', 'circle', { minzoom: 16, paint: { 'circle-radius': 3.5, 'circle-color': '#a86a00', 'circle-stroke-color': '#fff', 'circle-stroke-width': 1 } }),
    base('transit-points', 'transit', 'circle', { filter: ['==', ['geometry-type'], 'Point'], paint: { 'circle-radius': width(10, 2, 16, 5), 'circle-color': '#6f4a8c', 'circle-stroke-color': '#fff', 'circle-stroke-width': 1.5 } }),
    base('road-names', 'roads', 'symbol', {
        minzoom: 14, filter: ['has', 'name'],
        layout: { 'symbol-placement': 'line', 'text-field': ['get', 'name'], 'text-font': ['Noto Sans Regular'], 'text-size': 12 },
        paint: { 'text-color': '#40484c', 'text-halo-color': '#fff', 'text-halo-width': 1.5 },
    }),
    base('place-names', 'places', 'symbol', {
        layout: { 'text-field': ['coalesce', ['get', 'name:es'], ['get', 'name']], 'text-font': ['Noto Sans Regular'], 'text-size': 13, 'symbol-sort-key': ['coalesce', ['get', 'sort_key'], 0] },
        paint: { 'text-color': '#20272b', 'text-halo-color': '#fff', 'text-halo-width': 1.5 },
    }),
];

const lineLayers = () => {
    const colors = { landuse: '#7f9d63', water: '#3f86ab', buildings: '#a5907a', boundaries: '#94879c', transit: '#6f4a8c' };

    return [
        { id: 'background', type: 'background', paint: { 'background-color': '#fbfbfa' } },
        ...Object.entries(colors).map(([layer, color]) => base(layer, layer, 'line', { paint: { 'line-color': color, 'line-width': 1 } })),
        base('surfaces', 'buildings', 'fill', { filter: polygon, paint: { 'fill-color': '#a5907a', 'fill-opacity': 0.08 } }),
        line('roads', ['!', kind('rail')], ['match', ['get', 'kind'], ['highway', 'major_road'], '#b0530a', 'minor_road', '#3d4a50', '#8f9aa0'], 1.5),
        line('rail', kind('rail'), '#a01c4b', 1.5),
        ...oneway,
        ...['road_points', 'pois', 'transit'].map((layer) => base(`${layer}-points`, layer, 'circle', {
            minzoom: 15, filter: ['==', ['geometry-type'], 'Point'], paint: { 'circle-radius': 3, 'circle-color': colors[layer] ?? '#44545c' },
        })),
    ];
};

const empty = { type: 'FeatureCollection', features: [] };
// Sin tolerancia: MapLibre también simplifica lo que se le entrega como GeoJSON.
const overlay = () => ({ type: 'geojson', data: empty, tolerance: 0, maxzoom: 20 });

export const createStyle = (mode, url) => ({
    version: 8,
    sources: {
        tiles: { type: 'vector', url: `pmtiles://${url}`, attribution: '© colaboradores de OpenStreetMap' },
        vertices: overlay(), selection: overlay(), draft: overlay(), proposal: overlay(),
    },
    layers: [
        ...(mode === 'map' ? mapLayers() : lineLayers()),
        { id: 'selection-line', type: 'line', source: 'selection', paint: { 'line-color': '#e0007a', 'line-width': 3 } },
        { id: 'selection-points', type: 'circle', source: 'selection', paint: { 'circle-radius': 4, 'circle-color': '#fff', 'circle-stroke-color': '#e0007a', 'circle-stroke-width': 2 } },
        { id: 'vertices', type: 'circle', source: 'vertices', paint: { 'circle-radius': 2.2, 'circle-color': '#111' } },
        { id: 'draft', type: 'line', source: 'draft', paint: { 'line-color': '#111', 'line-width': 2, 'line-dasharray': [2, 2] } },
        { id: 'draft-points', type: 'circle', source: 'draft', paint: { 'circle-radius': 4, 'circle-color': '#111' } },
        { id: 'proposal', type: 'line', source: 'proposal', paint: { 'line-width': 5, 'line-opacity': 0.75, 'line-color': ['match', ['get', 'status'], 'snapped', '#008a5a', 'ambiguous', '#d98200', '#c8102e'] } },
    ],
});
