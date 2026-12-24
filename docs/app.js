// The game screen. All chess knowledge comes from the compiled Java code: `rules`
// (instant, on this page) and `engine` (thinking, in a background worker).
import { asset, loadChess, text } from "./loader.js?v=8da92527ac";
import { Board, alg, pieceImage, sq } from "./board.js?v=8da92527ac";
import { RELAY, Room, createRoom } from "./online.js?v=8da92527ac";

const $ = (id) => document.getElementById(id);
const LEVELS = ["Beginner", "Casual", "Club player", "Expert", "Master", "Maximum"];
const TIMES = [["No clock", 0, 0], ["3 + 2", 180, 2], ["5 + 0", 300, 0], ["10 + 5", 600, 5], ["15 + 10", 900, 10]];
const THEMES = [["Walnut", "#f0d9b5", "#b58863"], ["Forest", "#ebecd0", "#739552"], ["Ocean", "#dee3e6", "#7d9db5"], ["Slate", "#c9ccd1", "#6e7681"], ["Rose", "#f3e3e3", "#b97a83"]];
const START = "rnbqkbnrpppppppp" + ".".repeat(32) + "PPPPPPPPRNBQKBNR";

const store = {
  get(k, d) { try { return JSON.parse(localStorage.getItem(`javachess-${k}`)) ?? d; } catch { return d; } },
  set(k, v) { try { localStorage.setItem(`javachess-${k}`, JSON.stringify(v)); } catch { /* private window */ } },
};
const prefs = Object.assign({ where: "offline", who: "computer", level: "2", colour: "w", time: "0", custom: null, theme: 0, sound: true }, store.get("prefs", {}));
// choices saved by an earlier version: one list for all opponents, and minutes with a fraction
if (prefs.who === "online" || prefs.who === "here") Object.assign(prefs, { where: prefs.who === "online" ? "online" : "offline", who: prefs.who === "here" ? "board" : "computer" });
else if (/^[0-5]$/.test(prefs.who)) Object.assign(prefs, { level: prefs.who, who: "computer" });
const savePrefs = () => store.set("prefs", prefs);

// ---- state -------------------------------------------------------------------

let rules = null;
let room = null;
let net = null;                       // the relay's last word on an online game
const G = {                           // the game on screen
  mode: "friends",                    // versus (engine), friends (one device), explore, online
  fen: "", moves: [], shown: 0, me: "w", level: 2, names: { w: "White", b: "Black" },
  result: null, reason: "", known: null,
  tc: null,                           // time control in seconds: { w: [base, increment], b: [base, increment] }, or null
  clock: null, clockAt: 0,
};
let g = { boards: [START], san: [], names: [null], checks: [-1], legal: "", white: true, result: "", fen: "" };
let offered = null;                   // the saved game of an earlier visit, until it is continued or replaced
let thinking = false, analysing = false, reviewing = false, review = null, live = null, asking = null;

const total = () => G.moves.length;
const atEnd = () => G.shown === total();
const side = (ply) => (ply + (g.blackFirst ? 1 : 0)) % 2 ? "b" : "w";
const other = (c) => (c === "w" ? "b" : "w");

/** Ask the rules about the game as it stands, looking at half-move `shown`. */
function refreshGame() {
  if (!rules) return;
  const r = JSON.parse(rules.game(G.fen, G.moves.join(" "), G.shown));
  if (r.error) throw new Error(r.error);
  r.blackFirst = G.fen.split(" ")[1] === "b";
  r.number = +(G.fen.split(" ")[5] || 1);
  g = r;
}

// ---- engine ------------------------------------------------------------------

class Cancelled extends Error {}

const engine = {
  worker: null, job: null, id: 0,
  start() {
    this.worker = new Worker(asset("engine.js"), { type: "module" });
    this.worker.onmessage = ({ data }) => {
      const j = this.job;
      if (data.dead) return this.broken();
      if (data.ready) { if (!data.fast) $("setupnote").textContent = "The fast engine could not be used here, so the levels play weaker."; return; }
      if (data.progress !== undefined) { j?.progress?.(data.progress); return; }
      if (!j || data.id !== j.id) return;                       // answer to a cancelled question
      this.job = null;
      if (data.error) j.reject(new Error(data.error)); else j.resolve(data.result);
    };
    this.worker.onerror = (e) => { e.preventDefault?.(); this.broken(); };
  },
  /** The worker is of no use (its files did not load). The next question starts a new one. */
  broken() {
    const j = this.job;
    this.job = null;
    this.worker?.terminate();
    this.worker = null;
    j?.reject(new Error("The engine could not be loaded. Check your connection."));
  },
  ask(cmd, args, progress) {
    this.cancel();
    if (!this.worker) this.start();
    return new Promise((resolve, reject) => {
      this.job = { id: ++this.id, cmd, resolve, reject, progress };
      this.worker.postMessage({ id: this.id, cmd: cmd === "hint" ? "analyse" : cmd, args });
    });
  },
  cancel() {
    const j = this.job;
    if (!j) return;
    this.job = null;
    j.reject(new Cancelled());
    // analysis works in short slices and frees up by itself; anything longer is cut off
    if (j.cmd !== "analyse") { this.worker.terminate(); this.worker = null; this.start(); }
  },
};

function stopEngine() {
  thinking = reviewing = false;
  asking = null;
  clearTimeout(analyseSoon);
  engine.cancel();
}

const ignoreCancel = (e) => { if (!(e instanceof Cancelled)) { console.error(e); say(e.message); $("detail").textContent = e.message; } };

// ---- sound and announcements -----------------------------------------------------

let audio = null;
function sound(kind) {
  if (!prefs.sound) return;
  try {
    audio ??= new AudioContext();
    if (audio.state === "suspended") audio.resume();
    let t = audio.currentTime;
    for (const [f, d, v] of { move: [[190, 0.06, 0.5]], capture: [[130, 0.05, 0.7], [260, 0.05, 0.4]], check: [[520, 0.06, 0.25], [700, 0.09, 0.25]], end: [[392, 0.13, 0.3], [523, 0.13, 0.3], [659, 0.25, 0.3]] }[kind]) {
      const o = audio.createOscillator(), a = audio.createGain();
      o.frequency.value = f;
      a.gain.setValueAtTime(0.0001, t);
      a.gain.exponentialRampToValueAtTime(v, t + 0.005);
      a.gain.exponentialRampToValueAtTime(0.0001, t + d);
      o.connect(a).connect(audio.destination);
      o.start(t);
      o.stop(t + d);
      t += d;
    }
  } catch { /* no sound here */ }
}
const say = (s) => { $("live").textContent = s; };

