// The relay for online games on Cloudflare Workers (free plan):
//   npx wrangler dev        try it on this computer
//   npx wrangler deploy     put it online
//
// Every room is a Durable Object. It sleeps while nobody plays and keeps its game
// in storage, so nothing has to be kept awake and nothing is lost on a restart.
// As in server.js: anyone can talk to this, so nothing a client sends may throw.

import { DurableObject } from "cloudflare:workers";
import { Room as Game, allowed, isCode, random, settings } from "./room.js";

const MAX_PER_ROOM = 30, NEW_PER_VISITOR = 40, WINDOW_MS = 10 * 60 * 1000;
const BURST = 25, PER_SECOND = 5;                                 // messages per connection

let created = new Map(), windowEnds = 0;                          // visitor -> new games in this window

async function answer(request, env) {
  const { pathname, searchParams } = new URL(request.url), origin = request.headers.get("Origin");
  const cors = { Vary: "Origin", ...(allowed(origin) ? { "Access-Control-Allow-Origin": origin, "Access-Control-Allow-Headers": "Content-Type" } : {}) };
  if (pathname === "/" || pathname === "/health") return new Response("JavaChess relay", { headers: cors });
  if (!allowed(origin)) return new Response("This relay only serves the JavaChess page.", { status: 403 });
  if (request.method === "OPTIONS") return new Response(null, { status: 204, headers: cors });
  const room = (code) => env.ROOMS.get(env.ROOMS.idFromName(code));

  if (pathname === "/new" && request.method === "POST") {
    if (Number(request.headers.get("Content-Length")) > 1000) return new Response("Too long", { status: 413, headers: cors });
    const ask = await request.json().catch(() => null);
    if (Date.now() > windowEnds) { created = new Map(); windowEnds = Date.now() + WINDOW_MS; }
    const who = request.headers.get("CF-Connecting-IP") || "?", count = (created.get(who) || 0) + 1;
    if (count > NEW_PER_VISITOR) return new Response("Too many new games, try again in a few minutes", { status: 429, headers: cors });
    created.set(who, count);
    const code = random(8);
    return Response.json({ code, token: await room(code).create(settings(ask)) }, { headers: cors });
  }
  const code = pathname.replace("/ws/", "");
  if (isCode(code) && request.headers.get("Upgrade") === "websocket") {
    return room(code).fetch(new Request(`https://room/?token=${encodeURIComponent(searchParams.get("token") || "")}`, request));
  }
  return new Response("Not found", { status: 404, headers: cors });
}

export default {
  fetch: (request, env) => answer(request, env).catch(() => new Response("Bad request", { status: 400 })),
};

/** Role and message allowance are stored on the socket itself, so they survive the room going to sleep. */
const wrap = (ws) => ({
  ws,
  role: ws.deserializeAttachment()?.role,
  send(t) { try { ws.send(t); } catch { /* closing */ } },
  close(c, why) { ws.serializeAttachment(null); try { ws.close(c, why); } catch { /* already */ } },     // from here on it has no say
});

export class Room extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.room = new Game({
      conns: () => ctx.getWebSockets().map(wrap).filter((c) => c.role),
      save: async (g) => { await ctx.storage.put("game", g); await ctx.storage.setAlarm(this.room.due()); },
    });
    ctx.blockConcurrencyWhile(async () => { this.room.load(await ctx.storage.get("game")); });
    ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair("ping", "pong"));      // answered without waking the room
  }

  create(ask) { return this.room.create(ask); }

  async fetch(request) {
    const [client, server] = Object.values(new WebSocketPair());
    if (!this.room.g || this.ctx.getWebSockets().length >= MAX_PER_ROOM) {
      server.accept();
      if (!this.room.g) server.send('{"t":"gone"}');
      server.close(4004, "no such game");
    } else {
      const { role, hello } = await this.room.join(new URL(request.url).searchParams.get("token"));
      this.ctx.acceptWebSocket(server);
      server.serializeAttachment({ role, left: BURST, at: Date.now() });
      server.send(hello);
      this.room.tell();
    }
    return new Response(null, { status: 101, webSocket: client });
  }

  async webSocketMessage(ws, text) {
    const now = Date.now(), a = ws.deserializeAttachment();
    if (!a) return;
    const left = Math.min(BURST, a.left + ((now - a.at) / 1000) * PER_SECOND) - 1;
    ws.serializeAttachment({ role: a.role, left, at: now });
    const conn = wrap(ws);
    if (left < 0) { conn.close(4008, "too many messages"); this.room.tell(); return; }
    try { await this.room.message(conn, text); } catch (e) { console.error(e); conn.close(1011, "error"); }
  }

  webSocketClose(ws, code) { this.left(ws); try { ws.close(code === 1005 || code === 1006 ? 1000 : code); } catch { /* already */ } }
  webSocketError(ws) { this.left(ws); }
  left(ws) { const had = ws.deserializeAttachment(); ws.serializeAttachment(null); if (had) this.room.tell(); }

  async alarm() {
    if (await this.room.wake()) { await this.ctx.storage.deleteAll(); this.room.g = undefined; }
    else if (!this.room.running()) await this.ctx.storage.setAlarm(this.room.due());
  }
}
