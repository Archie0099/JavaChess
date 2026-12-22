/**
 * Shared transposition table: remembers positions already searched.
 *
 * All search threads use the same table without locks. Each entry stores
 * key ^ data next to data, so an entry torn by two threads writing at once
 * simply fails to match and is ignored.
 *
 * data: move 19 bits | score 16 | depth 8 | bound 2 | age 5 | static eval 14
 */
final class HashTable {
    static final int NONE = 0, UPPER = 1, LOWER = 2, EXACT = 3;
    static final int NO_EVAL = -8192;

    private long[] t;             // pairs: [key ^ data, data]
    private int mask;             // index of the first entry of a 4-entry bucket
    private int age;

    HashTable(int megabytes) { resize(megabytes); }

    /** Returns the size really used: less than asked for when memory is short. */
    int resize(int megabytes) {
        long entries = Math.max(1, megabytes) * 1024L * 1024L / 16;
        int size = (int) Math.min(1 << 27, Long.highestOneBit(entries));
        t = null;                                   // let the old table go first
        while (true) {
            try { t = new long[size * 2]; break; }
            catch (OutOfMemoryError e) { if (size <= 1 << 12) throw e; size /= 2; }
        }
        mask = size - 4;
        age = 0;
        return (int) Math.max(1, size * 16L >> 20);
    }

    void clear()     { java.util.Arrays.fill(t, 0); age = 0; }
    void newSearch() { age = (age + 1) & 31; }

    /** The entry's data, or 0 when the position is unknown. */
    long probe(long key) {
        int i = ((int) (key >>> 32) & mask) * 2;
        for (int k = 0; k < 8; k += 2) {
            long d = t[i + k + 1];
            if (d != 0 && (t[i + k] ^ d) == key) return d;
        }
        return 0;
    }

    static int move(long d)  { return (int) d & 0x7FFFF; }
    static int score(long d) { return (short) (d >>> 19); }
    static int depth(long d) { return (int) (d >>> 35) & 0xFF; }
    static int bound(long d) { return (int) (d >>> 43) & 3; }
    static int eval(long d)  { return (int) (d >> 50); }
    private static int age(long d) { return (int) (d >>> 45) & 31; }

    void store(long key, int move, int score, int depth, int bound, int eval) {
        int i = ((int) (key >>> 32) & mask) * 2;
        int slot = i, worst = Integer.MAX_VALUE;
        for (int k = 0; k < 8; k += 2) {
            long d = t[i + k + 1];
            if (d == 0) { slot = i + k; break; }
            if ((t[i + k] ^ d) == key) {
                if (move == 0) move = move(d);
                // keep a clearly deeper result from this same search
                if (bound != EXACT && age(d) == age && depth(d) > depth + 3) return;
                slot = i + k;
                break;
            }
            int worth = depth(d) - 4 * ((age - age(d)) & 31);
            if (worth < worst) { worst = worth; slot = i + k; }
        }
        long d = (move & 0x7FFFFL) | (score & 0xFFFFL) << 19 | (long) Math.max(0, Math.min(255, depth)) << 35
               | (long) bound << 43 | (long) age << 45
               | (long) Math.max(-8192, Math.min(8191, eval)) << 50;
        t[slot] = key ^ d;
        t[slot + 1] = d;
    }

    /** How full the table is with entries of the current search, in 1/1000. */
    int fullness() {
        int n = 0;
        int step = Math.max(1, t.length / 2 / 1000);
        for (int k = 0; k < 1000 && k * step * 2 + 1 < t.length; k++) {
            long d = t[k * step * 2 + 1];
            if (d != 0 && age(d) == age) n++;
        }
        return n;
    }
}
