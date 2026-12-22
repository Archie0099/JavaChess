// Tiny web server for trying web/dist on this computer:   node web/serve.mjs [port]
import { createServer } from "node:http";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const dist = path.join(path.dirname(fileURLToPath(import.meta.url)), "dist");
const TYPES = { ".html": "text/html; charset=utf-8", ".js": "text/javascript", ".css": "text/css", ".svg": "image/svg+xml", ".wasm": "application/wasm", ".txt": "text/plain; charset=utf-8" };

/** refuse(name): tests use it to make a file fail to load */
export const serve = (port, refuse = () => false) => new Promise((done) => {
  const s = createServer((req, res) => {
    const name = path.basename(new URL(req.url, "http://x").pathname) || "index.html", file = path.join(dist, name);
    if (!fs.existsSync(file) || refuse(name)) { res.writeHead(404); return res.end(); }
    res.writeHead(200, { "Content-Type": TYPES[path.extname(name)] || "application/octet-stream", "Cache-Control": "no-store" });
    fs.createReadStream(file).pipe(res);
  }).listen(port, "127.0.0.1", () => done(s));
});

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const port = +process.argv[2] || 8080;
  await serve(port);
  console.log(`http://localhost:${port}/`);
}
