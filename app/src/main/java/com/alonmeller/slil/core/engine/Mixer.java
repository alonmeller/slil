package com.alonmeller.slil.core.engine;

import com.alonmeller.slil.core.Const;
import com.alonmeller.slil.core.dsp.Biquad;
import com.alonmeller.slil.core.dsp.Compressor;
import com.alonmeller.slil.core.dsp.Limiter;
import com.alonmeller.slil.core.dsp.TapeChar;
import com.alonmeller.slil.core.dsp.TapeEcho;
import com.alonmeller.slil.core.model.Laws;
import com.alonmeller.slil.core.model.SessionState;
import com.alonmeller.slil.core.model.TrackState;

/**
 * The mixing desk: four channel strips (tape character, tone, compressor,
 * fader, pan, echo send), the echo unit and the master section. The live
 * engine and the offline renders (export, merge) each own one.
 */
public final class Mixer {
    /** Frames of delay through the master limiter. */
    public static final int LATENCY = Limiter.LOOKAHEAD;

    private static final double FS = Const.SR;
    private static final int IDLE_BLOCKS = 40;

    private final Strip[] strips = new Strip[Const.TRACKS];
    private final TapeChar.Wobble wobble = new TapeChar.Wobble(FS);
    private final TapeEcho echo = new TapeEcho(FS);
    private final Limiter limiter = new Limiter(FS);
    private final float[] send = new float[Const.MAX_BLOCK];
    private float masterGain, returnGain;
    private boolean primed;

    /** Mix to mono and ignore pan: used when merging tracks onto one track. */
    public boolean monoSum;
    /** Apply the master fader and limiter. Off when merging. */
    public boolean masterStage = true;
    /** When set, these tracks are heard regardless of mute and solo. */
    public boolean[] forceAudible;
    /** Leave the echo unit out of the result. */
    public boolean noEcho;

    /** Loudest post-fader sample per track since the meters were last read. */
    private final float[] trackPeak = new float[Const.TRACKS];
    private float peakL, peakR;

    private static final class Strip {
        final TapeChar tapeChar = new TapeChar();
        final Biquad lo = new Biquad(), hi = new Biquad();
        final Compressor comp = new Compressor(FS);
        final float[] buf = new float[Const.MAX_BLOCK];
        float loSet = Float.NaN, hiSet = Float.NaN, compSet = Float.NaN;
        float gain, left, right, sendGain;
        int idle = IDLE_BLOCKS;

        void reset() {
            tapeChar.reset(); lo.reset(); hi.reset(); comp.reset();
            idle = IDLE_BLOCKS;
        }
    }

    public Mixer() {
        for (int i = 0; i < strips.length; i++) strips[i] = new Strip();
    }

    public void reset() {
        for (Strip s : strips) s.reset();
        wobble.reset(); echo.reset(); limiter.reset();
        primed = false;
    }

    /** Reads and clears a track meter (0..1 and above). */
    public float takeTrackPeak(int t) { float p = trackPeak[t]; trackPeak[t] = 0; return p; }
    public float takePeakL() { float p = peakL; peakL = 0; return p; }
    public float takePeakR() { float p = peakR; peakR = 0; return p; }