// ---- playing -----------------------------------------------------------------

const board = new Board($("board"), {
  canPick: (s) => !$("panel").hidden && !reviewing && !!rules && ((myTurn() && isMine(g.boards[G.shown][s])) || (canPremove() && ownPiece(s))),
  targets: (s) => canPremove() ? premoveTargets(s) : [...new Set(g.legal.split(" ").filter((m) => m.startsWith(alg(s))).map((m) => sq(m.slice(2, 4))))],
  promotes: (f, t) => myTurn() && g.legal.includes(alg(f) + alg(t) + "q"),
  play: (f, t, p) => {
    if (canPremove()) { setPremove([f, t]); say(`Premove ${alg(f)} ${alg(t)}`); return; }
    const m = alg(f) + alg(t) + p; if (myTurn() && g.legal.split(" ").includes(m)) play(m);
  },
  elsewhere: () => {
    if (premove) return setPremove(null); if (G.mode !== "explore" && !G.result && !atEnd()) goTo(total()); },
  say,
});

const isMine = (p) => p !== "." && (p < "a") === g.white;
function myTurn() {
  if (G.result) return false;
  if (G.mode === "explore") return true;
  if (!atEnd()) return false;
  const turn = side(total());
  if (G.mode === "versus") return turn === G.me;
  if (G.mode === "online") return !!net?.ready && !net.elsewhere && turn === G.me && !net.pending;
  return true;
}

// ---- premoves: a move made during the other side's turn, played the moment it is ours ----

let premove = null;                   // [from, to]

function canPremove() {
  if (G.result || !atEnd() || side(total()) === G.me) return false;
  return G.mode === "versus" || (G.mode === "online" && !!net?.ready && !net.elsewhere && G.me !== "watch");
}
const ownPiece = (s) => { const p = g.boards[G.shown][s]; return p !== "." && (p < "a") === (G.me === "w"); };

function setPremove(pair) {
  premove = pair;
  board.setPremove(pair);
  render();
}

/** Everywhere this piece could possibly go, whatever the other side does next. */
function premoveTargets(s) {
  const b = g.boards[G.shown], kind = b[s].toLowerCase(), white = b[s] < "a", c = s & 7, r = s >> 3, out = [];
  const add = (dc, dr, far = 1) => { for (let i = 1; i <= far; i++) { const x = c + dc * i, y = r + dr * i; if (x < 0 || x > 7 || y < 0 || y > 7) break; out.push(y * 8 + x); } };
  const straight = [[1, 0], [-1, 0], [0, 1], [0, -1]], slant = [[1, 1], [1, -1], [-1, 1], [-1, -1]];
  if (kind === "p") { const d = white ? -1 : 1; add(0, d, r === (white ? 6 : 1) ? 2 : 1); add(1, d); add(-1, d); }
  if (kind === "n") for (const [x, y] of [[1, 2], [2, 1]]) for (const [i, j] of slant) add(x * i, y * j);
  if ("brq".includes(kind)) for (const [x, y] of [...(kind !== "b" ? straight : []), ...(kind !== "r" ? slant : [])]) add(x, y, 7);
  if (kind === "k") {
    for (const [x, y] of [...straight, ...slant]) add(x, y);
    const home = white ? 60 : 4, rook = white ? "R" : "r";
    if (s === home && b[home + 3] === rook) out.push(home + 2);
    if (s === home && b[home - 4] === rook) out.push(home - 2);
  }
  return out;
}

/** Our turn has come: play the waiting move if it is possible now (a pawn becomes a queen). */
function runPremove() {
  if (!premove || !myTurn()) return;
  const m = alg(premove[0]) + alg(premove[1]), legal = g.legal.split(" ");
  setPremove(null);
  const real = legal.includes(m) ? m : legal.includes(`${m}q`) ? `${m}q` : null;
  if (real) play(real);
}

function play(move) {
  const same = G.moves[G.shown] === move, capture = g.boards[G.shown][sq(move.slice(2, 4))] !== ".";
  const us = side(G.shown);
  stopEngine();
  if (G.mode !== "online") { settleClock(); if (G.result) return; }
  if (!same) { G.moves.length = G.shown; G.moves.push(move); review = null; G.known = null; }
  if (G.clock && G.mode !== "online" && G.moves.length > 2) G.clock[us] += G.tc[us][1] * 1000;
  G.shown++;
  if (G.mode === "online") { net.pending = { n: G.shown - 1, m: move }; room.send({ t: "move", ...net.pending }); }      // if this gets lost, onState sends it again
  show(true);
  announce(capture);
  next();
}

