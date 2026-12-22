import java.io.*;
import java.util.*;

/**
 * Engine and rules regression tests. Each part is independent, so they can run
 * at the same time:   java EngineTest rules | mates | tactics | uci | all
 */
public class EngineTest {
    static int fails = 0;

    static void check(boolean ok, String what) {
        System.out.println((ok ? "  ok    " : "  FAIL  ") + what);
        if (!ok) fails++;
    }

    public static void main(String[] a) throws Exception {
        String part = a.length > 0 ? a[0] : "all";
        boolean all = part.equals("all");
        if (all || part.equals("rules"))   rules();
        if (all || part.equals("mates"))   mates();
        if (all || part.equals("tactics")) tactics();
        if (all || part.equals("uci"))     uci();
        System.out.println(fails == 0 ? "ALL ENGINE TESTS PASSED (" + part + ")" : fails + " FAILURES (" + part + ")");
        System.exit(fails == 0 ? 0 : 1);
    }

    static Game played(String... moves) {
        Game g = new Game();
        for (String mv : moves) {
            Move m = Engine.toMove(Engine.boardFromGame(g).parseMove(mv), g.getAllLegalMoves(g.getCurrentPlayer()));
            if (m == null || !g.makeMove(m)) throw new IllegalStateException("bad test move " + mv);
        }
        return g;
    }

    static int score(Engine e, String fen, int depth) {
        Engine.Line[] l = e.search(SearchBoard.fromFEN(fen), Engine.Limits.depth(depth), null);
        return l[0].score;
    }

    // ------------------------------------------------------------------------

    static void rules() {
        System.out.println("rules:");
        Game g = played("e2e4","e7e5","g1f3","g8f6","f3g1","f6g8","g1f3","g8f6","f3g1","f6g8");
        check(g.isDrawByThreefold(), "threefold counts a position first reached by a double pawn push");
        g = played("e2e4","e7e5","e1e2","a7a6","e2e1","a6a5","h2h3","a5a4",
                   "h1h2","b8c6","h2h1","c6b8","h1h2","b8c6","h2h1","c6b8");
        check(g.isDrawByThreefold(), "threefold ignores a rook that moved after castling was already lost");
        g = played("g1f3","g8f6","h1g1","h8g8","g1h1","g8h8","f3g1","f6g8");
        check(!g.isDrawByThreefold() && !g.isGameOver(), "losing the right to castle makes a different position");
        g.undo(); g.undo(); g.redo(); g.redo();
        check(g.getPositionCounts().size() == 9 && !g.isDrawByThreefold(), "undo + redo rebuilds the repetition record");

        check(SearchBoard.fromFEN("4k3/8/8/8/8/8/8/4K3 w KQkq - 0 1").castle == 0, "castling rights without rooks are dropped");
        for (String bad : new String[]{"8/8/8/8/8/8/8/4K3 w - - 0 1", "4k3/8/8/8/8/8/8/4K2R/8 w - - 0 1", "",
                "P3k3/8/8/8/8/8/8/4K3 w - - 0 1", "4k3/4R3/8/8/8/8/8/4K3 w - - 0 1", "4k3/9/8/8/8/8/8/4K3 w - - 0 1"}) {
            boolean refused = false;
            try { SearchBoard.fromFEN(bad); } catch (IllegalArgumentException e) { refused = true; }
            check(refused, "impossible position refused: \"" + bad + "\"");
        }
        String fen = "rnbqkbnr/ppp1p1pp/8/3pPp2/8/8/PPPP1PPP/RNBQKBNR w KQkq f6 0 3";
        check(new Game(fen).toFEN().equals(fen), "FEN with en passant survives a round trip");
        check(new Game("rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq e3 0 1").toFEN().contains(" - "),
                "en-passant square nobody can use is dropped");

        Game san = new Game("r3k2r/8/8/8/8/8/1p6/R3K2R b KQkq - 0 1");
        check(san.findSAN("bxa1=N").promotion == 'N' && san.findSAN("O-O-O").isCastling && san.findSAN("0-0") != null
                && san.findSAN("Kd4") == null, "SAN is read back correctly");

        Engine e = new Engine(16, 1);
        int[] s = { score(e, "8/8/4k3/8/8/3NKN2/8/8 w - - 0 1", 8), score(e, "8/8/4k3/8/4B3/4KB2/8/8 w - - 0 1", 8) };
        check(s[0] == 0 && s[1] == 0, "two knights, or two same-coloured bishops, score as a dead draw");
        check(score(e, "7k/8/6K1/8/8/8/8/R7 w - - 99 80", 4) > 31_000, "mate on the 100th half-move beats the 50-move rule");
        check(score(e, "7k/8/8/8/8/8/R7/K7 w - - 99 80", 4) == 0, "otherwise the 50-move draw is seen");

        // the same position must score the same with colours swapped
        Random rng = new Random(5);
        int[] buf = new int[256];
        Eval ev = new Eval();
        int bad = 0;
        for (int k = 0; k < 400; k++) {
            SearchBoard b = SearchBoard.startpos();
            for (int i = rng.nextInt(120); i > 0; i--) {
                int n = b.genLegal(buf);
                if (n == 0) break;
                b.make(buf[rng.nextInt(n)]);
            }
            SearchBoard m = SearchBoard.fromFEN(mirror(b.toFEN()));
            if (ev.evaluate(b) != ev.evaluate(m)) { if (bad++ == 0) System.out.println("        e.g. " + b.toFEN() + "  " + ev.evaluate(b) + " vs " + ev.evaluate(m)); }
        }
        check(bad == 0, "evaluation treats White and Black identically (" + bad + " of 400 differ)");

        // a repetition nobody claimed: the game went on, so the next move still deserves a verdict
        Game rep = played("e2e4","e7e5","g1f3","b8c6","f3g1","c6b8","g1f3","b8c6","f3g1","c6b8","f1a6");
        Review rv = Review.run(e, null, rep.getAllMoves(), 3000, i -> { }, () -> false);
        check(!rv.moves[10].best.isEmpty() && rv.moves[10].grade.ordinal() >= Review.Grade.INACCURACY.ordinal(),
                "review judges moves played after an unclaimed repetition");

        // SEE against known exchanges
        SearchBoard b = SearchBoard.fromFEN("1k1r4/1pp4p/p7/4p3/8/P5P1/1PP4P/2K1R3 w - - 0 1");
        check(b.seeAtLeast(b.parseMove("e1e5"), 100) && !b.seeAtLeast(b.parseMove("e1e5"), 101), "exchange count: free pawn = 100");
        b = SearchBoard.fromFEN("1k1r3q/1ppn3p/p4b2/4p3/8/P2N2P1/1PP1R1BP/2K1Q3 w - - 0 1");
        check(!b.seeAtLeast(b.parseMove("d3e5"), 0) && b.seeAtLeast(b.parseMove("d3e5"), -220), "exchange count: knight for pawn = -220");
    }

