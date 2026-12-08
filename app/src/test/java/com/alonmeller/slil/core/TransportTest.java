package com.alonmeller.slil.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.alonmeller.slil.core.engine.Engine;
import com.alonmeller.slil.core.engine.Mixer;
import com.alonmeller.slil.core.model.SessionState;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class TransportTest {
    private static final int SR = Const.SR;
    private Rig rig;

    @Before public void setUp() throws Exception {
        rig = new Rig();
        rig.s.state.countIn = SessionState.COUNT_OFF;
    }

    @After public void tearDown() { rig.close(); }

    @Test public void playStopsShortlyAfterTheEndOfTheSong() throws Exception {
        rig.fill(0, Rig.sine(SR, 440, 0.3));
        rig.e.play();
        rig.runSeconds(2.5);
        assertEquals(Engine.PLAYING, rig.e.state());
        rig.runSeconds(1.0);
        assertEquals(Engine.STOPPED, rig.e.state());
        assertTrue(rig.sawEvent("stopped"));
        assertEquals(3.0 * SR, rig.e.position(), rig.block);
    }

    @Test public void anEmptyTapeKeepsRolling() {
        rig.e.play();
        rig.runSeconds(5.0);
        assertEquals(Engine.PLAYING, rig.e.state());
        rig.e.stop();
        assertEquals(Engine.STOPPED, rig.e.state());
        assertEquals(5.0 * SR, rig.e.position(), 1);
    }

    @Test public void loopPlaybackWrapsSeamlessly() throws Exception {
        // 480 Hz has exactly 100 frames per cycle, so a loop of whole cycles must sound continuous.
        rig.fill(0, Rig.sine(4 * SR, 480, 0.4));
        SessionState st = rig.s.state;
        st.markA = SR; st.markB = SR + 24000; st.loop = true;
        rig.e.play();
        long start = rig.frames;
        rig.runSeconds(2.2);                              // more than four times round
        assertEquals(Engine.PLAYING, rig.e.state());
        assertTrue(rig.e.position() >= SR && rig.e.position() < SR + 24000);
        float g = (float) Math.cos(Math.PI / 4);
        for (long i = start + Mixer.LATENCY + 1; i < start + 2 * SR; i++) {
            assertTrue("jump at " + (i - start), Math.abs(rig.out(i) - rig.out(i - 1)) < 0.4 * g * 0.07);
        }
        rig.e.stop();
        // Play from outside the loop starts at the loop start.
        rig.e.locate(3 * SR);
        rig.e.play();
        assertEquals(SR, rig.e.position(), 0);
    }

    @Test public void rewindGoesToLoopStartThenToZero() {
        SessionState st = rig.s.state;
        st.markA = SR; st.markB = 2 * SR; st.loop = true;
        rig.e.locate(SR + 30000);
        rig.e.rewindToStart();
        assertEquals(SR, rig.e.position(), 0);
        rig.e.rewindToStart();
        assertEquals(0, rig.e.position(), 0);
        assertEquals(0, st.position);
    }

    @Test public void metronomeFollowsTempoAndBar() {
        SessionState st = rig.s.state;
        st.click = true; st.bpm = 150; st.beats = 3; st.unit = 4;      // 19200 frames per beat
        rig.e.play();
        long start = rig.frames;
        rig.runSeconds(2.0);
        rig.e.stop();
        int beat = 19200;
        for (int b = 0; b < 5; b++) {
            float[] w = new float[2400];
            for (int i = 0; i < w.length; i++) w[i] = rig.out(start + Mixer.LATENCY + (long) b * beat + i);
            assertTrue("click " + b, Rig.rms(w, 0, 600) > 0.05);
            boolean accent = Rig.tone(w, 0, 1000, 2640) > Rig.tone(w, 0, 1000, 1760);
            assertEquals("accent on beat " + b, b % 3 == 0, accent);
            float[] gap = new float[4000];
            for (int i = 0; i < gap.length; i++) gap[i] = rig.out(start + Mixer.LATENCY + (long) b * beat + 8000 + i);
            assertTrue(Rig.rms(gap, 0, gap.length) < 1e-3);
        }
    }

    @Test public void metronomeIsNotPartOfTheRecordingPath() throws Exception {
        // The click is heard, but a muted, silent tape records silence from a silent input.
        rig.s.state.click = true;
        rig.source = t -> 0;
        rig.s.state.tracks[0].arm = true;
        rig.e.record();
        rig.runSeconds(1.0);
        rig.stopAndSettle();
        assertTrue(Rig.rms(rig.read(0), 0, rig.read(0).length) == 0);
    }

    @Test public void locateWhilePlayingJumps() throws Exception {
        rig.fill(0, Rig.signal(5 * SR));
        rig.e.play();
        rig.runSeconds(0.5);
        rig.e.locate(3 * SR);
        rig.runSeconds(0.5);
        assertEquals(3.5 * SR, rig.e.position() + rig.outLat + Mixer.LATENCY, rig.block);
        rig.e.stop();
        assertEquals((double) rig.s.state.position, rig.e.position(), 0);
    }

    @Test public void stoppingACountInReturnsToTheStartPoint() {
        SessionState st = rig.s.state;
        st.countIn = SessionState.COUNT_2;
        st.tracks[0].arm = true;
        rig.e.locate(SR);
        rig.e.record();
        rig.runSeconds(0.7);
        assertEquals(Engine.PREROLL, rig.e.state());
        rig.e.stop();
        assertEquals(SR, rig.e.position(), 0);
        rig.settle();
        assertEquals("nothing was recorded", 0, rig.read(0).length);
        assertFalse(rig.e.undoStack().canUndo());
    }

    @Test public void armCannotChangeDuringATake() {
        rig.s.state.tracks[0].arm = true;
        rig.e.record();
        rig.runSeconds(0.2);
        assertFalse(rig.e.setArm(1, true));
        assertFalse(rig.s.state.tracks[1].arm);
        rig.stopAndSettle();
        assertTrue(rig.e.setArm(1, true));
    }

    @Test public void metersShowTrackInputAndMaster() throws Exception {
        rig.fill(0, Rig.sine(SR, 440, 0.5));
        rig.s.state.tracks[1].arm = true;
        rig.source = t -> 0.25 * Math.sin(2 * Math.PI * 300 * t / SR);
        rig.e.play();
        rig.runSeconds(0.5);
        assertEquals(0.5, rig.e.takeTrackMeter(0), 0.01);
        assertEquals(0, rig.e.takeTrackMeter(1), 0);
        assertEquals(0.25, rig.e.takeInputMeter(1), 0.01);
        assertEquals(0.5 * Math.cos(Math.PI / 4), rig.e.takeMasterL(), 0.01);
        assertFalse(rig.e.takeInputClip());
        rig.source = t -> 1.0;
        rig.runSeconds(0.1);
        assertTrue(rig.e.takeInputClip());
    }

    @Test public void monitorIsHeardOnlyWhenAllowed() {
        rig.source = t -> 0.25 * Math.sin(2 * Math.PI * 300 * t / SR);
        rig.s.state.tracks[0].arm = true;
        rig.s.state.monitor = true;
        rig.runSeconds(0.3);
        float[] w = new float[4800];
        for (int i = 0; i < w.length; i++) w[i] = rig.out(rig.frames - 4800 + i);
        assertTrue("no monitoring through the speaker", Rig.rms(w, 0, w.length) == 0);
        rig.e.setInput(true, true);                       // headphones
        rig.runSeconds(0.3);
        for (int i = 0; i < w.length; i++) w[i] = rig.out(rig.frames - 4800 + i);
        assertEquals(0.25 * Math.cos(Math.PI / 4), Rig.tone(w, 0, w.length, 300), 0.005);
    }

    @Test public void calibrationFindsTheMissingDelay() {
        // The phone reports a round trip that is 150 frames too short.
        rig.lagError = -150;
        rig.loopGain = 0.5f;
        assertTrue(rig.e.startCalibration());
        rig.runSeconds(4.0);
        assertTrue(rig.sawEvent("calib:"));
        assertTrue(rig.calibOk);
        assertEquals(150, rig.calibFrames, 1);
        assertFalse(rig.e.isCalibrating());
    }

    @Test public void calibrationFailsInSilence() {
        rig.source = t -> 0;
        assertTrue(rig.e.startCalibration());
        rig.runSeconds(4.0);
        assertTrue(rig.sawEvent("calib:"));
        assertFalse(rig.calibOk);
    }

    @Test public void calibratedLagMakesOverdubsExactAgain() throws Exception {
        float[] ref = Rig.signal(3 * SR);
        rig.fill(0, ref);
        rig.lagError = -150;
        rig.s.state.tracks[1].arm = true;
        rig.e.record();
        rig.runSeconds(1.0);
        rig.stopAndSettle();
        // Uncorrected, the copy sits 150 frames late.
        float[] late = rig.read(1);
        float[] shifted = new float[late.length];
        System.arraycopy(late, 150, shifted, 0, late.length - 150);
        assertTrue(Rig.maxDiff(ref, shifted, 600, late.length - 800) < 2e-5);
        assertTrue(Rig.maxDiff(ref, late, 600, late.length - 800) > 0.05);
    }

    @Test public void exclusiveOperationsAreRefusedWhileRolling() throws Exception {
        rig.fill(0, Rig.signal(SR));
        rig.e.play();
        rig.runSeconds(0.1);
        assertFalse(rig.e.beginExclusive());
        assertFalse(rig.e.undo());
        rig.e.stop();
        assertTrue(rig.e.beginExclusive());
        rig.e.play();
        assertEquals("cannot start while an operation runs", Engine.STOPPED, rig.e.state());
        rig.e.endExclusive();
        rig.e.play();
        assertEquals(Engine.PLAYING, rig.e.state());
    }
}
