package com.alonmeller.slil.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.alonmeller.slil.core.engine.Mixer;
import com.alonmeller.slil.core.model.Laws;
import com.alonmeller.slil.core.model.SessionState;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** The speed knob behaves like a tape deck: pitch and tempo move together, also while recording. */
public class VarispeedTest {
    private static final int SR = Const.SR;
    private Rig rig;

    @Before public void setUp() throws Exception {
        rig = new Rig();
        rig.s.state.countIn = SessionState.COUNT_OFF;
    }

    @After public void tearDown() { rig.close(); }

    private static float knob(double semitones) { return (float) (0.5 + semitones / 24.0); }

    @Test public void knobLaw() {
        assertEquals(1.0, Laws.speedRatio(0.5f), 0);
        assertEquals(1.0, Laws.speedRatio(0.505f), 0);          // dead zone around the middle
        assertEquals(0.5, Laws.speedRatio(0f), 1e-12);
        assertEquals(2.0, Laws.speedRatio(1f), 1e-12);
        assertEquals(Math.pow(2, 7 / 12.0), Laws.speedRatio(knob(7)), 1e-6);
    }

    @Test public void playbackPitchFollowsTheSpeed() throws Exception {
        rig.fill(0, Rig.sine(4 * SR, 440, 0.5));
        double[] semis = {7, -5, 12, -12};
        for (double st : semis) {
            rig.e.locate(0);
            rig.s.state.speed = knob(st);
            rig.e.play();
            long start = rig.frames;
            rig.runSeconds(0.8);
            rig.e.stop();
            float[] out = new float[(int) (0.5 * SR)];
            for (int i = 0; i < out.length; i++) out[i] = rig.out(start + SR / 10 + i);
            double f = 440 * Math.pow(2, st / 12.0);
            double want = 0.5 * Math.cos(Math.PI / 4);      // centre pan law
            assertEquals("level at " + st, want, Rig.tone(out, 0, out.length, f), want * 0.01);
            assertTrue("old pitch gone at " + st, Rig.tone(out, 0, out.length, 440) < 0.005);
            rig.settle();
        }
    }

    @Test public void recordingAtHalfSpeedPlaysBackAnOctaveUp() {
        rig.source = t -> 0.4 * Math.sin(2 * Math.PI * 1000 * t / SR);
        rig.s.state.speed = 0f;                              // half speed
        rig.s.state.tracks[0].arm = true;
        rig.e.record();
        rig.runSeconds(2.0);
        rig.stopAndSettle();
        float[] got = rig.read(0);
        // Two seconds of playing used one second of tape ...
        assertEquals(SR, got.length, 0.02 * SR);
        // ... on which the note sits an octave higher.
        assertEquals(0.4, Rig.tone(got, 2000, got.length - 2000, 2000), 0.004);
        assertTrue(Rig.tone(got, 2000, got.length - 2000, 1000) < 0.002);
    }

    @Test public void recordingAtDoubleSpeedPlaysBackAnOctaveDown() {
        rig.source = t -> 0.4 * Math.sin(2 * Math.PI * 1000 * t / SR);
        rig.s.state.speed = 1f;                              // double speed
        rig.s.state.tracks[0].arm = true;
        rig.e.record();
        rig.runSeconds(1.0);
        rig.stopAndSettle();
        float[] got = rig.read(0);
        assertEquals(2 * SR, got.length, 0.03 * SR);
        assertEquals(0.4, Rig.tone(got, 2000, got.length - 2000, 500), 0.004);
    }

    @Test public void overdubStaysAlignedAtAnySpeed() throws Exception {
        float[] ref = Rig.signal(5 * SR);
        double[] semis = {3.5, -4, 12, -12};
        for (double st : semis) {
            rig.close();
            rig = new Rig();
            rig.s.state.countIn = SessionState.COUNT_OFF;
            rig.fill(0, ref);
            rig.s.state.speed = knob(st);
            rig.s.state.tracks[1].arm = true;
            rig.e.record();
            rig.runSeconds(1.5);
            rig.stopAndSettle();
            float[] got = rig.read(1);
            double ratio = Math.pow(2, st / 12.0);
            assertEquals("length at " + st, 1.5 * SR * ratio, got.length, 0.03 * SR * ratio + 2000);
            double err = Rig.maxDiff(ref, got, 2000, got.length - 2000);
            assertTrue("copy at " + st + " st is off by " + err, err < 3e-3);
        }
    }

    @Test public void turningTheKnobWhileRecordingKeepsTheCopyAligned() throws Exception {
        float[] ref = Rig.signal(6 * SR);
        rig.fill(0, ref);
        rig.s.state.tracks[1].arm = true;
        rig.e.record();
        rig.runSeconds(0.5);
        rig.s.state.speed = knob(5);
        rig.runSeconds(0.5);
        rig.s.state.speed = knob(-3);
        rig.runSeconds(0.5);
        rig.s.state.speed = 0.5f;
        rig.runSeconds(0.5);
        rig.stopAndSettle();
        float[] got = rig.read(1);
        assertTrue(got.length > 1.9 * SR);
        double err = Rig.maxDiff(ref, got, 2000, got.length - 2000);
        assertTrue("off by " + err, err < 3e-3);
    }

    @Test public void normalSpeedIsBitExact() throws Exception {
        float[] ref = Rig.signal(2 * SR);
        rig.fill(0, ref);
        rig.e.play();
        long start = rig.frames;
        rig.runSeconds(1.0);
        float g = (float) Math.cos(Math.PI / 4);
        for (int i = 0; i < SR / 2; i++) {
            assertEquals(ref[i] * g, rig.out(start + Mixer.LATENCY + i), 1e-7);
        }
    }
}
