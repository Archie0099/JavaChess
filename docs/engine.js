// Background worker: runs the engine, so the page never freezes while it thinks.
import { loadChess, text } from "./loader.js?v=8af2f552cc";

const ready = (async () => {
  const [{ chess, fast }, names, book] = await Promise.all([loadChess(), text("names.txt"), text("book.txt")]);
  chess.setup(names, book, fast ? 32 : 8);
  self.postMessage({ ready: true, fast });
  return chess;
})();

ready.catch(() => self.postMessage({ dead: true }));             // files could not be loaded: the page starts a new worker

self.onmessage = async ({ data: { id, cmd, args } }) => {
  try {
    const chess = await ready;
    self.postMessage({ id, result: chess[cmd](...args) });
  } catch (e) {
    self.postMessage({ id, error: String((e && e.message) || e) });
  }
};
