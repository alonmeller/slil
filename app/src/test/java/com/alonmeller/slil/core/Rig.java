package com.alonmeller.slil.core;

import com.alonmeller.slil.core.engine.Engine;
import com.alonmeller.slil.core.io.TapeIo;
import com.alonmeller.slil.core.model.Session;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * A simulated phone for tests: an audio loop with a known output and input
 * delay. By default the "microphone" hears exactly what the "speaker" plays
 * (a loop-back cable), so a correct recording lands on the tape exactly where
 * the audio it copies sits.
 */
public final class Rig implements Engine.Listener {
    public final File dir;
    public Session s;
    public final Engine e;
    public int block = 240;
    /** Frames between writing a sample and hearing it, and between a sound and reading it. */
    public int outLat = 480, inLat = 336;
    /** How wrong the reported lag is (the real one is outLat + inLat). */
    public int lagError = 0;
    public float loopGain = (float) Math.sqrt(2);
    /** When set, replaces the loop-back: the input sample captured at time T. */
    public java.util.function.LongToDoubleFunction source;
    public boolean inputOn = true;

    private float[] outL = new float[1 << 16];
    public long frames;
    public final List<String> events = new ArrayList<>();
    public volatile int calibFrames = Integer.MIN_VALUE;
    public volatile boolean calibOk;

    public Rig() throws IOException {
        dir = Files.createTempDirectory("slil-test").toFile();
        s = Session.open(new File(dir, "session"));
        e = new Engine(new File(dir, "undo"));
        e.setListener(this);
        e.attach(s);
        e.setInput(true, false);
    }

    /** The left output channel as written, by output frame index. */
    public float out(long i) { return i < 0 || i >= frames ? 0f : outL[(int) i]; }

    public void step() {
        float[] in = new float[block];
        float[] out = new float[block * 2];
        for (int i = 0; i < block; i++) {
            long t = frames + i - inLat;                 // when this input sample was captured
            in[i] = source != null ? (float) source.applyAsDouble(t) : out(t - outLat) * loopGain;
        }
        e.process(inputOn ? in : null, 1, out, block, outLat + inLat + lagError, outLat);
        if (frames + block > outL.length) outL = java.util.Arrays.copyOf(outL, outL.length * 2);
        for (int i = 0; i < block; i++) outL[(int) frames + i] = out[i * 2];
        frames += block;
        e.pumpWriter();
    }

    /** Runs the loop for at least {@code n} frames. */
    public void run(long n) {
        long end = frames + n;
        while (frames < end) step();
    }

    public void runSeconds(double sec) { run((long) (sec * Const.SR)); }

    /** Lets a finished take drain to the tape. */
    public void settle() {
        run(outLat + inLat + 4 * block + 2048);
        e.pumpWriter();
        if (!e.awaitIdle(1000)) throw new AssertionError("engine did not settle");
    }

    /** Stops and waits for the tape to be written. */
    public void stopAndSettle() {
        e.stop();
        settle();
    }

    public void fill(int track, float[] data) throws IOException {
        new TapeIo(4096).write(s.tracks[track].tape, 0, data, 0, data.length);
        s.tracks[track].peaks.rebuild(s.tracks[track].tape, new TapeIo(4096));
    }

    public float[] read(int track) {
        int n = (int) s.tracks[track].frames();
        float[] d = new float[n];
        new TapeIo(4096).read(s.tracks[track].tape, 0, d, 0, n);
        return d;
    }

    public void close() {
        e.shutdown();
        if (s != null) s.close();
        deleteTree(dir);
    }

    public static void deleteTree(File f) {
        File[] k = f.listFiles();
        if (k != null) for (File c : k) deleteTree(c);
        f.delete();
    }

    /** A test signal with no repetition, so any shift shows up as an error. */
    public static float[] signal(int n) {
        float[] d = new float[n];
        for (int i = 0; i < n; i++) {
            double t = i / (double) Const.SR;
            d[i] = (float) (0.22 * Math.sin(2 * Math.PI * 440 * t) + 0.14 * Math.sin(2 * Math.PI * 1234.5 * t + 1.0)
                    + 0.09 * Math.sin(2 * Math.PI * 97.3 * t + 0.4) + 0.05 * Math.sin(2 * Math.PI * 3301.7 * t * (1 + 0.01 * t)));
        }
        return d;
    }

    public static float[] sine(int n, double freq, double amp) {
        float[] d = new float[n];
        for (int i = 0; i < n; i++) d[i] = (float) (amp * Math.sin(2 * Math.PI * freq * i / Const.SR));
        return d;
    }

    /** Largest absolute difference between two arrays over {@code [from, to)}. */
    public static double maxDiff(float[] a, float[] b, int from, int to) {
        double m = 0;
        for (int i = from; i < to; i++) {
            float x = i < a.length ? a[i] : 0, y = i < b.length ? b[i] : 0;
            m = Math.max(m, Math.abs(x - y));
        }
        return m;
    }

    public static double rms(float[] a, int from, int to) {
        double s = 0;
        for (int i = from; i < to; i++) s += (double) a[i] * a[i];
        return Math.sqrt(s / Math.max(1, to - from));
    }

    /** Strength of one frequency in a stretch of signal (amplitude of the matching sine). */
    public static double tone(float[] a, int from, int to, double freq) {
        double re = 0, im = 0;
        int n = to - from;
        for (int i = 0; i < n; i++) {
            double w = 0.5 - 0.5 * Math.cos(2 * Math.PI * (i + 0.5) / n);
            double ph = 2 * Math.PI * freq * i / Const.SR;
            re += a[from + i] * w * Math.cos(ph);
            im += a[from + i] * w * Math.sin(ph);
        }
        return 2 * Math.sqrt(re * re + im * im) / (n * 0.5);
    }

    @Override public void onStopped() { synchronized (events) { events.add("stopped"); } }
    @Override public void onTake(boolean recorded) { synchronized (events) { events.add("take:" + recorded); } }
    @Override public void onError(String code) { synchronized (events) { events.add("error:" + code); } }
    @Override public void onCalibrated(boolean ok, int frames, float confidence) {
        calibOk = ok; calibFrames = frames;
        synchronized (events) { events.add("calib:" + ok + ":" + frames); }
    }

    public boolean sawEvent(String prefix) {
        // Events arrive on a helper thread; give it a moment.
        for (int i = 0; i < 200; i++) {
            synchronized (events) { for (String ev : events) if (ev.startsWith(prefix)) return true; }
            try { Thread.sleep(5); } catch (InterruptedException ex) { return false; }
        }
        return false;
    }
}
