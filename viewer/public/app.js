import * as maplibregl from 'maplibre-gl';
import { PMTiles, Protocol } from 'pmtiles';
import { createStyle } from './style.js';

maplibregl.setWorkerUrl('/vendor/maplibre-gl/dist/maplibre-gl-worker.mjs');
const protocol = new Protocol();
maplibregl.addProtocol('pmtiles', protocol.tile);

const $ = (selector) => document.querySelector(selector);
const megabytes = (bytes) => `${(bytes / 2 ** 20).toFixed(1)} MiB`;
const layers = ['roads', 'transit', 'road_points', 'buildings', 'pois', 'water', 'landuse', 'boundaries', 'places'];
const catalog = await fetch('/api/archives').then((response) => response.json());
const regions = Object.keys(catalog.regions);
const state = { style: 'map', draft: [], drawing: false };

const element = (tag, properties = {}, ...children) => {
    const node = Object.assign(document.createElement(tag), properties);
    node.append(...children);

    return node;
};
const table = (head, rows) => element('div', { className: 'scroll' }, element('table', {},
    element('thead', {}, element('tr', {}, ...head.map((text) => element('th', { scope: 'col' }, text)))),
    element('tbody', {}, ...rows.map(({ cells, differs }) => element('tr', { className: differs ? 'differs' : '' },
        element('th', { scope: 'row' }, cells[0]), ...cells.slice(1).map((text) => element('td', {}, String(text))))))));

if (!regions.length) {
    $('#inspector').replaceChildren(element('h2', {}, 'No hay archivos generados'), element('p', {}, 'Ejecuta bin/tiler run centro y vuelve a cargar esta página.'));
    throw new Error('Sin archivos');
}

const arrow = () => {
    const canvas = Object.assign(document.createElement('canvas'), { width: 24, height: 24 });
    const context = canvas.getContext('2d');
    context.strokeStyle = '#26343b';
    context.lineWidth = 3;
    context.stroke(new Path2D('M3 12H20M13 5L20 12L13 19'));

    return context.getImageData(0, 0, 24, 24);
};

/** Un mapa con su selector de archivo. */
class Pane {
    constructor(id) {
        this.root = $(id);
        this.select = this.root.querySelector('select');
        this.map = new maplibregl.Map({ container: this.root.querySelector('.map'), style: { version: 8, sources: {}, layers: [] }, center: [-103.35, 20.675], zoom: 12, maxZoom: 21, hash: false });
        this.map.addControl(new maplibregl.NavigationControl({ visualizePitch: false }), 'top-right');
        this.map.addControl(new maplibregl.ScaleControl(), 'bottom-left');
        this.map.on('style.load', () => { if (!this.map.hasImage('arrow')) this.map.addImage('arrow', arrow()); });
        this.map.on('error', ({ error }) => console.error(error));
        this.map.on('idle', () => this.showVertices());
        this.map.on('click', (event) => onClick(this, event));
        this.select.addEventListener('change', () => this.open(this.select.value));
    }

    fill(archives, selected) {
        this.archives = archives;
        this.select.replaceChildren(...archives.map(({ id, title }) => element('option', { value: id }, title)));
        this.select.value = selected;
        this.open(selected);
    }

    open(id) {
        this.archive = this.archives.find((archive) => archive.id === id);
        this.root.querySelector('.size').textContent = megabytes(this.archive.bytes);
        this.select.title = this.archive.description;
        const url = new URL(this.archive.url, location.href).href;
        if (!protocol.tiles.has(url)) protocol.add(new PMTiles(url));
        this.map.setStyle(createStyle(state.style, url), { diff: false });
        this.map.once('styledata', drawOverlays);
        clearSelection();
        // Un ajuste calculado con otro archivo ya no corresponde a lo que se ve.
        if (panes.some(({ proposal, proposalArchives }) => proposal && proposalArchives !== archivesShown())) {
            panes.forEach((pane) => { pane.proposal = null; });
            renderSnap();
        }
    }

    set(source, features) {
        this.map.getSource(source)?.setData({ type: 'FeatureCollection', features });
    }

    showVertices() {
        const wanted = $('#vertices').checked && this.map.getZoom() >= 14;
        const signature = wanted ? `${this.map.getBounds()}${this.archive.id}${state.style}` : '';
        if (signature === this.signature) return;
        this.signature = signature;
        const bounds = this.map.getBounds();
        const points = new Map();
        for (const sourceLayer of wanted ? ['roads', 'buildings', 'transit'] : []) {
            for (const feature of this.map.querySourceFeatures('tiles', { sourceLayer })) {
                for (const point of coordinates(feature.geometry)) if (bounds.contains(point)) points.set(String(point), point);
            }
        }
        this.set('vertices', [{ type: 'Feature', properties: {}, geometry: { type: 'MultiPoint', coordinates: [...points.values()] } }]);
    }

    /** Todos los fragmentos cargados del elemento: MapLibre los entrega cortados por tesela. */
    find(sourceLayer, id) {
        return this.map.querySourceFeatures('tiles', { sourceLayer }).filter((feature) => feature.id === id);
    }
}

