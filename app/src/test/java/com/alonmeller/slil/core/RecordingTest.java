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

/** Recording must land on the tape exactly where the player heard the music. */
public class RecordingTest {
    private static final int SR = Const.SR;
    private static final int FADE = 384;
    private Rig rig;
    private float[] ref;

    @Before public void setUp() throws Exception {
        rig = new Rig();
        rig.s.state.countIn = SessionState.COUNT_OFF;
        ref = Rig.signal(6 * SR);
        rig.fill(0, ref);
    }

    @After public void tearDown() { rig.close(); }

    @Test public void overdubIsSampleAccurate() {
        rig.s.state.tracks[1].arm = true;
        rig.e.record();
        assertEquals(Engine.RECORDING, rig.e.state());
        rig.runSeconds(3.0);
        rig.stopAndSettle();
        float[] got = rig.read(1);
        assertTrue("recorded about 3 s, got " + got.length, got.length > 2.9 * SR && got.length < 3.1 * SR);
        // Apart from the fades at both ends, track 2 is a copy of track 1.
        assertTrue(Rig.maxDiff(ref, got, FADE, got.length - FADE) < 2e-5);
        assertTrue(rig.sawEvent("take:true"));
    }

    @Test public void alignmentHoldsForOtherDelaysAndBlockSizes() {
        int[][] cases = {{96, 96, 96}, {192, 2000, 700}, {480, 1024, 4096}, {1000, 7000, 333}};
        for (int[] c : cases) {
            rig.close();
            try { rig = new Rig(); rig.fill(0, ref); } catch (Exception ex) { throw new AssertionError(ex); }
            rig.s.state.countIn = SessionState.COUNT_OFF;
            rig.block = c[0]; rig.outLat = c[1]; rig.inLat = c[2];
            rig.s.state.tracks[1].arm = true;
            rig.e.record();
            rig.runSeconds(2.0);
            rig.stopAndSettle();
            float[] got = rig.read(1);
            assertTrue("case " + c[0], got.length > 1.5 * SR);
            assertTrue("case " + c[0] + ": " + Rig.maxDiff(ref, got, FADE, got.length - FADE),
                    Rig.maxDiff(ref, got, FADE, got.length - FADE) < 2e-5);
        }
    }

    @Test public void recordingStartsWhereTheTapeIs() {
        rig.e.locate(SR);
        rig.s.state.tracks[1].arm = true;
        rig.e.record();
        rig.runSeconds(1.5);
        rig.stopAndSettle();
        float[] got = rig.read(1);
        // Nothing before one second, a copy after it.
        assertTrue(Rig.maxDiff(new float[SR], got, 0, SR) == 0);
        assertTrue(Rig.maxDiff(ref, got, SR + FADE, got.length - FADE) < 2e-5);
    }

    @Test public void punchInAndOutWhilePlaying() throws Exception {
        float[] old = Rig.sine(6 * SR, 300, 0.3);
        rig.fill(1, old);
        rig.s.state.tracks[1].mute = true;
        rig.s.state.tracks[1].arm = true;
        rig.e.play();
        rig.runSeconds(1.0);
        rig.e.record();                         // punch in
        assertEquals(Engine.RECORDING, rig.e.state());
        rig.runSeconds(1.0);
        rig.e.record();                         // punch out, tape keeps rolling
        assertEquals(Engine.PLAYING, rig.e.state());
        rig.runSeconds(0.5);
        rig.stopAndSettle();
        float[] got = rig.read(1);
        assertEquals(old.length, got.length);
        // The punch points are where the tape was *heard* at the moment of each press:
        // what had been written to the output but not yet played does not count.
        int heard = rig.outLat + Mixer.LATENCY;
        int in = SR - heard, out = 2 * SR - heard;
        // Outside the punch the old audio is untouched, bit for bit.
        assertTrue(Rig.maxDiff(old, got, 0, in) == 0);
        assertTrue(Rig.maxDiff(old, got, out, got.length) == 0);
        // Inside it is the new audio.
        assertTrue(Rig.maxDiff(ref, got, in + FADE, out - FADE) < 2e-5);
        // And the joins are smooth: no jump bigger than the signals themselves make.
        for (int i = in - 10; i < out + 10; i++) {
            assertTrue("click at " + i, Math.abs(got[i] - got[i - 1]) < 0.12);
        }
    }

    @Test public void autoPunchRecordsOnlyBetweenTheMarks() throws Exception {
        float[] old = Rig.sine(6 * SR, 300, 0.3);
        rig.fill(1, old);
        SessionState st = rig.s.state;
        st.tracks[1].arm = true;
        st.tracks[1].mute = true;
        st.markA = 2 * SR; st.markB = 3 * SR; st.punch = true;
        rig.e.locate(2 * SR + 100);
        rig.e.record();
        // The tape rolls in from three seconds before the first mark (clamped to the start).
        assertTrue(rig.e.position() < 100);
        rig.runSeconds(4.0);
        rig.stopAndSettle();
        float[] got = rig.read(1);
        assertTrue(Rig.maxDiff(old, got, 0, 2 * SR) == 0);
        assertTrue(Rig.maxDiff(old, got, 3 * SR, got.length) == 0);
        assertTrue(Rig.maxDiff(ref, got, 2 * SR + FADE, 3 * SR - FADE) < 2e-5);
    }

