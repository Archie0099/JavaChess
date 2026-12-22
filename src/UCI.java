import java.io.*;
import java.util.Random;
import java.util.concurrent.*;

/**
 * UCI adapter: lets the engine run inside any chess program (Arena, CuteChess,
 * BanksiaGUI ...) or play automated matches.
 *
 * Options: Hash (MB), Threads, OwnBook, MultiPV, Move Overhead (ms).
 * "eval" and "d" (show the position) are extras for debugging.
 */
public class UCI {
    private Engine engine = new Engine(64, 1);
    private SearchBoard board = SearchBoard.startpos();
    private final Random rng = new Random();
    private boolean ownBook = true;
    private int multiPv = 1, overhead = 30;

    /** One search thread for the whole session: starting a new one per move can cost 40 ms. */
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> Engine.daemon(r, "search"));
    private Future<?> searching;
    private final Object gate = new Object();
    private boolean endless;
    private boolean released;                 // "go infinite" may answer only after "stop"

    public static void main(String[] args) throws IOException { new UCI().loop(); }

    private static synchronized void say(String s) { System.out.println(s); System.out.flush(); }

    private void loop() throws IOException {
        worker.submit(() -> { });                  // start the thread now, not during the first move
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
        for (String line; (line = in.readLine()) != null; ) {
            line = line.trim();
            if (line.isEmpty()) continue;
            try {
                if (!handle(line.split("\\s+"))) return;
            } catch (Exception e) {
                say("info string error: " + e);        // a bad command must never kill the engine
            }
        }
        // input closed. A piped script still gets the answer of a limited search, but
        // an endless one must stop, or a crashed GUI would leave the engine running
        if (endless) finish();
        join();
    }

    private boolean handle(String[] tok) {
        switch (tok[0]) {
            case "uci":
                say("id name JavaChess 3.0");
                say("id author Archit Jindal");
                say("option name Hash type spin default 64 min 1 max 2048");
                say("option name Threads type spin default 1 min 1 max 64");
                say("option name OwnBook type check default true");
                say("option name MultiPV type spin default 1 min 1 max 10");
                say("option name Move Overhead type spin default 30 min 0 max 5000");
                say("uciok");
                break;
            case "isready":    say("readyok"); break;
            case "setoption":  finish(); setOption(tok); break;
            case "ucinewgame": finish(); engine.newGame(); board = SearchBoard.startpos(); break;
            case "position":   finish(); setPosition(tok); break;
            case "go":         finish(); go(tok); break;
            case "stop":       finish(); break;
            case "quit":       finish(); return false;
            case "d":          say(board.toFEN()); break;
            case "eval":       say("eval " + new Eval().evaluate(board) + " (side to move)"); break;
            default:           break;                  // unknown commands are ignored, per the protocol
        }
        return true;
    }

    private void setOption(String[] tok) {
        StringBuilder name = new StringBuilder(), value = new StringBuilder();
        StringBuilder cur = null;
        for (int i = 1; i < tok.length; i++) {
            if (tok[i].equals("name") && cur == null) cur = name;
            else if (tok[i].equals("value")) cur = value;
            else if (cur != null) cur.append(cur.length() > 0 ? " " : "").append(tok[i]);
        }
        String v = value.toString();
        switch (name.toString().toLowerCase()) {
            case "hash": {
                int want = clamp(v, 1, 2048), got = engine.setHash(want);
                if (got * 2 <= want) say("info string not enough memory for Hash " + want + ", using " + got + " MB (raise java -Xmx)");
                break;
            }
            case "threads":       engine.setThreads(clamp(v, 1, 64)); break;
            case "ownbook":       ownBook = v.equalsIgnoreCase("true"); break;
            case "multipv":       multiPv = clamp(v, 1, 10); break;
            case "move overhead": overhead = clamp(v, 0, 5000); break;
            default:              break;
        }
    }

    private static int clamp(String v, int lo, int hi) { return Math.max(lo, Math.min(hi, Integer.parseInt(v))); }

    private void setPosition(String[] tok) {
        int i = 1;
        SearchBoard b = SearchBoard.startpos();
        if (i < tok.length && tok[i].equals("startpos")) i++;
        else if (i < tok.length && tok[i].equals("fen")) {
            StringBuilder fen = new StringBuilder();
            for (i++; i < tok.length && !tok[i].equals("moves"); i++) fen.append(tok[i]).append(' ');
            try { b = SearchBoard.fromFEN(fen.toString()); }
            catch (IllegalArgumentException e) { say("info string bad fen (" + e.getMessage() + "), using startpos"); }
        }
        if (i < tok.length && tok[i].equals("moves"))
            for (i++; i < tok.length; i++) {
                int m = b.parseMove(tok[i]);
                if (m == 0) { say("info string illegal move " + tok[i]); break; }
                b.make(m);
            }
        board = b;
    }

    private static long num(String[] tok, int i, long def) {
        try { return i < tok.length ? Long.parseLong(tok[i]) : def; } catch (NumberFormatException e) { return def; }
    }

    private void go(String[] tok) {
        long movetime = -1, time = -1, inc = 0, togo = 0;
        String us = board.side == SearchBoard.WHITE ? "w" : "b";
        Engine.Limits lim = new Engine.Limits();
        lim.multiPv = multiPv;
        for (int i = 1; i < tok.length; i++) {
            String t = tok[i];
            if (t.equals("movetime"))            movetime = num(tok, ++i, -1);
            else if (t.equals(us + "time"))      time = Math.max(0, num(tok, ++i, -1));
            else if (t.equals(us + "inc"))       inc = Math.max(0, num(tok, ++i, 0));
            else if (t.equals("movestogo"))      togo = num(tok, ++i, 0);
            else if (t.equals("depth"))          lim.depth = (int) Math.max(1, Math.min(100, num(tok, ++i, 100)));
            else if (t.equals("nodes"))          lim.nodes = Math.max(1, num(tok, ++i, 0));
            else if (t.equals("infinite"))       lim.infinite = true;
            else if (t.equals("searchmoves")) {
                int[] only = new int[tok.length];
                int n = 0;
                for (int m; i + 1 < tok.length && (m = board.parseMove(tok[i + 1])) != 0; i++) only[n++] = m;
                if (n > 0) lim.searchMoves = java.util.Arrays.copyOf(only, n);
            }
        }
        if (lim.infinite) { /* no limits: runs until "stop" */ }
        else if (movetime >= 0) lim.softMs = lim.hardMs = Math.max(1, movetime - Math.min(overhead, movetime / 4));
        else if (time >= 0) {
            // keep a reserve: a busy computer can freeze any program for a tenth of a second
            long left = Math.max(1, time - Math.min(time / 2, overhead + 100));
            long moves = togo > 0 ? Math.min(togo, 30) : 26;
            lim.softMs = Math.max(1, Math.min(left / 2, left / moves + inc * (time > 1500 ? 3 : 2) / 4));
            lim.hardMs = Math.max(1, Math.min(togo == 1 ? left * 4 / 5 : left * 2 / 5, lim.softMs * 4));
            if (lim.hardMs == lim.softMs) lim.hardMs++;                    // still a clock game, not a fixed time
        } else if (lim.nodes == 0 && lim.depth == 100) lim.softMs = lim.hardMs = 5_000;     // bare "go"

        if (ownBook && !lim.infinite && multiPv == 1 && lim.searchMoves == null) {
            int m = engine.book.pick(board, rng);
            if (m != 0) { say("info string book move"); say("bestmove " + board.moveToString(m)); return; }
        }

        final SearchBoard pos = board.copy();
        engine.prepareForSearch();             // on this thread, so a later stop cannot be lost
        endless = lim.infinite;
        released = !lim.infinite;
        searching = worker.submit(() -> search(pos, lim));
    }

    private void search(SearchBoard pos, Engine.Limits lim) {
        String answer = "0000";
        try {
            Engine.Line[] best = engine.search(pos, lim, lines -> report(pos, lines));
            if (best.length > 0) answer = pos.moveToString(best[0].pv[0]);
        } catch (Throwable t) {
            say("info string search error: " + t);     // a "go" must always be answered
            int[] buf = new int[256];
            if (pos.copy().genLegal(buf) > 0) answer = pos.moveToString(buf[0]);
        }
        synchronized (gate) {
            while (!released) try { gate.wait(); } catch (InterruptedException e) { break; }
        }
        say("bestmove " + answer);
    }

    private void report(SearchBoard pos, Engine.Line[] lines) {
        long ms = engine.elapsedMs(), nodes = engine.nodes();
        for (int k = 0; k < lines.length; k++) {
            Engine.Line l = lines[k];
            if (l == null) continue;
            StringBuilder sb = new StringBuilder("info depth ").append(l.depth).append(" seldepth ").append(l.selDepth);
            if (lines.length > 1) sb.append(" multipv ").append(k + 1);
            sb.append(l.isMate() ? " score mate " + l.mateIn() : " score cp " + l.score);
            sb.append(" nodes ").append(nodes).append(" nps ").append(nodes * 1000 / Math.max(1, ms))
              .append(" hashfull ").append(engine.hashFull()).append(" time ").append(ms).append(" pv");
            for (int m : l.pv) sb.append(' ').append(pos.moveToString(m));
            say(sb.toString());
        }
    }

    private void release() { synchronized (gate) { released = true; gate.notifyAll(); } }

    private void join() {
        try { if (searching != null) searching.get(); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        catch (ExecutionException e) { say("info string search error: " + e.getCause()); }
        searching = null;
    }

    /** Stop any running search and wait until it has printed its answer. */
    private void finish() {
        if (searching == null) return;
        engine.stop();
        release();
        join();
    }
}
