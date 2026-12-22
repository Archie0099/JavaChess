import java.util.*;
import java.util.function.*;

/**
 * Goes through a finished game and grades every move by how much it lowered the
 * mover's winning chances (not by raw pawns: losing a pawn when you are a queen
 * up hardly matters, losing one in an equal position does).
 */
final class Review {

    enum Grade {
        BOOK("Book move", "", 0xA88865), BEST("Best move", "", 0x81B64C), GOOD("Good", "", 0x81B64C),
        INACCURACY("Inaccuracy", "?!", 0xF0C15C), MISTAKE("Mistake", "?", 0xE6912C), BLUNDER("Blunder", "??", 0xCA3431);
        final String label, mark; final int rgb;
        Grade(String label, String mark, int rgb) { this.label = label; this.mark = mark; this.rgb = rgb; }
    }

    static final class Judged {
        Grade grade;
        String best = "";            // SAN of the engine's choice
        int bestFrom, bestTo;
        double loss;                 // winning chances given away, 0-100
    }

    /** White's evaluation (centipawns, mates as +-10000) before move 0, 1, 2 ... and after the last. */
    final int[] white;
    final Judged[] moves;
    final double[] accuracy = new double[2];
    final int[][] counts = new int[2][Grade.values().length];

    private Review(int n) { white = new int[n + 1]; moves = new Judged[n]; }

    /** Winning chances in percent for a score in centipawns (a logistic curve fitted to human games). */
    static double winChance(double cp) {
        return 100 / (1 + Math.exp(-0.00368208 * Math.max(-1500, Math.min(1500, cp))));
    }

    /**
     * @param progress told how many positions are done
     * @param cancelled checked between positions; the result is null when it turns true
     */
    static Review run(Engine e, String startFen, List<Move> played, long nodes, IntConsumer progress, BooleanSupplier cancelled) {
        List<String> coords = new ArrayList<>();
        for (Move m : played) coords.add(CrossCheck.coord(m));
        return runCoords(e, startFen, coords, nodes, progress, cancelled);
    }

    /** The same for moves written as e2e4, e7e8q ... (used by the browser version). */
    static Review runCoords(Engine e, String startFen, List<String> played, long nodes, IntConsumer progress, BooleanSupplier cancelled) {
        SearchBoard b = startFen == null ? SearchBoard.startpos() : SearchBoard.fromFEN(startFen);
        int n = played.size();
        Review r = new Review(n);
        int[] best = new int[n + 1];
        int[] did = new int[n];
        int[] buf = new int[256];
        boolean[] named = new boolean[n + 1];
        SearchBoard[] at = new SearchBoard[n + 1];
        for (int i = 0; i <= n; i++) {
            if (cancelled.getAsBoolean()) return null;
            int s;
            if (b.genLegal(buf) == 0) s = b.inCheck(b.side) ? -10_000 : 0;
            else if (i == n && (b.insufficientMaterial() || b.halfmove >= 100 || b.occurrences() >= 3)) s = 0;   // drawn; earlier on, play simply continued
            else {
                Engine.Line[] l = e.search(b, Engine.Limits.nodes(nodes), null);
                if (cancelled.getAsBoolean() || l.length == 0) return null;
                best[i] = l[0].pv[0];
                s = l[0].isMate() ? (l[0].score > 0 ? 10_000 : -10_000) : l[0].score;
            }
            r.white[i] = b.side == SearchBoard.WHITE ? s : -s;
            at[i] = b.copy();
            named[i] = e.book.nameOf(b) != null;
            if (i < n) { did[i] = b.parseMove(played.get(i)); b.make(did[i]); }
            progress.accept(i + 1);
        }
        double[] sum = new double[2];
        int[] cnt = new int[2];
        boolean book = startFen == null;
        for (int i = 0; i < n; i++) {
            int us = at[i].side, sign = us == SearchBoard.WHITE ? 1 : -1;
            Judged j = r.moves[i] = new Judged();
            j.loss = did[i] == best[i] ? 0
                    : Math.max(0, winChance(sign * r.white[i]) - winChance(sign * r.white[i + 1]));
            if (best[i] != 0) {
                j.best = San.of(at[i], best[i]);
                j.bestFrom = best[i] & 63;
                j.bestTo = (best[i] >>> 6) & 63;
            }
            book &= named[i + 1] && j.loss < 10;
            j.grade = book ? Grade.BOOK : did[i] == best[i] ? Grade.BEST : j.loss >= 30 ? Grade.BLUNDER
                    : j.loss >= 20 ? Grade.MISTAKE : j.loss >= 10 ? Grade.INACCURACY : Grade.GOOD;
            r.counts[us][j.grade.ordinal()]++;
            sum[us] += Math.max(0, Math.min(100, 103.1668 * Math.exp(-0.04354 * j.loss) - 3.1669));
            cnt[us]++;
        }
        for (int c = 0; c < 2; c++) r.accuracy[c] = cnt[c] == 0 ? 100 : sum[c] / cnt[c];
        return r;
    }
}