    static String mirror(String fen) {
        String[] p = fen.split(" ");
        String[] rows = p[0].split("/");
        StringBuilder sb = new StringBuilder();
        for (int i = 7; i >= 0; i--) sb.append(swap(rows[i])).append(i > 0 ? "/" : "");
        String c = swap(p[2]);
        StringBuilder rights = new StringBuilder();
        for (char ch : "KQkq".toCharArray()) if (c.indexOf(ch) >= 0) rights.append(ch);
        String ep = p[3].equals("-") ? "-" : "" + p[3].charAt(0) + (char) ('1' + '8' - p[3].charAt(1));
        return sb + (p[1].equals("w") ? " b " : " w ") + (rights.length() == 0 ? "-" : rights) + " " + ep + " " + p[4] + " 1";
    }
    static String swap(String s) {
        StringBuilder sb = new StringBuilder();
        for (char ch : s.toCharArray()) sb.append(Character.isUpperCase(ch) ? Character.toLowerCase(ch) : Character.toUpperCase(ch));
        return sb.toString();
    }

    // ------------------------------------------------------------------------

    /**
     * Win basic endings inside the 50-move limit. The attacker searches 60,000 positions a
     * move; the two bishop endings, the hardest ones, get 300,000 (what a strong level uses).
     * Random starts won that way: bishop + knight 54 of 55, two bishops 43 of 43. With far
     * fewer positions it often runs into the 50-move rule instead.
     */
    static void mates() {
        System.out.println("mates (the engine plays both sides):");
        String[][] t = {
            {"queen",           "4k3/8/8/8/8/8/3Q4/4K3 w - - 0 1", "30"},
            {"rook",            "7k/8/8/8/8/8/8/R4K2 w - - 0 1", "50"},
            {"two rooks",       "4k3/8/8/8/8/8/8/R3K2R w - - 0 1", "25"},
            {"two bishops",     "4k3/8/8/8/8/8/8/2B1KB2 w - - 0 1", "60"},
            {"bishop + knight", "4k3/8/8/8/8/8/8/2B1K1N1 w - - 0 1", "90"},
            {"pawn",            "4k3/8/4K3/4P3/8/8/8/8 w - - 0 1", "60"},
        };
        for (String[] c : t) {
            Engine e = new Engine(64, 1), defender = new Engine(16, 1);
            SearchBoard b = SearchBoard.fromFEN(c[1]);
            int[] buf = new int[256];
            int plies = 0, max = Integer.parseInt(c[2]);
            while (b.genLegal(buf) > 0 && plies < max + 20 && b.halfmove < 100 && b.occurrences() < 3) {
                int nodes = b.side == SearchBoard.BLACK ? 20_000 : c[0].contains("bishop") ? 300_000 : 60_000;
                b.make((b.side == SearchBoard.WHITE ? e : defender).search(b, Engine.Limits.nodes(nodes), null)[0].pv[0]);
                plies++;
            }
            boolean mate = b.genLegal(buf) == 0 && b.inCheck(b.side);
            check(mate && plies <= max, c[0] + ": " + (mate ? "mate in " + (plies + 1) / 2 + " moves" : "NOT won") + " (limit " + max / 2 + ")");
        }
    }

