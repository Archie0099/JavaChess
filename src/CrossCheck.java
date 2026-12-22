import java.util.*;

/**
 * The project has two independent rule engines: Game (objects, used by the
 * window) and SearchBoard (bitboards, used by the engine). This plays random
 * games on both at once and checks, at every single position, that they agree on
 *   - every legal move, including which piece a pawn promotes to
 *   - check, and every kind of draw (50 moves, repetition, material)
 *   - move notation (both ways), and saving + opening every game as PGN
 *   - the FEN, and the position hash reached by moves vs. built from scratch
 *
 *   java CrossCheck [games] [seed]
 */
public class CrossCheck {
    public static void main(String[] args) {
        int games = args.length > 0 ? Integer.parseInt(args[0]) : 300;
        long seed = args.length > 1 ? Long.parseLong(args[1]) : 42;
        Random rng = new Random(seed);
        long positions = 0, repeats = 0, eps = 0;
        int bad = 0;

        for (int g = 0; g < games && bad < 10; g++) {
            Game game = new Game();
            SearchBoard sb = SearchBoard.startpos();
            boolean shuffle = g % 3 == 0;                    // often step back: makes repetitions
            Move last = null, prev = null;
            for (int ply = 0; ply < 160; ply++) {
                positions++;
                List<Move> legal = game.getAllLegalMoves(game.getCurrentPlayer());
                String why = compare(game, sb, legal);
                if (why != null) {
                    bad++;
                    System.out.println("MISMATCH game " + g + " ply " + ply + ": " + why + "\n  " + game.toFEN()
                            + "\n  " + game.getSANHistory());
                    break;
                }
                if (game.isDrawByThreefold()) repeats++;
                if (sb.ep >= 0) eps++;
                if (game.isGameOver()) break;
                Move mv = legal.get(rng.nextInt(legal.size()));
                if (shuffle && prev != null && rng.nextInt(10) < 8)
                    for (Move m : legal) if (m.from.equals(prev.to) && m.to.equals(prev.from)) mv = m;
                prev = last;
                last = mv;
                int im = sb.parseMove(coord(mv));
                String san = San.of(sb, im);
                Move back = game.findSAN(san);
                game.makeMove(mv);
                sb.make(im);
                List<String> all = game.getSANHistory();
                if (!san.equals(all.get(all.size() - 1)) || !mv.equals(back)) {
                    bad++;
                    System.out.println("MISMATCH notation: " + san + " vs " + all.get(all.size() - 1));
                }
            }
            if (!Pgn.read(Pgn.write(game, "A", "B", game.getPGNResult())).game.toFEN().equals(game.toFEN())) {
                bad++;
                System.out.println("MISMATCH game " + g + " does not survive being saved and opened (PGN)");
            }
        }
        System.out.printf("Checked %,d positions in %d random games (%d threefold draws, %d en-passant chances).%n",
                positions, games, repeats, eps);
        System.out.println(bad == 0 ? "Game and SearchBoard AGREE EVERYWHERE" : bad + " MISMATCHES FOUND");
        if (bad > 0) System.exit(1);
    }

    static String coord(Move m) {
        return m.from.toAlgebraic() + m.to.toAlgebraic()
                + (m.isPromotion ? String.valueOf(Character.toLowerCase(m.promotion)) : "");
    }

    private static String compare(Game game, SearchBoard sb, List<Move> legal) {
        Set<String> a = new TreeSet<>(), b = new TreeSet<>();
        for (Move m : legal) a.add(coord(m));
        int[] buf = new int[256];
        int n = sb.genLegal(buf);
        for (int i = 0; i < n; i++) b.add(sb.moveToString(buf[i]));
        if (!a.equals(b)) return "legal moves differ: " + a + " vs " + b;
        if (game.isInCheck(game.getCurrentPlayer()) != sb.inCheck(sb.side)) return "check differs";
        if (game.isDrawByThreefold() != (sb.occurrences() >= 3)) return "threefold differs";
        if (game.isDrawBy50MoveRule() != (sb.halfmove >= 100)) return "50-move differs";
        if (game.isInsufficientMaterial() != sb.insufficientMaterial()) return "material draw differs";
        String fen = game.toFEN();
        if (!fen.substring(0, fen.lastIndexOf(' ')).equals(sb.toFEN().substring(0, sb.toFEN().lastIndexOf(' '))))
            return "FEN differs: " + sb.toFEN();
        if (SearchBoard.fromFEN(fen).hash != sb.hash) return "hash depends on the move order";
        if (!new Game(fen).toFEN().equals(fen)) return "FEN does not survive a round trip";
        return null;
    }
}
