import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/**
 * Plays two UCI engines against each other and reports the Elo difference.
 *
 *   java EngineMatch "<command A>" "<command B>" [games=40] [ms=100 | nodes=N | tc=5+0.05]
 *                    [parallel=2] [seed=1] [optA=Name:Value,...] [optB=...]
 *
 * Every opening is a random but balanced 8-ply start, played twice with the
 * colours swapped. This program is the referee: it replays each move on
 * SearchBoard, so illegal moves, crashes and time losses are caught and make
 * the run fail. Example, new version against an older one:
 *
 *   java EngineMatch "java -cp . UCI" "java -cp ../../Chess-v2/Chess UCI" games=40 ms=100
 */
public class EngineMatch {

    static final class Player implements Closeable {
        final String cmd;
        final Process p;
        final BufferedWriter out;
        final BlockingQueue<String> lines = new LinkedBlockingQueue<>();

        Player(String cmd, String opts) throws Exception {
            this.cmd = cmd;
            ProcessBuilder pb = new ProcessBuilder(cmd.trim().split("\\s+"));
            pb.redirectErrorStream(true);
            p = pb.start();
            out = new BufferedWriter(new OutputStreamWriter(p.getOutputStream()));
            BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream()));
            Thread t = new Thread(() -> {
                try { for (String s; (s = in.readLine()) != null; ) lines.add(s); } catch (IOException ignored) { }
                lines.add("EOF");
            });
            t.setDaemon(true);
            t.start();
            send("uci");
            await("uciok", 60_000);
            send("setoption name OwnBook value false");
            for (String o : opts.split(",")) {
                int i = o.indexOf(':');
                if (i > 0) send("setoption name " + o.substring(0, i) + " value " + o.substring(i + 1));
            }
            ready();
        }
        void send(String s) throws IOException { out.write(s); out.newLine(); out.flush(); }
        void ready() throws Exception { send("isready"); await("readyok", 60_000); }
        String await(String prefix, long ms) throws Exception {
            long end = System.currentTimeMillis() + ms;
            while (true) {
                String s = lines.poll(Math.max(1, end - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
                if (s == null) throw new IOException("no '" + prefix + "' within " + ms + " ms from " + cmd);
                if (s.equals("EOF")) throw new IOException("engine exited: " + cmd);
                if (s.startsWith(prefix)) return s;
            }
        }
        @Override public void close() {
            try { send("quit"); if (!p.waitFor(2, TimeUnit.SECONDS)) p.destroyForcibly(); }
            catch (Exception e) { p.destroyForcibly(); }
        }
    }

    static String limit = "movetime 100";
    static double base = -1, inc = 0;                      // clock game, in ms
    static int win, loss, draw, faults;
    static final Map<String, Integer> ends = new TreeMap<>();

    public static void main(String[] a) throws Exception {
        if (a.length < 2) { System.out.println("usage: java EngineMatch \"<cmd A>\" \"<cmd B>\" [games=40] [ms=100]"); return; }
        int games = 40, parallel = 2;
        long seed = 1;
        String optA = "", optB = "";
        for (int i = 2; i < a.length; i++) {
            String k = a[i].substring(0, a[i].indexOf('=')), v = a[i].substring(a[i].indexOf('=') + 1);
            switch (k) {
                case "games":    games = Integer.parseInt(v); break;
                case "parallel": parallel = Integer.parseInt(v); break;
                case "seed":     seed = Long.parseLong(v); break;
                case "ms":       limit = "movetime " + v; break;
                case "nodes":    limit = "nodes " + v; break;
                case "tc":       base = 1000 * Double.parseDouble(v.split("\\+")[0]); inc = 1000 * Double.parseDouble(v.split("\\+")[1]); break;
                case "optA":     optA = v; break;
                case "optB":     optB = v; break;
                default:         throw new IllegalArgumentException("unknown setting " + a[i]);
            }
        }
        List<String[]> openings = openings((games + 1) / 2, seed);
        Queue<Integer> todo = new ConcurrentLinkedQueue<>();
        for (int g = 0; g < games; g++) todo.add(g);
        final String oA = optA, oB = optB;
        List<Thread> pool = new ArrayList<>();
        for (int w = 0; w < parallel; w++) {
            Thread t = new Thread(() -> {
                try (Player pa = new Player(a[0], oA); Player pb = new Player(a[1], oB)) {
                    for (Integer g; (g = todo.poll()) != null; ) {
                        boolean aWhite = g % 2 == 0;
                        String[] why = {""};
                        int r = play(aWhite ? pa : pb, aWhite ? pb : pa, openings.get(g / 2), why);
                        record(aWhite ? r : -r, why[0]);
                    }
                } catch (Exception e) {
                    synchronized (EngineMatch.class) { faults++; System.out.println("ERROR " + e); }
                }
            });
            pool.add(t);
            t.start();
        }
        for (Thread t : pool) t.join();
        System.out.println(summary());
        System.out.println("endings: " + ends);
        if (faults > 0) { System.out.println(faults + " FAULTS (illegal move, crash or lost on time)"); System.exit(1); }
    }

    static synchronized void record(int r, String why) {
        if (r > 0) win++; else if (r < 0) loss++; else draw++;
        ends.merge(why, 1, Integer::sum);
        if (why.startsWith("FAULT")) { faults++; System.out.println(why); }
        if ((win + loss + draw) % 20 == 0) { System.out.println(summary()); System.out.flush(); }
    }

    static String summary() {
        int n = win + loss + draw;
        if (n == 0) return "no games finished";
        double s = (win + draw / 2.0) / n;
        double var = (win * sq(1 - s) + loss * sq(s) + draw * sq(0.5 - s)) / n;
        double se = Math.sqrt(var / n);
        String e = s >= 1 ? "+inf" : s <= 0 ? "-inf" : String.format("%+.0f (95%%: %+.0f to %+.0f)", elo(s), elo(s - 1.96 * se), elo(s + 1.96 * se));
        return String.format("A vs B: +%d =%d -%d  score %.1f%%  Elo %s", win, draw, loss, 100 * s, e);
    }
    static double sq(double x) { return x * x; }
    static double elo(double s) { s = Math.max(0.001, Math.min(0.999, s)); return -400 * Math.log10(1 / s - 1); }

    /** +1 white wins, -1 black wins, 0 draw. */
    static int play(Player w, Player b, String[] opening, String[] why) throws Exception {
        w.send("ucinewgame"); w.ready();
        b.send("ucinewgame"); b.ready();
        SearchBoard sb = SearchBoard.startpos();
        StringBuilder pos = new StringBuilder("position startpos moves");
        for (String m : opening) { sb.make(sb.parseMove(m)); pos.append(' ').append(m); }
        double[] clock = {base, base};
        int[] buf = new int[256];
        while (true) {
            int us = sb.side;
            if (sb.genLegal(buf) == 0) {
                if (sb.inCheck(us)) { why[0] = "checkmate"; return us == SearchBoard.WHITE ? -1 : 1; }
                why[0] = "stalemate"; return 0;
            }
            if (sb.insufficientMaterial()) { why[0] = "material"; return 0; }
            if (sb.occurrences() >= 3)     { why[0] = "repetition"; return 0; }
            if (sb.halfmove >= 100)        { why[0] = "50 moves"; return 0; }
            if (sb.plies() >= 400)         { why[0] = "move cap"; return 0; }
            Player p = us == SearchBoard.WHITE ? w : b;
            p.send(pos.toString());
            long t0 = System.nanoTime();
            p.send(base < 0 ? "go " + limit : String.format("go wtime %d btime %d winc %d binc %d",
                    (long) clock[0], (long) clock[1], (long) inc, (long) inc));
            String mv = p.await("bestmove", 60_000).split("\\s+")[1];
            if (base >= 0) {
                double had = clock[us], used = (System.nanoTime() - t0) / 1e6;
                clock[us] -= used;
                if (clock[us] < 0) {
                    System.out.printf("  move %d: had %.0f ms, used %.0f ms%n", sb.plies() / 2 + 1, had, used);
                    why[0] = "FAULT time loss by " + p.cmd;
                    return us == SearchBoard.WHITE ? -1 : 1;
                }
                clock[us] += inc;
            }
            int m = sb.parseMove(mv);
            if (m == 0) { why[0] = "FAULT illegal move " + mv + " by " + p.cmd + " in " + sb.toFEN(); return us == SearchBoard.WHITE ? -1 : 1; }
            sb.make(m);
            pos.append(' ').append(mv);
        }
    }

    /** Random 8-ply starts that a quick search considers roughly equal. */
    static List<String[]> openings(int count, long seed) {
        Random rng = new Random(seed);
        Engine e = new Engine(16, 1);
        List<String[]> out = new ArrayList<>();
        int[] buf = new int[256];
        while (out.size() < count) {
            SearchBoard b = SearchBoard.startpos();
            String[] line = new String[8];
            int i = 0;
            for (; i < 8; i++) {
                int n = b.genLegal(buf);
                if (n == 0) break;
                int m = buf[rng.nextInt(n)];
                line[i] = b.moveToString(m);
                b.make(m);
            }
            if (i < 8 || b.genLegal(buf) == 0) continue;
            Engine.Line[] l = e.search(b, Engine.Limits.nodes(4000), null);
            if (l.length > 0 && Math.abs(l[0].score) <= 70) out.add(line);
        }
        return out;
    }
}
