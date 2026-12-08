package com.alonmeller.slil.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.alonmeller.slil.core.dsp.Biquad;
import com.alonmeller.slil.core.dsp.Click;
import com.alonmeller.slil.core.dsp.Compressor;
import com.alonmeller.slil.core.dsp.Limiter;
import com.alonmeller.slil.core.dsp.Sinc;
import com.alonmeller.slil.core.dsp.TapeChar;
import com.alonmeller.slil.core.dsp.TapeEcho;
import com.alonmeller.slil.core.engine.Mixer;
import com.alonmeller.slil.core.model.Laws;
import com.alonmeller.slil.core.model.SessionState;

import org.junit.Test;

public class DspTest {
    private static final int SR = Const.SR;

    private static void finite(float[] a, String what) {
        for (float v : a) assertFalse(what + " produced NaN/Inf", Float.isNaN(v) || Float.isInfinite(v));
    }

    @Test public void sincInterpolatesASineCleanly() {
        float[] s = new float[4096];
        double f = 5000;
        for (int i = 0; i < s.length; i++) s[i] = (float) Math.sin(2 * Math.PI * f * i / SR);
        double worst = 0;
        for (int k = 0; k < 2000; k++) {
            double pos = 100 + k * 1.37;
            double want = Math.sin(2 * Math.PI * f * pos / SR);
            worst = Math.max(worst, Math.abs(want - Sinc.interp(s, pos, 1.0)));
        }
        assertTrue("error " + worst, worst < 1e-3);
        // On whole positions the samples come back unchanged.
        for (int i = 200; i < 300; i++) assertEquals(s[i], Sinc.interp(s, i, 1.0), 1e-6);
    }

    @Test public void sincRemovesWhatWouldAliasWhenSpeedingUp() {
        // 15 kHz played at double speed would land at 30 kHz, beyond what 48 kHz can hold.
        float[] s = new float[8192];
        for (int i = 0; i < s.length; i++) s[i] = (float) Math.sin(2 * Math.PI * 15000.0 * i / SR);
        double peak = 0;
        for (int k = 0; k < 3000; k++) peak = Math.max(peak, Math.abs(Sinc.interp(s, 100 + k * 2.0, 2.0)));
        assertTrue("leak " + peak, peak < 0.01);
        // 5 kHz survives and comes out as 10 kHz at full level.
        for (int i = 0; i < s.length; i++) s[i] = (float) Math.sin(2 * Math.PI * 5000.0 * i / SR);
        float[] o = new float[3000];
        for (int k = 0; k < o.length; k++) o[k] = Sinc.interp(s, 100 + k * 2.0, 2.0);
        assertEquals(1.0, Rig.tone(o, 0, o.length, 10000), 0.01);
    }

    @Test public void shelvesBoostAndCut() {
        Biquad lo = new Biquad(), hi = new Biquad();
        lo.setLowShelf(SR, 110, 12);
        hi.setHighShelf(SR, 6500, -12);
        float[] bass = Rig.sine(SR, 30, 0.1), mid = Rig.sine(SR, 1000, 0.1), top = Rig.sine(SR, 16000, 0.1);
        float[] b = bass.clone(), m = mid.clone(), t = top.clone();
        lo.process(b, 0, SR); lo.reset(); lo.process(m, 0, SR);
        assertEquals(0.1 * Math.pow(10, 12 / 20.0), Rig.tone(b, SR / 2, SR, 30), 0.02);
        assertEquals(0.1, Rig.tone(m, SR / 2, SR, 1000), 0.004);
        hi.process(t, 0, SR); hi.reset(); m = mid.clone(); hi.process(m, 0, SR);
        assertEquals(0.1 * Math.pow(10, -12 / 20.0), Rig.tone(t, SR / 2, SR, 16000), 0.004);
        assertEquals(0.1, Rig.tone(m, SR / 2, SR, 1000), 0.006);
        // A flat setting leaves the signal exactly as it was.
        Biquad flat = new Biquad();
        flat.setLowShelf(SR, 110, 0);
        float[] x = mid.clone();
        flat.process(x, 0, SR);
        assertTrue(Rig.maxDiff(mid, x, 0, SR) == 0);
    }

    @Test public void compressorTamesLoudAndLeavesBypassUntouched() {
        Compressor c = new Compressor(SR);
        float[] loud = Rig.sine(SR, 440, 0.9), x = loud.clone();
        c.setAmount(0);
        c.process(x, 0, SR);
        assertTrue("bypass is exact", Rig.maxDiff(loud, x, 0, SR) == 0);

        c.setAmount(0.8);
        float[] quiet = Rig.sine(SR, 440, 0.02), q = quiet.clone();
        x = loud.clone();
        c.process(x, 0, SR);
        c.reset();
        c.process(q, 0, SR);
        double loudGain = Rig.rms(x, SR / 2, SR) / Rig.rms(loud, SR / 2, SR);
        double quietGain = Rig.rms(q, SR / 2, SR) / Rig.rms(quiet, SR / 2, SR);
        // Quiet material gets the make-up gain; loud material is held back relative to it.
        assertTrue("quiet gain " + quietGain, quietGain > 1.5);
        assertTrue("ratio " + loudGain / quietGain, loudGain / quietGain < 0.5);
        finite(x, "compressor");
    }

