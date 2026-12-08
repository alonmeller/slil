package com.alonmeller.slil.core.engine;

import com.alonmeller.slil.core.Const;

/**
 * Measures how far off the recording alignment is: it plays a series of short
 * noise bursts, records them through the normal input path, and finds the
 * shift at which the recording matches what was played.
 */
final class Calibrator {
    private static final int LEN = (int) (2.9 * Const.SR);
    private static final int BACK = Const.SR / 10;          // look 100 ms early ...
    private static final int AHEAD = Const.SR * 3 / 10;     // ... to 300 ms late
    private static final int BURST = 288;

    private final float[] ref = new float[LEN];
    private final float[] rec = new float[LEN + AHEAD + BACK];
    private final int[] burstAt;
    final long startOut;
    private boolean heardInput;

    /** Result: how many frames later than expected the recording arrived, and how clear the match was. */
    int offsetFrames;
    float confidence;

    Calibrator(long startOut) {
        this.startOut = startOut;
        // Uneven spacing, so the pattern only matches itself at one shift.
        double[] times = {0.35, 0.66, 1.03, 1.31, 1.72, 2.01, 2.44};
        burstAt = new int[times.length];
        long seed = 0x9E3779B97F4A7C15L;
        for (int b = 0; b < times.length; b++) {
            burstAt[b] = (int) (times[b] * Const.SR);
            float prev = 0;
            for (int i = 0; i < BURST; i++) {
                seed ^= seed << 13; seed ^= seed >>> 7; seed ^= seed << 17;
                float noise = ((seed >>> 40) & 0xFFFF) / 32768f - 1f;
                prev += 0.55f * (noise - prev);                       // tame the very top end
                float win = (float) (0.5 - 0.5 * Math.cos(2 * Math.PI * (i + 0.5) / BURST));
                ref[burstAt[b] + i] = prev * win * 0.9f;
            }
        }
    }

    /** Writes the test signal for output frames starting at {@code outIndex}. */
    void render(long outIndex, float[] out, int off, int n) {
        for (int i = 0; i < n; i++) {
            long c = outIndex + i - startOut;
            float v = (c >= 0 && c < LEN) ? ref[(int) c] : 0f;
            out[(off + i) * 2] = v;
            out[(off + i) * 2 + 1] = v;
        }
    }

    /** Stores input frames; {@code h0} is the output frame that was audible when input frame 0 was captured. */
    void feed(long h0, float[] in, int inCh, int n) {
        for (int i = 0; i < n; i++) {
            long c = h0 + i - startOut + BACK;
            if (c < 0 || c >= rec.length) continue;
            float v = in[i * inCh];
            rec[(int) c] = v;
            if (v > 0.002f || v < -0.002f) heardInput = true;
        }
    }

    boolean finished(long h) { return h - startOut >= LEN + AHEAD; }

    /** Finds the best shift. Returns false when the bursts were not picked up clearly. */
    boolean compute() {
        if (!heardInput) { confidence = 0; return false; }
        int shifts = BACK + AHEAD;
        double best = 0, sumSq = 0;
        int bestD = 0;
        for (int d = -BACK; d < AHEAD; d++) {
            double acc = 0;
            for (int at : burstAt) {
                int base = at + d + BACK;
                for (int i = 0; i < BURST; i++) acc += ref[at + i] * rec[base + i];
            }
            sumSq += acc * acc;
            if (Math.abs(acc) > best) { best = Math.abs(acc); bestD = d; }
        }
        double rms = Math.sqrt(sumSq / shifts);
        confidence = rms > 1e-12 ? (float) (best / rms) : 0f;
        offsetFrames = bestD;
        return confidence >= 8f;
    }
}
