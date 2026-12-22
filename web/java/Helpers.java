/** Browser stand-in for src/Helpers.java: the engine runs on one thread there. */
final class Helpers {
    void start(Runnable search) { throw new IllegalStateException("one thread only in the browser"); }
    void finish() { }
}
