// Loads the chess code (rules + engine, compiled from Java). WebAssembly when
// the browser can run it; otherwise the same code as plain JavaScript, which
// works everywhere but thinks about 30 times slower.
const V = "8af2f552cc";
export const asset = (name) => new URL(`${name}?v=${V}`, import.meta.url).href;

export async function loadChess() {
  try {
    const { load } = await import(asset("chess-runtime.js"));
    const chess = (await load(asset("chess.wasm"))).exports;
    if (chess.selfTest() === "ok") return { chess, fast: true };
  } catch (e) {
    console.info("WebAssembly version not available here, using JavaScript:", e.message || e);
  }
  return { chess: await import(asset("chess.js")), fast: false };
}

export const text = (name) => fetch(asset(name)).then((r) => (r.ok ? r.text() : ""), () => "");
