import java.util.*;
import org.teavm.jso.JSBody;
import org.teavm.jso.JSExport;

/**
 * The browser version's door to the Java code. TeaVM compiles this class, and
 * everything it uses from ../src, to WebAssembly. The page loads it twice: once
 * for the rules (instant answers) and once in a background worker for the engine.
 *
 * Everything goes in and out as plain strings: moves as "e2e4 e7e5", answers as JSON.
 */
public final class WebMain {
    private static Engine engine;
    private static Book book;

    public static void main(String[] args) { }

    /** Call first. Both texts may be empty; without them there are no names and no book moves. */
    @JSExport public static void setup(String names, String bookText, int hashMb) {
        book = new Book(new ArrayList<>(), lines(bookText));
        for (String l : lines(names))                            // "hash name", prepared by NameIndex
            if (l.length() > 17) book.names().put(Long.parseLong(l.substring(0, 8), 16) << 32 | Long.parseLong(l.substring(8, 16), 16), l.substring(17));
        if (hashMb > 0) engine = new Engine(hashMb, 1, book);
    }

    private static List<String> lines(String text) {
        List<String> out = new ArrayList<>();
        int from = 0;
        while (from < text.length()) {
            int to = text.indexOf('\n', from);
            if (to < 0) to = text.length();
            out.add(text.substring(from, to).trim());
            from = to + 1;
        }
        return out;
    }

    private static List<String> split(String moves) {
        List<String> out = new ArrayList<>();
        for (String m : moves.split(" ")) if (!m.isEmpty()) out.add(m);
        return out;
    }

    private static SearchBoard start(String fen) {
        return fen.isEmpty() ? SearchBoard.startpos() : SearchBoard.fromFEN(fen);
    }

    // ------------------------------------------------------------------------
    //  Rules (main page)
    // ------------------------------------------------------------------------

    /**
     * Everything the page needs to show a game: the board after every half-move,
     * notation, opening names, and the legal moves and state at half-move `ply`.
     */
    @JSExport public static String game(String fen, String moves, int ply) {
        try {
            SearchBoard b = start(fen);
            List<String> list = split(moves);
            StringBuilder boards = new StringBuilder(), san = new StringBuilder(), names = new StringBuilder(), checks = new StringBuilder();
            String at = "";
            String name = null;
            for (int i = 0; ; i++) {
                String n = fen.isEmpty() && book != null ? book.nameOf(b) : null;
                if (n != null) name = n;
                String sep = i > 0 ? "," : "";
                boards.append(sep).append('"').append(squares(b)).append('"');
                names.append(sep).append(name == null ? "null" : quote(name));
                checks.append(sep).append(b.inCheck(b.side) ? b.kingSq[b.side] : -1);
                if (i == ply) at = state(b);
                if (i == list.size()) break;
                int m = b.parseMove(list.get(i));
                if (m == 0) return error("Illegal move " + list.get(i));
                san.append(sep).append(quote(San.of(b, m)));
                b.make(m);
            }
            return "{\"boards\":[" + boards + "],\"san\":[" + san + "],\"names\":[" + names + "],\"checks\":[" + checks + "]," + at + "}";
        } catch (IllegalArgumentException e) { return error(e.getMessage()); }
    }

    private static String squares(SearchBoard b) {
        char[] c = new char[64];
        for (int s = 0; s < 64; s++) c[s] = ".PNBRQKpnbrqk".charAt(b.sq[s]);
        return new String(c);
    }

    private static String state(SearchBoard b) {
        int[] buf = new int[256];
        int n = b.genLegal(buf);
        StringBuilder legal = new StringBuilder();
        for (int i = 0; i < n; i++) legal.append(i > 0 ? " " : "").append(b.moveToString(buf[i]));
        String result = "", reason = "";
        if (n == 0 && b.inCheck(b.side)) { result = b.side == SearchBoard.WHITE ? "0-1" : "1-0"; reason = "By checkmate"; }
        else if (n == 0) { result = "1/2-1/2"; reason = "By stalemate"; }
        else if (b.halfmove >= 100) { result = "1/2-1/2"; reason = "By the 50-move rule"; }
        else if (b.occurrences() >= 3) { result = "1/2-1/2"; reason = "By threefold repetition"; }
        else if (b.insufficientMaterial()) { result = "1/2-1/2"; reason = "By insufficient material"; }
        return "\"white\":" + (b.side == SearchBoard.WHITE) + ",\"legal\":\"" + legal + "\",\"result\":\"" + result
                + "\",\"reason\":\"" + reason + "\",\"fen\":\"" + b.toFEN() + "\",\"bareWhite\":" + (b.occ[0] == b.bb[6])
                + ",\"bareBlack\":" + (b.occ[1] == b.bb[12]);
    }

    /** Read PGN or FEN text. */
    @JSExport public static String open(String text) {
        text = text.trim();
        try {
            if (text.matches("(?s)[1-8pnbrqkPNBRQK]+(/[1-8pnbrqkPNBRQK]+){7}.*"))
                return "{\"fen\":" + quote(new Game(text).toFEN()) + ",\"moves\":\"\",\"white\":\"White\",\"black\":\"Black\",\"result\":\"*\"}";
            Pgn.Loaded l = Pgn.read(text);
            if (l.game.totalPlies() == 0 && l.game.getStartFen() == null) return error("No moves found");
            StringBuilder m = new StringBuilder();
            for (Move mv : l.game.getAllMoves()) m.append(m.length() > 0 ? " " : "").append(CrossCheck.coord(mv));
            String w = l.tags.get("White"), b = l.tags.get("Black");
            return "{\"fen\":" + quote(l.game.getStartFen() == null ? "" : l.game.getStartFen()) + ",\"moves\":\"" + m + "\",\"white\":"
                    + quote(w == null ? "White" : w) + ",\"black\":" + quote(b == null ? "Black" : b) + ",\"result\":" + quote(l.result) + "}";
        } catch (IllegalArgumentException e) { return error(e.getMessage()); }
    }

