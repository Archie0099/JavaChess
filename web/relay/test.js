// Attacks a running copy of the relay the way a bored stranger would:   npm test
// By default it starts server.js. For the Cloudflare version, start "npx wrangler dev"
// first and give its port:   npm test -- 8787
import { spawn } from "node:child_process";
import net from "node:net";
import { WebSocket } from "ws";

const other = Number(process.argv[2]) || 0;                       // an already running relay
const PORT = other || 8799, URL_ = `http://127.0.0.1:${PORT}`, Origin = "http://localhost:1";
const server = other ? null : spawn(process.execPath, ["server.js"], { env: { ...process.env, PORT }, stdio: ["ignore", "pipe", "inherit"] });
if (server) await new Promise((r) => server.stdout.once("data", r));
let fails = 0, dead = false;
server?.on("exit", () => { dead = true; });
const check = (ok, what) => { console.log(`${ok ? "  ok    " : "  FAIL  "}${what}`); if (!ok) fails++; };
const wait = (ms) => new Promise((r) => setTimeout(r, ms));
const alive = async () => !dead && (await fetch(`${URL_}/health`).then((r) => r.ok, () => false));
const post = (body, ip = "1.1.1.1") => fetch(`${URL_}/new`, { method: "POST", headers: { Origin, "X-Forwarded-For": ip }, body });
const raw = (text) => new Promise((done) => { const s = net.connect(PORT, "127.0.0.1", () => { s.write(text); setTimeout(() => { s.destroy(); done(); }, 80); }); s.on("error", () => done()); });

function player(code, token = "") {
  const ws = new WebSocket(`ws://127.0.0.1:${PORT}/ws/${code}?token=${token}`, { headers: { Origin } });
  const p = { ws, state: null, closed: 0, send: (m) => { if (ws.readyState === 1) ws.send(typeof m === "string" ? m : JSON.stringify(m)); } };
  ws.on("message", (d) => { const m = d.toString(); if (m === "pong") return; const j = JSON.parse(m); if (j.t === "seat") { p.role = j.role; p.token = j.token || token; } else if (j.t === "state") p.state = j; else if (j.t === "gone") p.gone = true; });
  ws.on("close", (c) => { p.closed = c || 1; });
  ws.on("error", () => {});
  p.until = async (f) => { for (let i = 0; i < 100; i++) { if (f(p)) return true; await wait(20); } return false; };
  return p;
}
async function pair(base = 0, more = {}) {
  const { code, token } = await (await post(JSON.stringify({ color: "w", base, inc: 0, ...more }), String(Math.random()))).json();
  const w = player(code, token);
  await w.until((p) => p.state);
  const b = player(code);
  await b.until((p) => p.state?.ready);
  await w.until((p) => p.state?.ready);
  return { code, token, w, b };
}
const move = async (p, q, n, m) => { p.send({ t: "move", n, m }); return q.until((x) => x.state.moves.length === n + 1); };

