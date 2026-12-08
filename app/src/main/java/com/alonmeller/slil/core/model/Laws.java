package com.alonmeller.slil.core.model;

/** How knob and fader positions (0..1) translate into audio quantities. */
public final class Laws {
    private Laws() {}

    /** Fader position where the gain is exactly 1. */
    public static final float UNITY = 0.75f;

    /** Fader: silent at the bottom, unity at three quarters, +5 dB at the top. */
    public static float faderGain(float pos) {
        if (pos <= 0.001f) return 0f;
        float x = pos / UNITY;
        return x * x;
    }

    public static double gainToDb(double g) { return g <= 1e-9 ? -180 : 20 * Math.log10(g); }

    /** Constant-power pan; -1 is left, 1 is right. */
    public static float panLeft(float pan) { return (float) Math.cos((pan + 1) * Math.PI / 4); }
    public static float panRight(float pan) { return (float) Math.sin((pan + 1) * Math.PI / 4); }

    /** Tone knobs: -1..1 maps to -12..+12 dB. */
    public static double eqDb(float v) { return v * 12.0; }

    public static float sendGain(float v) { return v * v; }

    /** Echo time knob, free running: 50 ms to 1 s. */
    public static double echoSeconds(float v) { return 0.05 * Math.pow(20, Math.max(0, Math.min(1, v))); }

    /** Echo divisions when synced to the tempo, in beats (quarter notes). */
    public static final double[] ECHO_DIV = {0.125, 1.0 / 6, 0.25, 1.0 / 3, 0.375, 0.5, 2.0 / 3, 0.75, 1.0, 1.5, 2.0};
    public static final String[] ECHO_DIV_NAME = {"1/32", "1/16T", "1/16", "1/8T", "1/16.", "1/8", "1/4T", "1/8.", "1/4", "1/4.", "1/2"};

    public static int echoDivIndex(float v) {
        int i = Math.round(Math.max(0, Math.min(1, v)) * (ECHO_DIV.length - 1));
        return i;
    }

    /** Speed knob: 0..1 maps to -12..+12 semitones with a dead zone around the middle. */
    public static double speedSemitones(float v) {
        double st = (Math.max(0, Math.min(1, v)) - 0.5) * 24.0;
        return Math.abs(st) < 0.3 ? 0 : st;
    }

    public static double speedRatio(float v) {
        double st = speedSemitones(v);
        return st == 0 ? 1.0 : Math.pow(2, st / 12.0);
    }

    /** Input trim knob: 0..1 maps to -12..+24 dB; one third is 0 dB. */
    public static double inputDb(float v) { return -12.0 + 36.0 * Math.max(0, Math.min(1, v)); }
    public static float inputGain(float v) {
        double db = inputDb(v);
        return Math.abs(db) < 0.05 ? 1f : (float) Math.pow(10, db / 20.0);
    }

    public static float clickGain(float v) { return v * v * 0.9f; }
}
