package com.alonmeller.slil.core.dsp;

/**
 * A tape echo with a spring reverb, in the spirit of the classic echo boxes:
 * one playback head whose distance sets the delay, repeats that get darker and
 * softer each time round, and a small spring tank mixed in.
 */
public final class TapeEcho {
    private static final int LEN = 1 << 17;      // 2.7 s of tape
    private static final int MASK = LEN - 1;

    private final double fs;
    private final float[] tape = new float[LEN];
    private int w;
    private double delay, delayTarget;
    private final double delayGlide;
    private float fb, fbTarget;
    private float reverb, reverbTarget;
    private final Biquad fbHp = new Biquad(), fbLp = new Biquad();
    private final Biquad inHp = new Biquad(), inLp = new Biquad();
    private double wowPhase, flutterPhase;
    private final Spring[] springs;
    private boolean idle = true;
    private int quietBlocks;
    private float[] scratch = new float[1024];

    public TapeEcho(double fs) {
        this.fs = fs;
        delay = delayTarget = 0.3 * fs;
        delayGlide = 1 - Math.exp(-1 / (0.22 * fs));
        fbHp.setHighPass(fs, 110, 0.707);
        fbLp.setLowPass(fs, 4200, 0.707);
        inHp.setHighPass(fs, 170, 0.707);
        inLp.setLowPass(fs, 5200, 0.707);
        springs = new Spring[] {
            new Spring(fs, 0.0331, 0.62, 0.79), new Spring(fs, 0.0473, 0.60, 0.77),
            new Spring(fs, 0.0367, 0.61, 0.78), new Spring(fs, 0.0521, 0.63, 0.76) };
    }

    /**
     * @param timeSec delay between repeats in seconds
     * @param repeat  0..1, how strongly each repeat feeds the next (1 = runaway)
     * @param reverbAmt 0..1 amount of spring reverb
     */
    public void setParams(double timeSec, double repeat, double reverbAmt) {
        delayTarget = Math.max(0.02, Math.min(2.5, timeSec)) * fs;
        fbTarget = (float) (Math.max(0, Math.min(1, repeat)) * 1.06);
        reverbTarget = (float) Math.max(0, Math.min(1, reverbAmt));
    }

    public void reset() {
        java.util.Arrays.fill(tape, 0);
        fbHp.reset(); fbLp.reset(); inHp.reset(); inLp.reset();
        for (Spring s : springs) s.reset();
        delay = delayTarget; fb = fbTarget; reverb = reverbTarget;
        idle = true; quietBlocks = 0;
    }

