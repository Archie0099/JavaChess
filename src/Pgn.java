import java.text.SimpleDateFormat;
import java.util.*;
import java.util.regex.*;

/** Reads and writes games in PGN, the standard text format for chess games. */
final class Pgn {
    private Pgn() { }

    /** @param result "1-0", "0-1", "1/2-1/2" or "*" (covers resignation and time, which the board cannot know) */
    static String write(Game g, String white, String black, String result) {
        return write(g, white, black, result, new SimpleDateFormat("yyyy.MM.dd").format(new Date()));
    }

    static String write(Game g, String white, String black, String result, String date) {
        StringBuilder sb = new StringBuilder();
        tag(sb, "Event", "JavaChess game");
        tag(sb, "Site", "Local");
        tag(sb, "Date", date);
        tag(sb, "Round", "-");
        tag(sb, "White", white);
        tag(sb, "Black", black);
        tag(sb, "Result", result);
        if (g.getStartFen() != null) { tag(sb, "SetUp", "1"); tag(sb, "FEN", g.getStartFen()); }
        sb.append('\n');
        List<String> san = g.getSANHistory();
        int ply = g.getStartSide() == PieceColor.BLACK ? 1 : 0, col = 0;
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < san.size(); i++, ply++) {
            String num = ply % 2 == 0 ? (g.getStartFullmove() + ply / 2) + ". " : i == 0 ? (g.getStartFullmove() + ply / 2) + "... " : "";
            for (String w : (num + san.get(i)).split(" ")) col = word(body, w, col);
        }
        word(body, result, col);
        return sb.append(body).append('\n').toString();
    }

    private static int word(StringBuilder sb, String w, int col) {
        if (col + w.length() + 1 > 80) { sb.append('\n'); col = 0; }
        if (col > 0) { sb.append(' '); col++; }
        sb.append(w);
        return col + w.length();
    }

    private static void tag(StringBuilder sb, String k, String v) {
        sb.append('[').append(k).append(" \"").append(v.replace("\\", "\\\\").replace("\"", "\\\"")).append("\"]\n");
    }

    static final class Loaded {
        Game game;
        final Map<String, String> tags = new LinkedHashMap<>();
        String result = "*";
    }

    /**
     * Read the first game in the text. Comments, variations and annotations are skipped.
     * @throws IllegalArgumentException naming the first move that makes no sense
     */
    static Loaded read(String text) {
        Loaded out = new Loaded();
        text = text.replace("\uFEFF", "").replace("\r", "");
        Matcher t = Pattern.compile("\\G\\s*\\[(\\w+)\\s+\"((?:\\\\.|[^\"\\\\])*)\"\\s*\\]").matcher(text);
        int end = 0;
        while (t.find()) { out.tags.put(t.group(1), t.group(2).replaceAll("\\\\(.)", "$1")); end = t.end(); }
        String fen = out.tags.get("FEN");
        out.game = fen == null ? new Game() : new Game(fen);

        String body = text.substring(end).replaceAll("(?s)\\{.*?\\}", " ").replaceAll(";[^\\n]*", " ");
        int depth = 0;
        StringBuilder flat = new StringBuilder();
        for (char c : body.toCharArray()) {
            if (c == '(') depth++;
            else if (c == ')') { if (depth > 0) depth--; flat.append(' '); }
            else if (depth == 0) flat.append(c);
        }
        for (String w : flat.toString().trim().split("\\s+")) {
            w = w.replaceFirst("^\\d+\\.+", "");
            if (w.isEmpty() || w.startsWith("$") || w.matches("\\d+|\\.+|[!?]+|e\\.p\\.")) continue;
            if (w.matches("1-0|0-1|1/2-1/2|\\*")) { out.result = w; break; }
            if (w.startsWith("[")) break;                               // the next game in the file
            Move m = out.game.findSAN(w);
            if (m == null || !out.game.makeMove(m))
                throw new IllegalArgumentException("Cannot play \"" + w + "\" after " + out.game.getHistory().size() + " half-moves");
        }
        return out;
    }
}
