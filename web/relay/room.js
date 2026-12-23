// One online game: who sits where, the moves and the clocks. server.js handles
// the connections.
//
// The relay does not know the rules of chess: both browsers check every move
// themselves, with the same code as the desktop game. What it does guarantee is
// that only the two seated players can move, in turn, and that the clock is its own.

const LETTERS = "abcdefghjkmnpqrstuvwxyz23456789";                // no look-alikes
export const random = (n) => Array.from(crypto.getRandomValues(new Uint8Array(n)), (b) => LETTERS[b % LETTERS.length]).join("");

const KEEP_MS = 3 * 24 * 3600 * 1000;                             // forget a room 3 days after its last change,
const EMPTY_MS = 3600 * 1000;                                     // or after an hour if nobody took up the invitation
const SITES = [/^https:\/\/archie0099\.github\.io$/, /^http:\/\/(localhost|127\.0\.0\.1)(:\d+)?$/];
export const allowed = (origin) => SITES.some((s) => s.test(origin || ""));
export const isCode = (code) => typeof code === "string" && /^[a-z2-9]{8}$/.test(code);

/** Clean up what the page asked for. Times in seconds. */
export function settings(ask) {
  const n = (v, max) => (typeof v === "number" && v > 0 ? Math.round(Math.min(max, v)) * 1000 : 0);
  if (!ask || typeof ask !== "object") ask = {};
  return { seat: ask.color === "w" || ask.color === "b" ? ask.color : Math.random() < 0.5 ? "w" : "b", base: n(ask.base, 10800), inc: n(ask.inc, 180) };
}

const fresh = (base) => ({ moves: [], clock: [base, base], turnAt: 0, result: null, reason: "", offer: null, again: null });

export class Room {
  /**
   * @param host { conns(): [{ role, send(text), close(code, why) }], save(game) }
   * @param game what an earlier save() stored, or undefined
   */
  constructor(host, game) { this.host = host; this.g = game; }

  /** Set up the game. Returns the token that proves who sits in the first seat. */
  async create({ seat, base, inc }) {
    const token = random(24);
    this.g = { seats: { w: null, b: null }, base, inc, no: 1, ...fresh(base) };
    this.g.seats[seat] = token;
    await this.host.save(this.g);
    return token;
  }

  /** Somebody opened the link. The first stranger gets the free seat, later ones watch. */
  async join(token) {
    const { seats } = this.g;
    let role = token && token === seats.w ? "w" : token && token === seats.b ? "b" : null, mine = null;
    if (!role) {
      role = !seats.w ? "w" : !seats.b ? "b" : "watch";
      if (role !== "watch") {
        mine = seats[role] = random(24);
        await this.host.save(this.g);
      }
    }
    // a player who comes back replaces the old connection
    if (role !== "watch") for (const c of this.host.conns()) if (c.role === role) this.bye(c, 4001, "opened elsewhere");
    return { role, hello: JSON.stringify({ t: "seat", role, token: mine }) };
  }

  async message(conn, text) {
    const g = this.g, role = conn.role;
    if (!g || role === "watch" || typeof text !== "string" || text.length > 200) return;
    let m;
    try { m = JSON.parse(text); } catch { return; }
    if (!m || typeof m !== "object" || typeof m.t !== "string") return;
    const other = role === "w" ? "b" : "w", turn = g.moves.length % 2 ? "b" : "w";

    if (m.t === "again") {
      if (g.again !== other) g.again = role;
      else {                                                       // both want another game: swap colours
        g.seats = { w: g.seats.b, b: g.seats.w };
        g.no++;
        Object.assign(g, fresh(g.base));
        await this.host.save(g);
        for (const c of this.host.conns()) if (c.role !== "watch") this.bye(c, 4002, "colours swapped");
      }
      await this.host.save(g);
      return this.tell();
    }
    if (g.result || !g.seats.w || !g.seats.b) return;

    if (m.t === "move") {
      if (role !== turn || m.n !== g.moves.length || typeof m.m !== "string" || !/^[a-h][1-8][a-h][1-8][qrbn]?$/.test(m.m) || g.moves.length >= 1000) return this.tell(conn);
      if (!this.settle(true)) {
        g.moves.push(m.m);
        if (g.offer === other) g.offer = null;                     // playing on declines the draw
      }
    } else if (m.t === "resign") this.end(role === "w" ? "0-1" : "1-0", `${role === "w" ? "White" : "Black"} resigned`);
    else if (m.t === "draw") { if (g.offer === other) this.end("1/2-1/2", "By agreement"); else g.offer = role; }
    else if (m.t === "nodraw") { if (g.offer === other) g.offer = null; }
    else if (m.t === "flag") { if (!this.settle(false)) return this.tell(conn); }
    else return;
    await this.host.save(g);
    this.tell();
  }

