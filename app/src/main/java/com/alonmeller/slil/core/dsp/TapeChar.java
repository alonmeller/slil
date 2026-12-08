package com.alonmeller.slil.core.dsp;

/**
 * The character of a cassette track: a little wow and flutter, peaks that
 * round off, and less sparkle on top. With the amount at zero the signal
 * passes through bit for bit.
 */
public final class TapeChar {
    private static final int LEN = 512, MASK = LEN - 1;
    private final float[] line = new float[LEN];
    private int w;
    private float lpState;
    private boolean active;

    public void reset() { java.util.Arrays.fill(line, 0); lpState = 0; active = false; }

    /** Wow and flutter shared by all tracks, so the whole tape wobbles together. */
    public static final class Wobble {
        private final double fs;
        private double wowPhase, flutterPhase;
        private float amount;
        /** Delay in samples for every frame of the current block. */
        float[] delay = new float[1024];
        float amount0, amount1;

        public Wobble(double fs) { this.fs = fs; }

        public void reset() { amount = 0; amount0 = 0; amount1 = 0; }

        /** Prepares {@code n} frames, gliding from the previous amount to {@code target} (0..1). */
        public void prepare(int n, float target) {
            if (delay.length < n) delay = new float[n];
            amount0 = amount; amount1 = target;
            if (amount0 == 0 && amount1 == 0) return;
            final double wowInc = 2 * Math.PI * 0.57 / fs, flInc = 2 * Math.PI * 8.3 / fs;
            final float step = (target - amount) / n;
            float a = amount;
            for (int i = 0; i < n; i++) {
                a += step;
                wowPhase += wowInc; flutterPhase += flInc;
                // Up to about 1.8 ms of slow wow and a trace of flutter; never negative.
                delay[i] = a * a * (float) (43.2 * (1 + Math.sin(wowPhase)) + 0.6 * (1 + Math.sin(flutterPhase)));
            }
            if (wowPhase > 2 * Math.PI) wowPhase -= 2 * Math.PI;
            if (flutterPhase > 2 * Math.PI) flutterPhase -= 2 * Math.PI;
            amount = target;
        }

        public boolean bypass() { return amount0 == 0 && amount1 == 0; }
    }

    public void process(float[] buf, int n, Wobble wob, double fs) { process(buf, 0, n, wob, fs); }

    /** Treats {@code n} frames starting at {@code off}. */
    public void process(float[] buf, int off, int n, Wobble wob, double fs) {
        if (wob.bypass()) {
            if (active) reset();
            return;
        }
        active = true;
        final float[] dl = wob.delay;
        // Drive and treble loss follow the amount; one value per block is smooth enough.
        final float a0 = wob.amount0, a1 = wob.amount1;
        final float drive0 = 1 + 1.6f * a0, drive1 = 1 + 1.6f * a1;
        final float out0 = (float) (Math.sqrt(drive0) / drive0), out1 = (float) (Math.sqrt(drive1) / drive1);
        final float k0 = lpCoef(a0, fs), k1 = lpCoef(a1, fs);
        final float inv = 1f / n;
        float lp = lpState;
        for (int i = 0; i < n; i++) {
            float t = (i + 1) * inv;
            line[w] = buf[off + i];
            float rp = w - dl[i];
            int ri = (int) Math.floor(rp);
            float fr = rp - ri;
            float a = line[ri & MASK], b = line[(ri + 1) & MASK];
            float x = a + (b - a) * fr;
            w = (w + 1) & MASK;
            float drive = drive0 + (drive1 - drive0) * t;
            x = Sat.soft(x * drive) * (out0 + (out1 - out0) * t);
            lp += (k0 + (k1 - k0) * t) * (x - lp);
            buf[off + i] = lp;
        }
        lpState = Math.abs(lp) < 1e-20f ? 0 : lp;
    }

    private static float lpCoef(float amount, double fs) {
        if (amount <= 0) return 1f;
        double fc = 20000 - 12500 * amount;
        return (float) (1 - Math.exp(-2 * Math.PI * fc / fs));
    }
}