    /**
     * Mixes {@code n} frames (at most {@link Const#MAX_BLOCK}).
     *
     * @param tape per track: what the tape plays, or null for silence
     * @param live per track: live input to hear through the strip, or null
     */
    public void render(SessionState st, float[][] tape, float[][] live, int n, float[] outL, float[] outR) {
        boolean anySolo = false;
        for (TrackState t : st.tracks) anySolo |= t.solo;
        wobble.prepare(n, st.tape);
        for (int i = 0; i < n; i++) { outL[i] = 0; outR[i] = 0; send[i] = 0; }
        final float inv = 1f / n;

        for (int t = 0; t < Const.TRACKS; t++) {
            Strip s = strips[t];
            TrackState ts = st.tracks[t];
            boolean audible = forceAudible != null ? forceAudible[t] : (!ts.mute && (!anySolo || ts.solo));
            float g1 = audible ? Laws.faderGain(ts.level) : 0f;
            float l1, r1;
            if (monoSum) { l1 = g1 * 0.70710678f; r1 = l1; }
            else { l1 = g1 * Laws.panLeft(ts.pan); r1 = g1 * Laws.panRight(ts.pan); }
            float s1 = noEcho ? 0f : g1 * Laws.sendGain(ts.echo);
            if (!primed) { s.gain = g1; s.left = l1; s.right = r1; s.sendGain = s1; }

            float[] tp = tape == null ? null : tape[t], lv = live == null ? null : live[t];
            if (tp == null && lv == null) {
                // Nothing coming in: let the strip ring out, then rest.
                if (s.idle >= IDLE_BLOCKS) { s.gain = g1; s.left = l1; s.right = r1; s.sendGain = s1; continue; }
                s.idle++;
                if (s.idle == IDLE_BLOCKS) { s.reset(); s.gain = g1; s.left = l1; s.right = r1; s.sendGain = s1; continue; }
            } else {
                s.idle = 0;
            }
            final float[] b = s.buf;
            if (tp != null) {
                System.arraycopy(tp, 0, b, 0, n);
                s.tapeChar.process(b, n, wobble, FS);
            } else {
                for (int i = 0; i < n; i++) b[i] = 0;
                s.tapeChar.process(b, n, wobble, FS);
            }
            if (lv != null) for (int i = 0; i < n; i++) b[i] += lv[i];

            if (ts.lo != s.loSet) { s.loSet = ts.lo; s.lo.setLowShelf(FS, 110, Laws.eqDb(ts.lo)); }
            if (ts.hi != s.hiSet) { s.hiSet = ts.hi; s.hi.setHighShelf(FS, 6500, Laws.eqDb(ts.hi)); }
            if (ts.comp != s.compSet) { s.compSet = ts.comp; s.comp.setAmount(ts.comp); }
            s.lo.process(b, 0, n);
            s.hi.process(b, 0, n);
            s.comp.process(b, 0, n);

            float g = s.gain, gl = s.left, gr = s.right, gs = s.sendGain;
            final float dg = (g1 - g) * inv, dl = (l1 - gl) * inv, dr = (r1 - gr) * inv, ds = (s1 - gs) * inv;
            float pk = 0;
            for (int i = 0; i < n; i++) {
                g += dg; gl += dl; gr += dr; gs += ds;
                float x = b[i];
                float m = x * g;
                if (m < 0) m = -m;
                if (m > pk) pk = m;
                outL[i] += x * gl;
                outR[i] += x * gr;
                send[i] += x * gs;
            }
            s.gain = g1; s.left = l1; s.right = r1; s.sendGain = s1;
            if (pk > trackPeak[t]) trackPeak[t] = pk;
        }

        float ret1 = noEcho ? 0f : Laws.faderGain(st.echoReturn);
        if (monoSum) ret1 *= 0.5f;        // the two wet channels are summed afterwards
        if (!primed) returnGain = ret1;
        echo.setParams(st.echoSeconds(), st.echoRepeat, st.echoReverb);
        echo.process(send, n, outL, outR, returnGain, ret1);
        returnGain = ret1;

        if (monoSum) {
            for (int i = 0; i < n; i++) { float m = (outL[i] + outR[i]) * 0.70710678f; outL[i] = m; outR[i] = m; }
        }
        if (masterStage) {
            float m1 = Laws.faderGain(st.master);
            if (!primed) masterGain = m1;
            float m = masterGain;
            final float dm = (m1 - m) * inv;
            for (int i = 0; i < n; i++) { m += dm; outL[i] *= m; outR[i] *= m; }
            masterGain = m1;
        }
        primed = true;
    }

    /** The last stage: limiter and master meters. Kept separate so the click can join in front of it. */
    public void finish(float[] outL, float[] outR, int n) {
        limiter.process(outL, outR, n);
        float pl = 0, pr = 0;
        for (int i = 0; i < n; i++) {
            float a = outL[i] < 0 ? -outL[i] : outL[i], b = outR[i] < 0 ? -outR[i] : outR[i];
            if (a > pl) pl = a;
            if (b > pr) pr = b;
        }
        if (pl > peakL) peakL = pl;
        if (pr > peakR) peakR = pr;
    }
}
