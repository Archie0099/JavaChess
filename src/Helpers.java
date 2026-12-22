import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

/**
 * The extra search threads. They are reused: starting one can take 40 ms, too
 * long in a fast game. The browser version has its own, single-threaded copy of
 * this class (web/java/Helpers.java), because WebAssembly has no Java threads.
 */
final class Helpers {
    private final ExecutorService pool = Executors.newCachedThreadPool(r -> Engine.daemon(r, "search-helper"));
    private final List<Future<?>> running = new ArrayList<>();

    void start(Runnable search) { running.add(pool.submit(search)); }

    /** Wait until every started search has ended. */
    void finish() {
        try {
            for (Future<?> f : running) f.get();
        }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        catch (ExecutionException e) { throw new IllegalStateException("helper thread failed", e.getCause()); }
        finally { running.clear(); }
    }
}