const coordinates = ({ type, coordinates: value }) => type === 'Point' ? [value] : value.flat(type.startsWith('Multi') ? (type === 'MultiPolygon' ? 2 : type === 'MultiPoint' ? 0 : 1) : type === 'Polygon' ? 1 : 0);

const panes = [new Pane('#left'), new Pane('#right')];
let moving = false;
panes.forEach((pane, index) => pane.map.on('move', () => {
    const other = panes[1 - index].map;
    $('#position').textContent = `z${pane.map.getZoom().toFixed(2)} · ${pane.map.getCenter().lat.toFixed(5)}, ${pane.map.getCenter().lng.toFixed(5)}`;
    if (moving) return;
    moving = true;
    other.jumpTo({ center: pane.map.getCenter(), zoom: pane.map.getZoom(), bearing: pane.map.getBearing(), pitch: pane.map.getPitch() });
    moving = false;
}));

// --- inspección ------------------------------------------------------------------------------------------------------

const archivesShown = () => panes.map(({ archive }) => archive?.url).join('|');
const clearSelection = () => panes?.forEach((pane) => pane.set('selection', []));

const osmLink = (id) => {
    const type = [null, 'node', 'way', 'relation'][Math.floor(id / 2 ** 44)];

    return type ? element('a', { href: `https://www.openstreetmap.org/${type}/${id % 2 ** 44}`, target: '_blank', rel: 'noreferrer' }, `${type}/${id % 2 ** 44}`) : String(id ?? 'sin id');
};

const inspect = (feature) => {
    const found = panes.map((pane) => pane.find(feature.sourceLayer, feature.id));
    panes.forEach((pane, index) => pane.set('selection', found[index].map(({ geometry }) => ({ type: 'Feature', properties: {}, geometry }))));
    // Si una calle también lleva vía férrea hay dos entidades con el mismo id: se compara la del mismo tipo.
    const same = found.map((list) => list.find(({ properties }) => properties.kind === feature.properties.kind) ?? list[0]);
    const vertices = found.map((list) => new Set(list.flatMap(({ geometry }) => coordinates(geometry).map(String))).size);
    const names = [...new Set(same.flatMap((item) => Object.keys(item?.properties ?? {})))].sort();
    $('#inspector').replaceChildren(
        element('h2', {}, feature.properties.name ?? feature.properties.kind_detail ?? feature.properties.kind ?? feature.sourceLayer),
        element('p', {}, `${feature.sourceLayer} · `, osmLink(feature.id)),
        table(['', 'Izquierda', 'Derecha'], [
            { cells: ['Vértices visibles', ...vertices], differs: vertices[0] !== vertices[1] },
            ...names.map((name) => {
                const values = same.map((item) => item?.properties[name] ?? '—');

                return { cells: [name, ...values], differs: values[0] !== values[1] };
            }),
        ]),
    );
};

const onClick = (pane, { point, lngLat }) => {
    if (state.drawing) {
        state.draft.push([lngLat.lng, lngLat.lat]);
        drawOverlays();
        return renderSnap();
    }
    const box = [[point.x - 5, point.y - 5], [point.x + 5, point.y + 5]];
    const [feature] = pane.map.queryRenderedFeatures(box).filter((item) => item.source === 'tiles')
        .sort((left, right) => layers.indexOf(left.sourceLayer) - layers.indexOf(right.sourceLayer));
    if (feature) inspect(feature);
    else clearSelection();
};

// --- ajuste a calles con el algoritmo del editor GTFS --------------------------------------------------------------------

const lineFeature = (points) => points.length > 1 ? [{ type: 'Feature', properties: {}, geometry: { type: 'LineString', coordinates: points } }] : points.map((point) => ({ type: 'Feature', properties: {}, geometry: { type: 'Point', coordinates: point } }));
const drawOverlays = () => panes.forEach((pane) => {
    pane.set('draft', lineFeature(state.draft));
    pane.set('proposal', pane.proposal?.features ?? []);
});

const renderSnap = (rows) => {
    const panel = $('#snap');
    panel.hidden = !state.drawing && !rows;
    if (panel.hidden) return;
    const run = element('button', { type: 'button', disabled: state.draft.length < 2 }, 'Ajustar');
    const clear = element('button', { type: 'button' }, 'Borrar trazo');
    run.addEventListener('click', runSnap);
    clear.addEventListener('click', () => {
        state.draft = [];
        panes.forEach((pane) => { pane.proposal = null; });
        drawOverlays();
        renderSnap();
    });
    panel.replaceChildren(element('h2', {}, 'Ajuste a calles'),
        element('p', {}, `Marca puntos sobre el mapa (${state.draft.length}) y ajústalos con el algoritmo del editor GTFS en ambos archivos. Verde: ajustado; naranja: ambiguo; rojo: sin calle.`),
        run, ' ', clear, ...(rows ? [table(['', 'Izquierda', 'Derecha'], rows)] : []));
};

