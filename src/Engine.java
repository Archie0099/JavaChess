import java.util.*;
import java.util.function.Consumer;

/**
 * The chess engine: owns the hash table, the search threads, the clock and the
 * playing strength. Used by the window, by the UCI adapter and by the tests.
 *
 * Typical use:   Move m = new Engine().findBestMove(game, Level.HARD, null);
 */
public final class Engine {

    /** One line of analysis: moves, score for the side to move, search depth. */
    public static final class Line {
        final int[] pv;
        public final int score, depth, selDepth;
        Line(int[] pv, int score, int depth, int selDepth) {
            this.pv = pv; this.score = score; this.depth = depth; this.selDepth = selDepth;
        }
        public boolean isMate() { return Math.abs(score) > Searcher.MATE_BOUND; }
        /** Moves to mate: positive = side to move mates, negative = gets mated. */
        public int mateIn() {
            int plies = Searcher.MATE - Math.abs(score);
            return score > 0 ? (plies + 1) / 2 : -(plies + 1) / 2;
        }
    }

    /** What to stop at. Zero / false means "no such limit". */
    public static final class Limits {
        long softMs, hardMs, nodes;
        int depth = 100, multiPv = 1;
        boolean infinite;
        int[] searchMoves;                                       // look at these moves only (null = all)
        static Limits time(long ms)  { Limits l = new Limits(); l.softMs = l.hardMs = ms; return l; }
        static Limits depth(int d)   { Limits l = new Limits(); l.depth = d; return l; }
        static Limits nodes(long n)  { Limits l = new Limits(); l.nodes = n; return l; }
    }

    private final HashTable tt;
    private Searcher[] searchers;
    final Book book;
    private final Random rng = new Random();

    // read by the search threads
    int depthLimit, multiPv = 1;
    boolean stopOnMate;
    int[] searchMoves;
    private long startNs, softMs, hardMs, nodeLimit;
    private boolean fixedTime;
    private volatile boolean stopRequested;
    private Consumer<Line[]> listener;

    public Engine() { this(64, 1); }

    public Engine(int hashMb, int threads) { this(hashMb, threads, new Book()); }

    Engine(int hashMb, int threads, Book book) {
        this.book = book;
        tt = new HashTable(hashMb);
        setThreads(threads);
    }

    public void setThreads(int n) {
        searchers = new Searcher[Math.max(1, n)];
        for (int i = 0; i < searchers.length; i++) searchers[i] = new Searcher(this, tt, i);
    }
    public int setHash(int mb) { return tt.resize(mb); }

    /** Forget everything learned from earlier games. */
    public void newGame() {
        tt.clear();
        for (Searcher s : searchers) s.clearHistory();
    }

    /** Ask a running search to finish now. It still returns its best move so far. */
    public void stop() { stopRequested = true; }

    /**
     * Clear an earlier stop(). Call this on the thread that hands out searches,
     * before starting one, so a stop() that follows can never be lost.
     */
    public void prepareForSearch() { stopRequested = false; }

    // ------------------------------------------------------------------------
    //  Searching
    // ------------------------------------------------------------------------

    /**
     * Search the position and return the best lines, best first (empty when
     * there is no legal move). Blocks until done; progress goes to onDepth.
     */
    Line[] search(SearchBoard board, Limits lim, Consumer<Line[]> onDepth) {
        startNs = System.nanoTime();
        softMs = lim.softMs; hardMs = lim.hardMs; nodeLimit = lim.nodes;
        fixedTime = softMs == hardMs;
        depthLimit = Math.max(1, lim.depth);
        multiPv = Math.max(1, lim.multiPv);
        stopOnMate = !lim.infinite;
        searchMoves = lim.searchMoves;
        last = new Line[0];
        listener = onDepth;
        tt.newSearch();

        for (Searcher s : searchers) s.prepare(board.copy());
        helpersStop = false;
        for (int i = 1; i < searchers.length; i++) helpers.start(searchers[i]);
        try { searchers[0].run(); }
        finally {
            helpersStop = true;
            helpers.finish();
        }
        Searcher main = searchers[0];
        if (main.bestMove == 0) return new Line[0];
        // the last, unfinished iteration may have found something better
        if (last.length == 0 || last[0].pv[0] != main.bestMove) {
            Line better = new Line(main.bestPv.length > 0 ? main.bestPv : new int[]{main.bestMove},
                    main.bestScore, Math.max(1, main.depthDone), 0);
            List<Line> out = new ArrayList<>();
            out.add(better);
            for (Line l : last) if (l != null && l.pv[0] != better.pv[0] && out.size() < multiPv) out.add(l);
            last = out.toArray(new Line[0]);
        }
        return last;
    }

    private final Helpers helpers = new Helpers();

    static Thread daemon(Runnable r, String name) {
        Thread t = new Thread(null, r, name, 64L << 20);
        t.setDaemon(true);
        return t;
    }

