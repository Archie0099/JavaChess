// Drives the built page in a real (invisible) browser:
//   node web/test.mjs play | features | phone | online | trouble | premove     (each part can run on its own)
// Needs Playwright: set PLAYWRIGHT to a folder whose node_modules has it.
// The online, trouble and premove parts also need the relay's packages: npm install in web/relay.
// RELAY=http://localhost:8787 plays the online part through a relay that is already running.
import { spawn } from "node:child_process";
import { createRequire } from "node:module";
import net from "node:net";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { serve } from "./serve.mjs";

const web = path.dirname(fileURLToPath(import.meta.url));
const home = process.env.PLAYWRIGHT || path.join(web, "..", "..", "..", "gifgen");
const engineName = process.env.BROWSER || "chromium";              // or firefox, webkit (Safari's engine)
const playwright = createRequire(path.join(home, "x.js"))("playwright");
const part = process.argv[2] || "play", pics = process.argv[3];
let fails = 0;
const check = (ok, what) => { console.log(`${ok ? "  ok    " : "  FAIL  "}${what}`); if (!ok) fails++; };

const port = { play: 8101, features: 8102, phone: 8103, online: 8104, trouble: 8105, premove: 8106 }[part] + { chromium: 0, firefox: 10, webkit: 20 }[engineName] + (process.env.NO_WASM ? 30 : 0), refused = new Set(), server = await serve(port, (name) => refused.has(name)), base = `http://localhost:${port}/`;
const browser = await playwright[engineName].launch();
const problems = [];

async function open(size, url = base, more = {}) {
  const ctx = await browser.newContext({ viewport: size, ...more });
  if (engineName === "chromium") await ctx.grantPermissions(["clipboard-read", "clipboard-write"], { origin: base.slice(0, -1) });
  if (process.env.NO_WASM) await ctx.route("**/chess.wasm*", (r) => r.abort());          // pretend to be an old browser
  const p = await ctx.newPage();
  p.on("pageerror", (e) => problems.push(e.message));
  p.on("console", (m) => { if (m.type() === "error") problems.push(m.text()); });
  await p.goto(url);
  await p.waitForFunction(() => document.body.dataset.ready === "yes", null, { timeout: 30000 });
  return p;
}
const at = async (p, s) => {
  const b = await p.locator("#board").boundingBox(), flip = await p.evaluate(() => document.querySelector(".coords i").textContent === "1");
  let c = "abcdefgh".indexOf(s[0]), r = 8 - +s[1];
  if (flip) { c = 7 - c; r = 7 - r; }
  return [b.x + ((c + 0.5) * b.width) / 8, b.y + ((r + 0.5) * b.height) / 8];
};
const click = async (p, s) => p.mouse.click(...(await at(p, s)));
const drag = async (p, a, b) => { await p.mouse.move(...(await at(p, a))); await p.mouse.down(); await p.mouse.move(...(await at(p, b)), { steps: 5 }); await p.mouse.up(); };
const moves = async (p, ...list) => { for (const m of list) { await click(p, m.slice(0, 2)); await click(p, m.slice(2, 4)); } };
const san = (p) => p.locator("#moves button").allTextContents();
const text = (p, id) => p.locator(id).first().textContent();
const plies = (p, n, ms = 15000) => p.waitForFunction((k) => document.querySelectorAll("#moves button").length === k, n, { timeout: ms }).then(() => true, () => false);
const shot = async (p, name) => { if (pics) { await p.waitForTimeout(350); await p.screenshot({ path: path.join(pics, `web-${name}.png`) }); } };
/** who: a level "0" to "5", "here" (two people, one device) or "online" */
const pick = async (p, who) => {
  const set = (n, v) => p.locator(`[name=${n}][value="${v}"]`).check({ force: true });
  await set("where", who === "online" ? "online" : "offline");
  if (who === "online") return;
  await set("who", who === "here" ? "board" : "computer");
  if (who !== "here") await set("level", who);
};
const choose = async (p, who, colour, time) => {
  await pick(p, who);
  for (const [n, v] of [["colour", colour], ["time", time]]) if (v !== undefined) await p.locator(`[name=${n}][value="${v}"]`).check({ force: true });
  await p.locator("#start").click();
};
const menu = async (p, what) => { await p.locator("#menubtn").click(); await p.locator(`[data-do=${what}]`).click(); };
const wide = { width: 1280, height: 800 };

