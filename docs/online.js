// The connection to a friend's game, through the relay (web/relay/relay.js).
// Address of the deployed relay (web/relay/cloudflare.js). Empty = online play is not offered.
const DEPLOYED = "https://javachess-relay.arcjindal09.workers.dev";
const local = /^(localhost|127\.0\.0\.1)$/.test(location.hostname);
export const RELAY = (local && new URLSearchParams(location.search).get("relay")) || DEPLOYED;

const seats = new Map();                                         // also in memory: storage can be blocked
const store = {
  get: (code) => { try { return seats.get(code) || localStorage.getItem(`javachess-seat-${code}`) || ""; } catch { return ""; } },
  set: (code, token) => { seats.set(code, token); try { localStorage.setItem(`javachess-seat-${code}`, token); } catch { /* private window: a reload would lose the seat */ } },
};

/** Create a room. Returns its code. */
export async function createRoom(color, [base, inc], [base2, inc2]) {
  const r = await fetch(`${RELAY}/new`, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ color, base, inc, base2, inc2 }) });
  if (!r.ok) throw new Error(`relay answered ${r.status}`);
  const { code, token } = await r.json();
  store.set(code, token);
  return code;
}

export class Room {
  /** on: { state(s), seat(role), link(up), gone(), elsewhere() } */
  constructor(code, on) {
    this.code = code;
    this.on = on;
    this.tries = 0;
    this.open();
  }

  open() {
    if (this.closed) return;
    clearTimeout(this.retry);
    const ws = (this.ws = new WebSocket(`${RELAY.replace(/^http/, "ws")}/ws/${this.code}?token=${store.get(this.code)}`));
    ws.onmessage = ({ data }) => {
      if (ws !== this.ws) return;
      this.asked = 0;
      if (data === "pong") return;
      const m = JSON.parse(data);
      if (m.t === "seat") { this.tries = 0; this.role = m.role; if (m.token) store.set(this.code, m.token); this.on.link(true); this.on.seat(m.role); }
      else if (m.t === "state") this.on.state(m);
      else if (m.t === "bye") { ws.onclose({ code: m.code }); ws.close(); }
      else if (m.t === "gone") { this.close(); this.on.gone(); }
    };
    ws.onclose = (e) => {
      if (ws !== this.ws || this.closed) return;
      clearInterval(this.beat);
      if (e.code === 4001) { this.closed = true; this.on.elsewhere(); return; }
      if (e.code === 4002) { this.open(); return; }              // colours swapped for a rematch
      this.on.link(false);
      this.retry = setTimeout(() => this.open(), Math.min(8000, 400 * 2 ** this.tries++));
    };
    clearInterval(this.beat);
    this.asked = 0;                                              // when the last unanswered "ping" went out
    this.beat = setInterval(() => {                              // notice a dead connection that never said goodbye
      if (this.asked && Date.now() - this.asked > 9000) { ws.onclose({ code: 0 }); try { ws.close(); } catch { /* already */ } }
      else if (ws.readyState === 1 && !this.asked) { this.asked = Date.now(); ws.send("ping"); }
    }, 10000);
  }

  send(m) {
    if (this.ws.readyState !== 1) return false;
    this.ws.send(JSON.stringify(m));
    return true;
  }

  close() { this.closed = true; clearInterval(this.beat); clearTimeout(this.retry); this.ws.close(); }
}