    private volatile boolean helpersStop;
    private Line[] last = new Line[0];

    void report(Line[] lines) {
        last = lines;
        if (listener != null) listener.accept(lines);
    }

    long nodes() { long n = 0; for (Searcher s : searchers) n += s.nodes; return n; }
    long elapsedMs() { return (System.nanoTime() - startNs) / 1_000_000; }
    int hashFull() { return tt.fullness(); }

    boolean isTimed() { return hardMs > 0; }

    boolean shouldStop(Searcher s) {
        if (stopRequested) return true;
        if (s.id != 0) return helpersStop;
        if (nodeLimit > 0 && s.depthDone > 0 && s.nodes >= nodeLimit) return true;
        return hardMs > 0 && s.depthDone > 0 && elapsedMs() >= hardMs;
    }

    /** After an iteration: is another one worth starting? */
    boolean enoughTime(int stable, int scoreDrop, int depth) {
        if (nodeLimit > 0 && searchers[0].nodes >= nodeLimit) return true;
        if (softMs <= 0) return false;
        if (fixedTime) return elapsedMs() >= softMs;
        // spend less on an obvious move, more when the score is falling
        double f = stable >= 6 ? 0.55 : stable >= 3 ? 0.8 : stable >= 1 ? 1.0 : 1.35;
        if (depth > 6) f *= scoreDrop > 40 ? 1.6 : scoreDrop > 15 ? 1.25 : 1.0;
        return elapsedMs() >= softMs * f * 0.62;
    }

    // ------------------------------------------------------------------------
    //  Playing against a person
    // ------------------------------------------------------------------------

    /**
     * Pick a move for the side to move in a real game at the given strength.
     * Null only when the game has no legal moves.
     */
    public Move findBestMove(Game game, Level level, Consumer<Line[]> onDepth) {
        SearchBoard b = boardFromGame(game);
        List<Move> legal = game.getAllLegalMoves(game.getCurrentPlayer());
        if (legal.isEmpty()) return null;
        Move mv = toMove(chooseMove(b, level, Long.MAX_VALUE, onDepth), legal);
        return mv != null ? mv : legal.get(0);
    }

    /** The same on an engine board, using at most maxMs. Returns 0 if there is no legal move. */
    int chooseMove(SearchBoard b, Level level, long maxMs, Consumer<Line[]> onDepth) {
        int m = level.bookPlies > b.plies() ? book.pick(b, rng) : 0;
        return m != 0 ? m : pickMove(b, level, maxMs, onDepth);
    }

    private int pickMove(SearchBoard b, Level level, long maxMs, Consumer<Line[]> onDepth) {
        Limits lim = new Limits();
        lim.softMs = lim.hardMs = Math.max(20, Math.min(maxMs, level.timeMs));
        lim.depth = level.depth;
        lim.nodes = level.nodes;
        lim.multiPv = level.spread > 0 ? 8 : 1;
        Line[] lines = search(b, lim, onDepth);
        if (lines.length == 0) return 0;
        if (level.spread <= 0) return lines[0].pv[0];
        // weaker levels: each candidate gets a random nudge, so slightly (or, at the
        // lowest levels, badly) worse moves are sometimes preferred
        int best = lines[0].pv[0];
        double top = Double.NEGATIVE_INFINITY;
        for (Line l : lines) {
            if (l == null) continue;
            double v = Math.max(-1500, Math.min(1500, l.score)) + rng.nextGaussian() * level.spread;
            if (v > top) { top = v; best = l.pv[0]; }
        }
        return best;
    }

    // ------------------------------------------------------------------------
    //  Conversion between the two boards
    // ------------------------------------------------------------------------

    /** Engine board for a game, with its moves replayed so repetitions are known. */
    static SearchBoard boardFromGame(Game game) {
        String fen = game.toFEN();
        SearchBoard b = game.getStartFen() == null ? SearchBoard.startpos() : SearchBoard.fromFEN(game.getStartFen());
        for (Move mv : game.getHistory()) {
            int m = b.parseMove(CrossCheck.coord(mv));
            if (m == 0) return SearchBoard.fromFEN(fen);
            b.make(m);
        }
        SearchBoard now = SearchBoard.fromFEN(fen);
        return now.hash == b.hash ? b : now;     // differs only if someone edited the board directly
    }

    static Move toMove(int m, List<Move> legal) {
        if (m == 0) return null;
        for (Move mv : legal) {
            if (mv.from.row * 8 + mv.from.col != (m & 63) || mv.to.row * 8 + mv.to.col != ((m >>> 6) & 63)) continue;
            int pr = (m >>> 12) & 15;
            if (pr == 0 ? !mv.isPromotion : mv.isPromotion && ".PNBRQKPNBRQK".charAt(pr) == mv.promotion) return mv;
        }
        return null;
    }
}
