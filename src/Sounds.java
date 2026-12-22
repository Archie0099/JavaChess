import javax.sound.sampled.*;

/** Short move sounds, generated in code so no audio files are needed. */
final class Sounds {
    private Sounds() { }
    static volatile boolean on = true;

    static void move()    { play(new double[]{190, 0.055, 0.5}); }
    static void capture() { play(new double[]{130, 0.05, 0.8}, new double[]{260, 0.05, 0.5}); }
    static void check()   { play(new double[]{520, 0.06, 0.4}, new double[]{700, 0.09, 0.4}); }
    static void end()     { play(new double[]{392, 0.13, 0.4}, new double[]{523, 0.13, 0.4}, new double[]{659, 0.25, 0.4}); }

    /** Each note: frequency, seconds, loudness. */
    private static void play(double[]... notes) {
        if (!on) return;
        Thread t = new Thread(() -> {
            try {
                float rate = 44100;
                int total = 0;
                for (double[] n : notes) total += (int) (n[1] * rate);
                byte[] pcm = new byte[total * 2 + 4000];
                int at = 0;
                java.util.Random r = new java.util.Random(1);
                for (double[] n : notes) {
                    int len = (int) (n[1] * rate);
                    for (int i = 0; i < len; i++, at++) {
                        double fade = Math.exp(-5.0 * i / len) * Math.min(1, i / 40.0);
                        double knock = i < 200 ? (r.nextDouble() - 0.5) * 0.5 : 0;
                        int v = (int) (9000 * n[2] * fade * (Math.sin(2 * Math.PI * n[0] * i / rate) + knock));
                        pcm[2 * at] = (byte) v;
                        pcm[2 * at + 1] = (byte) (v >> 8);
                    }
                }
                AudioFormat f = new AudioFormat(rate, 16, 1, true, false);
                try (SourceDataLine line = AudioSystem.getSourceDataLine(f)) {
                    line.open(f);
                    line.start();
                    line.write(pcm, 0, pcm.length);
                    line.drain();
                }
            } catch (Throwable noAudio) { on = false; }      // no sound device: stay silent
        }, "sound");
        t.setDaemon(true);
        t.start();
    }
}
