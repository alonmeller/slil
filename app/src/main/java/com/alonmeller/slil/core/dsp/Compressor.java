package com.alonmeller.slil.core.dsp;

/**
 * One-knob compressor. Turning the knob up lowers the threshold, raises the
 * ratio and adds make-up gain. At zero it leaves the signal untouched.
 */
public final class Compressor {
    private static final int STEP = 16;          // samples between gain updates
    private static final double KNEE = 8.0;      // dB
    private static final double LN10_20 = 0.11512925464970229;

    private final double attack, release, makeupSmooth;
    private double amount;
    private double threshold, slope, makeup;
    private double grDb;          // smoothed gain reduction in dB (0 or negative)
    private double makeupNow;     // smoothed make-up gain in dB
    private double gain = 1, gainInc;
    private float peakInStep;
    private int stepPos;

    public Compressor(double fs) {
        double rate = fs / STEP;
        attack = 1 - Math.exp(-1 / (0.006 * rate));
        release = 1 - Math.exp(-1 / (0.16 * rate));
        makeupSmooth = 1 - Math.exp(-1 / (0.03 * rate));
    }

    public void setAmount(double a) {
        amount = Math.max(0, Math.min(1, a));
        if (amount < 0.0005) {
            amount = 0; threshold = 0; slope = 0; makeup = 0;
        } else {
            threshold = -4 - 26 * amount;
            double ratio = 1 + 9 * amount;
            slope = 1 - 1 / ratio;
            makeup = -threshold * slope * 0.55;
        }
    }

    public void reset() { grDb = 0; makeupNow = 0; gain = 1; gainInc = 0; peakInStep = 0; stepPos = 0; }

    /** Current gain reduction in dB (0 or negative). */
    public double reductionDb() { return grDb; }

    private double target(double levelDb) {
        if (amount == 0) return 0;
        double over = levelDb - threshold;
        if (over <= -KNEE / 2) return 0;
        if (over >= KNEE / 2) return -over * slope;
        double t = over + KNEE / 2;
        return -slope * t * t / (2 * KNEE);
    }

    public void process(float[] buf, int off, int n) {
        if (amount == 0 && grDb == 0 && makeupNow == 0 && gain == 1) return;   // fully idle
        double g = gain, inc = gainInc;
        for (int i = off, end = off + n; i < end; i++) {
            float x = buf[i];
            float ax = x < 0 ? -x : x;
            if (ax > peakInStep) peakInStep = ax;
            if (stepPos == 0) {
                double lv = 20 * Math.log10(peakInStep + 1e-9);
                double tg = target(lv);
                grDb += (tg < grDb ? attack : release) * (tg - grDb);
                makeupNow += makeupSmooth * (makeup - makeupNow);
                if (amount == 0) {
                    if (grDb > -0.001) grDb = 0;
                    if (makeupNow < 0.001) makeupNow = 0;
                }
                double want = (grDb == 0 && makeupNow == 0) ? 1 : Math.exp((grDb + makeupNow) * LN10_20);
                inc = (want - g) / STEP;
                peakInStep = 0;
            }
            g += inc;
            buf[i] = (float) (x * g);
            if (++stepPos == STEP) stepPos = 0;
        }
        if (amount == 0 && grDb == 0 && makeupNow == 0 && Math.abs(g - 1) < 1e-6) { g = 1; inc = 0; }
        gain = g; gainInc = inc;
    }
}