    @Test public void loopRecordingKeepsTheLastPass() throws Exception {
        SessionState st = rig.s.state;
        st.tracks[1].arm = true;
        st.markA = SR; st.markB = 2 * SR; st.loop = true;
        rig.e.record();
        assertEquals("starts at the loop start", SR, Math.round(rig.e.position()), rig.block + 600);
        rig.runSeconds(2.6);                    // two and a half times round
        rig.stopAndSettle();
        float[] got = rig.read(1);
        assertEquals(2 * SR, got.length);
        assertTrue(Rig.maxDiff(new float[SR], got, 0, SR) == 0);
        assertTrue(Rig.maxDiff(ref, got, SR + FADE, 2 * SR - FADE) < 2e-5);
    }

    @Test public void layerModeAddsToTheTape() throws Exception {
        float[] old = Rig.sine(6 * SR, 300, 0.2);
        rig.fill(1, old);
        SessionState st = rig.s.state;
        st.tracks[1].arm = true;
        st.tracks[1].mute = true;
        st.layer = true;
        rig.e.record();
        rig.runSeconds(2.0);
        rig.stopAndSettle();
        float[] got = rig.read(1);
        float[] want = new float[got.length];
        for (int i = 0; i < want.length; i++) want[i] = old[i] + ref[i];
        assertTrue(Rig.maxDiff(want, got, FADE, 2 * SR - 2 * FADE - rig.block) < 3e-5);
        assertTrue(Rig.maxDiff(old, got, 2 * SR + 1000, got.length) == 0);
    }

    @Test public void undoAndRedoRestoreTheTapeExactly() throws Exception {
        float[] old = Rig.sine(4 * SR, 300, 0.3);
        rig.fill(1, old);
        rig.s.state.tracks[1].arm = true;
        rig.s.state.tracks[1].mute = true;
        rig.e.locate(3 * SR);
        rig.e.record();
        rig.runSeconds(2.0);                    // overwrites the last second and adds one more
        rig.stopAndSettle();
        float[] after = rig.read(1);
        assertTrue(after.length > 4.9 * SR);
        assertTrue(rig.e.undoStack().canUndo());

        assertTrue(rig.e.undo());
        float[] undone = rig.read(1);
        assertEquals(old.length, undone.length);
        assertTrue(Rig.maxDiff(old, undone, 0, old.length) == 0);
        assertTrue(rig.e.undoStack().canRedo());

        assertTrue(rig.e.redo());
        float[] redone = rig.read(1);
        assertEquals(after.length, redone.length);
        assertTrue(Rig.maxDiff(after, redone, 0, after.length) == 0);

        assertTrue(rig.e.undo());
        assertTrue(Rig.maxDiff(old, rig.read(1), 0, old.length) == 0);
    }

    @Test public void undoAfterLoopRecordingRestoresTheOriginal() throws Exception {
        float[] old = Rig.sine(3 * SR, 300, 0.3);
        rig.fill(1, old);
        SessionState st = rig.s.state;
        st.tracks[1].arm = true; st.tracks[1].mute = true;
        st.markA = SR; st.markB = 2 * SR; st.loop = true;
        rig.e.record();
        rig.runSeconds(3.4);
        rig.stopAndSettle();
        assertTrue(Rig.maxDiff(old, rig.read(1), SR + FADE, 2 * SR - FADE) > 0.1);
        assertTrue(rig.e.undo());
        assertTrue(Rig.maxDiff(old, rig.read(1), 0, old.length) == 0);
    }

    @Test public void countInClicksThenRecordsFromTheStartPoint() {
        SessionState st = rig.s.state;
        st.countIn = SessionState.COUNT_1;
        st.bpm = 120; st.beats = 4; st.unit = 4;
        st.tracks[1].arm = true;
        rig.s.state.tracks[0].mute = false;
        rig.e.record();
        assertEquals(Engine.PREROLL, rig.e.state());
        assertTrue("counter runs up from minus one bar", rig.e.position() < 0);
        long start = rig.frames;
        rig.runSeconds(2.0 + 1.5);              // one bar of count-in, then 1.5 s of recording
        rig.stopAndSettle();
        // Four clicks, half a second apart, before the music starts.
        int beat = SR / 2;
        for (int b = 0; b < 4; b++) {
            long at = start + (long) b * beat + Mixer.LATENCY;
            double loud = 0, quiet = 0;
            for (int i = 0; i < 300; i++) loud = Math.max(loud, Math.abs(rig.out(at + i)));
            for (int i = 4000; i < 20000; i++) quiet = Math.max(quiet, Math.abs(rig.out(at + i)));
            assertTrue("click " + b + " missing: " + loud, loud > 0.2);
            assertTrue("noise between clicks: " + quiet, quiet < 1e-3);
        }
        float[] got = rig.read(1);
        assertTrue("got " + got.length, got.length > 1.4 * SR && got.length < 1.6 * SR);
        assertTrue(Rig.maxDiff(ref, got, FADE, got.length - FADE) < 2e-5);
    }