    /**
     * Reads {@code n} samples of the send bus and adds the wet signal to
     * {@code outL}/{@code outR}, scaled by {@code gain0}..{@code gain1} across the block.
     */
    public void process(float[] in, int n, float[] outL, float[] outR, float gain0, float gain1) {
        float inPeak = 0;
        for (int i = 0; i < n; i++) { float a = in[i] < 0 ? -in[i] : in[i]; if (a > inPeak) inPeak = a; }
        if (idle) {
            if (inPeak < 1e-7f) { delay = delayTarget; fb = fbTarget; reverb = reverbTarget; return; }
            idle = false; quietBlocks = 0;
        }
        if (scratch.length < n) scratch = new float[n];
        final float[] rv = scratch;
        final float fbStep = (fbTarget - fb) / n, rvStep = (reverbTarget - reverb) / n;
        final double wowInc = 2 * Math.PI * 0.43 / fs, flInc = 2 * Math.PI * 6.1 / fs;
        float outPeak = 0;
        float gain = gain0;
        final float gainStep = (gain1 - gain0) / n;
        for (int i = 0; i < n; i++) {
            delay += (delayTarget - delay) * delayGlide;
            wowPhase += wowInc; flutterPhase += flInc;
            double d = delay + 9.0 * Math.sin(wowPhase) + 0.7 * Math.sin(flutterPhase);
            double rp = w - d;
            int ri = (int) Math.floor(rp);
            float fr = (float) (rp - ri);
            float a = tape[ri & MASK], b = tape[(ri + 1) & MASK];
            float echo = a + (b - a) * fr;
            echo = fbLp.tick(fbHp.tick(echo));
            fb += fbStep; reverb += rvStep;
            tape[w] = Sat.soft(in[i] + echo * fb) + 1e-20f;
            w = (w + 1) & MASK;
            // The spring hears the dry send and the echoes.
            rv[i] = inLp.tick(inHp.tick(in[i] + 0.6f * echo)) * reverb;
            float e = echo * gain;
            outL[i] += e; outR[i] += e;
            float ae = echo < 0 ? -echo : echo;
            if (ae > outPeak) outPeak = ae;
            gain += gainStep;
        }
        if (wowPhase > 2 * Math.PI) wowPhase -= 2 * Math.PI;
        if (flutterPhase > 2 * Math.PI) flutterPhase -= 2 * Math.PI;
        fb = fbTarget; reverb = reverbTarget;
        float spPeak = 0;
        spPeak = Math.max(spPeak, springs[0].process(rv, n, outL, 0.75f, gain0, gain1));
        spPeak = Math.max(spPeak, springs[1].process(rv, n, outL, 0.55f, gain0, gain1));
        spPeak = Math.max(spPeak, springs[2].process(rv, n, outR, 0.75f, gain0, gain1));
        spPeak = Math.max(spPeak, springs[3].process(rv, n, outR, 0.55f, gain0, gain1));
        if (inPeak < 1e-7f && outPeak < 1e-6f && spPeak < 1e-6f) {
            // Stay awake until whatever is still on the tape has passed the head.
            if ((long) ++quietBlocks * n > delay + 4 * fs) {
                java.util.Arrays.fill(tape, 0);
                for (Spring s : springs) s.reset();
                fbHp.reset(); fbLp.reset(); inHp.reset(); inLp.reset();
                idle = true;
            }
        } else {
            quietBlocks = 0;
        }
    }

    /** One spring: a feedback loop whose high frequencies travel slower, which gives the "boing". */
    private static final class Spring {
        private static final int SECTIONS = 30;
        private static final int STRETCH = 4;
        private final float[] line;
        private final int len;
        private int pos;
        private final float coef, loopGain;
        private final float[] xs = new float[SECTIONS * STRETCH], ys = new float[SECTIONS * STRETCH];
        private int ap;
        private float lpState;
        private final float lpCoef;

        Spring(double fs, double seconds, double coef, double loopGain) {
            len = (int) (seconds * fs);
            line = new float[len];
            this.coef = (float) coef;
            this.loopGain = (float) loopGain;
            lpCoef = (float) (1 - Math.exp(-2 * Math.PI * 3800 / fs));
        }

        void reset() {
            java.util.Arrays.fill(line, 0); java.util.Arrays.fill(xs, 0); java.util.Arrays.fill(ys, 0);
            lpState = 0;
        }

        float process(float[] in, int n, float[] out, float level, float gain0, float gain1) {
            float peak = 0;
            final float c = coef;
            float gain = gain0 * level;
            final float gainStep = (gain1 - gain0) * level / n;
            for (int i = 0; i < n; i++) {
                float back = line[pos];
                lpState += lpCoef * (back - lpState);
                float s = in[i] + lpState * loopGain;
                int base = ap;
                for (int k = 0; k < SECTIONS; k++) {
                    int idx = k * STRETCH + base;
                    float y = c * s + xs[idx] - c * ys[idx];
                    xs[idx] = s; ys[idx] = y;
                    s = y;
                }
                ap = (ap + 1) % STRETCH;
                line[pos] = s + 1e-20f;
                if (++pos == len) pos = 0;
                out[i] += back * gain;
                gain += gainStep;
                float ab = back < 0 ? -back : back;
                if (ab > peak) peak = ab;
            }
            if (Math.abs(lpState) < 1e-20f) lpState = 0;
            return peak;
        }
    }
}
