/**
 * Proves the engine's move generator: counts every line of play to a fixed
 * depth and compares with the published totals. The positions cover castling
 * through check, en-passant pins, promotions, underpromotions and so on.
 *
 *   java Perft          standard depths (a few seconds)
 *   java Perft deep     one ply deeper (~1 billion positions)
 */
public class Perft {

    private static final Object[][] TESTS = {
        // { name, FEN, depth, expected, deeper expected }
        {"startpos", "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1", 5, 4_865_609L, 119_060_324L},
        {"kiwipete", "r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1", 4, 4_085_603L, 193_690_690L},
        {"pos3",     "8/2p5/3p4/KP5r/1R3p1k/8/4P1P1/8 w - - 0 1", 5, 674_624L, 11_030_083L},
        {"pos4",     "r3k2r/Pppp1ppp/1b3nbN/nP6/BBP1P3/q4N2/Pp1P2PP/R2Q1RK1 w kq - 0 1", 4, 422_333L, 15_833_292L},
        {"pos5",     "rnbq1k1r/pp1Pbppp/2p5/8/2B5/8/PPP1NnPP/RNBQK2R w KQ - 1 8", 4, 2_103_487L, 89_941_194L},
        {"pos6",     "r4rk1/1pp1qppp/p1np1n2/2b1p1B1/2B1P1b1/P1NP1N2/1PP1QPPP/R4RK1 w - - 0 10", 4, 3_894_594L, 164_075_551L},
    };

    public static void main(String[] args) {
        boolean deep = args.length > 0 && args[0].equals("deep");
        boolean all = true;
        long nodes = 0, t0 = System.nanoTime();
        for (Object[] t : TESTS) {
            int depth = (Integer) t[2] + (deep ? 1 : 0);
            long expected = (Long) t[deep ? 4 : 3];
            long s = System.nanoTime();
            long got = SearchBoard.fromFEN((String) t[1]).perft(depth);
            nodes += got;
            all &= got == expected;
            System.out.printf("%-9s d%d  expected %,13d  got %,13d  %6d ms  %s%n", t[0], depth, expected, got,
                    (System.nanoTime() - s) / 1_000_000, got == expected ? "OK" : "FAIL");
        }
        double sec = (System.nanoTime() - t0) / 1e9;
        System.out.printf("%,d positions in %.1f s (%,.0f per second)%n", nodes, sec, nodes / sec);

        for (Object[] t : TESTS) SearchBoard.fromFEN((String) t[1]).perftAudit(3);
        System.out.println("Hashes, bitboards and scores rebuilt from scratch at every node: all match.");
        System.out.println(all ? "ALL PERFT TESTS PASSED" : "PERFT FAILURES");
        if (!all) System.exit(1);
    }
}