    @JSExport public static String pgn(String fen, String moves, String white, String black, String result, String date) {
        Game g = fen.isEmpty() ? new Game() : new Game(fen);
        for (String c : split(moves))
            for (Move m : g.getAllLegalMoves(g.getCurrentPlayer()))
                if (CrossCheck.coord(m).equals(c)) { g.makeMove(m); break; }
        String known = g.getPGNResult();
        return Pgn.write(g, white, black, known.equals("*") ? result : known, date);
    }

    // ------------------------------------------------------------------------
    //  Engine (background worker)
    // ------------------------------------------------------------------------

    private static SearchBoard replay(String fen, String moves) {
        SearchBoard b = start(fen);
        for (String m : split(moves)) b.make(b.parseMove(m));
        return b;
    }

    @JSExport public static void newGame() { engine.newGame(); }

    /** @param level index into Level; @param maxMs time cap, 0 for none */
    @JSExport public static String move(String fen, String moves, int level, int maxMs) {
        SearchBoard b = replay(fen, moves);
        int m = engine.chooseMove(b, Level.values()[level], maxMs > 0 ? maxMs : Long.MAX_VALUE, null);
        return m == 0 ? "" : b.moveToString(m);
    }

    /** Search for ms milliseconds and describe the best lines. Repeating it goes deeper: the hash table is kept. */
    @JSExport public static String analyse(String fen, String moves, int ms, int lines) {
        SearchBoard b = replay(fen, moves);
        Engine.Limits lim = Engine.Limits.time(ms);
        lim.multiPv = lines;
        Engine.Line[] found = engine.search(b, lim, null);
        int number = 1;
        if (!fen.isEmpty()) {
            String[] p = fen.split(" ");
            if (p.length > 5) number = Integer.parseInt(p[5]);
        }
        boolean blackFirst = !fen.isEmpty() && start(fen).side == SearchBoard.BLACK;
        int ply = b.plies() + (blackFirst ? 1 : 0) + 2 * (number - 1);
        StringBuilder sb = new StringBuilder("{\"nodes\":" + engine.nodes() + ",\"lines\":[");
        int sign = b.side == SearchBoard.WHITE ? 1 : -1;
        boolean first = true;
        for (Engine.Line l : found) {
            if (l == null) continue;
            sb.append(first ? "" : ",").append("{\"depth\":").append(l.depth)
              .append(",\"cp\":").append(l.isMate() ? (l.score > 0 ? 10_000 : -10_000) * sign : l.score * sign)
              .append(",\"mate\":").append(l.isMate() ? l.mateIn() * sign : 0)
              .append(",\"move\":\"").append(b.moveToString(l.pv[0])).append("\",\"text\":").append(quote(San.line(b, l.pv, ply, 10))).append('}');
            first = false;
        }
        return sb.append("]}").toString();
    }

    @JSBody(params = {"done", "total"}, script = "self.postMessage({progress: done / total});")
    private static native void progress(int done, int total);

    @JSExport public static String review(String fen, String moves, int nodes) {
        List<String> list = split(moves);
        Review r = Review.runCoords(engine, fen.isEmpty() ? null : fen, list, nodes, done -> progress(done, list.size() + 1), () -> false);
        if (r == null) return error("The review could not be finished");
        StringBuilder sb = new StringBuilder("{\"accuracy\":[" + Math.round(r.accuracy[0]) + "," + Math.round(r.accuracy[1]) + "],\"cp\":[");
        for (int i = 0; i < r.white.length; i++) sb.append(i > 0 ? "," : "").append(r.white[i]);
        sb.append("],\"moves\":[");
        for (int i = 0; i < r.moves.length; i++) {
            Review.Judged j = r.moves[i];
            sb.append(i > 0 ? "," : "").append("{\"grade\":\"").append(j.grade.name().toLowerCase()).append("\",\"label\":").append(quote(j.grade.label))
              .append(",\"mark\":\"").append(j.grade.mark).append("\",\"best\":").append(quote(j.best))
              .append(",\"from\":").append(j.bestFrom).append(",\"to\":").append(j.bestTo).append('}');
        }
        return sb.append("]}").toString();
    }

    /** Checks the compiled code against known results. Returns "ok" or what went wrong. */
    @JSExport public static String selfTest() {
        long a = SearchBoard.fromFEN("r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1").perft(3);
        long b = SearchBoard.fromFEN("8/2p5/3p4/KP5r/1R3p1k/8/4P1P1/8 w - - 0 1").perft(4);
        if (a != 97_862 || b != 43_238) return "move generator: " + a + " " + b;
        SearchBoard.startpos().perftAudit(2);
        return "ok";
    }

    // ------------------------------------------------------------------------

    private static String error(String s) { return "{\"error\":" + quote(s) + "}"; }

    private static String quote(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') sb.append('\\').append(c);
            else if (c < 32) sb.append(' ');
            else sb.append(c);
        }
        return sb.append('"').toString();
    }
}
