import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Opening knowledge, from two files:
 *
 *   openings.txt  every named opening. Used ONLY to show the opening's name:
 *                 it includes traps and jokes such as the Fool's Mate.
 *   book.txt      the moves the engine may play by itself. Every one was
 *                 checked by the engine (see BookBuilder), and carries a weight.
 */
final class Book {
    private final Map<Long, String> names = new HashMap<>();
    private final Map<Long, int[]> moves = new HashMap<>();      // move, weight, move, weight ...

    Book() { this(read("openings.txt"), read("book.txt")); }

    /** From lines already loaded (the browser version downloads them itself). */
    Book(List<String> openings, List<String> book) {
        SearchBoard b = SearchBoard.startpos();
        String name = null;
        for (String line : openings) {
            if (line.startsWith("#")) { name = line.matches("# *[A-E]\\d\\d .*[A-Za-z].*") ? line.substring(1).trim() : null; continue; }
            if (line.isEmpty() || name == null) continue;
            while (b.plies() > 0) b.unmake();
            boolean ok = true;
            for (String mv : line.split("\\s+")) {
                int m = quickParse(b, mv);
                if (m == 0) { ok = false; break; }
                b.make(m);
            }
            if (ok) names.putIfAbsent(b.hash, name);
        }
        for (String line : book) {
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] p = line.split("\\s+");                      // hash move weight move weight ...
            int[] e = new int[p.length - 1];
            for (int i = 1; i + 1 < p.length; i += 2) {
                int from = SearchBoard.algToSq(p[i].substring(0, 2)), to = SearchBoard.algToSq(p[i].substring(2, 4));
                e[i - 1] = from | (to << 6);
                e[i] = Integer.parseInt(p[i + 1]);
            }
            moves.put(Long.parseLong(p[0].substring(0, 8), 16) << 32 | Long.parseLong(p[0].substring(8), 16), e);
        }
    }

    /** Opening lines never contain promotions, so from + to identifies the move. */
    static int quickParse(SearchBoard b, String mv) {
        if (mv.length() != 4) return b.parseMove(mv);
        int ft = SearchBoard.algToSq(mv.substring(0, 2)) | (SearchBoard.algToSq(mv.substring(2, 4)) << 6);
        return expand(b, ft);
    }

    private static int expand(SearchBoard b, int fromTo) {
        int[] buf = new int[256];
        int n = b.genMoves(buf);
        for (int i = 0; i < n; i++) {
            if ((buf[i] & 4095) != fromTo) continue;
            b.make(buf[i]);
            boolean ok = !b.inCheck(b.side ^ 1);
            b.unmake();
            return ok ? buf[i] : 0;
        }
        return 0;
    }

    /** Find a data file next to the classes, inside the jar, or in the current folder. */
    static List<String> read(String file) {
        List<String> out = new ArrayList<>();
        InputStream in = Book.class.getResourceAsStream("/" + file);
        try {
            if (in == null) {
                File f = new File(file);
                if (!f.exists()) return out;
                in = new FileInputStream(f);
            }
            try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                for (String line; (line = r.readLine()) != null; ) out.add(line.trim());
            }
        } catch (IOException e) {
            System.err.println("Could not read " + file + ": " + e);
        }
        return out;
    }

    /** "C50 Italian Game", or null when the position has no name. */
    String nameOf(SearchBoard b) { return names.get(b.hash); }

    Map<Long, String> names() { return names; }

    int size() { return moves.size(); }
    int namedPositions() { return names.size(); }

    /** A vetted book move, chosen at random by weight; 0 if out of book. */
    int pick(SearchBoard b, Random rng) {
        int[] e = moves.get(b.hash);
        if (e == null || b.occurrences() > 1) return 0;
        int total = 0;
        for (int i = 1; i < e.length; i += 2) total += e[i];
        int r = rng.nextInt(Math.max(1, total));
        for (int i = 0; i + 1 < e.length; i += 2) {
            r -= e[i + 1];
            if (r < 0) return expand(b, e[i]);
        }
        return 0;
    }
}
