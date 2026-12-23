// The board: shows a position and turns mouse, touch and keyboard into moves.
// It knows no rules; it asks its host. Squares are numbered a8 = 0 ... h1 = 63.
import { PIECES } from "./pieces.js?v=e0e473083b";

const NAMES = { p: "pawn", n: "knight", b: "bishop", r: "rook", q: "queen", k: "king" };
export const alg = (s) => "abcdefgh"[s & 7] + (8 - (s >> 3));
export const sq = (a) => (8 - +a[1]) * 8 + "abcdefgh".indexOf(a[0]);
const SVG = "http://www.w3.org/2000/svg";

export function pieceImage(p) {
  const img = document.createElement("span");
  img.className = "pc";
  img.style.backgroundImage = PIECES[p];
  return img;
}

export class Board {
  /** host: { canPick(sq), targets(sq) -> [sq], promotes(from, to), play(from, to, promo), elsewhere() } */
  constructor(el, host) {
    this.el = el;
    this.host = host;
    this.board = ".".repeat(64);
    this.flipped = false;
    this.selected = -1;
    this.targets = [];
    this.userArrows = [];
    this.arrows = [];
    this.cursor = 52;
    this.men = new Map();                                        // square -> element
    el.innerHTML = '<div class="marks"></div><div class="coords" aria-hidden="true"></div><div class="men"></div>' +
      '<svg class="arrows" viewBox="0 0 8 8" aria-hidden="true"></svg><div class="badge" hidden></div><div class="promo" hidden></div>';
    [this.marksEl, this.coordsEl, this.menEl, this.svg, this.badgeEl, this.promoEl] = el.children;
    el.addEventListener("pointerdown", (e) => this.down(e));
    el.addEventListener("pointermove", (e) => this.move(e));
    el.addEventListener("pointerup", (e) => this.up(e));
    el.addEventListener("pointercancel", () => this.drop());
    el.addEventListener("contextmenu", (e) => e.preventDefault());
    el.addEventListener("keydown", (e) => this.key(e));
    el.addEventListener("focus", () => this.marks());
    el.addEventListener("blur", () => this.marks());
    this.pointer = true;                                         // last used mouse or touch, not the keyboard
    document.addEventListener("pointerdown", () => { this.pointer = true; }, true);
    document.addEventListener("keydown", (e) => { if (e.key === "Tab") this.pointer = false; }, true);
    this.coords();
  }

  // ---- what to show ----

  /** keep: hold on to a picked-up piece when the other side moves meanwhile */
  show(board, { last = null, check = -1, animate = false, keep = false } = {}) {
    const was = this.board;
    this.board = board;
    this.last = last;
    this.check = check;
    const s0 = this.selected;
    if (keep && s0 >= 0 && board[s0] === was[s0] && this.promoEl.hidden && this.host.canPick(s0)) this.targets = this.host.targets(s0);
    else this.clear();
    this.userArrows = [];
    const men = new Map(), gone = [];
    for (const [s, m] of this.men) if (board[s] === was[s]) men.set(s, m); else gone.push([s, m, was[s]]);
    for (let s = 0; s < 64; s++) {
      if (board[s] === "." || men.has(s)) continue;
      // the nearest vanished piece of the same kind has moved here (also covers castling and take-backs)
      let best = -1;
      gone.forEach(([g, , p], i) => { if (p === board[s] && (best < 0 || dist(g, s) < dist(gone[best][0], s))) best = i; });
      let m;
      if (best >= 0) m = gone.splice(best, 1)[0][1];
      else { m = pieceImage(board[s]); this.menEl.append(m); }
      men.set(s, m);
    }
    for (const [, m] of gone) m.remove();
    this.men = men;
    this.menEl.classList.toggle("slide", animate && !this.dropped);
    this.dropped = false;
    this.place();
    this.marks();
    this.draw();
  }

  flip(f) { if (f !== this.flipped) this.cursor = 63 - this.cursor; this.flipped = f; this.menEl.classList.remove("slide"); this.clear(); this.coords(); this.place(); this.marks(); this.draw(); }
  /** [from, to] of a move waiting for its turn, or null */
  setPremove(pair) { this.pre = pair; this.marks(); }
  setArrows(list) { this.arrows = list; this.draw(); }
  setBadge(s, mark, grade) {
    this.badgeEl.hidden = !mark;
    if (!mark) return;
    this.badgeEl.textContent = mark;
    this.badgeEl.dataset.grade = grade;
    const [x, y] = this.xy(s);
    this.badgeEl.style.left = `${Math.min(x * 12.5 + 8.6, 95)}%`;
    this.badgeEl.style.top = `${Math.max(y * 12.5 - 1.8, 0)}%`;
  }
  clear() { this.selected = -1; this.targets = []; this.dragging = null; this.promoEl.hidden = true; this.marks(); }

