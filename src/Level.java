/**
 * Playing strength. Weak levels look at several candidate moves and add random
 * noise (spread, in centipawns) to their scores, which gives believable mistakes
 * instead of perfect play interrupted by nonsense moves.
 */
public enum Level {
    //          name           time   depth  nodes   noise  book plies
    BEGINNER   ("Beginner",     400,   2,     2_000,  220,   2),
    CASUAL     ("Casual",       600,   4,     8_000,  110,   6),
    CLUB       ("Club player",  900,   7,    40_000,   50,  10),
    EXPERT     ("Expert",      1200,  11,   250_000,   16,  16),
    MASTER     ("Master",      1500, 100,         0,    0,  24),
    MAXIMUM    ("Maximum",     5000, 100,         0,    0,  30);

    public final String label;
    final long timeMs, nodes;
    final int depth, spread, bookPlies;

    Level(String label, long timeMs, int depth, long nodes, int spread, int bookPlies) {
        this.label = label; this.timeMs = timeMs; this.depth = depth;
        this.nodes = nodes; this.spread = spread; this.bookPlies = bookPlies;
    }
    @Override public String toString() { return label; }
}