function announce(capture) {
  const s = g.san[G.shown - 1];
  sound(/[+#]/.test(s) ? "check" : capture || s.includes("x") ? "capture" : "move");
  say(`${side(G.shown - 1) === "w" ? "White" : "Black"}: ${s}`);
}

/** After a move: end the game, or let the engine answer. */
function next() {
  if (G.mode === "online") return;                               // decided in onState, when the relay has the move
  if (g.result && atEnd() && !G.result && G.mode !== "explore") return finish(g.result, g.reason);
  if (G.mode === "versus" && !G.result && atEnd()) { if (side(total()) !== G.me) think(); else runPremove(); }
}

function finish(result, reason) {
  if (G.result) return;
  stopEngine();
  setPremove(null);
  analysing = false;
  live = null;
  Object.assign(G, { result, reason });
  if (G.clock) settleClock();
  sound("end");
  show(false);
  say(`${$("headline").textContent}. ${reason}`);
}

async function think() {
  thinking = true;
  render();
  const left = G.clock ? G.clock[other(G.me)] : 0;
  const cap = left ? Math.max(30, Math.round(left / 25 + G.tc[other(G.me)][1] * 700)) : 0, t0 = performance.now();
  try {
    const m = await engine.ask("move", [G.fen, G.moves.join(" "), G.level, cap]);
    const rest = Math.min(350, cap || 350) - (performance.now() - t0);
    const ticket = (asking = {});
    if (rest > 0) await new Promise((r) => setTimeout(r, rest));      // instant replies feel wrong
    if (asking !== ticket) return;
    thinking = false;
    if (!atEnd()) { G.shown = total(); refreshGame(); }
    if (m) play(m);
  } catch (e) {
    if (e instanceof Cancelled) return;
    thinking = false;
    render();
    ignoreCancel(e);
    const n = total();
    setTimeout(() => { if (G.mode === "versus" && !G.result && !thinking && total() === n && side(n) !== G.me) think(); }, 4000);
  }
}

/** tc: time control as in G.tc */
function newGame({ mode, level = 2, me = "w", tc = null }) {
  offered = null;
  setPremove(null);
  stopEngine();
  leaveRoom();
  const bot = `JavaChess ${LEVELS[level]}`;
  Object.assign(G, {
    mode, level, me, fen: "", moves: [], shown: 0, result: null, reason: "", known: null, tc,
    clock: tc ? { w: tc.w[0] * 1000, b: tc.b[0] * 1000 } : null, clockAt: performance.now(),
    names: mode === "versus" ? { [me]: "You", [other(me)]: bot } : { w: "White", b: "Black" },
  });
  analysing = false; review = null; live = null;
  board.flip(mode === "versus" && me === "b");
  panel(true);
  show(false);
  if (mode === "versus") next();
}

function explore(at = G.shown) {
  setPremove(null);
  stopEngine();
  if (G.mode === "online") leaveRoom();
  Object.assign(G, { mode: "explore", known: G.result || G.known, result: null, reason: "", clock: null, shown: at });
  analysing = true;
  panel(true);
  show(false);
}

/** Leaving an unfinished online game needs a clear yes. */
const mayLeave = () => G.mode !== "online" || !room || !!G.result || !net?.ready || G.me === "watch" || confirm("Leave your online game? Your friend will be left waiting.");

/** Lost on time: taking a move back would only lose again at once. */
const flagged = () => !!G.clock && Math.min(G.clock.w, G.clock.b) <= 0;

function takeBack() {
  if (G.mode === "explore" || G.mode === "online" || reviewing || !total()) return;
  if (G.mode === "versus" && G.me === "b" && total() <= 1) return;     // only the engine has moved
  settleClock();                                                      // the time already used stays used
  if (flagged()) return;
  stopEngine();
  Object.assign(G, { result: null, reason: "", known: null });
  review = null; analysing = false; live = null;
  setPremove(null);
  G.moves.pop();
  if (G.mode === "versus" && side(total()) !== G.me) G.moves.pop();
  G.shown = total();
  show(true);
  next();
}

function goTo(ply) {
  ply = Math.max(0, Math.min(total(), ply));
  if (ply === G.shown || reviewing) return;
  const step = Math.abs(ply - G.shown) === 1;
  if (engine.job?.cmd === "hint") engine.cancel();
  if (premove) setPremove(null);
  G.shown = ply;
  show(step);
}

// ---- clock ---------------------------------------------------------------------

function settleClock() {
  if (!G.clock) return;
  const now = performance.now(), used = now - G.clockAt;
  G.clockAt = now;
  const going = G.mode === "online" ? net?.running && !g.result : total() >= 2;
  if (G.result || !going) return;
  const us = side(total());
  G.clock[us] -= used;
  if (G.clock[us] > 0) return;
  G.clock[us] = 0;
  if (G.mode === "online") { if (!net.flagged) { net.flagged = true; room.send({ t: "flag" }); } return; }
  const end = JSON.parse(rules.game(G.fen, G.moves.join(" "), total()));
  const bare = us === "w" ? end.bareBlack : end.bareWhite;
  finish(bare ? "1/2-1/2" : us === "w" ? "0-1" : "1-0", bare ? "Time ran out, but a lone king cannot win" : "On time");
}
setInterval(() => { if (G.clock && !G.result) { settleClock(); clocks(); } }, 100);

const clockText = (ms) => {
  const s = Math.floor(Math.max(0, ms) / 1000), two = (n) => String(n).padStart(2, "0");
  if (ms < 20000) return `0:${two(s)}.${Math.floor((Math.max(0, ms) % 1000) / 100)}`;
  return s >= 3600 ? `${Math.floor(s / 3600)}:${two(Math.floor(s / 60) % 60)}:${two(s % 60)}` : `${Math.floor(s / 60)}:${two(s % 60)}`;
};

// ---- hint, analysis, review ---------------------------------------------------------

async function hint() {
  if (G.mode !== "versus" || thinking || !myTurn()) return;
  try {
    const a = JSON.parse(await engine.ask("hint", [G.fen, G.moves.join(" "), 700, 1]));
    if (a.lines[0]) { const m = a.lines[0].move; board.setArrows([[sq(m.slice(0, 2)), sq(m.slice(2, 4)), "best"]]); say(`Hint: ${a.lines[0].text}`); }
  } catch (e) { ignoreCancel(e); }
}

let analyseSoon = 0;
const fair = () => G.mode === "explore" || G.mode === "friends" || !!G.result;      // no engine help during a real game

async function analyse() {
  const ply = G.shown, moves = G.moves.slice(0, ply).join(" "), fen = G.fen;
  if (g.legal === "") { live = { cp: g.result === "1/2-1/2" ? 0 : g.result === "1-0" ? 10000 : -10000, text: g.result === "1/2-1/2" ? "0.0" : "#", lines: [] }; render(); return; }
  let slice = 200, deepest = 0, spent = 0;
  try {
    while (analysing && G.shown === ply && spent < 60000) {      // a minute per position is plenty, and spares the battery
      const a = JSON.parse(await engine.ask("analyse", [fen, moves, slice, 3]));
      if (!analysing || G.shown !== ply || G.moves.slice(0, ply).join(" ") !== moves) return;
      spent += slice;
      slice = Math.min(1000, slice * 1.5);
      if (!a.lines.length || a.lines[0].depth < deepest) continue;
      deepest = a.lines[0].depth;
      const best = a.lines[0];
      live = { cp: best.cp, text: best.mate ? `#${Math.abs(best.mate)}` : barText(best.cp), lines: a.lines };
      board.setArrows(deepest >= 8 ? [[sq(best.move.slice(0, 2)), sq(best.move.slice(2, 4)), "best"]] : []);
      render();
    }
  } catch (e) { ignoreCancel(e); }
}

function toggleAnalysis() {
  if (!fair() || reviewing) return;
  analysing = !analysing;
  if (!analysing) { stopEngine(); live = null; }
  show(false);
}

async function startReview() {
  if (!total() || reviewing) return;
  stopEngine();
  analysing = false; live = null; reviewing = true;
  board.setArrows([]);
  render();
  try {
    const r = JSON.parse(await engine.ask("review", [G.fen, G.moves.join(" "), 60000], (p) => { $("detail").textContent = `${Math.round(p * 100)}% done`; }));
    if (r.error) throw new Error(r.error);
    review = r;
    reviewing = false;
    if (atEnd()) G.shown = Math.min(1, total());
    show(false);
  } catch (e) { reviewing = false; ignoreCancel(e); render(); }
}

const barText = (cp) => (Math.abs(cp) >= 10000 ? "#" : Math.abs(cp) >= 1000 ? String(Math.round(Math.abs(cp) / 100)) : (Math.abs(cp) / 100).toFixed(1));
const chance = (cp) => 100 / (1 + Math.exp(-0.00368208 * Math.max(-1500, Math.min(1500, cp))));

// ---- showing things --------------------------------------------------------------

/** The position on the board changed. */
function show(animate) {
  if (engine.job?.cmd === "analyse" || engine.job?.cmd === "hint") engine.cancel();
  refreshGame();
  const m = G.shown ? G.moves[G.shown - 1] : null;
  board.show(g.boards[G.shown], { last: m && [sq(m.slice(0, 2)), sq(m.slice(2, 4))], check: g.checks[G.shown], animate, keep: G.mode === "versus" || G.mode === "online" });
  const j = review && G.shown ? review.moves[G.shown - 1] : null;
  board.setBadge(m ? sq(m.slice(2, 4)) : 0, j?.mark, j?.grade);
  board.setArrows(j?.mark && j.best ? [[j.from, j.to, "best"]] : []);
  clearTimeout(analyseSoon);
  if (analysing) { live = null; analyseSoon = setTimeout(analyse, 120); }
  render();
  save();
}

function render() {
  const over = !!G.result, versus = G.mode === "versus", online = G.mode === "online", waiting = online && !net?.ready;
  players();
  clocks();
  moveList();

  $("opening").textContent = g.names[G.shown] || "";
  let h, d = "";
  if (reviewing) { h = "Reviewing the game..."; d = "0% done"; }
  else if (review) {
    h = `Accuracy: White ${review.accuracy[0]}%, Black ${review.accuracy[1]}%`;
    const j = G.shown ? review.moves[G.shown - 1] : null;
    d = j ? `${g.san[G.shown - 1]}: ${j.label.toLowerCase()}${j.mark && j.best ? `. Best was ${j.best}` : ""}` : "Tap a move, or use the arrow keys";
  } else if (over) {
    const mine = versus || (online && G.me !== "watch");
    h = G.result === "*" ? "Game stopped" : G.result === "1/2-1/2" ? "Draw" : mine ? ((G.result === "1-0") === (G.me === "w") ? "You won!" : "You lost") : G.result === "1-0" ? "White won" : "Black won";
    d = G.reason;
    if (online && net?.again && G.me !== "watch") d += net.again === G.me ? ". Rematch offered" : ". Your friend wants a rematch";
  } else if (online && net?.elsewhere) { h = "Open somewhere else"; d = "This game is open in another tab or device. Reload to continue here."; }
  else if (waiting) { h = G.me === "watch" ? "Waiting for the players" : "Waiting for your friend..."; d = "The game starts when they open the link."; }
  else if (thinking) h = "Thinking...";
  else if (G.mode === "explore") { h = "Analysis board"; d = "Move the pieces of either side"; }
  else if (versus) h = "Your move";
  else if (online && G.me !== "watch") {
    h = side(total()) === G.me ? "Your move" : "Your friend's move";
    if (net.offer) d = net.offer === G.me ? "You offered a draw" : "Your friend offers a draw";
    if (net.down) d = "Connection lost, trying again...";
  } else h = side(total()) === "w" ? "White to move" : "Black to move";
  if (premove) d = "Premove set. Tap an empty square to cancel it.";
  if (!rules) { h = "Loading..."; d = ""; }
  $("headline").textContent = h;
  if (!reviewing || !$("detail").textContent.endsWith("done")) $("detail").textContent = d;

  const vis = (id, on) => { $(id).hidden = !on; };
  vis("invite", waiting && G.me !== "watch");
  vis("offer", online && !over && net?.offer && net.offer !== G.me && G.me !== "watch");
  vis("review", !review && total() > 0);
  vis("explore", over);
  vis("again", over && !(online && (G.me === "watch" || net?.elsewhere)));
  vis("endrow", !reviewing && (over || (G.mode === "explore" && total() > 0 && !review)));
  vis("takeback", versus || G.mode === "friends");
  vis("hint", versus && !over);
  vis("analyse", fair() && !(online && !over));
  const seated = online && !waiting && G.me !== "watch" && !net?.elsewhere;
  vis("draw", seated && !over);
  vis("resign", (versus || seated) && !over);
  vis("graph", !!review);
  vis("lines", analysing);
  $("takeback").disabled = reviewing || flagged() || total() <= (versus && G.me === "b" ? 1 : 0);
  $("hint").disabled = thinking;
  $("draw").disabled = net?.offer === G.me || !!net?.down;
  $("resign").disabled = $("again").disabled = online && !!net?.down;
  $("analyse").setAttribute("aria-pressed", analysing);
  $("first").disabled = $("prev").disabled = G.shown === 0 || reviewing;
  $("last").disabled = $("next").disabled = atEnd() || reviewing;
  vis("actions", [...$("actions").children].some((b) => !b.hidden));

  if (analysing) {
    $("lines").replaceChildren(...[0, 1, 2].map((i) => {
      const p = document.createElement("p"), l = live?.lines[i];
      if (l) {
        const b = document.createElement("b");
        b.textContent = l.mate ? `${l.mate < 0 ? "-" : ""}#${Math.abs(l.mate)}` : `${l.cp >= 0 ? "+" : "-"}${(Math.abs(l.cp) / 100).toFixed(2)}`;
        p.append(b, " ", l.text);
        p.title = `Depth ${l.depth}`;
      } else if (!i && !live) p.textContent = "Thinking...";
      return p;
    }));
  }
  const cp = analysing ? live?.cp : review ? review.cp[G.shown] : null;
  const bar = $("evalbar");
  bar.hidden = !(analysing || review);
  if (cp !== null && cp !== undefined) {
    const w = Math.max(3, Math.min(97, chance(cp))), ahead = cp >= 0, label = bar.lastElementChild;
    bar.firstElementChild.style.height = `${w}%`;
    bar.firstElementChild.style.setProperty("--w", `${w}%`);
    label.textContent = analysing ? live.text : barText(cp);
    label.style.color = ahead ? "#302e2b" : "#ece9e4";
    const low = ahead !== board.flipped;
    label.style.bottom = low ? "4px" : "auto";
    label.style.top = low ? "auto" : "4px";
  }
  bar.classList.toggle("flipped", board.flipped);
  if (review) graph();
}

function players() {
  const b = g.boards[G.shown], count = {};
  for (const p of b) count[p] = (count[p] || 0) + 1;
  const full = { p: 8, n: 2, b: 2, r: 2, q: 1 }, worth = { p: 1, n: 3, b: 3, r: 5, q: 9 };
  let lead = 0;
  for (const k in worth) lead += worth[k] * ((count[k.toUpperCase()] || 0) - (count[k] || 0));
  for (const [id, white] of [["top", board.flipped], ["bottom", !board.flipped]]) {
    const c = white ? "w" : "b", el = $(id);
    el.className = `player${!G.result && G.mode !== "explore" && side(total()) === c ? " active" : ""}`;
    const disc = document.createElement("span"), who = document.createElement("div"), name = document.createElement("span"), taken = document.createElement("div");
    disc.className = "disc";
    disc.style.background = white ? "#f2f0ec" : "#151412";
    disc.title = white ? "White" : "Black";
    who.className = "who";
    name.className = "name";
    name.textContent = G.names[c];
    if (G.mode === "online" && net?.ready && !net.online[c] && c !== G.me) { const off = document.createElement("span"); off.className = "off"; off.textContent = " (disconnected)"; name.append(off); }
    taken.className = "taken";
    const box = document.createElement("span");
    box.className = "box";
    if (!G.fen) for (const k in full) {
      const n = Math.max(0, full[k] - (count[white ? k : k.toUpperCase()] || 0));
      for (let i = 0; i < n; i++) { const p = pieceImage(white ? k : k.toUpperCase()); if (i === n - 1) p.classList.add("end"); box.append(p); }
    }
    if (box.childElementCount) taken.append(box);
    const l = white ? lead : -lead;
    if (l > 0) taken.append(`+${l}`);
    who.append(name, taken);
    el.replaceChildren(disc, who);
    if (G.clock) { const t = document.createElement("span"); t.className = "clock"; t.dataset.c = c; el.append(t); }
  }
}

function clocks() {
  if (G.clock) for (const el of document.querySelectorAll(".clock")) {
    const ms = G.clock[el.dataset.c], t = clockText(ms);
    if (el.textContent !== t) el.textContent = t;
    el.classList.toggle("low", ms < 20000);
  }
}

let listed = "";
function moveList() {
  const key = g.san.join() + (review ? "r" : "") + g.number + g.blackFirst;
  if (key !== listed) {
    listed = key;
    const rows = [], first = g.blackFirst ? 1 : 0;
    g.san.forEach((s, i) => {
      const cell = i + first;
      if (cell % 2 === 0 || i === 0) {
        const li = document.createElement("li"), n = document.createElement("span");
        n.textContent = `${(cell >> 1) + g.number}.`;
        li.append(n);
        if (cell % 2) li.append(document.createElement("span"));
        rows.push(li);
      }
      const b = document.createElement("button"), j = review?.moves[i];
      b.type = "button";
      b.textContent = s + (j?.mark || "");
      if (j?.mark) { b.dataset.grade = j.grade; b.title = j.label; }
      b.dataset.ply = i + 1;
      rows.at(-1).append(b);
    });
    $("moves").replaceChildren(...rows);
  }
  $("moves").querySelector("[aria-current]")?.removeAttribute("aria-current");
  const cur = $("moves").querySelector(`[data-ply="${G.shown}"]`);
  if (cur) {
    cur.setAttribute("aria-current", "true");
    const box = $("moves"), r = cur.getBoundingClientRect(), o = box.getBoundingClientRect();
    if (r.top < o.top || r.bottom > o.bottom) box.scrollTop += r.top - o.top - o.height / 2;      // never scrolls the page itself
  } else $("moves").scrollTop = 0;
}

function graph() {
  const c = $("graph"), w = c.clientWidth, h = 84, k = devicePixelRatio || 1;
  if (!w) return;
  c.width = w * k; c.height = h * k;
  const x = c.getContext("2d"), n = review.cp.length - 1, y = (i) => h * (1 - chance(review.cp[i]) / 100);
  x.scale(k, k);
  x.fillStyle = "#45423d"; x.fillRect(0, 0, w, h);
  x.beginPath(); x.moveTo(0, h);
  for (let i = 0; i <= n; i++) x.lineTo((w * i) / n, y(i));
  x.lineTo(w, h); x.fillStyle = "#e4e1db"; x.fill();
  x.fillStyle = "#8886"; x.fillRect(0, h / 2, w, 1);
  x.fillStyle = "#5c9a2e"; x.fillRect(Math.min(w - 2, (w * G.shown) / n - 1), 0, 2, h);
  review.moves.forEach((m, i) => {
    const col = { inaccuracy: "#e0a92e", mistake: "#e6812c", blunder: "#ca3431" }[m.grade];
    if (!col) return;
    x.beginPath(); x.arc((w * (i + 1)) / n, Math.max(5, Math.min(h - 5, y(i + 1))), 4, 0, 7); x.fillStyle = col; x.fill();
  });
}

function panel(on) {
  $("setup").hidden = on;
  document.body.classList.toggle("choosing", !on);
  $("panel").hidden = !on;
  $("menu").hidden = true;
  $("newgame").hidden = !on;
  const last = G.mode !== "online" && offered;
  $("back").hidden = !last && !total() && G.mode !== "online";
  $("back").textContent = !last ? "Back to the game" : last.result ? "Look at your last game" : "Continue your game";
  $("setupnote").textContent = "";
}

// ---- online ----------------------------------------------------------------------

function leaveRoom() {
  if (!room) return;
  room.close();
  room = null;
  net = null;
  if (location.hash) history.replaceState(null, "", location.pathname + location.search);
}

function enterRoom(code) {
  setPremove(null);
  stopEngine();
  room?.close();
  net = null;
  Object.assign(G, { mode: "online", me: "watch", fen: "", moves: [], shown: 0, result: null, reason: "", known: null, clock: null, names: { w: "White", b: "Black" } });
  analysing = false; review = null; live = null;
  history.replaceState(null, "", `${location.pathname}${location.search}#g=${code}`);
  $("link").value = location.href;
  panel(true);
  show(false);
  room = new Room(code, {
    seat(role) {
      G.me = role;
      G.names = role === "watch" ? { w: "White", b: "Black" } : { [role]: "You", [other(role)]: "Friend" };
      board.flip(role === "b");
      show(false);
    },
    state: onState,
    link(up) { if (net) { net.down = !up; net.back = up; render(); } },
    gone() {
      const played = total() > 0;
      leaveRoom();
      if (played) { explore(total()); toast("The server no longer has this game. You can still look at it here."); return; }
      Object.assign(G, { mode: "friends", clock: null });
      panel(false);
      $("back").hidden = true;
      $("setupnote").textContent = "That game no longer exists. Start a new one?";
    },
    elsewhere() { if (net) { net.elsewhere = true; board.clear(); render(); } },
  });
}

function onState(s) {
  const was = net, fresh = !was || was.no !== s.no;
  if (was && !was.ready && s.ready) sound("check");
  // our own move, if the relay does not have it yet; after a break in the connection it is sent again
  const pending = !fresh && was.pending && !s.result && s.moves.length === was.pending.n ? was.pending : null;
  if (pending && was.back) room.send({ t: "move", ...pending });
  net = { ...s, pending, flagged: false, broken: !fresh && was.broken };
  if (net.broken) return render();
  if (fresh) {
    setPremove(null);
    stopEngine(); Object.assign(G, { moves: [], shown: 0, result: null, reason: "", known: null }); review = null; analysing = false; live = null; listed = ""; }
  Object.assign(G, { clock: s.base ? { w: s.clock[0], b: s.clock[1] } : null, clockAt: performance.now() });
  if (!pending) {
    const grew = s.moves.length > G.moves.length, one = s.moves.length === G.moves.length + 1, follow = atEnd() || G.shown > s.moves.length;
    if (fresh || s.moves.join() !== G.moves.join()) {
      const old = [G.moves, G.shown];
      G.moves = s.moves.slice();
      if (follow) G.shown = total();
      try { show(!fresh && follow && one); }
      catch (e) {                                                // our own rules refuse the move
        [G.moves, G.shown] = old;
        net.broken = true;
        G.clock = null;
        show(false);
        console.warn(e.message);
        return finish("*", "The other side sent an impossible move");
      }
      if (grew && one && !fresh && follow) announce(false);
    }
  }
  if (!G.result && !pending) {
    const end = JSON.parse(rules.game("", G.moves.join(" "), total()));
    if (end.result) finish(end.result, end.reason);
    else if (s.result) finish(s.result, G.me !== "watch" && s.reason.endsWith("resigned") ? (s.reason.startsWith("White") === (G.me === "w") ? "You resigned" : "Your friend resigned") : s.reason);
  }
  render();
  runPremove();
}

async function hostOnline(color, own, friend) {
  $("setupnote").textContent = "Creating the game...";
  $("start").disabled = true;
  try { enterRoom(await createRoom(color, own, friend)); }
  catch { $("setupnote").textContent = "Could not reach the server for online games. It may be waking up: try again in a minute."; }
  $("start").disabled = false;
}

// ---- files -----------------------------------------------------------------------

const today = () => { const d = new Date(); return [d.getFullYear(), d.getMonth() + 1, d.getDate()].map((n) => String(n).padStart(2, "0")).join("."); };
const pgn = () => rules.pgn(G.fen, G.moves.join(" "), G.names.w, G.names.b, G.result || G.known || "*", today());

function openText(t) {
  const r = JSON.parse(rules.open(t));
  if (r.error) return r.error;
  if (!mayLeave()) return "";
  offered = null;
  leaveRoom();
  Object.assign(G, { fen: r.fen, moves: r.moves ? r.moves.split(" ") : [], shown: 0, names: { w: r.white, b: r.black }, result: null });
  review = null; live = null; G.known = null;
  board.flip(false);
  explore(0);
  G.known = r.result === "*" ? null : r.result;
  return "";
}

async function copy(t, what) {
  try { await navigator.clipboard.writeText(t); toast(`${what} copied`); }
  catch { toast("Copying is blocked by the browser"); }
}
function toast(t) { $("detail").textContent = t; say(t); }

function save() {
  if (G.mode === "online" || offered) return;
  const { mode, fen, moves, me, level, names, result, reason, known, tc, clock } = G;
  store.set("game", moves.length ? { mode, fen, moves, me, level, names, result, reason, known, tc, clock } : null);
}

function restore() {
  const s = store.get("game", null);
  offered = null;
  if (!s || !Array.isArray(s.moves) || !s.moves.length) return false;
  try {
    if (!s.names?.w || !s.names?.b || !["versus", "friends", "explore"].includes(s.mode) || !(s.level in LEVELS) || (s.clock && !(s.clock.w >= 0 && s.clock.b >= 0))) throw new Error("damaged");
    if (s.clock && !s.tc) s.tc = { w: [s.base || 0, s.inc || 0], b: [s.base || 0, s.inc || 0] };      // saved before times could differ
    if (s.clock && !(s.tc.w[1] >= 0 && s.tc.b[1] >= 0)) throw new Error("damaged");
    Object.assign(G, s, { shown: s.moves.length, clockAt: performance.now() });
    refreshGame();
  } catch {                                                      // not usable: forget it and start clean
    store.set("game", null);
    Object.assign(G, { mode: "friends", fen: "", moves: [], shown: 0, result: null, reason: "", known: null, tc: null, clock: null, level: 2, me: "w", names: { w: "White", b: "Black" } });
    return false;
  }
  board.flip(G.mode === "versus" && G.me === "b");
  panel(true);
  show(false);
  next();
  return true;
}

// ---- controls --------------------------------------------------------------------

function choices(id, list, value, cols) {
  const f = $(id);
  f.style.setProperty("--n", cols);
  for (const [v, label, cls] of list) {
    const l = document.createElement("label"), i = document.createElement("input"), s = document.createElement("span");
    Object.assign(i, { type: "radio", name: id, value: v, checked: v === value });
    s.textContent = label;
    if (cls) l.className = cls;
    l.append(i, s);
    f.append(l);
  }
  if (!f.querySelector(":checked")) f.querySelector("input").checked = true;
}
const picked = (id) => document.querySelector(`[name=${id}]:checked`).value;

if (!RELAY) prefs.where = "offline";
choices("where", [["offline", "Offline"], ...(RELAY ? [["online", "Online"]] : [])], prefs.where, 2);
choices("who", [["computer", "Computer"], ["board", "On the board"]], prefs.who, 2);
choices("level", LEVELS.map((l, i) => [String(i), l]), prefs.level, 3);
$("where").hidden = !RELAY;
/** "computer", "board" (two people, one device) or "online" */
const opponent = () => (picked("where") === "online" ? "online" : picked("who"));
choices("colour", [["w", "White"], ["r", "Random"], ["b", "Black"]], prefs.colour, 3);
choices("time", [...TIMES.map(([t], i) => [String(i), t]), ["custom", "Custom"]], prefs.time, 3);

// custom time: starting minutes and seconds, plus seconds per move; the same or different for the two sides
const MIN_START = 1, MAX_START = 3 * 3600;
const number = (id) => { const v = parseFloat(String($(id).value).replace(",", ".")); return Number.isFinite(v) && v > 0 ? v : 0; };

/** [starting seconds, seconds per move]; anything out of range goes to the nearest possible time */
const readTime = (i) => [Math.max(MIN_START, Math.min(MAX_START, Math.round(number(`min${i}`) * 60 + number(`sec${i}`)))), Math.min(180, Math.round(number(`inc${i}`)))];
const readCustom = () => ({ v: 2, own: readTime(1), other: readTime(2), same: $("same").checked });
function showCustom({ own, other: them, same }) {
  [own, them].forEach(([start, inc], k) => {
    const i = k + 1;
    [$(`min${i}`).value, $(`sec${i}`).value, $(`inc${i}`).value] = [Math.floor(start / 60), start % 60, inc];
  });
  $("same").checked = same;
}
const usual = { v: 2, own: [600, 5], other: [300, 0], same: true };
{
  let c = prefs.custom;
  try { if (c && c.v !== 2) c = { v: 2, own: [Math.round(c.own[0] * 60), c.own[1]], other: [Math.round(c.other[0] * 60), c.other[1]], same: c.same }; } catch { c = null; }
  const ok = c && [...c.own, ...c.other].every((n) => Number.isInteger(n) && n >= 0);
  showCustom(ok ? c : usual);
}

/** The chosen time in seconds: [yours or White's, the other side's], or null for no clock. */
function pickedTimes() {
  if (prefs.time !== "custom") { const [, base, inc] = TIMES[+prefs.time] || TIMES[0]; return base ? [[base, inc], [base, inc]] : null; }
  const c = prefs.custom;
  return [c.own, c.same ? c.own : c.other];
}

function setupChange() {
  const w = opponent(), split = !$("same").checked;
  $("who").hidden = w === "online";
  $("level").hidden = w !== "computer";
  $("colour").hidden = w === "board";
  $("start").textContent = w === "online" ? "Create a link" : "Start game";
  $("custom").hidden = picked("time") !== "custom";
  document.querySelector("#custom .side2").hidden = !split;
  $("who1").textContent = !split ? "Both players" : w === "board" ? "White" : "You";
  $("who2").textContent = w === "board" ? "Black" : w === "online" ? "Friend" : "Computer";
}
$("setup").addEventListener("change", (e) => {
  setupChange();
  if (e.target.value === "custom" || e.target.id === "same") $("custom").scrollIntoView({ block: "nearest" });
});
setupChange();

$("setup").addEventListener("submit", (e) => {
  e.preventDefault();
  if (!rules || !mayLeave()) return;
  Object.assign(prefs, { where: picked("where"), who: picked("who"), level: picked("level"), colour: picked("colour"), time: picked("time"), custom: readCustom() });
  showCustom(prefs.custom);                                      // shows what an odd entry was turned into
  savePrefs();
  const [own, them] = pickedTimes() || [[0, 0], [0, 0]], timed = own[0] > 0;
  if (opponent() === "online") return hostOnline(prefs.colour, own, them);
  if (opponent() === "board") return newGame({ mode: "friends", tc: timed ? { w: own, b: them } : null });
  const me = prefs.colour === "r" ? (Math.random() < 0.5 ? "w" : "b") : prefs.colour;
  newGame({ mode: "versus", level: +prefs.level, me, tc: timed ? { [me]: own, [other(me)]: them } : null });
});

const flip = () => { board.flip(!board.flipped); show(false); };
function resign() {
  if (G.result) return;
  if (G.mode === "online") { if (confirm("Resign this game?")) room?.send({ t: "resign" }); }
  else if (G.mode === "versus") finish(G.me === "w" ? "0-1" : "1-0", "You resigned");
}
function openDialog() { $("openerror").textContent = ""; $("pgntext").value = ""; $("menu").hidden = true; $("opendlg").showModal(); }
function setup() {
  // a finished online game should not come back when the page is reloaded
  if (G.mode === "online" && (G.result || G.me === "watch")) history.replaceState(null, "", location.pathname + location.search);
  panel(false);
  scrollTo(0, 0);
}

const click = (id, f) => $(id).addEventListener("click", f);
click("free", () => { if (!rules || !mayLeave()) return; offered = null; leaveRoom(); Object.assign(G, { fen: "", moves: [], shown: 0, result: null, known: null, names: { w: "White", b: "Black" } }); review = null; board.flip(false); explore(0); });
click("back", () => { if (!offered || G.mode === "online") panel(true); else if (!restore()) { refreshGame(); panel(false); } });
click("newgame", () => setup());
click("openfile", openDialog);
click("first", () => goTo(0));
click("prev", () => goTo(G.shown - 1));
click("next", () => goTo(G.shown + 1));
click("last", () => goTo(total()));
click("flip", flip);
click("takeback", takeBack);
click("hint", hint);
click("analyse", toggleAnalysis);
click("resign", resign);
click("review", startReview);
click("explore", () => explore());
click("draw", () => room?.send({ t: "draw" }));
click("yes", () => room?.send({ t: "draw" }));
click("no", () => room?.send({ t: "nodraw" }));
click("again", () => {
  if (G.mode === "online") room?.send({ t: "again" });
  else {
    const swap = G.mode === "versus", { tc } = G;                // the time stays with the player, not the colour
    newGame({ mode: G.mode, level: G.level, me: swap ? other(G.me) : "w", tc: tc && swap ? { w: tc.b, b: tc.w } : tc });
  }
});
click("copylink", async () => {
  if (navigator.share && matchMedia("(pointer: coarse)").matches) { try { await navigator.share({ title: "Chess?", text: "Play chess with me:", url: $("link").value }); return; } catch { /* copy instead */ } }
  $("link").select();
  await copy($("link").value, "Link");
  $("copylink").textContent = "Copied";
  setTimeout(() => { $("copylink").textContent = "Copy link"; }, 1500);
});
$("moves").addEventListener("click", (e) => { const b = e.target.closest("[data-ply]"); if (b) goTo(+b.dataset.ply); });
const scrub = (e) => { if (review && (e.type === "pointerdown" || e.buttons)) { const r = $("graph").getBoundingClientRect(); goTo(Math.round(((e.clientX - r.left) / r.width) * total())); } };
$("graph").addEventListener("pointerdown", scrub);
$("graph").addEventListener("pointermove", scrub);

function menu(open) { $("menu").hidden = !open; $("menubtn").setAttribute("aria-expanded", open); if (open) { $("menu").querySelector("[data-do=sound]").textContent = prefs.sound ? "Sound off" : "Sound on"; $("menu").querySelector("button").focus({ focusVisible: false }); } }
click("menubtn", () => menu($("menu").hidden));
document.addEventListener("pointerdown", (e) => { if (!$("menu").hidden && !e.target.closest("#menu, #menubtn")) menu(false); });
$("menu").addEventListener("click", (e) => {
  const what = e.target.closest("[data-do]")?.dataset.do;
  if (!what) return;
  menu(false);
  if (what === "new") setup();
  if (what === "open") openDialog();
  if (what === "copypgn") copy(pgn(), "Game");
  if (what === "copyfen") copy(g.fen, "Position");
  if (what === "sound") { prefs.sound = !prefs.sound; savePrefs(); sound("move"); }
  if (what === "save") {
    const a = document.createElement("a");
    a.href = URL.createObjectURL(new Blob([pgn()], { type: "application/x-chess-pgn" }));
    a.download = "game.pgn";
    a.click();
    setTimeout(() => URL.revokeObjectURL(a.href), 5000);
  }
});

function theme(i) {
  prefs.theme = i;
  savePrefs();
  document.documentElement.style.setProperty("--light", THEMES[i][1]);
  document.documentElement.style.setProperty("--dark", THEMES[i][2]);
  document.querySelectorAll(".swatches button").forEach((b, k) => b.setAttribute("aria-pressed", k === i));
}
document.querySelector(".swatches").append(...THEMES.map(([name, a, b], i) => {
  const s = document.createElement("button");
  s.type = "button"; s.title = name; s.setAttribute("aria-label", name);
  s.style.cssText = `--a:${a};--b:${b}`;
  s.addEventListener("click", () => theme(i));
  return s;
}));
theme(THEMES[prefs.theme] ? prefs.theme : 0);

click("opencancel", () => $("opendlg").close());
click("openok", () => { const err = openText($("pgntext").value); if (err) $("openerror").textContent = `This is not a game or position I can read. ${err}`; else $("opendlg").close(); });
$("pgnfile").addEventListener("change", async (e) => { const f = e.target.files[0]; if (f) $("pgntext").value = await f.text(); e.target.value = ""; });

document.addEventListener("keydown", (e) => {
  if (e.key === "Escape") menu(false);
  if (e.target.closest?.("input, textarea, dialog") || e.altKey || $("panel").hidden) return;
  if (e.ctrlKey || e.metaKey) { if (e.key === "z") { e.preventDefault(); takeBack(); } return; }
  const f = { ArrowLeft: () => goTo(G.shown - 1), ArrowRight: () => goTo(G.shown + 1), Home: () => goTo(0), End: () => goTo(total()), f: flip, h: hint }[e.key];
  if (f) { e.preventDefault(); f(); }
});
document.addEventListener("paste", (e) => { if (rules && !e.target.closest?.("input, textarea")) { const t = e.clipboardData.getData("text"), busy = total() > 0 && !G.result && G.mode !== "explore" && G.mode !== "online";
  if (busy && !JSON.parse(rules.open(t)).error && !confirm("Replace the game on the board with the pasted one?")) return;
  const err = openText(t); if (err) toast(`Cannot read that: ${err}`); } });
addEventListener("pagehide", () => { settleClock(); save(); });       // a reload does not give time back
addEventListener("resize", () => { if (review) graph(); });
addEventListener("hashchange", () => { const c = location.hash.match(/^#g=([a-z2-9]{8})$/); if (!c || !rules || room?.code === c[1]) return; if (mayLeave()) enterRoom(c[1]); else history.replaceState(null, "", `#g=${room.code}`); });

// ---- start ----------------------------------------------------------------------

board.show(START);
players();
$("start").disabled = true;
engine.start();                                                  // warm up in the background
Promise.all([loadChess(), text("names.txt")]).then(([{ chess }, names]) => {
  rules = chess;
  rules.setup(names, "", 0);
  $("start").disabled = false;
  const code = location.hash.match(/^#g=([a-z2-9]{8})$/);
  // a refresh carries on where it was; a new visit starts with a choice
  const refresh = document.wasDiscarded || performance.getEntriesByType("navigation")[0]?.type === "reload";
  if (code && RELAY) enterRoom(code[1]);
  else if (!refresh || !restore()) {
    refreshGame();
    const s = store.get("game", null);
    if (Array.isArray(s?.moves) && s.moves.length) { offered = s; panel(false); }
  }
  document.body.dataset.ready = "yes";
}, (e) => { console.error(e); $("setupnote").textContent = "The game could not be loaded. Check your connection and reload."; });
