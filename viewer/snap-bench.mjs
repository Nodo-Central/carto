// Pasa por el ajuste a calles del editor GTFS trazos con error conocido y mide cuánto se aleja el resultado de la calle
// de OSM. Los trazos salen del PBF, no de las teselas, así que todos los archivos se comparan contra la misma verdad.
import { execFileSync } from 'node:child_process';
import { mkdir, mkdtemp, readdir, readFile, rm, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { createServer, nodoCentral } from './server.mjs';

const [data, region, extra] = process.argv.slice(2);
const drafts = 150;
const spacing = 60;
const noise = 4;

const module = (file) => import(pathToFileURL(path.join(nodoCentral, 'resources/js/gtfs/road-snap', file)));
const { buildSnapProposal, filterRoads, PmTilesRoadSource } = await module('index.js').catch(() => {
    console.error(`Error: no se encontró el editor GTFS en ${nodoCentral}. Define NODO_CENTRAL_DIR.`);
    process.exit(2);
});
const { metersBetween, projectToSegment } = await module('geometry.js');

// Generador fijo: los mismos trazos en cada corrida.
let seed = 20261226;
const random = () => {
    seed = (seed * 1103515245 + 12345) % 2 ** 31;

    return seed / 2 ** 31;
};

const clips = (await readdir(path.join(data, 'clips'))).filter((name) => name.startsWith(`${region}-`) && /-[0-9a-f]{12}$/.test(name));
if (clips.length !== 1) {
    console.error(`Error: se esperaba un solo recorte de ${region} en ${path.join(data, 'clips')} y hay ${clips.length}.`);
    process.exit(2);
}
const extract = path.join(data, 'clips', clips[0], 'extract.osm.pbf');
await mkdir(path.join(data, 'tmp'), { recursive: true });
const work = await mkdtemp(path.join(data, 'tmp/snap-'));
execFileSync('osmium', ['tags-filter', '-o', path.join(work, 'roads.osm.pbf'), extract, 'w/highway=trunk,primary,secondary,tertiary,residential,unclassified']);
execFileSync('osmium', ['export', '--geometry-types=linestring', '-a', 'id', '-x', 'print_record_separator=false', '-f', 'geojsonseq', '-o', path.join(work, 'roads.geojsonseq'), path.join(work, 'roads.osm.pbf')]);
const [west, south, east, north] = JSON.parse(await readFile(path.join(data, 'clips', clips[0], 'region.geojson'), 'utf8')).properties.bounds.split(',').map(Number);
const inside = ([x, y]) => x > west && x < east && y > south && y < north;
const ways = (await readFile(path.join(work, 'roads.geojsonseq'), 'utf8')).split('\n').filter(Boolean).map(JSON.parse)
    .filter(({ properties, geometry }) => properties.name && !properties.access && !properties.junction && geometry.coordinates.every(inside))
    .map(({ properties, geometry }) => ({ properties, points: properties.oneway === '-1' ? geometry.coordinates.toReversed() : geometry.coordinates }))
    .sort((left, right) => left.properties['@id'] - right.properties['@id']);
await rm(work, { recursive: true });

// Encadena tramos de la misma calle para cruzar esquinas y bordes de tesela, como hace una ruta real.
const starts = Map.groupBy(ways, ({ points }) => String(points[0]));
const length = (points) => points.slice(1).reduce((total, point, index) => total + metersBetween(points[index], point), 0);
const chain = (way) => {
    const points = [...way.points];
    const used = new Set([way]);
    while (length(points) < 2000) {
        const next = (starts.get(String(points.at(-1))) ?? []).find((candidate) => !used.has(candidate) && candidate.properties.name === way.properties.name);
        if (!next) break;
        used.add(next);
        points.push(...next.points.slice(1));
    }

    return points;
};
const sample = (points) => {
    const result = [points[0]];
    let pending = spacing;
    for (let index = 1; index < points.length; index++) {
        const size = metersBetween(points[index - 1], points[index]);
        let at = pending;
        for (; at <= size; at += spacing) result.push(points[index - 1].map((value, axis) => value + (points[index][axis] - value) * at / size));
        pending = at - size;
    }

    return [...result, points.at(-1)].map(([x, y]) => [x + (random() - 0.5) * 2 * noise / (111320 * Math.cos(y * Math.PI / 180)), y + (random() - 0.5) * 2 * noise / 111320]);
};
const candidates = ways.map(chain).filter((points) => length(points) >= 500);
const step = Math.max(1, Math.floor(candidates.length / drafts));
const cases = candidates.filter((_, index) => index % step === 0).slice(0, drafts).map((truth) => ({ truth, draft: sample(truth) }));
if (!cases.length) {
    console.error('Error: la región no tiene calles de 500 m para probar.');
    process.exit(2);
}

const server = createServer(path.resolve(data));
await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
const origin = `http://127.0.0.1:${server.address().port}`;
const catalog = await fetch(`${origin}/api/archives`).then((response) => response.json());
const archives = [...(catalog.regions[region]?.archives ?? [])];
if (extra === 'published' && catalog.baseline) archives.push(catalog.baseline);
else if (extra) { console.error('Error: --with sólo acepta «published», el archivo actual de nodocentral.org.'); process.exit(2); }

const toLine = (point, line) => Math.min(...line.slice(1).map((end, index) => projectToSegment(point, line[index], end).distance));
const percentile = (values, p) => values.length ? values[Math.min(values.length - 1, Math.floor(values.length * p))] : 0;
const rows = [];
for (const archive of archives) {
    const source = new PmTilesRoadSource(origin + archive.url, { maxCacheEntries: 256 });
    const errors = [];
    const missed = [];
    const totals = { samples: 0, matched: 0, ambiguous: 0, unmatched: 0 };
    const start = performance.now();
    for (const { truth, draft } of cases) {
        const { roads } = await source.loadCorridor(draft);
        const proposal = buildSnapProposal(draft, filterRoads(roads));
        totals.samples += proposal.sampleCount;
        totals.matched += proposal.matchedCount;
        totals.ambiguous += proposal.ambiguousCount;
        totals.unmatched += proposal.unmatchedCount;
        proposal.points.forEach((point, index) => { if (proposal.statuses[index] === 'snapped') errors.push(toLine(point, truth)); });
        // En el otro sentido se ve si el trazo se saltó una curva.
        truth.forEach((point) => missed.push(toLine(point, proposal.points)));
    }
    errors.sort((left, right) => left - right);
    missed.sort((left, right) => left - right);
    rows.push({
        archive: archive.id, title: archive.title, drafts: cases.length, ...totals, seconds: (performance.now() - start) / 1000,
        snapped_p50_m: percentile(errors, 0.5), snapped_p95_m: percentile(errors, 0.95),
        snapped_within_1m: errors.filter((value) => value <= 1).length / Math.max(1, errors.length),
        street_p50_m: percentile(missed, 0.5), street_p95_m: percentile(missed, 0.95),
    });
}
server.close();
const percent = (value, total) => `${(100 * value / total).toFixed(2)} %`;
const report = [`# Ajuste a calles: ${region}`, '',
    `${cases.length} trazos de 500 m o más, con un punto cada ${spacing} m desplazado hasta ±${noise} m por eje. Algoritmo de \`${path.relative(process.cwd(), nodoCentral)}\`.`, '',
    '*Trazo → calle*: de cada punto ajustado a la calle de OSM. *Calle → trazo*: de cada vértice de OSM al trazo resultante.', '',
    '| Archivo | Ajustadas | Ambiguas | Sin calle | Trazo → calle p50 / p95 | A menos de 1 m | Calle → trazo p50 / p95 | Tiempo |', '|---|---:|---:|---:|---:|---:|---:|---:|',
    ...rows.map((row) => `| ${row.title} | ${percent(row.matched, row.samples)} | ${percent(row.ambiguous, row.samples)} | ${percent(row.unmatched, row.samples)} | ${row.snapped_p50_m.toFixed(2)} / ${row.snapped_p95_m.toFixed(2)} m | ${percent(row.snapped_within_1m, 1)} | ${row.street_p50_m.toFixed(2)} / ${row.street_p95_m.toFixed(2)} m | ${row.seconds.toFixed(1)} s |`), ''].join('\n');
await mkdir(path.join(data, 'reports', region), { recursive: true });
await writeFile(path.join(data, 'reports', region, 'snap.md'), report);
await writeFile(path.join(data, 'reports', region, 'snap.json'), JSON.stringify(rows, null, 2));
console.log(report);