    @Test public void limiterIsTransparentBelowTheCeilingAndHoldsAboveIt() {
        Limiter lim = new Limiter(SR);
        float[] l = Rig.sine(SR, 440, 0.9), r = l.clone(), ref = l.clone();
        lim.process(l, r, SR);
        for (int i = Limiter.LOOKAHEAD; i < SR; i++) assertEquals(ref[i - Limiter.LOOKAHEAD], l[i], 0);

        lim.reset();
        float[] hot = Rig.sine(SR, 220, 3.0), hr = hot.clone();
        lim.process(hot, hr, SR);
        double peak = 0;
        for (float v : hot) peak = Math.max(peak, Math.abs(v));
        assertTrue("peak " + peak, peak <= 1.0);
        // It turns the level down instead of chopping the tops off: still a clean sine.
        double fund = Rig.tone(hot, SR / 2, SR, 220), third = Rig.tone(hot, SR / 2, SR, 660);
        assertTrue("distortion " + third / fund, third / fund < 0.02);
    }

    @Test public void echoRepeatsAndDiesAway() {
        TapeEcho e = new TapeEcho(SR);
        e.setParams(0.25, 0.5, 0);
        e.reset();
        int n = 4 * SR;
        float[] in = new float[n], l = new float[n], r = new float[n];
        // A short burst, then silence.
        for (int i = 0; i < 480; i++) in[i] = (float) (0.8 * Math.sin(2 * Math.PI * 1000 * i / SR) * Math.sin(Math.PI * i / 480));
        for (int p = 0; p < n; p += 256) {
            float[] ib = java.util.Arrays.copyOfRange(in, p, Math.min(n, p + 256));
            float[] lb = new float[ib.length], rb = new float[ib.length];
            e.process(ib, ib.length, lb, rb, 1f, 1f);
            System.arraycopy(lb, 0, l, p, ib.length);
            System.arraycopy(rb, 0, r, p, ib.length);
        }
        finite(l, "echo");
        int d = (int) (0.25 * SR);
        double first = Rig.rms(l, d - 100, d + 700), second = Rig.rms(l, 2 * d - 100, 2 * d + 700);
        double between = Rig.rms(l, d + 2000, 2 * d - 2000), late = Rig.rms(l, n - SR / 2, n);
        assertTrue("first repeat " + first, first > 0.05);
        assertTrue("second is softer", second < first * 0.75 && second > first * 0.2);
        assertTrue("quiet between repeats", between < first * 0.05);
        assertTrue("dies away " + late, late < 1e-3);
    }

    @Test public void echoAtFullRepeatStaysBounded() {
        TapeEcho e = new TapeEcho(SR);
        e.setParams(0.12, 1.0, 1.0);
        e.reset();
        float[] in = new float[512], l = new float[512], r = new float[512];
        double peak = 0;
        for (int b = 0; b < 20 * SR / 512; b++) {
            for (int i = 0; i < 512; i++) {
                in[i] = b < 40 ? (float) (0.9 * Math.sin(2 * Math.PI * 300 * (b * 512 + i) / SR)) : 0f;
                l[i] = 0; r[i] = 0;
            }
            e.process(in, 512, l, r, 1f, 1f);
            for (int i = 0; i < 512; i++) peak = Math.max(peak, Math.max(Math.abs(l[i]), Math.abs(r[i])));
            finite(l, "echo"); finite(r, "echo");
        }
        assertTrue("runaway echo stays within reason: " + peak, peak < 6);
    }

    @Test public void springReverbRingsThenStops() {
        TapeEcho e = new TapeEcho(SR);
        e.setParams(0.3, 0.0, 1.0);
        e.reset();
        int n = 8 * SR;
        float[] l = new float[n];
        float[] in = new float[256], lb = new float[256], rb = new float[256];
        for (int p = 0; p < n; p += 256) {
            for (int i = 0; i < 256; i++) { in[i] = (p == 0 && i < 64) ? 0.9f * (float) Math.sin(i * 0.4) : 0f; lb[i] = 0; rb[i] = 0; }
            e.process(in, 256, lb, rb, 1f, 1f);
            System.arraycopy(lb, 0, l, p, 256);
        }
        finite(l, "spring");
        double early = Rig.rms(l, 2000, 12000), mid = Rig.rms(l, SR, SR + 12000), late = Rig.rms(l, 6 * SR, 7 * SR);
        assertTrue("reverb is audible: " + early, early > 0.003);
        assertTrue("it decays: " + mid + " vs " + early, mid < early * 0.5);
        assertTrue("and ends: " + late, late < 1e-4);
    }