  xy(s) { const c = s & 7, r = s >> 3; return this.flipped ? [7 - c, 7 - r] : [c, r]; }
  place() { for (const [s, m] of this.men) { if (this.dragging?.moved && this.dragging.man === m) continue; const [x, y] = this.xy(s); m.style.transform = `translate(${x * 100}%, ${y * 100}%)`; m.classList.remove("held"); } }

  coords() {
    this.coordsEl.innerHTML = "";
    for (let i = 0; i < 8; i++) {
      const rank = document.createElement("i"), file = document.createElement("i");
      rank.textContent = this.flipped ? i + 1 : 8 - i;
      rank.style.cssText = `left:.4%;top:${i * 12.5 + 0.2}%`;
      rank.className = i % 2 ? "on-dark" : "on-light";
      file.textContent = "abcdefgh"[this.flipped ? 7 - i : i];
      file.style.cssText = `right:${(7 - i) * 12.5 + 0.5}%;bottom:.2%`;
      file.className = i % 2 ? "on-light" : "on-dark";
      this.coordsEl.append(rank, file);
    }
  }

  marks() {
    if (!this.marksEl) return;
    this.marksEl.innerHTML = "";
    const add = (s, cls) => {
      const d = document.createElement("div"), [x, y] = this.xy(s);
      d.className = cls;
      d.style.cssText = `left:${x * 12.5}%;top:${y * 12.5}%`;
      this.marksEl.append(d);
    };
    if (this.last) this.last.forEach((s) => add(s, "last"));
    if (this.pre) this.pre.forEach((s) => add(s, "pre"));
    if (this.selected >= 0) add(this.selected, "sel");
    if (this.check >= 0) add(this.check, "check");
    for (const t of this.targets) add(t, this.board[t] !== "." || (/p/i.test(this.board[this.selected]) && (t & 7) !== (this.selected & 7)) ? "take" : "dot");
    if (this.byKeyboard()) add(this.cursor, "cursor");
  }

  draw() {
    this.svg.innerHTML = "";
    for (const [from, to, cls] of [...this.arrows, ...this.userArrows]) {
      const [x1, y1] = this.xy(from), [x2, y2] = this.xy(to);
      let e;
      if (from === to) {
        e = document.createElementNS(SVG, "circle");
        e.setAttribute("cx", x1 + 0.5); e.setAttribute("cy", y1 + 0.5); e.setAttribute("r", 0.45);
      } else {
        const len = Math.hypot(x2 - x1, y2 - y1) - 0.08;
        e = document.createElementNS(SVG, "path");
        e.setAttribute("d", `M.3 -.085H${len - 0.38}V-.22L${len} 0L${len - 0.38} .22V.085H.3Z`);
        e.setAttribute("transform", `translate(${x1 + 0.5} ${y1 + 0.5}) rotate(${(Math.atan2(y2 - y1, x2 - x1) * 180) / Math.PI})`);
      }
      e.setAttribute("class", cls);
      this.svg.append(e);
    }
  }

  // ---- mouse and touch ----

  at(e) {
    const r = this.el.getBoundingClientRect();
    const c = Math.floor(((e.clientX - r.left) / r.width) * 8), row = Math.floor(((e.clientY - r.top) / r.height) * 8);
    if (c < 0 || c > 7 || row < 0 || row > 7) return -1;
    return this.flipped ? (7 - row) * 8 + 7 - c : row * 8 + c;
  }

  down(e) {
    if (e.target.closest(".promo button")) return;
    const s = this.at(e);
    if (e.button === 2) { this.arrowFrom = s; this.clear(); return; }
    if (e.button !== 0) return;
    if (this.userArrows.length) { this.userArrows = []; this.draw(); }
    if (!this.promoEl.hidden) { this.clear(); this.place(); return; }
    if (s < 0) return;
    if (this.selected >= 0 && this.targets.includes(s)) { this.commit(this.selected, s, false); return; }
    if (!this.host.canPick(s)) { this.clear(); this.host.elsewhere(); return; }
    this.again = this.selected === s;
    this.selected = s;
    this.targets = this.host.targets(s);
    this.dragging = { man: this.men.get(s), x: e.clientX, y: e.clientY, moved: false };
    this.el.setPointerCapture(e.pointerId);
    this.marks();
  }

