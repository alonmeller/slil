package com.alonmeller.slil.core.dsp;

/**
 * Stereo peak limiter with a short look-ahead. Below the ceiling it does
 * nothing; above it, it turns the level down before the peak arrives.
 */
public final class Limiter {
    /** Delay through the limiter, in frames. */
    public static final int LOOKAHEAD = 96;
    private static final float CEILING = 0.985f;

    private final float[] dl = new float[LOOKAHEAD], dr = new float[LOOKAHEAD];
    private int pos;
    private float hold;
    private int holdLeft;
    private float gain = 1;
    private final float attack, release, holdDecay;

    public Limiter(double fs) {
        attack = (float) (1 - Math.exp(-1 / (LOOKAHEAD / 5.0)));
        release = (float) (1 - Math.exp(-1 / (0.09 * fs)));
        holdDecay = (float) Math.exp(-1 / (0.02 * fs));
    }

    public void reset() {
        java.util.Arrays.fill(dl, 0); java.util.Arrays.fill(dr, 0);
        hold = 0; holdLeft = 0; gain = 1;
    }

    public void process(float[] l, float[] r, int n) {
        float g = gain;
        for (int i = 0; i < n; i++) {
            float xl = l[i], xr = r[i];
            float a = xl < 0 ? -xl : xl, b = xr < 0 ? -xr : xr;
            if (b > a) a = b;
            if (a >= hold) { hold = a; holdLeft = LOOKAHEAD; }
            else if (holdLeft > 0) holdLeft--;
            else { hold *= holdDecay; if (a > hold) hold = a; }
            float want = hold > CEILING ? CEILING / hold : 1f;
            g += (want < g ? attack : release) * (want - g);
            float yl = dl[pos] * g, yr = dr[pos] * g;
            dl[pos] = xl; dr[pos] = xr;
            if (++pos == LOOKAHEAD) pos = 0;
            l[i] = yl > 1f ? 1f : (yl < -1f ? -1f : yl);
            r[i] = yr > 1f ? 1f : (yr < -1f ? -1f : yr);
        }
        if (g > 0.99999f && hold <= CEILING) g = 1f;
        if (hold < 1e-12f) hold = 0;
        gain = g;
    }
}
