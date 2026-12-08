package com.alonmeller.slil.core.dsp;

/**
 * Band-limited interpolation with a Kaiser-windowed sinc. Used whenever the
 * tape runs at a speed other than 1 and when importing audio at another
 * sample rate.
 */
public final class Sinc {
    /** Zero crossings on each side of the kernel at unity ratio. */
    public static final int H = 16;
    private static final int RES = 256;
    private static final float[] TABLE = new float[H * RES + 2];

    static {
        double beta = 8.6, i0b = bessel0(beta);
        for (int i = 0; i < TABLE.length; i++) {
            double x = (double) i / RES;
            double s = x == 0 ? 1 : Math.sin(Math.PI * x) / (Math.PI * x);
            double t = x / H;
            double w = t >= 1 ? 0 : bessel0(beta * Math.sqrt(1 - t * t)) / i0b;
            TABLE[i] = (float) (s * w);
        }
    }

    private static double bessel0(double x) {
        double sum = 1, term = 1, q = x * x / 4;
        for (int k = 1; k < 60; k++) {
            term *= q / ((double) k * k);
            sum += term;
            if (term < 1e-13 * sum) break;
        }
        return sum;
    }

    private Sinc() {}

    /** How many source samples the kernel reaches to each side of the position. */
    public static int reach(double ratio) { return (int) Math.ceil(H * Math.max(1, ratio)); }

    /**
     * Value of {@code src} at fractional index {@code pos}.
     * {@code ratio} is the number of source samples per output sample; above 1
     * the kernel widens so that nothing aliases. The caller guarantees that
     * indexes {@code floor(pos) - reach .. floor(pos) + reach + 1} exist.
     */
    public static float interp(float[] src, double pos, double ratio) {
        double r = ratio > 1 ? ratio : 1;
        double scale = RES / r;                      // table steps per source sample
        double half = H * r;
        int first = (int) Math.ceil(pos - half);
        int last = (int) Math.floor(pos + half);
        float acc = 0, norm = 0;
        final float[] tb = TABLE;
        final int tmax = tb.length - 2;
        for (int i = first; i <= last; i++) {
            double d = i - pos;
            if (d < 0) d = -d;
            double tp = d * scale;
            int ti = (int) tp;
            if (ti > tmax) continue;
            float fr = (float) (tp - ti);
            float c = tb[ti] + (tb[ti + 1] - tb[ti]) * fr;
            acc += src[i] * c;
            norm += c;
        }
        return norm != 0 ? acc / norm : 0;
    }

    /**
     * Same as {@link #interp} for a ring buffer: the sample with absolute index
     * {@code i} lives at {@code ring[i & mask]}.
     */
    public static float interpRing(float[] ring, int mask, long base, double frac, double ratio) {
        double r = ratio > 1 ? ratio : 1;
        double scale = RES / r;
        double half = H * r;
        int first = (int) Math.ceil(frac - half);
        int last = (int) Math.floor(frac + half);
        float acc = 0, norm = 0;
        final float[] tb = TABLE;
        final int tmax = tb.length - 2;
        for (int i = first; i <= last; i++) {
            double d = i - frac;
            if (d < 0) d = -d;
            double tp = d * scale;
            int ti = (int) tp;
            if (ti > tmax) continue;
            float fr = (float) (tp - ti);
            float c = tb[ti] + (tb[ti + 1] - tb[ti]) * fr;
            acc += ring[(int) ((base + i) & mask)] * c;
            norm += c;
        }
        return norm != 0 ? acc / norm : 0;
    }
}
