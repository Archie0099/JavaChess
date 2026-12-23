// Runs the online-play relay as an ordinary Node server, on any computer. The tests
// use this one; the public relay is cloudflare.js.
//   npm install && npm start          then point the page at its address
// Rooms live in memory: if the host restarts, games in progress are lost.
//
// Anyone on the internet can talk to this, with any program. So: nothing a
// client sends may throw past the handlers here, and everything has a limit.

import { createServer } from "node:http";
import { WebSocketServer } from "ws";
import { Room, allowed, isCode, random, settings } from "./room.js";

const MAX_ROOMS = 3000, MAX_SOCKETS = 3000, MAX_PER_ROOM = 30;
const NEW_PER_VISITOR = 40, WINDOW_MS = 10 * 60 * 1000;           // new games per address in ten minutes
const BURST = 25, PER_SECOND = 5;                                 // messages per connection
const MAX_BACKLOG = 128 * 1024;                                   // unread bytes before a connection is dropped

const rooms = new Map();                                          // code -> { room, conns, timer }
let created = new Map();                                          // visitor -> new games in this window
setInterval(() => { created = new Map(); }, WINDOW_MS).unref();

function drop(code) { clearTimeout(rooms.get(code)?.timer); rooms.delete(code); }

/** Room for one more? If not, the oldest invitation nobody accepted has to go. */
function makeSpace() {
  if (rooms.size < MAX_ROOMS) return true;
  for (const [code, e] of rooms) if (!e.room.full()) { for (const c of [...e.conns]) c.close(4004, "expired"); drop(code); return true; }
  return false;
}

function plan(code, entry) {
  clearTimeout(entry.timer);
  entry.timer = setTimeout(async () => {
    try {
      if (await entry.room.wake()) drop(code);
      else if (!entry.room.running()) plan(code, entry);
    } catch (e) { console.error("wake", e); drop(code); }
  }, Math.max(50, Math.min(2 ** 31 - 1, entry.room.due() - Date.now())));
}

function makeRoom() {
  const code = random(8), entry = { conns: new Set(), timer: null };
  entry.room = new Room({ conns: () => [...entry.conns], save: async () => plan(code, entry) });
  rooms.set(code, entry);
  return { code, entry };
}

const visitor = (req) => String(req.headers["cf-connecting-ip"] || String(req.headers["x-forwarded-for"] || "").split(",")[0].trim() || req.socket.remoteAddress);
const pathOf = (req) => String(req.url).split("?")[0];

async function answer(req, res) {
  const origin = req.headers.origin, path = pathOf(req);
  const reply = (status, body, headers = {}) => {
    res.writeHead(status, { Vary: "Origin", ...(allowed(origin) ? { "Access-Control-Allow-Origin": origin, "Access-Control-Allow-Headers": "Content-Type" } : {}), ...headers });
    res.end(body);
  };
  if (path === "/" || path === "/health") return reply(200, `JavaChess relay, ${rooms.size} rooms`);
  if (!allowed(origin)) return reply(403, "This relay only serves the JavaChess page.");
  if (req.method === "OPTIONS") return reply(204);
  if (path !== "/new" || req.method !== "POST") return reply(404, "Not found");
  let body = "";
  for await (const part of req) if ((body += part).length > 1000) return reply(413, "Too long");
  let ask = null;
  try { ask = JSON.parse(body); } catch { /* defaults */ }
  const who = visitor(req), count = (created.get(who) || 0) + 1;
  if (count > NEW_PER_VISITOR) return reply(429, "Too many new games, try again in a few minutes");
  if (!makeSpace()) return reply(503, "Too many games");
  created.set(who, count);
  const { code, entry } = makeRoom();
  const token = await entry.room.create(settings(ask));
  reply(200, JSON.stringify({ code, token }), { "Content-Type": "application/json" });
}

const http = createServer((req, res) => {
  answer(req, res).catch(() => { if (!res.headersSent) res.writeHead(400); res.end(); });      // e.g. the visitor hung up
});
http.requestTimeout = 10000;

const wss = new WebSocketServer({ noServer: true, maxPayload: 1024 });

async function connect(ws, code, token) {
  const entry = rooms.get(code);
  if (!entry) { ws.send('{"t":"gone"}'); return ws.close(4004, "no such game"); }
  if (entry.conns.size >= MAX_PER_ROOM) return ws.close(4008, "too many watchers");
  const conn = {
    role: null,
    send(t) { if (ws.readyState === 1) { if (ws.bufferedAmount > MAX_BACKLOG) ws.terminate(); else ws.send(t); } },
    close(c, why) { conn.role = null; entry.conns.delete(conn); ws.close(c, why); },            // from here on it has no say
  };
  let budget = BURST, last = Date.now();
  ws.on("message", (data) => {
    ws.alive = true;
    const now = Date.now();
    budget = Math.min(BURST, budget + ((now - last) / 1000) * PER_SECOND) - 1;
    last = now;
    if (budget < 0) return ws.terminate();
    const t = data.toString();
    if (t === "ping") conn.send("pong");
    else if (conn.role) entry.room.message(conn, t).catch((e) => { console.error("message", e); ws.terminate(); });
  });
  ws.on("close", () => { if (entry.conns.delete(conn)) entry.room.tell(); });
  const { role, hello } = await entry.room.join(token);
  if (ws.readyState !== 1) return;
  conn.role = role;
  entry.conns.add(conn);
  conn.send(hello);
  entry.room.tell();
}

http.on("upgrade", (req, socket, head) => {
  socket.on("error", () => socket.destroy());
  try {
    const code = pathOf(req).replace("/ws/", "");
    if (!allowed(req.headers.origin) || !isCode(code) || wss.clients.size >= MAX_SOCKETS) return socket.destroy();
    const token = new URLSearchParams(String(req.url).split("?")[1] || "").get("token") || "";
    wss.handleUpgrade(req, socket, head, (ws) => {
      ws.alive = true;
      ws.on("error", () => ws.terminate());
      ws.on("pong", () => { ws.alive = true; });
      connect(ws, code, token).catch((e) => { console.error("connect", e); ws.terminate(); });
    });
  } catch { socket.destroy(); }
});

// connections that died without saying goodbye
setInterval(() => { for (const ws of wss.clients) { if (!ws.alive) ws.terminate(); else { ws.alive = false; ws.ping(); } } }, 30000).unref();

process.on("unhandledRejection", (e) => console.error("unhandled", e));
const port = process.env.PORT || 8787;
http.listen(port, () => console.log(`relay listening on ${port}`));