if (part === "play") {
  const t0 = Date.now(), p = await open(wide);
  console.log(`  page ready after ${Date.now() - t0} ms`);
  await shot(p, "setup");
  await choose(p, "0", "w", "0");
  await drag(p, "e2", "e5");
  check((await san(p)).length === 0, "an illegal drag does nothing");
  await drag(p, "e2", "e4");
  check((await san(p))[0] === "e4", "dragging a piece moves it");
  check(await plies(p, 2), "the engine answers");
  await click(p, "g1");
  await shot(p, "play");
  await click(p, "f3");
  check((await san(p)).length >= 3, "click and click moves it too");
  await plies(p, 4);
  await p.locator("#takeback").click();
  check((await san(p)).length === 2, "take back returns to your last turn");
  await drag(p, "d2", "d4");
  await p.locator("#takeback").click();
  await p.waitForTimeout(1200);
  check((await san(p)).length === 2, "take back while the engine thinks cancels its move");
  await p.locator("#hint").click();
  check(await p.locator(".arrows .best").waitFor({ timeout: 8000 }).then(() => true, () => false), "hint draws an arrow");
  await p.reload();
  await p.waitForFunction(() => document.body.dataset.ready === "yes");
  check((await san(p)).length === 2, "the game is still there after a reload");
  await p.locator("#resign").click();
  check((await text(p, "#headline")) === "You lost", "resigning loses");
  await p.locator("#again").click();
  check(await plies(p, 1) && (await text(p, "#bottom .name")) === "You", "rematch swaps colours and the engine opens");
  await menu(p, "new");
  await choose(p, "0", "w", "0");
  await p.keyboard.press("Tab");
  await p.evaluate(() => document.querySelector("#board").focus({ focusVisible: true }));
  for (const k of ["Enter", "ArrowUp", "ArrowUp"]) await p.keyboard.press(k);
  const heard = await text(p, "#live");
  await p.keyboard.press("Enter");
  check((await san(p))[0] === "e4" && heard === "e4, can move here", `the board works by keyboard alone ("${heard}")`);
  // thinking hard must not freeze the page
  await menu(p, "new");
  await choose(p, "5", "w", "0");
  await drag(p, "h2", "h3");
  await p.waitForTimeout(300);
  const lag = await p.evaluate(() => new Promise((done) => { let worst = 0, last = performance.now(), n = 0; const f = () => { const t = performance.now(); worst = Math.max(worst, t - last); last = t; if (++n < 60) requestAnimationFrame(f); else done(worst); }; requestAnimationFrame(f); }));
  check(lag < 250, `page stays smooth while the strongest level thinks (longest pause ${Math.round(lag)} ms)`);
}

