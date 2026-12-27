// Servidor local del visualizador: archivos estáticos, PMTiles con peticiones Range y el listado de lo generado.
import { createReadStream } from 'node:fs';
import { readdir, readFile, realpath, stat } from 'node:fs/promises';
import http from 'node:http';
import { homedir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
export const nodoCentral = process.env.NODO_CENTRAL_DIR ?? path.join(homedir(), 'Desarrollo/nodocentral.org');
const types = {
    '.html': 'text/html; charset=utf-8', '.js': 'text/javascript', '.mjs': 'text/javascript', '.css': 'text/css',
    '.json': 'application/json', '.md': 'text/markdown; charset=utf-8', '.pmtiles': 'application/octet-stream',
};
const exists = (file) => stat(file).then(() => true, () => false);

const listArchives = async (data) => {
    const regions = {};
    const directories = await readdir(path.join(data, 'tiles'), { withFileTypes: true }).catch(() => []);
    for (const directory of directories.filter((entry) => entry.isDirectory())) {
        const folder = path.join(data, 'tiles', directory.name);
        const archives = [];
        for (const file of (await readdir(folder)).filter((name) => name.endsWith('.pmtiles') && !name.includes('.partial'))) {
            const info = await readFile(path.join(folder, file.replace('.pmtiles', '.json')), 'utf8').then(JSON.parse, () => ({}));
            archives.push({
                id: file.replace('.pmtiles', ''),
                title: info.title ?? file,
                description: info.description ?? '',
                bytes: (await stat(path.join(folder, file))).size,
                url: `/tiles/${directory.name}/${file}`,
            });
        }
        archives.sort((left, right) => right.bytes - left.bytes);
        if (archives.length) {
            const report = `/reports/${directory.name}/latest/report.json`;
            regions[directory.name] = { archives, report: await exists(path.join(data, report)) ? report : null };
        }
    }
    const published = path.join(nodoCentral, 'public/tiles/v1/amg.pmtiles');

    return {
        regions,
        baseline: await exists(published)
            ? { id: 'published', title: 'Publicado hoy (Protomaps)', description: 'El archivo que usa ahora el editor GTFS.', bytes: (await stat(published)).size, url: '/published.pmtiles' }
            : null,
        roadSnap: await exists(path.join(nodoCentral, 'resources/js/gtfs/road-snap/index.js')),
    };
};

const sendFile = async (request, response, file) => {
    const { size } = await stat(file);
    const headers = { 'Content-Type': types[path.extname(file)] ?? 'application/octet-stream', 'Accept-Ranges': 'bytes', 'Cache-Control': 'no-cache' };
    const match = /^bytes=(\d+)-(\d*)$/.exec(request.headers.range ?? '');
    if (!match) {
        response.writeHead(200, { ...headers, 'Content-Length': size });
        if (request.method === 'HEAD') return response.end();
        return createReadStream(file).on('error', () => response.destroy()).pipe(response);
    }
    const start = Number(match[1]);
    const end = Math.min(match[2] ? Number(match[2]) : size - 1, size - 1);
    if (start > end) {
        response.writeHead(416, { 'Content-Range': `bytes */${size}` });
        return response.end();
    }
    response.writeHead(206, { ...headers, 'Content-Length': end - start + 1, 'Content-Range': `bytes ${start}-${end}/${size}` });
    if (request.method === 'HEAD') return response.end();

    return createReadStream(file, { start, end }).on('error', () => response.destroy()).pipe(response);
};

export const createServer = (data) => {
    const roots = {
        tiles: path.join(data, 'tiles'),
        reports: path.join(data, 'reports'),
        vendor: path.join(here, 'node_modules'),
        // El algoritmo se sirve desde su repositorio: así se prueba el que está en uso, no una copia.
        'road-snap': path.join(nodoCentral, 'resources/js/gtfs/road-snap'),
    };

    return http.createServer(async (request, response) => {
        try {
            const url = decodeURIComponent(new URL(request.url, 'http://localhost').pathname);
            if (url === '/api/archives') {
                response.writeHead(200, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' });
                return response.end(JSON.stringify(await listArchives(data)));
            }
            if (url === '/published.pmtiles') return await sendFile(request, response, path.join(nodoCentral, 'public/tiles/v1/amg.pmtiles'));
            const [, first, ...rest] = url.split('/');
            const root = roots[first] ?? path.join(here, 'public');
            const target = path.join(root, roots[first] ? rest.join('/') : url === '/' ? 'index.html' : url);
            const real = await realpath(target);
            if (!real.startsWith(await realpath(root) + path.sep) || !(await stat(real)).isFile()) throw new Error('fuera de la raíz');
            return await sendFile(request, response, real);
        } catch {
            if (!response.headersSent) response.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' });
            return response.end('No encontrado');
        }
    });
};

if (process.argv[1] === fileURLToPath(import.meta.url)) {
    const [data = path.join(here, '../data'), port = '8090'] = process.argv.slice(2);
    // Sólo en este equipo.
    createServer(path.resolve(data)).listen(Number(port), '127.0.0.1', () => console.log(`Visualizador: http://localhost:${port}`));
}