const runSnap = async () => {
    const { buildSnapProposal, filterRoads, PmTilesRoadSource, shapeProposalGeojson } = await import('/road-snap/index.js');
    const { projectToSegment } = await import('/road-snap/geometry.js');
    try {
        for (const pane of panes) {
            const start = performance.now();
            const loaded = await new PmTilesRoadSource(new URL(pane.archive.url, location.href).href).loadCorridor(state.draft);
            const proposal = buildSnapProposal(state.draft, filterRoads(loaded.roads));
            pane.proposalArchives = archivesShown();
            pane.proposal = { ...proposal, features: shapeProposalGeojson(proposal).features, milliseconds: performance.now() - start, roads: loaded.roads.length, zoom: loaded.zoom };
        }
    } catch (error) {
        return renderSnap([{ cells: ['Error', error.message, ''] }]);
    }
    drawOverlays();
    const [left, right] = panes.map(({ proposal }) => proposal);
    const separation = (from, to) => Math.max(0, ...from.points.map((point) => Math.min(...to.points.slice(1).map((end, index) => projectToSegment(point, to.points[index], end).distance))));
    const row = (name, value) => ({ cells: [name, value(left), value(right)] });

    return renderSnap([
        row('Muestras ajustadas', (p) => `${p.matchedCount} / ${p.sampleCount}`), row('Ambiguas', (p) => p.ambiguousCount), row('Sin calle', (p) => p.unmatchedCount),
        row('Vértices del trazo', (p) => p.points.length), row('Vías leídas', (p) => `${p.roads} (z${p.zoom})`), row('Tiempo', (p) => `${p.milliseconds.toFixed(0)} ms`),
        { cells: ['Mayor separación con el otro', `${separation(left, right).toFixed(2)} m`, `${separation(right, left).toFixed(2)} m`] },
    ]);
};

// --- informe y controles -------------------------------------------------------------------------------------------------

const showReport = async (url) => {
    const panel = $('#report');
    panel.replaceChildren();
    if (!url) return;
    const { runs, created_at: created } = await fetch(url).then((response) => response.json());
    const roads = (run, metric) => run.evaluation.zooms[run.evaluation.max_zoom].layers.roads[metric];
    const row = (name, value) => ({ cells: [name, ...runs.map(value)] });
    const report = table(['', ...runs.map((run) => run.build.title)], [
        row('Tamaño', (run) => megabytes(run.build.output_bytes)),
        row('Tiempo', (run) => `${run.build.resources.wall_seconds.toFixed(0)} s`),
        row('Memoria', (run) => megabytes(run.build.resources.peak_anonymous_bytes)),
        row('Vértices de roads', (run) => `${(100 * run.evaluation.conservation.roads.kept_vertices / run.evaluation.conservation.roads.source_vertices).toFixed(2)} %`),
        row('Error máx. por simplificar', (run) => `${roads(run, 'simplification').max_m.toFixed(2)} m`),
        row('Error máx. por cuantizar', (run) => `${roads(run, 'quantization').max_m.toFixed(2)} m`),
    ]);
    report.querySelectorAll('thead th').forEach((cell) => { cell.style.color = 'inherit'; });
    panel.append(element('h2', {}, 'Último informe'), element('p', {}, `${created} · zoom máximo`), report,
        element('p', {}, element('a', { href: url.replace('.json', '.md'), target: '_blank' }, 'Informe completo')));
};

const openRegion = async (name) => {
    const { archives, report } = catalog.regions[name];
    const all = catalog.baseline ? [...archives, catalog.baseline] : archives;
    panes[0].fill(all, all[0].id);
    panes[1].fill(all, (archives.at(-1) ?? all[0]).id);
    const header = await protocol.tiles.get(new URL(all[0].url, location.href).href).getHeader();
    panes[0].map.fitBounds([[header.minLon, header.minLat], [header.maxLon, header.maxLat]], { animate: false, padding: 20 });
    await showReport(report);
};

$('#region').append(...regions.map((name) => element('option', { value: name }, name)));
$('#region').addEventListener('change', ({ target }) => openRegion(target.value));
$('#style').addEventListener('change', ({ target }) => {
    state.style = target.value;
    panes.forEach((pane) => pane.open(pane.archive.id));
});
$('#vertices').addEventListener('change', () => panes.forEach((pane) => pane.showVertices()));
$('#dual').addEventListener('change', ({ target }) => {
    $('main').classList.toggle('single', !target.checked);
    panes.forEach((pane) => pane.map.resize());
});
$('#draw').disabled = !catalog.roadSnap;
$('#draw').title = catalog.roadSnap ? '' : 'No se encontró nodocentral.org: define NODO_CENTRAL_DIR';
$('#draw').addEventListener('click', ({ currentTarget }) => {
    state.drawing = !state.drawing;
    currentTarget.setAttribute('aria-pressed', state.drawing);
    panes.forEach((pane) => { pane.map.getCanvas().style.cursor = state.drawing ? 'crosshair' : ''; });
    renderSnap();
});
await openRegion(regions[0]);
// Para inspeccionar desde la consola del navegador.
window.panes = panes;