  move(e) {
    const d = this.dragging;
    if (!d) return;
    if (!d.moved && Math.hypot(e.clientX - d.x, e.clientY - d.y) < 5) return;
    d.moved = true;
    const r = this.el.getBoundingClientRect(), t = r.width / 8;
    const lift = e.pointerType === "touch" ? 0.6 : 0;             // keep the piece visible above a finger
    this.menEl.classList.remove("slide");
    d.man.classList.add("held");
    d.man.style.transform = `translate(${e.clientX - r.left - t / 2}px, ${e.clientY - r.top - t * (0.5 + lift)}px) scale(1.12)`;
  }

  up(e) {
    const s = this.at(e);
    if (e.button === 2) {
      if (this.arrowFrom >= 0 && s >= 0) {
        const i = this.userArrows.findIndex((a) => a[0] === this.arrowFrom && a[1] === s);
        if (i >= 0) this.userArrows.splice(i, 1); else this.userArrows.push([this.arrowFrom, s, "mine"]);
        this.draw();
      }
      this.arrowFrom = -1;
      return;
    }
    const d = this.dragging;
    if (!d) return;
    this.dragging = null;
    if (d.moved && this.targets.includes(s)) this.commit(this.selected, s, true);
    else { if (s === this.selected && this.again && !d.moved) this.clear(); this.place(); }
  }

  drop() { this.dragging = null; this.place(); }

  commit(from, to, byDrop) {
    if (this.host.promotes(from, to)) return this.askPromotion(from, to);
    this.clear();
    this.dropped = byDrop;                                       // it is already there: no slide
    this.host.play(from, to, "");
    this.dropped = false;
    this.place();
  }

  askPromotion(from, to) {
    const white = to < 8;
    this.promoEl.innerHTML = "";
    this.promoEl.hidden = false;
    this.targets = [];
    this.marks();
    const [x, y] = this.xy(to), down = y === 0;
    [["q", "Queen"], ["n", "Knight"], ["r", "Rook"], ["b", "Bishop"]].forEach(([p, name], i) => {
      const b = document.createElement("button");
      b.type = "button";
      b.setAttribute("aria-label", `Promote to ${name.toLowerCase()}`);
      b.style.cssText = `left:${x * 12.5}%;top:${(down ? i : 7 - i) * 12.5}%`;
      b.append(pieceImage(white ? p.toUpperCase() : p));
      b.addEventListener("click", () => { this.clear(); this.dropped = true; this.host.play(from, to, p); this.dropped = false; this.place(); this.el.focus({ preventScroll: true }); });
      this.promoEl.append(b);
    });
    this.promoEl.firstChild.focus({ focusVisible: this.byKeyboard() });
  }

  // ---- keyboard: arrows move a cursor, Enter picks up and puts down ----

  /** Is the cursor in use? If not, the arrow keys step through the moves instead of the squares. */
  byKeyboard() { return document.activeElement === this.el && !this.pointer; }

  key(e) {
    if (e.key === "Escape") { this.clear(); this.place(); this.el.focus(); return; }
    if (e.target !== this.el) return;
    if (this.pointer && (e.key === "Enter" || e.key === " ")) { this.pointer = false; this.marks(); e.preventDefault(); return; }
    if (!this.byKeyboard()) return;
    const step = { ArrowLeft: -1, ArrowRight: 1, ArrowUp: -8, ArrowDown: 8 }[e.key];
    if (step) {
      const d = this.flipped ? -step : step, c = (this.cursor & 7) + (Math.abs(d) === 1 ? d : 0), to = this.cursor + d;
      if (to >= 0 && to < 64 && c >= 0 && c < 8) this.cursor = to;
      this.marks();
      const p = this.board[this.cursor];
      this.host.say(`${alg(this.cursor)}${p === "." ? "" : `, ${p < "a" ? "white" : "black"} ${NAMES[p.toLowerCase()]}`}${this.targets.includes(this.cursor) ? ", can move here" : ""}`);
    } else if (e.key === "Enter" || e.key === " ") {
      if (this.selected >= 0 && this.targets.includes(this.cursor)) this.commit(this.selected, this.cursor, false);
      else if (this.selected === this.cursor) this.clear();
      else if (this.host.canPick(this.cursor)) { this.selected = this.cursor; this.targets = this.host.targets(this.cursor); this.marks(); this.host.say(`Picked up ${alg(this.cursor)}, ${this.targets.length} moves`); }
    } else return;
    e.preventDefault();
    e.stopPropagation();
  }
}

const dist = (a, b) => Math.max(Math.abs((a >> 3) - (b >> 3)), Math.abs((a & 7) - (b & 7)));
