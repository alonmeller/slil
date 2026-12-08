package com.alonmeller.slil.core.dsp;

/** The metronome sound: a short, bright tick; the first beat of the bar is higher. */
public final class Click {
    private final double fs;
    private double phase, phaseInc;
    private float env;
    private final float decay;
    private int startIn = -1;
    private boolean pendingAccent;

    public Click(double fs) {
        this.fs = fs;
        decay = (float) Math.exp(-1 / (0.012 * fs));
    }

    public void reset() { env = 0; startIn = -1; }

    /** Schedules a tick {@code offset} frames into the next rendered block. */
    public void trigger(int offset, boolean accent) { startIn = offset; pendingAccent = accent; }

    /** Adds the click to both channels. */
    public void render(float[] l, float[] r, int n, float level) {
        if (env < 1e-5f && startIn < 0) return;
        for (int i = 0; i < n; i++) {
            if (i == startIn) {
                env = 1f; phase = 0;
                phaseInc = 2 * Math.PI * (pendingAccent ? 2640.0 : 1760.0) / fs;
                startIn = -1;
            }
            if (env >= 1e-5f) {
                float s = (float) Math.sin(phase) * env * level;
                phase += phaseInc;
                env *= decay;
                l[i] += s; r[i] += s;
            }
        }
        if (startIn >= n) startIn -= n; else if (startIn >= 0) startIn = -1;
        if (env < 1e-5f) env = 0;
    }
}