    /** Well-known test positions with one clearly best move. */
    static void tactics() {
        System.out.println("tactics (800,000 positions each):");
        String[][] t = {
            {"1k1r4/pp1b1R2/3q2pp/4p3/2B5/4Q3/PPP2B2/2K5 b - - 0 1", "d6d1"},
            {"2rr3k/pp3pp1/1nnqbN1p/3pN3/2pP4/2P3Q1/PPB4P/R4RK1 w - - 0 1", "g3g6"},
            {"r1bq2rk/pp3pbp/2p1p1pQ/7P/3P4/2PB1N2/PP3PPR/2KR4 w - - 0 1", "h6h7"},
            {"5k2/6pp/p1qN4/1p1p4/3P4/2PKP2Q/PP3r2/3R4 b - - 0 1", "c6c4"},
            {"7k/p7/1R5K/6r1/6p1/6P1/8/8 w - - 0 1", "b6b7"},
            {"rnbqkb1r/pppp1ppp/8/4P3/6n1/7P/PPPNPPP1/R1BQKBNR b KQkq - 0 1", "g4e3"},
            {"r4q1k/p2bR1rp/2p2Q1N/5p2/5p2/2P5/PP3PPP/R5K1 w - - 0 1", "e7f7"},
            {"3q1rk1/p4pp1/2pb3p/3p4/6Pr/1PNQ4/P1PB1PP1/4RRK1 b - - 0 1", "d6h2"},
            {"2br2k1/2q3rn/p2NppQ1/2p1P3/Pp5R/4P3/1P3PPP/3R2K1 w - - 0 1", "h4h7"},
            {"r1b1kb1r/3q1ppp/pBp1pn2/8/Np3P2/5B2/PPP3PP/R2Q1RK1 w kq - 0 1", "f3c6"},
            {"8/k7/3p4/p2P1p2/P2P1P2/8/8/K7 w - - 0 1", "a1b1"},
            {"8/7p/5k2/5p2/p1p2P2/Pr1pPK2/1P1R3P/8 b - - 0 1", "b3b2"},
        };
        int ok = 0;
        for (String[] c : t) {
            Engine e = new Engine(32, 1);
            SearchBoard b = SearchBoard.fromFEN(c[0]);
            String got = b.moveToString(e.search(b, Engine.Limits.nodes(800_000), null)[0].pv[0]);
            if (got.equals(c[1])) ok++; else System.out.println("        missed " + c[1] + " (played " + got + ") in " + c[0]);
        }
        check(ok >= t.length - 1, ok + " of " + t.length + " solved");
    }

    // ------------------------------------------------------------------------

