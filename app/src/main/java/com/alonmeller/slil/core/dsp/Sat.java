package com.alonmeller.slil.core.dsp;

/** Soft clipping, the way tape rounds off loud peaks. */
public final class Sat {
    private Sat() {}

    /** Smoothly limits to the range -1..1; unity gain for small signals. */
    public static float soft(float x) {
        if (x > 1.5f) return 1f;
        if (x < -1.5f) return -1f;
        return x - 0.14814815f * x * x * x;
    }
}
