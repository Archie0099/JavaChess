import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Builds book.txt: takes every move in openings.txt and mainlines.txt, lets the
 * engine judge the position it leads to, and keeps only the sound ones.
 *
 *   java BookBuilder [nodes per position=30000] [threads=3] [output=book.txt]
 *
 * A move is kept when it scores within 35 centipawns of the best the engine sees
 * there. Its weight is how many named openings go through it, so popular main
 * lines are played most often.
 */
public class BookBuilder {
    static final int MAX_LOSS = 35;

    static final class Node {
        SearchBoard b;
        int score;                                        // for the side to move
        final Map<Integer, Long> next = new LinkedHashMap<>();   // move -> resulting position
        final Map<Integer, Integer> count = new HashMap<>();
    }

    public static void main(String[] a) throws Exception {
        int nodes = a.length > 0 ? Integer.parseInt(a[0]) : 30_000;
        int threads = a.length > 1 ? Integer.parseInt(a[1]) : 3;
        String out = a.length > 2 ? a[2] : "book.txt";

        Map<Long, Node> tree = new LinkedHashMap<>();
        for (String file : new String[]{"openings.txt", "mainlines.txt"})
            for (String line : Book.read(file)) {
                if (line.isEmpty() || line.startsWith("#")) continue;
                SearchBoard b = SearchBoard.startpos();
                Node n = tree.computeIfAbsent(b.hash, k -> node(SearchBoard.startpos()));
                for (String mv : line.split("\\s+")) {
                    int m = Book.quickParse(b, mv);
                    if (m == 0) { System.out.println("bad line in " + file + ": " + line); break; }
                    b.make(m);
                    n.next.put(m, b.hash);
                    n.count.merge(m, file.startsWith("main") ? 20 : 1, Integer::sum);
                    n = tree.computeIfAbsent(b.hash, k -> node(b.copy()));
                }
            }
        List<Node> all = new ArrayList<>(tree.values());
        System.out.println(all.size() + " positions to judge");

        AtomicInteger at = new AtomicInteger();
        List<Thread> pool = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            Thread th = new Thread(null, () -> {
                Engine e = new Engine(16, 1);
                for (int i; (i = at.getAndIncrement()) < all.size(); ) {
                    Engine.Line[] l = e.search(all.get(i).b, Engine.Limits.nodes(nodes), null);
                    all.get(i).score = l.length == 0 ? -30_000 : l[0].score;
                    if (i % 1000 == 999) { System.out.println((i + 1) + " done"); System.out.flush(); }
                }
            }, "judge-" + t, 64L << 20);
            pool.add(th);
            th.start();
        }
        for (Thread th : pool) th.join();

        int kept = 0, dropped = 0;
        StringBuilder sb = new StringBuilder("# Built by BookBuilder. Position hash, then move + weight pairs.\n");
        for (Map.Entry<Long, Node> en : tree.entrySet()) {
            Node n = en.getValue();
            if (n.next.isEmpty()) continue;
            int best = n.score;
            for (long h : n.next.values()) best = Math.max(best, -tree.get(h).score);
            int top = 0;
            for (int m : n.next.keySet())
                if (-tree.get(n.next.get(m)).score >= best - MAX_LOSS) top = Math.max(top, n.count.get(m));
            StringBuilder line = new StringBuilder();
            for (int m : n.next.keySet()) {
                boolean sound = -tree.get(n.next.get(m)).score >= best - MAX_LOSS;
                if (sound && n.count.get(m) * 25 >= top) { line.append(' ').append(n.b.moveToString(m)).append(' ').append(n.count.get(m)); kept++; }
                else dropped++;
            }
            if (line.length() > 0) sb.append(String.format("%016x", en.getKey())).append(line).append('\n');
        }
        try (Writer w = new OutputStreamWriter(new FileOutputStream(out), "UTF-8")) { w.write(sb.toString()); }
        System.out.println("kept " + kept + " moves, dropped " + dropped + " unsound or rare ones");
    }

    private static Node node(SearchBoard b) { Node n = new Node(); n.b = b; return n; }
}
