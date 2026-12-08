package com.alonmeller.slil.core.dsp;

/** A second-order filter (RBJ cookbook), transposed direct form II. */
public final class Biquad {
    private double b0 = 1, b1, b2, a1, a2;
    private double z1, z2;

    public void reset() { z1 = 0; z2 = 0; }

    public void setIdentity() { b0 = 1; b1 = 0; b2 = 0; a1 = 0; a2 = 0; }

    public boolean isIdentity() { return b0 == 1 && b1 == 0 && b2 == 0 && a1 == 0 && a2 == 0; }

    private void set(double nb0, double nb1, double nb2, double a0, double na1, double na2) {
        b0 = nb0 / a0; b1 = nb1 / a0; b2 = nb2 / a0; a1 = na1 / a0; a2 = na2 / a0;
    }

    public void setLowShelf(double fs, double f0, double gainDb) {
        if (Math.abs(gainDb) < 0.01) { setIdentity(); return; }
        double a = Math.pow(10, gainDb / 40), w = 2 * Math.PI * f0 / fs;
        double cs = Math.cos(w), sn = Math.sin(w), al = sn / 2 * Math.sqrt(2), sq = 2 * Math.sqrt(a) * al;
        set(a * ((a + 1) - (a - 1) * cs + sq), 2 * a * ((a - 1) - (a + 1) * cs), a * ((a + 1) - (a - 1) * cs - sq),
                (a + 1) + (a - 1) * cs + sq, -2 * ((a - 1) + (a + 1) * cs), (a + 1) + (a - 1) * cs - sq);
    }

    public void setHighShelf(double fs, double f0, double gainDb) {
        if (Math.abs(gainDb) < 0.01) { setIdentity(); return; }
        double a = Math.pow(10, gainDb / 40), w = 2 * Math.PI * f0 / fs;
        double cs = Math.cos(w), sn = Math.sin(w), al = sn / 2 * Math.sqrt(2), sq = 2 * Math.sqrt(a) * al;
        set(a * ((a + 1) + (a - 1) * cs + sq), -2 * a * ((a - 1) + (a + 1) * cs), a * ((a + 1) + (a - 1) * cs - sq),
                (a + 1) - (a - 1) * cs + sq, 2 * ((a - 1) - (a + 1) * cs), (a + 1) - (a - 1) * cs - sq);
    }

    public void setLowPass(double fs, double f0, double q) {
        double w = 2 * Math.PI * Math.min(f0, fs * 0.49) / fs, cs = Math.cos(w), al = Math.sin(w) / (2 * q);
        set((1 - cs) / 2, 1 - cs, (1 - cs) / 2, 1 + al, -2 * cs, 1 - al);
    }

    public void setHighPass(double fs, double f0, double q) {
        double w = 2 * Math.PI * f0 / fs, cs = Math.cos(w), al = Math.sin(w) / (2 * q);
        set((1 + cs) / 2, -(1 + cs), (1 + cs) / 2, 1 + al, -2 * cs, 1 - al);
    }

    public float tick(float x) {
        double y = b0 * x + z1;
        z1 = b1 * x - a1 * y + z2;
        z2 = b2 * x - a2 * y;
        return (float) y;
    }

    /** Filters {@code n} samples in place. */
    public void process(float[] buf, int off, int n) {
        if (isIdentity()) { z1 = 0; z2 = 0; return; }
        double s1 = z1, s2 = z2;
        final double c0 = b0, c1 = b1, c2 = b2, d1 = a1, d2 = a2;
        for (int i = off, end = off + n; i < end; i++) {
            double x = buf[i];
            double y = c0 * x + s1;
            s1 = c1 * x - d1 * y + s2;
            s2 = c2 * x - d2 * y;
            buf[i] = (float) y;
        }
        // Values this small would only slow the CPU down.
        if (Math.abs(s1) < 1e-25) s1 = 0;
        if (Math.abs(s2) < 1e-25) s2 = 0;
        z1 = s1; z2 = s2;
    }
}