    @Test public void runUpPlaysTheSongBeforeRecording() {
        SessionState st = rig.s.state;
        st.countIn = SessionState.COUNT_RUNUP;
        st.tracks[1].arm = true;
        rig.e.locate(4 * SR);
        rig.e.record();
        assertEquals(Engine.PREROLL, rig.e.state());
        rig.runSeconds(3.0 + 1.0);              // three seconds of run-up, one of recording
        rig.stopAndSettle();
        float[] got = rig.read(1);
        assertTrue(Rig.maxDiff(new float[4 * SR], got, 0, 4 * SR) == 0);
        assertTrue(Rig.maxDiff(ref, got, 4 * SR + FADE, got.length - FADE) < 2e-5);
    }

    @Test public void wobblyReportedTimingStillRecordsCleanly() {
        // A real phone reports a slightly different latency every block. The take
        // must still come out as one continuous piece, not stitched fragments.
        rig.jitter = 24;
        rig.s.state.tracks[1].arm = true;
        rig.e.record();
        rig.runSeconds(2.5);
        rig.stopAndSettle();
        float[] got = rig.read(1);
        assertTrue("recorded about 2.5 s, got " + got.length, got.length > 2.4 * SR);
        double err = Rig.bestShiftDiff(ref, got, FADE, got.length - FADE, 80);
        assertTrue("the take is warbled: off by " + err, err < 2e-5);
    }

    @Test public void wobblyTimingDoesNotWarbleLongTakes() {
        rig.jitter = 40;
        rig.block = 192;
        rig.s.state.tracks[1].arm = true;
        rig.e.record();
        rig.runSeconds(5.0);
        rig.stopAndSettle();
        float[] got = rig.read(1);
        // No gaps and no doubled samples anywhere: the envelope follows the source.
        for (int p = SR; p + 4800 < got.length - FADE; p += 4800) {
            double a = Rig.rms(ref, p, p + 4800), b = Rig.rms(got, p, p + 4800);
            assertEquals("level dips at " + p, a, b, a * 0.02 + 1e-4);
        }
        assertTrue(Rig.bestShiftDiff(ref, got, SR, 4 * SR, 120) < 2e-5);
    }

    @Test public void aChangeInLatencyIsPickedUpBeforeTheNextTake() {
        // The route changes (headphones in) and the phone's delay jumps.
        rig.s.state.tracks[1].arm = true;
        rig.e.record();
        rig.runSeconds(0.5);
        rig.stopAndSettle();
        assertTrue(Rig.maxDiff(ref, rig.read(1), FADE, (int) (0.4 * SR)) < 2e-5);

        rig.inLat += 900;                       // the route changes and the delay grows
        rig.runSeconds(0.5);                    // a moment of idling is enough to pick it up
        rig.e.locate(2 * SR);
        rig.e.record();
        rig.runSeconds(1.0);
        rig.stopAndSettle();
        float[] got = rig.read(1);
        assertTrue("the new take is misplaced", Rig.maxDiff(ref, got, 2 * SR + FADE, (int) (2.9 * SR)) < 2e-5);
    }

    @Test public void needsAnArmedTrackAndAnInput() {
        rig.e.record();
        assertEquals(Engine.STOPPED, rig.e.state());
        assertTrue(rig.sawEvent("error:arm"));
        rig.s.state.tracks[1].arm = true;
        rig.e.setInput(false, false);
        rig.e.record();
        assertEquals(Engine.STOPPED, rig.e.state());
        assertTrue(rig.sawEvent("error:noinput"));
    }

    @Test public void twoTracksRecordAtOnce() {
        rig.s.state.tracks[1].arm = true;
        rig.s.state.tracks[3].arm = true;
        rig.e.record();
        rig.runSeconds(1.0);
        rig.stopAndSettle();
        float[] a = rig.read(1), b = rig.read(3);
        assertEquals(a.length, b.length);
        assertTrue(Rig.maxDiff(a, b, 0, a.length) == 0);
        assertTrue(Rig.maxDiff(ref, a, FADE, a.length - FADE) < 2e-5);
        // One undo takes back both.
        try { assertTrue(rig.e.undo()); } catch (Exception ex) { throw new AssertionError(ex); }
        assertEquals(0, rig.read(1).length);
        assertEquals(0, rig.read(3).length);
        assertFalse(rig.e.undoStack().canUndo());
    }
}