  /** Closing a connection can take seconds, so the page is told in a message as well. */
  bye(conn, code, why) { conn.send(JSON.stringify({ t: "bye", code })); conn.close(code, why); }

  end(result, reason) { Object.assign(this.g, { result, reason, offer: null }); }

  /** Both players get a free first move; after that the side to move is on the clock. */
  running() { const g = this.g; return g.base > 0 && !g.result && g.moves.length >= 2; }

  /** When to call wake(): the moment the running clock hits zero, or when the room is old. */
  due() {
    const g = this.g;
    if (this.running()) return g.turnAt + g.clock[g.moves.length % 2] + 300;
    return Date.now() + (this.full() ? KEEP_MS : EMPTY_MS);
  }

  full() { return !!(this.g && this.g.seats.w && this.g.seats.b); }

  /** Returns true when the room is finished with and can be deleted. */
  async wake() {
    if (!this.g) return true;
    if (this.running()) {
      const over = this.settle(false);
      await this.host.save(this.g);
      if (over) this.tell();
      return false;
    }
    return this.host.conns().length === 0;
  }

  /** Charge the thinking time so far. True if it ran out, which ends the game. */
  settle(moved) {
    const g = this.g, now = Date.now(), us = g.moves.length % 2;
    if (this.running()) {
      const left = g.clock[us] - (now - g.turnAt);
      if (left <= 0) {
        g.clock[us] = 0;
        const bare = this.loneKing(us ^ 1);
        this.end(bare ? "1/2-1/2" : us ? "1-0" : "0-1", bare ? "Time ran out, but a lone king cannot win" : "On time");
        return true;
      }
      if (moved) g.clock[us] = left + g.inc;
    }
    if (moved) g.turnAt = now;
    return false;
  }

  /** Follow the captures: has this side (0 white, 1 black) only its king left? */
  loneKing(side) {
    const at = new Map();
    for (const [rank, s] of [["1", 0], ["2", 0], ["7", 1], ["8", 1]])
      for (const f of "abcdefgh") at.set(f + rank, { s, pawn: rank === "2" || rank === "7", king: f === "e" && (rank === "1" || rank === "8") });
    for (const m of this.g.moves) {
      const from = m.slice(0, 2), to = m.slice(2, 4), p = at.get(from);
      if (!p) return false;
      if (p.pawn && from[0] !== to[0] && !at.has(to)) at.delete(to[0] + from[1]);          // en passant
      if (p.king && from[0] === "e" && (to[0] === "g" || to[0] === "c")) {
        const rook = (to[0] === "g" ? "h" : "a") + from[1];
        at.set((to[0] === "g" ? "f" : "d") + from[1], at.get(rook));
        at.delete(rook);
      }
      at.delete(from);
      at.set(to, m.length > 4 ? { s: p.s } : p);
    }
    return [...at.values()].filter((p) => p && p.s === side).length === 1;
  }

  /** Send the state to one connection, or to everybody. `gone` = a connection that is just closing. */
  tell(only, gone) {
    const g = this.g;
    if (!g) return;
    const clock = [...g.clock], us = g.moves.length % 2, conns = this.host.conns().filter((c) => c !== gone);
    if (this.running()) clock[us] = Math.max(0, clock[us] - (Date.now() - g.turnAt));
    const text = JSON.stringify({
      t: "state", no: g.no, moves: g.moves, base: g.base, inc: g.inc, clock, running: this.running(), result: g.result, reason: g.reason,
      offer: g.offer, again: g.again, ready: this.full(),
      online: { w: conns.some((c) => c.role === "w"), b: conns.some((c) => c.role === "b") },
    });
    for (const c of only ? [only] : conns) c.send(text);
  }
}