if (part === "features") {
  const p = await open(wide);
  await choose(p, "here", undefined, "0");
  await moves(p, "f2f3", "e7e5", "g2g4", "d8h4");
  check((await text(p, "#headline")) === "Black won" && (await text(p, "#detail")) === "By checkmate", "checkmate ends the game");
  await shot(p, "mate");
  await p.locator("#review").click();
  await p.waitForFunction(() => /Accuracy/.test(document.querySelector("#headline").textContent), null, { timeout: 40000 });
  check((await san(p))[2] === "g4??", "review calls 2.g4 a blunder");
  await p.locator('[data-ply="3"]').click();
  await shot(p, "review");
  await p.locator("#explore").click();
  await moves(p, "b8c6");
  check((await san(p)).join(" ") === "f3 e5 g4 Nc6", "explore: a new move starts a new branch");
  check(await p.waitForFunction(() => document.querySelector("#lines p b")?.textContent.length > 1, null, { timeout: 15000 }).then(() => true, () => false), `live analysis: ${await text(p, "#lines p")}`);
  await p.keyboard.press("ArrowLeft"); await p.keyboard.press("ArrowLeft");
  check((await p.locator('[data-ply="2"][aria-current]').count()) === 1 && (await san(p)).length === 4, "arrow keys step through the moves");

  const load = async (t) => { await menu(p, "open"); await p.locator("#pgntext").fill(t); await p.locator("#openok").click(); };
  await load("hello there");
  check(await p.locator("#opendlg").isVisible() && (await text(p, "#openerror")).length > 10, "nonsense text is refused");
  await p.locator("#opencancel").click();
  await load("7k/P7/8/8/8/8/8/K7 w - - 0 1");
  await drag(p, "a7", "a8");
  await shot(p, "promotion");
  await click(p, "e4");
  check((await san(p)).length === 0, "clicking away cancels a promotion");
  await drag(p, "a7", "a8");
  await p.locator('[aria-label="Promote to knight"]').click();
  check((await san(p))[0] === "a8=N", "promoting to a knight");
  await load("r3k2r/8/8/3pP3/8/8/8/R3K2R w KQkq d6 0 1");
  await drag(p, "e5", "d6"); await moves(p, "e8c8"); await drag(p, "e1", "g1");
  check((await san(p)).join(" ") === "exd6 O-O-O O-O", `en passant and castling: ${(await san(p)).join(" ")}`);
  const pgn = '[White "Morphy"]\n[Black "Duke / Count"]\n[Result "1-0"]\n\n1.e4 e5 2.Nf3 d6 3.d4 Bg4 4.dxe5 Bxf3 5.Qxf3 dxe5 6.Bc4 Nf6 7.Qb3 Qe7 8.Nc3 c6 9.Bg5 b5 10.Nxb5 cxb5 11.Bxb5+ Nbd7 12.O-O-O Rd8 13.Rxd7 Rxd7 14.Rd1 Qe6 15.Bxd7+ Nxd7 16.Qb8+ Nxb8 17.Rd8# 1-0';
  await load(pgn);
  check((await san(p)).length === 33 && (await text(p, "#bottom .name")) === "Morphy", "opens a PGN game");
  await menu(p, "copypgn");
  await p.waitForTimeout(200);
  const copied = await p.evaluate(() => navigator.clipboard.readText());
  check(/17\. Rd8# 1-0/.test(copied) && /Morphy/.test(copied), "and copies it back out");
  await p.locator('[data-ply="27"]').click();
  await p.waitForTimeout(3500);
  check((await text(p, "#opening")).includes("Philidor"), `opening name: ${await text(p, "#opening")}`);
  await shot(p, "analysis");

  await menu(p, "new");
  await choose(p, "here", undefined, "1");
  await moves(p, "e2e4", "e7e5");
  await p.waitForTimeout(1500);
  const c = await text(p, "#bottom .clock"), d = await text(p, "#top .clock");
  check(c === "2:58" && d === "3:00", `clocks run for the side to move (${c}, ${d})`);

  {
    const q = await open(wide), seen = async () => (await q.evaluate(() => ["where", "who", "level", "colour"].filter((id) => !document.getElementById(id).hidden).join(" ")));
    check((await seen()) === "where who level colour", "offline against the computer asks for a level and a colour");
    await q.locator('[name=who][value="board"]').check({ force: true });
    check((await seen()) === "where who", "on the board needs neither");
    await q.locator('[name=where][value="online"]').check({ force: true });
    check((await seen()) === "where colour" && (await text(q, "#start")) === "Create a link", "online asks for a colour and creates a link");
    await q.evaluate(() => localStorage.setItem("javachess-prefs", JSON.stringify({ who: "4", colour: "b", time: "custom", custom: { own: [1.5, 2], other: [5, 0], same: true } })));
    await q.reload(); await q.waitForFunction(() => document.body.dataset.ready === "yes");
    const kept = await q.evaluate(() => [...document.querySelectorAll("#setup :checked")].map((e) => e.value).join(" ") + " | " + ["min1", "sec1", "inc1"].map((i) => document.getElementById(i).value).join(" "));
    check(kept === "offline computer 4 b custom on | 1 30 2", `choices saved by the previous version are kept (${kept})`);
    await q.context().close();
  }

  const custom = async (q, who, colour, own, them) => {
    await q.locator("#newgame").click();
    await pick(q, who);
    if (colour) await q.locator(`[name=colour][value="${colour}"]`).check({ force: true });
    await q.locator('[name=time][value="custom"]').check({ force: true });
    for (const [k, id] of ["min1", "sec1", "inc1"].entries()) await q.locator(`#${id}`).fill(own[k]);
    await q.locator("#same").setChecked(!them);
    if (them) for (const [k, id] of ["min2", "sec2", "inc2"].entries()) await q.locator(`#${id}`).fill(them[k]);
  };
  const times = async (q) => [await text(q, "#bottom .clock"), await text(q, "#top .clock")].join(" / ");
  await custom(p, "0", "b", ["7", "0", "3"], ["1", "30", "0"]);
  await p.locator("#min1").focus();
  await p.locator("#same").setChecked(true); await p.locator("#same").setChecked(false);
  await shot(p, "custom");
  const covered = await p.evaluate(() => ["min1", "sec1", "inc1", "min2", "sec2", "inc2", "same"].filter((id) => { const e = document.getElementById(id), r = e.getBoundingClientRect(); return document.elementFromPoint(r.x + r.width / 2, r.y + r.height / 2) !== e; }));
  check(covered.length === 0, `all the custom time boxes are in view ${covered}`);
  check((await text(p, "#who1")) === "You" && (await text(p, "#who2")) === "Computer", "custom time names both sides");
  await p.locator("#start").click();
  check((await times(p)) === "7:00 / 1:30", `you and the computer get different times (${await times(p)})`);
  await plies(p, 1);
  await moves(p, "e7e5"); await plies(p, 3); await p.waitForTimeout(250);
  await p.reload();
  await p.waitForFunction(() => document.body.dataset.ready === "yes");
  check(/^6:5\d \/ 1:\d\d$/.test(await times(p)), `a refresh keeps both clocks (${await times(p)})`);
  await moves(p, "b8c6");
  check(/^7:0\d/.test(await times(p)), `your own seconds per move are added (${await times(p)})`);
  await p.locator("#resign").click(); await p.locator("#again").click();
  check((await times(p)) === "7:00 / 1:30" && (await text(p, ".coords i")) === "8", "a rematch swaps the colours but not the times");
  await custom(p, "here", null, ["2", "15", "0"]);
  check((await text(p, "#who1")) === "Both players", "one time for both is the default");
  await p.locator("#start").click();
  check((await times(p)) === "2:15 / 2:15", "and gives both the same, minutes and seconds");
  await custom(p, "here", null, ["-4", "", "999"], ["999", "75", "5"]);
  await p.locator("#start").click();
  check((await times(p)) === "0:01.0 / 3:00:00", `odd entries become something sensible (${await times(p)})`);

  // short games against the computer: the time asked for is the time given, and nothing ever puts time back on a clock
  const secs = (t) => t.split(":").reduce((a, b) => a * 60 + +b, 0), low = async (q) => [secs(await text(q, "#bottom .clock")), secs(await text(q, "#top .clock"))];
  await custom(p, "0", "w", ["0", "3", "0"]);
  await p.locator("#start").click();
  check((await times(p)) === "0:03.0 / 0:03.0", `a 3 second game starts with 3 seconds (${await times(p)})`);
  await p.evaluate(() => {
    window.rises = []; const last = {};
    window.watch = setInterval(() => { for (const e of document.querySelectorAll(".clock")) { const v = e.textContent.split(":").reduce((a, b) => a * 60 + +b, 0), c = e.dataset.c; if (v > last[c]) window.rises.push(c + " " + last[c] + " -> " + v); last[c] = v; } }, 20);
  });
  await moves(p, "e2e4"); await plies(p, 2); await moves(p, "d2d4"); await plies(p, 4); await p.waitForTimeout(700);
  const before = await low(p);
  await p.locator("#takeback").click();
  const after = await low(p);
  check((await san(p)).length === 2 && after[0] <= before[0] && after[1] <= before[1] && after[0] > before[0] - 1, `take back leaves the clocks alone (${before.join(" / ")}, then ${after.join(" / ")})`);
  await p.waitForFunction(() => /lost|won|Draw/.test(document.querySelector("#headline").textContent), null, { timeout: 15000 });
  check((await text(p, "#headline")) === "You lost" && (await text(p, "#detail")) === "On time", "a short game ends when the time is up");
  const rises = await p.evaluate(() => { clearInterval(window.watch); return window.rises; });
  check(rises.length === 0, `no clock went up during the game ${rises.slice(0, 4).join(", ")}`);
  const n = (await san(p)).length;
  await p.keyboard.press("Control+z");
  check(await p.locator("#takeback").isDisabled() && (await san(p)).length === n && (await text(p, "#headline")) === "You lost", "a game lost on time cannot be taken back");
  if (await p.locator("#again").isVisible()) await p.locator("#again").click();
  check((await times(p)) === "0:03.0 / 0:03.0", `a rematch gives the 3 seconds again (${await times(p)})`);
}

if (part === "phone") {
  const p = await open({ width: 390, height: 844 }, base, { deviceScaleFactor: 2, isMobile: true, hasTouch: true });
  await shot(p, "phone-setup");
  const fits = () => p.evaluate(() => document.documentElement.scrollWidth <= innerWidth);
  check(await fits(), "setup fits the width");
  await p.setViewportSize({ width: 360, height: 780 });
  await p.locator('[name=time][value="custom"]').check({ force: true });
  await p.locator("#same").uncheck();
  check(await fits() && (await p.evaluate(() => { const c = document.querySelector("#custom"), y = (i) => document.getElementById(i).getBoundingClientRect().top; return c.scrollWidth <= c.clientWidth && y("min1") === y("sec1"); })), "custom time fits a small phone");
  await shot(p, "phone-custom");
  await p.setViewportSize({ width: 390, height: 844 });
  await choose(p, "1", "w", "2");
  check(await fits(), "game fits the width");
  const tap = async (s) => p.touchscreen.tap(...(await at(p, s)));
  await tap("e2"); await tap("e4");
  check((await san(p))[0] === "e4", "tapping moves a piece");
  await plies(p, 2);
  await tap("g1");
  await shot(p, "phone-play");
  const small = await p.evaluate(() => [...document.querySelectorAll("button, #board")].filter((b) => b.offsetParent && b.offsetHeight < 30).map((b) => b.id || b.textContent));
  check(small.length === 0, `buttons are big enough to tap ${small}`);
  await p.locator("#resign").click();
  await p.locator("#review").click();
  await p.waitForFunction(() => /Accuracy/.test(document.querySelector("#headline").textContent), null, { timeout: 40000 });
  await shot(p, "phone-review");
  check(await fits(), "review fits the width");
  // closing the page and opening the link again must not trap you in the old game
  const visit = async (from, url = base) => { const q = await from.context().newPage(); await from.close(); await q.goto(url); await q.waitForFunction(() => document.body.dataset.ready === "yes"); return q; };
  let v = await open({ width: 390, height: 844 }, base, { isMobile: true, hasTouch: true });
  await choose(v, "1", "w", "0");
  await drag(v, "e2", "e4"); await plies(v, 2);
  v = await visit(v);
  check(await v.locator("#setup").isVisible(), "opening the link again shows the New game screen, not the old game");
  await shot(v, "phone-return");
  v = await visit(v);
  const go = v.getByRole("button", { name: "Continue your game" });
  check(await go.isVisible(), "the unfinished game is offered, even after leaving that screen once more");
  await go.click({ timeout: 3000 }).catch(() => {});
  check((await san(v)).length === 2, "and can be continued");
  await v.locator("header").getByRole("button", { name: "New game" }).click({ timeout: 3000 }).catch(() => {});
  check(await v.locator("#setup").isVisible(), "New game is one tap away during a game");
  await choose(v, "here", undefined, "0");
  check((await san(v)).length === 0 && (await text(v, "#headline")) === "White to move", "and starts a fresh one");
  await v.close();
  await p.setViewportSize({ width: 844, height: 390 });
  await shot(p, "phone-sideways");
  check(await fits(), "sideways fits the width");
  await p.setViewportSize({ width: 360, height: 640 });
  check(await fits(), "small phone fits the width");
}

const relayDir = process.env.RELAY_DIR || path.join(web, "relay");
async function startRelay(p) {
  const relay = spawn(process.execPath, ["server.js"], { cwd: relayDir, env: { ...process.env, PORT: String(p) }, stdio: ["ignore", "pipe", "inherit"] });
  await new Promise((r) => relay.stdout.once("data", r));
  return relay;
}

if (part === "premove") {
  const marked = (p) => p.locator(".marks .pre").count();
  {
    const p = await open({ width: 390, height: 844 }, base, { isMobile: true, hasTouch: true });
    await choose(p, "5", "w", "0");
    const tap = async (s) => p.touchscreen.tap(...(await at(p, s)));
    await tap("h2"); await tap("h4"); await plies(p, 2);
    await p.evaluate(() => { document.activeElement.blur(); document.querySelector("#board").focus(); });       // what switching apps does
    check((await p.locator(".cursor").count()) === 0, "no blue keyboard square when playing by touch");
    await tap("a2"); await tap("a3"); await plies(p, 3);            // out of the book: the engine thinks for seconds now
    await tap("a1"); await tap("a2");
    check((await marked(p)) === 2 && (await san(p)).length === 3, "a premove is marked, not played");
    check(/premove/i.test(await text(p, "#detail")), `the page says so: ${await text(p, "#detail")}`);
    await shot(p, "phone-premove");
    check(await plies(p, 5, 12000) && (await san(p))[4] === "Ra2" && (await marked(p)) === 0, `it is played as soon as the computer has moved (${(await san(p)).join(" ")})`);
    await tap("g2"); await tap("g3");
    const before = await marked(p);
    await tap("e6");
    check(before === 2 && (await marked(p)) === 0, "tapping elsewhere cancels a premove");
    await tap("b2"); await tap("c3");                              // only possible if something lands on c3
    await plies(p, 6, 12000); await p.waitForTimeout(400);
    check((await san(p)).length === 6 && (await marked(p)) === 0 && (await text(p, "#headline")) === "Your move", "a premove that turns out impossible is dropped");
    await p.close();
  }
  const relay = await startRelay(8790), addr = `${base}?relay=http://localhost:8790`;
  try {
    const a = await open(wide, addr);
    await choose(a, "online", "w", "1");
    await a.locator("#invite").waitFor({ timeout: 8000 });
    const b = await open(wide, await a.locator("#link").inputValue());
    await a.waitForFunction(() => document.querySelector("#headline").textContent === "Your move");
    await b.waitForFunction(() => document.querySelector("#headline").textContent === "Your friend's move");
    await drag(b, "d7", "d5");
    check((await marked(b)) === 2 && (await san(a)).length === 0, "online: Black premoves before White has moved");
    await drag(a, "e2", "e4");
    check(await plies(a, 2) && (await san(a))[1] === "d5" && await plies(b, 2), "online: it answers at once");
    await drag(b, "d8", "d5");                                     // take back on d5, still my own pawn there
    await moves(a, "e4d5");
    check(await plies(a, 4) && (await san(a))[3] === "Qxd5", "online: a recapture can be premoved");
    await b.mouse.move(...(await at(b, "g8"))); await b.mouse.down(); await b.mouse.move(...(await at(b, "f6")), { steps: 4 });
    await moves(a, "b1c3"); await plies(b, 5);
    await b.mouse.up();
    check(await plies(a, 6) && (await san(a))[5] === "Nf6", "online: a piece already in the hand when the friend moves can still be dropped");
    await drag(b, "d5", "d8");
    await moves(a, "c3d5"); await plies(b, 7); await b.waitForTimeout(400);
    check((await san(b)).length === 7 && (await marked(b)) === 0, "online: a premove by a piece that was taken is dropped");
    await drag(b, "a7", "a6"); await plies(a, 8);
    await drag(b, "h7", "h6");
    a.on("dialog", (d) => d.accept());
    await a.locator("#resign").click();
    await b.waitForFunction(() => document.querySelector("#headline").textContent === "You won!", null, { timeout: 6000 }).catch(() => {});
    check((await marked(b)) === 0 && (await san(b)).length === 8, "a premove disappears when the game ends");
  } finally { relay.kill(); }
}

if (part === "trouble") {
  let relay = await startRelay(8788);
  // a wire between page and relay that can be cut
  const wires = new Set();
  let cut = false;
  const proxy = net.createServer((c) => {
    if (cut) return c.destroy();
    const s = net.connect(8788, "127.0.0.1"), end = () => { c.destroy(); s.destroy(); };
    c.pipe(s).pipe(c);
    for (const x of [c, s]) { x.on("error", end); x.on("close", end); }
    wires.add(end);
  }).listen(8789, "127.0.0.1");
  const break_ = (on) => { cut = on; if (on) { wires.forEach((f) => f()); wires.clear(); } };
  const direct = `${base}?relay=http://localhost:8788`, wired = `${base}?relay=http://127.0.0.1:8789`;
  const is = (p, id, t, ms = 8000) => p.waitForFunction(([i, x]) => document.querySelector(i).textContent.includes(x), [id, t], { timeout: ms }).then(() => true, () => false);
  const host = async (addr, time, more) => { const p = await open(wide, addr, more); await choose(p, "online", "w", time); await p.locator("#invite").waitFor({ timeout: 8000 }).catch(() => {}); return [p, (await p.locator("#link").inputValue()).replace(/^.*#/, "#")]; };
  try {
    {
      const [a, room] = await host(direct, "0");
      const b = await open(wide, wired + room);
      await is(a, "#headline", "Your move");
      await moves(a, "f2f3"); await plies(b, 1); await moves(b, "e7e5"); await plies(a, 2); await moves(a, "g2g4"); await plies(b, 3);
      break_(true);
      await is(b, "#detail", "Connection lost");
      await moves(b, "d8h4");
      await b.waitForTimeout(300);
      check(!(await text(b, "#headline")).includes("won") && (await san(a)).length === 3, "a mating move made while offline does not count yet");
      break_(false);
      check(await is(b, "#headline", "You won!", 12000) && await is(a, "#headline", "You lost"), "it is delivered when the connection returns, and both sides agree");
      await b.locator("#again").click();
      await is(a, "#detail", "wants a rematch");
      await a.locator("#review").click();
      await a.locator("#again").click();
      await a.waitForTimeout(1500);
      check(/move$/.test(await text(a, "#headline")) && (await san(a)).length === 0, `a rematch interrupts a review cleanly (${await text(a, "#headline")})`);
      let asked = 0;
      a.once("dialog", (d) => { asked++; d.dismiss(); });
      await a.evaluate(() => { const c = new DataTransfer(); c.setData("text", "e4"); document.body.dispatchEvent(new ClipboardEvent("paste", { clipboardData: c, bubbles: true })); });
      check(asked === 1 && /move$/.test(await text(a, "#headline")) && a.url().includes("#g="), "pasting text by accident does not end an online game");
      const tab = await a.context().newPage();
      await tab.goto(a.url());
      check(await is(tab, "#headline", "move") && await is(a, "#headline", "Open somewhere else"), "a second tab takes over and the first one says so");
      relay.kill();
      relay = await startRelay(8788);
      check(await is(tab, "#setupnote", "no longer exists", 15000), "after a server restart the page says the game is gone");
      await pick(tab, "0"); await tab.locator("#start").click();
      check(await is(tab, "#headline", "move") || await is(tab, "#headline", "Thinking"), "... and a new game can be started");
    }
    {
      const [a, room] = await host(direct, "1");
      const { WebSocket } = createRequire(path.join(relayDir, "x.js"))("ws");
      const cheat = new WebSocket(`ws://127.0.0.1:8788/ws/${room.slice(3)}`, { headers: { Origin: "http://localhost:1" } });
      await new Promise((r) => cheat.once("open", r));
      await is(a, "#headline", "Your move");
      await moves(a, "e2e4");
      await a.waitForTimeout(300);
      cheat.send(JSON.stringify({ t: "move", n: 1, m: "e7e1" }));
      check(await is(a, "#headline", "Game stopped") && (await san(a)).length === 1, `an illegal move from a cheat stops the game: ${await text(a, "#detail")}`);
      cheat.terminate();
    }
    {
      const ctx = { viewport: wide };
      const p = await (await browser.newContext(ctx)).newPage();
      await p.addInitScript(() => Object.defineProperty(window, "localStorage", { get() { throw new Error("blocked"); } }));
      await p.goto(direct);
      await p.waitForFunction(() => document.body.dataset.ready === "yes");
      await choose(p, "online", "w", "0");
      check(await p.locator("#invite").waitFor({ timeout: 6000 }).then(() => true, () => false), "hosting works with storage blocked");
    }
    {
      const p = await (await browser.newContext({ viewport: wide })).newPage();
      await p.route("**/style.css*", async (r) => { const x = await r.fetch(); r.fulfill({ response: x, body: (await x.text()).replaceAll("round(", "unknown(") }); });
      await p.goto(base);
      const h = (await p.locator("#board").boundingBox()).height;
      check(h > 300, `the board shows in browsers without CSS round() (${Math.round(h)} px)`);
      await p.evaluate(() => localStorage.setItem("javachess-game", JSON.stringify({ mode: "versus", moves: ["e2e4"], names: null })));
      await p.reload();
      check(await p.waitForFunction(() => document.body.dataset.ready === "yes", null, { timeout: 15000 }).then(() => true, () => false), "a damaged saved game does not stop the page from starting");
      await click(p, "e2"); await click(p, "e4");
      check((await san(p)).length === 0, "the board waits until a game is started");
    }
    {
      const p = await (await browser.newContext({ viewport: wide })).newPage();
      refused.add("board.js");
      await p.goto(base);
      check(await is(p, "#setupnote", "did not load completely"), "a page that arrives incomplete says so");
      refused.clear();
    }
    {
      const p = await open(wide);
      await choose(p, "5", "w", "0");
      await drag(p, "h2", "h4");
      await plies(p, 2);
      await drag(p, "h1", "h3");                                   // out of the opening book: now it has to think
      await p.waitForTimeout(400);
      refused.add("engine.js");
      await p.locator("#takeback").click();                        // cuts the engine off, so it has to start again
      await drag(p, "h1", "h3");
      const told = await is(p, "#detail", "could not be loaded");
      check(told, `a missing engine file is reported ${told ? "" : [await text(p, "#headline"), await text(p, "#detail"), (await san(p)).join(" ")].join(" | ")}`);
      refused.clear();
      check(await plies(p, 4, 25000), "and the engine moves once it can be loaded again");
    }
  } finally { relay.kill(); proxy.close(); }
}

if (part === "online") {
  const relay = process.env.RELAY ? null : await startRelay(8787);
  const addr = `${base}?relay=${process.env.RELAY || "http://localhost:8787"}`;
  try {
    const a = await open(wide, addr);
    await choose(a, "online", "w", "1");
    await a.locator("#invite").waitFor({ timeout: 8000 });
    const link = await a.locator("#link").inputValue();
    check(/#g=[a-z2-9]{8}$/.test(link), `invite link: ${link.replace(/^.*#/, "#")}`);
    await shot(a, "online-wait");
    await drag(a, "e2", "e4");
    check((await san(a)).length === 0, "no moves before the friend arrives");
    const b = await open({ width: 390, height: 844 }, link, { isMobile: true, hasTouch: true });
    await a.waitForFunction(() => document.querySelector("#headline").textContent === "Your move");
    const t1 = Date.now(), joined = await b.waitForFunction(() => document.querySelector("#headline").textContent === "Your friend's move", null, { timeout: 5000 }).then(() => true, () => false);
    check(joined && (await text(b, "#bottom .name")) === "You", `the friend joins as Black on a phone (${joined ? Date.now() - t1 + " ms later" : await text(b, "#headline")})`);
    await drag(a, "e2", "e4");
    check(await plies(b, 1), "a move travels to the friend");
    await drag(a, "d2", "d4");
    await a.waitForTimeout(300);
    check((await san(a)).length === 1 && (await san(b)).length === 1 && (await a.locator(".marks .pre").count()) === 2, "nobody can move twice: the second one only waits as a premove");
    await click(a, "e6");                                          // cancel it
    check((await a.locator(".marks .pre").count()) === 0, "and can be cancelled");
    await moves(b, "e7e5"); await plies(a, 2);
    await moves(a, "f1c4"); await plies(b, 3);
    await shot(a, "online-play"); await shot(b, "online-phone");
    check((await a.locator("#hint").isHidden()) && (await a.locator("#analyse").isHidden()) && (await a.locator("#takeback").isHidden()), "no engine help and no take back in an online game");

    const w = await open(wide, link);
    check(await plies(w, 3) && (await text(w, "#headline")) === "Black to move", "a third visitor can only watch");
    await drag(w, "b8", "c6");
    check((await san(w)).length === 3, "... and not move");

    await b.reload();
    await b.waitForFunction(() => document.body.dataset.ready === "yes");
    check(await plies(b, 3) && (await text(b, "#headline")) === "Your move", "reloading brings the friend back into the game");
    await b.context().setOffline(true);
    await b.evaluate(() => 0);
    await b.context().setOffline(false);
    await moves(b, "b8c6"); await plies(a, 4);
    await a.locator("#draw").click();
    await b.locator("#yes").waitFor({ timeout: 4000 });
    check(true, "a draw offer arrives");
    await b.locator("#no").click();
    await a.waitForFunction(() => !document.querySelector("#draw").disabled);
    await moves(a, "d1h5"); await plies(b, 5); await moves(b, "g8f6"); await plies(a, 6); await moves(a, "h5f7");
    await b.waitForFunction(() => document.querySelector("#headline").textContent === "You lost", null, { timeout: 6000 }).catch(() => {});
    await a.waitForFunction(() => document.querySelector("#headline").textContent === "You won!", null, { timeout: 6000 }).catch(() => {});
    check((await text(a, "#headline")) === "You won!" && (await text(b, "#headline")) === "You lost", "checkmate ends the game on both sides");
    await a.locator("#again").click();
    await b.waitForFunction(() => /wants a rematch/.test(document.querySelector("#detail").textContent), null, { timeout: 5000 }).catch(() => {});
    await b.locator("#again").click();
    await b.waitForFunction(() => document.querySelector("#headline").textContent === "Your move", null, { timeout: 8000 }).catch(() => {});
    check((await text(b, "#headline")) === "Your move" && (await san(b)).length === 0, `rematch with colours swapped (${await text(b, "#headline")}, ${(await san(b)).length} moves)`);
    await moves(b, "e2e4"); await plies(a, 1); await moves(a, "e7e5"); await plies(b, 2);
    a.on("dialog", (d) => d.accept());
    await a.locator("#resign").click();
    await b.waitForFunction(() => document.querySelector("#headline").textContent === "You won!", null, { timeout: 5000 }).catch(() => {});
    check((await text(b, "#detail")).startsWith("Your friend resigned"), "resigning is seen by the friend");
    {
      const h = await open(wide, addr);
      await pick(h, "online"); await h.locator('[name=colour][value="b"]').check({ force: true }); await h.locator('[name=time][value="custom"]').check({ force: true });
      await h.locator("#min1").fill("3"); await h.locator("#sec1").fill("20"); await h.locator("#inc1").fill("0"); await h.locator("#same").uncheck(); await h.locator("#min2").fill("12"); await h.locator("#sec2").fill("0"); await h.locator("#inc2").fill("10");
      check((await text(h, "#who2")) === "Friend", "custom time is offered for online games");
      await h.locator("#start").click(); await h.locator("#invite").waitFor({ timeout: 8000 });
      const g = await open(wide, await h.locator("#link").inputValue()), both = async (q) => [await text(q, "#bottom .clock"), await text(q, "#top .clock")].join(" / ");
      await g.waitForFunction(() => document.querySelector("#headline").textContent === "Your move");
      check((await both(h)) === "3:20 / 12:00" && (await both(g)) === "12:00 / 3:20", `both browsers show the different times (${await both(h)})`);
    }
    const n = await open(wide, `${addr}#g=zzzzzzzz`);
    await n.waitForTimeout(800);
    check((await text(n, "#setupnote")).includes("no longer exists"), "a dead link says so");
  } finally { relay?.kill(); }
}

const real = problems.filter((t) => !/ERR_INTERNET_DISCONNECTED|WebSocket connection|ERR_FAILED|ERR_CONNECTION|status of 404|could not be loaded/.test(t));
check(real.length === 0, `no errors in the browser console ${real.slice(0, 3).join(" | ")}`);
console.log(fails ? `${fails} FAILURES (${part})` : `ALL WEB TESTS PASSED (${part})`);
await browser.close();
server.close();
process.exit(fails ? 1 : 0);