    static void uci() throws Exception {
        System.out.println("uci:");
        String exe = System.getProperty("java.home") + File.separator + "bin" + File.separator + "java";
        String cmd = exe + "|-Xmx400m|-cp|" + System.getProperty("java.class.path") + "|UCI";
        Process p = new ProcessBuilder(cmd.split("\\|")).redirectErrorStream(true).start();
        Writer out = new OutputStreamWriter(p.getOutputStream());
        BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream()));
        send(out, "uci"); until(in, "uciok");
        send(out, "setoption name OwnBook value false");

        String mateInOne = "position fen 6k1/5ppp/8/8/8/8/8/R3K3 w - - 0 1";
        send(out, mateInOne, "go infinite");
        Thread.sleep(700);
        send(out, "isready");
        List<String> got = until(in, "readyok");
        check(!has(got, "bestmove"), "'go infinite' stays silent until 'stop', even with a mate found");
        send(out, "stop");
        check(has(until(in, "bestmove"), "bestmove a1a8"), "... and then gives the mate");

        send(out, "position startpos", "go infinite", "stop");
        check(has(until(in, "bestmove"), "bestmove"), "an immediate 'stop' is never lost");

        long t0 = System.nanoTime();
        send(out, "position startpos", "go wtime 0 btime 0"); until(in, "bestmove");
        send(out, "go wtime 5 btime 5"); until(in, "bestmove");
        check(ms(t0) < 600, "moves at once with no time left (" + ms(t0) + " ms for two moves)");

        t0 = System.nanoTime();
        send(out, "go movetime 300"); until(in, "bestmove");
        check(ms(t0) >= 200 && ms(t0) < 450, "movetime 300 respected (" + ms(t0) + " ms)");

        send(out, "position startpos moves e2e4 e7e5");
        List<Long> took = new ArrayList<>();
        for (int i = 0; i < 40; i++) { t0 = System.nanoTime(); send(out, "go movetime 1"); until(in, "bestmove"); took.add(ms(t0)); }
        Collections.sort(took);
        check(took.get(20) <= 12, "answers without delay when asked to hurry (typically " + took.get(20) + " ms)");

        send(out, "go depth 6");
        check(has(until(in, "bestmove"), "info depth 6 "), "'go depth 6' reaches depth 6");
        send(out, "position fen total rubbish", "go nodes 2000");
        check(!has(until(in, "bestmove"), "bestmove 0000"), "a nonsense position falls back to the start");
        send(out, "position", "go depth", "setoption name Hash value x", "position fen", "go nodes 500");
        until(in, "bestmove"); until(in, "bestmove");
        send(out, "isready"); until(in, "readyok");
        check(p.isAlive(), "survives malformed commands");
        send(out, "position fen 7k/5Q2/6K1/8/8/8/8/8 b - - 0 1", "go depth 3");
        check(has(until(in, "bestmove"), "bestmove 0000"), "answers 0000 when there is no legal move");

        send(out, "setoption name Threads value 2", "position startpos moves e2e4 e7e5", "go movetime 500");
        check(!has(until(in, "bestmove"), "bestmove 0000"), "two search threads work");
        send(out, "setoption name MultiPV value 3", "go depth 6");
        check(has(until(in, "bestmove"), "multipv 3"), "MultiPV reports three lines");
        send(out, "setoption name MultiPV value 1", "position startpos", "go depth 5 searchmoves a2a3 h2h3");
        String only = until(in, "bestmove").toString();
        check(only.contains("bestmove a2a3") || only.contains("bestmove h2h3"), "'searchmoves' is respected");
        send(out, "setoption name Hash value 2048", "go depth 4");
        check(!has(until(in, "bestmove"), "bestmove 0000"), "asking for more hash memory than there is does not stop the engine");
        Process q = new ProcessBuilder(cmd.split("\\|")).redirectErrorStream(true).start();
        Writer qo = new OutputStreamWriter(q.getOutputStream());
        send(qo, "position startpos", "go infinite");
        Thread.sleep(1200);
        qo.close();
        Thread drain = new Thread(() -> { try { while (q.getInputStream().read() >= 0) { } } catch (IOException ignored) { } });
        drain.setDaemon(true);
        drain.start();
        check(q.waitFor(4, java.util.concurrent.TimeUnit.SECONDS), "stops when the chess program goes away during 'go infinite'");
        q.destroyForcibly();
        send(out, "quit");
        check(p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS), "quits cleanly");
    }

    static long ms(long t0) { return (System.nanoTime() - t0) / 1_000_000; }
    static void send(Writer out, String... lines) throws IOException { for (String s : lines) out.write(s + "\n"); out.flush(); }
    static boolean has(List<String> lines, String part) { for (String s : lines) if (s.contains(part)) return true; return false; }
    static List<String> until(BufferedReader in, String prefix) throws IOException {
        List<String> got = new ArrayList<>();
        for (String s; (s = in.readLine()) != null; ) { got.add(s); if (s.startsWith(prefix)) return got; }
        throw new IOException("engine exited while waiting for " + prefix + ": " + got);
    }
}