    @Test public void tapeCharacterIsExactBypassAtZero() {
        TapeChar tc = new TapeChar();
        TapeChar.Wobble w = new TapeChar.Wobble(SR);
        float[] x = Rig.signal(4096), ref = x.clone();
        for (int p = 0; p < 4096; p += 512) {
            float[] b = java.util.Arrays.copyOfRange(x, p, p + 512);
            w.prepare(512, 0f);
            tc.process(b, 512, w, SR);
            System.arraycopy(b, 0, x, p, 512);
        }
        assertTrue(Rig.maxDiff(ref, x, 0, 4096) == 0);
    }

    @Test public void tapeCharacterWobblesAndSaturatesWithoutBlowingUp() {
        TapeChar tc = new TapeChar();
        TapeChar.Wobble w = new TapeChar.Wobble(SR);
        int n = 4 * SR;
        float[] x = Rig.sine(n, 1000, 0.9), y = new float[n];
        for (int p = 0; p < n; p += 480) {
            float[] b = java.util.Arrays.copyOfRange(x, p, p + 480);
            w.prepare(480, 1f);
            tc.process(b, 480, w, SR);
            System.arraycopy(b, 0, y, p, 480);
        }
        finite(y, "tape");
        double peak = 0;
        for (int i = SR; i < n; i++) peak = Math.max(peak, Math.abs(y[i]));
        assertTrue("peaks are rounded off: " + peak, peak < 0.75 && peak > 0.3);
        // Wow lets the pitch drift a little, so measure over short stretches: still the same note.
        double lowest = 1;
        for (int p = SR; p + 4800 <= n; p += 4800) lowest = Math.min(lowest, Rig.tone(y, p, p + 4800, 1000));
        assertTrue("still the same note throughout: " + lowest, lowest > 0.4);
        // And it does drift: over a long stretch the energy is no longer on one exact frequency.
        assertTrue(Rig.tone(y, SR, n, 1000) < lowest * 0.6);
    }

    @Test public void clickIsShortAndAccentIsHigher() {
        Click c = new Click(SR);
        float[] l = new float[4800], r = new float[4800];
        c.trigger(100, true);
        c.render(l, r, 4800, 1f);
        assertEquals(0f, l[99], 0);
        assertTrue(Rig.rms(l, 100, 400) > 0.2);
        assertTrue(Rig.rms(l, 3000, 4800) < 0.01);
        assertTrue(Rig.tone(l, 100, 1100, 2640) > Rig.tone(l, 100, 1100, 1760) * 2);
    }

    @Test public void mixerDefaultsPassTheTapeThrough() {
        Mixer m = new Mixer();
        SessionState st = new SessionState();
        float[] x = Rig.signal(1024);
        float[][] tape = {x, null, null, null};
        float[] l = new float[1024], r = new float[1024];
        m.render(st, tape, null, 1024, l, r);
        float g = Laws.panLeft(0);
        for (int i = 0; i < 1024; i++) {
            assertEquals(x[i] * g, l[i], 1e-7);
            assertEquals(l[i], r[i], 1e-7);
        }
    }

    @Test public void mixerMuteSoloPanAndFader() {
        SessionState st = new SessionState();
        float[] a = Rig.sine(1024, 500, 0.5), b = Rig.sine(1024, 2000, 0.5);
        float[] l = new float[1024], r = new float[1024];

        Mixer m = new Mixer();
        st.tracks[1].mute = true;
        m.render(st, new float[][] {a, b, null, null}, null, 1024, l, r);
        assertTrue(Rig.tone(l, 0, 1024, 2000) < 0.003);
        assertTrue(Rig.tone(l, 0, 1024, 500) > 0.3);

        m = new Mixer();
        st.tracks[1].mute = false; st.tracks[1].solo = true;
        m.render(st, new float[][] {a, b, null, null}, null, 1024, l, r);
        assertTrue(Rig.tone(l, 0, 1024, 500) < 0.003);
        assertTrue(Rig.tone(l, 0, 1024, 2000) > 0.3);

        m = new Mixer();
        st.tracks[1].solo = false; st.tracks[0].pan = -1f; st.tracks[1].pan = 1f;
        m.render(st, new float[][] {a, b, null, null}, null, 1024, l, r);
        assertEquals(0.5, Rig.tone(l, 0, 1024, 500), 0.01);
        assertTrue(Rig.tone(r, 0, 1024, 500) < 0.003);
        assertEquals(0.5, Rig.tone(r, 0, 1024, 2000), 0.01);

        m = new Mixer();
        st.tracks[0].pan = 0; st.tracks[0].level = 0f;
        m.render(st, new float[][] {a, null, null, null}, null, 1024, l, r);
        assertTrue("fader down is silence", Rig.rms(l, 0, 1024) == 0);
    }

    @Test public void faderLaw() {
        assertEquals(1f, Laws.faderGain(Laws.UNITY), 0);
        assertEquals(0f, Laws.faderGain(0f), 0);
        assertEquals(5.0, Laws.gainToDb(Laws.faderGain(1f)), 0.1);
        assertEquals(1f, Laws.inputGain(1f / 3f), 0);
        assertEquals(1.0, Laws.panLeft(0) * Laws.panLeft(0) + Laws.panRight(0) * Laws.panRight(0), 1e-6);
    }
}
