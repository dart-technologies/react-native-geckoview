/**
 * Hermetic origin child process — see testServer.ts for why this exists.
 * Plain JS so the detached child needs no ts-node bootstrap.
 */
const http = require('http');

const HTML = (name) =>
    `<!doctype html><html><head><title>${name}</title></head><body>${name}</body></html>`;

http.createServer((req, res) => {
    process.stdout.write(`req ${req.url}\n`);
    const name = req.url === '/two' ? 'two' : 'one';
    res.writeHead(200, { 'content-type': 'text/html' });
    res.end(HTML(name));
// Bind on all interfaces: the emulator's 10.0.2.2 route NATs into the
// host's network stack, where a loopback-only listener is unreachable.
}).listen(8799, '0.0.0.0');