try {
  {
    const { Room } = await import("./room.js"), saved = [];
    const old = new Room({ conns: () => [], save: async (g) => { saved.push(g); } }, { seats: { w: "a", b: "b" }, base: 300000, inc: 2000, no: 1, moves: ["e2e4", "e7e5"], clock: [300000, 300000], turnAt: Date.now() - 1000, result: null, reason: "", offer: null, again: null });
    await old.message({ role: "w", send() {}, close() {} }, '{"t":"move","n":2,"m":"g1f3"}');
    check(old.g.moves.length === 3 && old.g.clock[0] > 300500 && old.g.clock[0] <= 301000, "games stored by the previous version carry on");
  }
  await raw("GET // HTTP/1.1\r\nHost: x\r\n\r\n");
  await raw("GET //[ HTTP/1.1\r\nHost: x\r\nOrigin: http://localhost:1\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: x\r\nSec-WebSocket-Version: 13\r\n\r\n");
  await raw("POST /new HTTP/1.1\r\nHost: x\r\nOrigin: http://localhost:1\r\nContent-Length: 500\r\n\r\n{");
  for (const b of ['{"base":{"toString":0,"valueOf":0}}', "null", "7", "[]", '"x"', "{", ""]) await post(b);
  const lost = new WebSocket(`ws://127.0.0.1:${PORT}/ws/abcdefgh`, { headers: { Origin } });
  lost.on("error", () => {});
  lost.on("open", () => lost._socket.write(Buffer.from([0xff, 0xff, 0xff, 0xff])));
  await wait(200);
  check(await alive(), "odd requests, aborted uploads and broken frames do not crash it");
  check((await fetch(`${URL_}/new`, { method: "POST", headers: { Origin: "https://evil.example" } })).status === 403, "other websites are turned away");

  let { code, token, w, b } = await pair();
  for (const m of [{ t: "move", n: 0, m: { toString: 0, valueOf: 0 } }, { t: "move", n: 0, m: ["e2e4"] }, { t: {} }, "null", "7", "[]", "x".repeat(500), { t: "move", n: 0, m: "e2e9" }]) w.send(m);
  await wait(150);
  check((await alive()) && w.state.moves.length === 0, "nonsense moves are ignored");
  b.send({ t: "move", n: 0, m: "e2e4" });
  await wait(80);
  check(w.state.moves.length === 0, "Black cannot make White's move");
  check(await move(w, b, 0, "e2e4"), "White can");
  const spy = player(code);
  await spy.until((p) => p.state);
  spy.send({ t: "resign" });
  await wait(80);
  check(spy.role === "watch" && !w.state.result && !JSON.stringify(spy.state).includes(token), "a third visitor only watches and learns no secrets");

  // rematch: the old White connection ignores the goodbye and tries to keep playing
  b.send({ t: "resign" });
  await w.until((p) => p.state.result);
  const old = w.ws;
  old.close = () => {};
  old._receiver.removeAllListeners("conclude");
  w.send({ t: "again" }); b.send({ t: "again" });
  await wait(150);
  const b2 = player(code, b.token);                               // now White
  await b2.until((p) => p.state?.no === 2);
  old.send(JSON.stringify({ t: "move", n: 0, m: "a2a3" })); old.send(JSON.stringify({ t: "resign" }));
  await wait(200);
  check(b2.role === "w" && b2.state.moves.length === 0 && !b2.state.result, "after a rematch the old connection has no say");

  ({ w, b } = await pair(1));
  await move(w, b, 0, "e2e4"); await move(b, w, 1, "e7e5");
  check(await b.until((p) => p.state.result === "0-1"), "the clock ends the game by itself");
  ({ w, b } = await pair(300));
  await move(w, b, 0, "e2e4"); await move(b, w, 1, "e7e5");
  b.send({ t: "flag" });
  await wait(80);
  check(!b.state.result, "nobody can claim time that has not run out");

  {
    const { code: c, w: x, b: y } = await pair(600, { inc: 5, base2: 60, inc2: 1 });
    check(x.state.clock.join() === "600000,60000" && y.state.clock.join() === "600000,60000", "each side can have its own time");
    await move(x, y, 0, "e2e4"); await move(y, x, 1, "e7e5"); await move(x, y, 2, "g1f3"); await move(y, x, 3, "b8c6");
    check(x.state.clock[0] > 604000 && x.state.clock[0] <= 605000 && x.state.clock[1] > 60000 && x.state.clock[1] <= 61000, "and its own seconds per move");
    x.send({ t: "again" }); y.send({ t: "again" });
    await x.until((p) => p.closed);
    const y2 = player(c, y.token), x2 = player(c, x.token);
    await x2.until((p) => p.state?.no === 2 && p.state.online.w);
    check(x2.role === "b" && x2.state.clock.join() === "60000,600000", "in a rematch the time stays with the player, not the colour");
    y2.ws.terminate(); x2.ws.terminate();
    const odd = await pair(600, { base2: 0 });
    check(odd.w.state.clock.join() === "0,0", "a clock for one side only is not possible");
  }
  for (let i = 0; i < 200; i++) w.send({ t: "move" });
  check(await b.until((p) => !p.state.online.w) && (await alive()), "a flood of messages gets the sender thrown out");
  let last = 0;
  for (let i = 0; i < 45; i++) last = (await post("{}", "9.9.9.9")).status;
  check(last === 429 && (other || (await post("{}", "8.8.8.8")).status === 200), "one visitor cannot use up all the games");
  if (!other) for (let k = 0; k < 82; k++) await Promise.all(Array.from({ length: 40 }, () => post("{}", `10.0.0.${k}`)));
  if (!other) check((await post("{}", "7.7.7.7")).status === 200 && (await alive()), "when full, the oldest unanswered invitation makes room");
  check(b.ws.readyState === 1 && !b.closed, "and games in progress are kept");
} catch (e) { check(false, `test stopped: ${e.stack}`); }
console.log(fails ? `${fails} FAILURES (relay)` : "ALL RELAY TESTS PASSED");
server?.kill();
process.exit(fails ? 1 : 0);
