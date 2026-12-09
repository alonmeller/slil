package com.alonmeller.slil.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.alonmeller.slil.core.engine.Ops;
import com.alonmeller.slil.core.engine.RegionFx;
import com.alonmeller.slil.core.model.Fades;
import com.alonmeller.slil.core.model.Regions;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;

/** Regions: where they are, what can be done to one, and that the rest is left alone. */
public class RegionTest {
    private static final int SR = Const.SR;
    private Rig rig;

    @Before public void setUp() throws Exception { rig = new Rig(); }
    @After public void tearDown() { rig.close(); }

    private long[] splits(int t) { return rig.s.state.tracks[t].splits; }

    @Test public void aTrackStartsAsOneRegionAndSplitsInTwo() throws Exception {
        rig.fill(0, Rig.signal(4 * SR));
        assertEquals(1, Regions.count(splits(0), 4 * SR));
        long[] r = Ops.regionAt(rig.s, 0, 2 * SR);
        assertEquals(0, r[0]);
        assertEquals(4 * SR, r[1]);

        assertTrue(Ops.splitAt(rig.e, 0, 2 * SR));
        assertEquals(2, Regions.count(splits(0), 4 * SR));
        r = Ops.regionAt(rig.s, 0, SR);
        assertEquals(0, r[0]);
        assertEquals(2 * SR, r[1]);
        r = Ops.regionAt(rig.s, 0, 3 * SR);
        assertEquals(2 * SR, r[0]);
        assertEquals(4 * SR, r[1]);
        assertEquals(2, Regions.indexAt(splits(0), 4 * SR, 3 * SR));

        // Splitting again at the same spot changes nothing.
        assertFalse(Ops.splitAt(rig.e, 0, 2 * SR + 10));
        // Undo takes the split back; the audio was never touched.
        assertTrue(rig.e.undo());
        assertEquals(1, Regions.count(splits(0), 4 * SR));
        assertTrue(rig.e.redo());
        assertEquals(2, Regions.count(splits(0), 4 * SR));
        assertTrue(Ops.joinAt(rig.e, 0, SR));
        assertEquals(1, Regions.count(splits(0), 4 * SR));
    }

    @Test public void splitsFollowTheirAudioThroughAnEdit() throws Exception {
        rig.fill(0, Rig.signal(6 * SR));
        Ops.splitAt(rig.e, 0, 2 * SR);
        Ops.splitAt(rig.e, 0, 4 * SR);
        assertEquals(3, Regions.count(splits(0), 6 * SR));

        // Cutting the first second moves everything after it one second earlier.
        Ops.cutRange(rig.e, new int[] {0}, 0, SR, null);
        long[] sp = splits(0);
        assertEquals(2, sp.length);
        assertEquals(SR, sp[0]);
        assertEquals(3 * SR, sp[1]);

        // Inserting silence pushes the later ones along and leaves a region of its own.
        Ops.insertSilence(rig.e, new int[] {0}, SR, SR, null);
        sp = splits(0);
        assertEquals(SR, sp[0]);
        assertEquals(2 * SR, sp[1]);
        assertEquals(4 * SR, sp[2]);

        assertTrue(rig.e.undo());
        assertEquals(2, splits(0).length);
    }

    @Test public void fadeInAndFadeOutShapeOnlyTheirOwnRegion() throws Exception {
        float[] a = Rig.sine(4 * SR, 300, 0.5);
        rig.fill(0, a);
        Ops.splitAt(rig.e, 0, 2 * SR);

        Ops.applyFx(rig.e, 0, 0, 2 * SR, RegionFx.fadeIn(SR), null);
        float[] got = rig.read(0);
        assertEquals(4 * SR, got.length);
        assertTrue("starts from silence", Math.abs(got[0]) < 1e-4);
        assertEquals("half way up the fade", 0.5, Rig.rms(got, SR / 2 - 300, SR / 2 + 300) / Rig.rms(a, 0, 600), 0.06);
        assertEquals("full by the end of the fade", 1.0, Rig.rms(got, SR + 2000, SR + 8000) / Rig.rms(a, 0, 6000), 0.02);
        assertTrue("the second region is untouched", Rig.maxDiff(a, got, 2 * SR, 4 * SR) == 0);

        Ops.applyFx(rig.e, 0, 2 * SR, 4 * SR, RegionFx.fadeOut(SR), null);
        got = rig.read(0);
        assertTrue("ends in silence", Math.abs(got[got.length - 1]) < 1e-4);
        assertEquals(1.0, Rig.rms(got, 2 * SR + 2000, 2 * SR + 8000) / Rig.rms(a, 0, 6000), 0.02);
        assertTrue(rig.e.undo());
        assertTrue(Rig.maxDiff(a, rig.read(0), 2 * SR, 4 * SR) == 0);
    }

    @Test public void gainAndNormalizeLiftOneRegionOnly() throws Exception {
        float[] a = Rig.sine(4 * SR, 300, 0.25);
        rig.fill(0, a);
        Ops.splitAt(rig.e, 0, 2 * SR);
        Ops.applyFx(rig.e, 0, 0, 2 * SR, RegionFx.gain(6), null);
        float[] got = rig.read(0);
        assertEquals(0.5, Rig.tone(got, 10000, 2 * SR - 10000, 300), 0.01);
        assertEquals("the neighbour keeps its level", 0.25, Rig.tone(got, 2 * SR + 10000, 4 * SR - 10000, 300), 0.005);
        // The edges meet the untreated audio without a jump.
        for (int i = 2 * SR - 600; i < 2 * SR + 600; i++) {
            assertTrue("jump at " + i, Math.abs(got[i] - got[i - 1]) < 0.05);
        }
        assertTrue(rig.e.undo());

        Ops.applyFx(rig.e, 0, 2 * SR, 4 * SR, RegionFx.normalize(), null);
        got = rig.read(0);
        float peak = 0;
        for (int i = 2 * SR + 10000; i < 4 * SR - 10000; i++) peak = Math.max(peak, Math.abs(got[i]));
        assertEquals("normalised to just under full scale", 0.891, peak, 0.01);
    }

    @Test public void silenceAndReverseActOnOneRegion() throws Exception {
        float[] a = Rig.signal(4 * SR);
        rig.fill(0, a);
        Ops.applyFx(rig.e, 0, SR, 2 * SR, RegionFx.silence(), null);
        float[] got = rig.read(0);
        assertTrue(Rig.rms(got, SR + 300, 2 * SR - 300) == 0);
        assertTrue(Rig.maxDiff(a, got, 0, SR - 300) == 0);
        assertTrue(Rig.maxDiff(a, got, 2 * SR + 300, 4 * SR) == 0);
        assertTrue(rig.e.undo());

        Ops.reverseRegion(rig.e, 0, SR, 2 * SR, null);
        got = rig.read(0);
        for (int i = SR + 400; i < 2 * SR - 400; i += 37) {
            assertEquals("reversed at " + i, a[2 * SR - 1 - (i - SR)], got[i], 1e-6);
        }
        assertTrue("the rest is as it was", Rig.maxDiff(a, got, 2 * SR + 300, 4 * SR) == 0);
        for (int i = SR - 400; i < SR + 400; i++) {
            assertTrue("jump at " + i, Math.abs(got[i] - got[i - 1]) < 0.12);
        }
        assertTrue(rig.e.undo());
        assertTrue(Rig.maxDiff(a, rig.read(0), 0, a.length) == 0);
    }

    @Test public void echoOnARegionRingsOnPastIt() throws Exception {
        float[] a = new float[4 * SR];
        for (int i = 0; i < 3000; i++) a[SR + i] = (float) (0.6 * Math.sin(2 * Math.PI * 800 * i / SR));
        rig.fill(0, a);
        rig.s.state.echoRepeat = 0.5f;
        rig.s.state.echoReverb = 0f;
        Ops.applyFx(rig.e, 0, SR, 2 * SR, RegionFx.echo(rig.s.state), null);
        float[] got = rig.read(0);
        assertEquals("the track does not get longer", 4 * SR, got.length);
        assertTrue("repeats inside the region", Rig.rms(got, SR + 20000, 2 * SR) > 0.005);
        assertTrue("and the tail carries on after it", Rig.rms(got, 2 * SR, 2 * SR + 20000) > 0.002);
        double early = Rig.rms(got, 2 * SR, 2 * SR + 20000), late = Rig.rms(got, (int) (3.5 * SR), 4 * SR);
        assertTrue("but dies away: " + early + " then " + late, late < early / 5 && late < 0.01);
    }

    @Test public void copyAndPasteARegionOntoAnotherTrack() throws Exception {
        float[] a = Rig.sine(4 * SR, 300, 0.4), b = Rig.sine(4 * SR, 900, 0.3);
        rig.fill(0, a); rig.fill(1, b);
        Ops.splitAt(rig.e, 0, SR);
        Ops.splitAt(rig.e, 0, 2 * SR);
        File clip = new File(rig.dir, "clip.wav");
        assertEquals(SR, Ops.copyRegion(rig.s, 0, SR, 2 * SR, clip));

        // Laid over what is already there, in place.
        Ops.pasteAt(rig.e, 1, 2 * SR, clip, false, null);
        float[] got = rig.read(1);
        assertEquals(4 * SR, got.length);
        assertEquals(0.4, Rig.tone(got, 2 * SR + 10000, 3 * SR - 10000, 300), 0.01);
        assertTrue(Rig.tone(got, 2 * SR + 10000, 3 * SR - 10000, 900) < 0.01);
        assertTrue("before and after are untouched", Rig.maxDiff(b, got, 0, 2 * SR - 300) == 0);
        assertTrue(Rig.maxDiff(b, got, 3 * SR + 300, 4 * SR) == 0);
        assertEquals("what was laid down is a region of its own", 3, Regions.count(splits(1), 4 * SR));
        for (int i = 2 * SR - 400; i < 2 * SR + 400; i++) {
            assertTrue("jump at " + i, Math.abs(got[i] - got[i - 1]) < 0.06);
        }
        assertTrue(rig.e.undo());
        assertTrue(Rig.maxDiff(b, rig.read(1), 0, b.length) == 0);

        // Pushed in, moving the rest along.
        Ops.pasteAt(rig.e, 1, 2 * SR, clip, true, null);
        got = rig.read(1);
        assertEquals(5 * SR, got.length);
        assertEquals(0.4, Rig.tone(got, 2 * SR + 10000, 3 * SR - 10000, 300), 0.01);
        assertEquals(0.3, Rig.tone(got, 3 * SR + 10000, 4 * SR - 10000, 900), 0.01);
        assertTrue(rig.e.undo());
        assertEquals(4 * SR, rig.read(1).length);
    }

    @Test public void aRegionCanBeCutDuplicatedAndTrimmedOnItsOwnTrack() throws Exception {
        float[] a = Rig.signal(6 * SR), other = Rig.sine(6 * SR, 300, 0.3);
        rig.fill(0, a); rig.fill(1, other);
        Ops.splitAt(rig.e, 0, 2 * SR);
        Ops.splitAt(rig.e, 0, 4 * SR);
        long[] r = Ops.regionAt(rig.s, 0, 3 * SR);

        Ops.duplicateRange(rig.e, new int[] {0}, r[0], r[1], null);
        assertEquals(8 * SR, rig.read(0).length);
        assertEquals("the other track stays where it was", 6 * SR, rig.read(1).length);
        assertTrue(rig.e.undo());

        Ops.cutRange(rig.e, new int[] {0}, r[0], r[1], null);
        assertEquals(4 * SR, rig.read(0).length);
        assertEquals(6 * SR, rig.read(1).length);
        float[] got = rig.read(0);
        for (int i = 2 * SR + 300; i < 4 * SR; i++) assertEquals(a[i + 2 * SR], got[i], 0);
    }

    @Test public void aFadeShapesPlaybackWithoutTouchingTheTape() throws Exception {
        float[] a = Rig.sine(4 * SR, 300, 0.5);
        rig.fill(0, a);
        Ops.splitAt(rig.e, 0, 2 * SR);
        Ops.setFade(rig.e, 0, 0, 2 * SR, SR, 0, 0, 0);
        // The tape itself is untouched ...
        assertTrue(Rig.maxDiff(a, rig.read(0), 0, a.length) == 0);
        // ... but what comes out of it is shaped.
        long[] f = rig.s.state.tracks[0].fades;
        assertEquals(0f, Fades.gainAt(f, 0), 1e-6);
        assertEquals(0.5f, Fades.gainAt(f, SR / 2), 0.02);
        assertEquals(1f, Fades.gainAt(f, SR), 1e-6);
        assertEquals("past the fade nothing is touched", 1f, Fades.gainAt(f, 3 * SR), 0);

        float[] out = rig.renderMix();
        assertTrue("silent at the very start", Math.abs(out[0]) < 1e-4);
        double half = Rig.tone(out, SR / 2 - 2000, SR / 2 + 2000, 300);
        double full = Rig.tone(out, 3 * SR, 3 * SR + 8000, 300);
        assertEquals(0.5, half / full, 0.08);

        // Dragging the handle again only replaces the shape.
        Ops.setFade(rig.e, 0, 0, 2 * SR, SR / 2, 0, 0, 0);
        assertEquals(SR / 2, Fades.inLen(rig.s.state.tracks[0].fades, 0, 2 * SR));
        Ops.setFade(rig.e, 0, 0, 2 * SR, 0, 0, 0, 0);
        assertEquals(0, rig.s.state.tracks[0].fades.length);
        assertTrue(rig.e.undo());
        assertEquals(SR / 2, Fades.inLen(rig.s.state.tracks[0].fades, 0, 2 * SR));
    }

    @Test public void twoFadesShareARegionTooShortForBoth() throws Exception {
        rig.fill(0, Rig.sine(2 * SR, 300, 0.4));
        Ops.setFade(rig.e, 0, 0, 2 * SR, 2 * SR, 2 * SR, 0, 0);
        long[] f = rig.s.state.tracks[0].fades;
        assertEquals(SR, Fades.inLen(f, 0, 2 * SR));
        assertEquals(SR, Fades.outLen(f, 0, 2 * SR));
        // Silent at both ends, full where they meet.
        assertEquals(0f, Fades.gainAt(f, 0), 1e-6);
        assertEquals(1f, Fades.gainAt(f, SR), 1e-3);
        assertEquals(0f, Fades.gainAt(f, 2 * SR - 1), 1e-4);
    }

    @Test public void trimmingShortensARegionAndSilencesWhatItGivesUp() throws Exception {
        float[] a = Rig.signal(6 * SR);
        rig.fill(0, a);
        Ops.splitAt(rig.e, 0, 2 * SR);
        Ops.splitAt(rig.e, 0, 4 * SR);

        Ops.trimRegion(rig.e, 0, 2 * SR, 4 * SR, (long) (2.5 * SR), (long) (3.5 * SR), null);
        float[] got = rig.read(0);
        assertEquals("the track keeps its length", 6 * SR, got.length);
        assertTrue("the start it gave up is gone", Rig.rms(got, 2 * SR + 300, (int) (2.5 * SR) - 300) == 0);
        assertTrue("the end it gave up is gone", Rig.rms(got, (int) (3.5 * SR) + 300, 4 * SR - 300) == 0);
        assertTrue("what it kept is untouched", Rig.maxDiff(a, got, (int) (2.5 * SR), (int) (3.5 * SR)) == 0);
        assertTrue("its neighbours are untouched", Rig.maxDiff(a, got, 0, 2 * SR - 300) == 0);
        assertTrue(Rig.maxDiff(a, got, 4 * SR + 300, 6 * SR) == 0);
        long[] r = Ops.regionAt(rig.s, 0, 3 * SR);
        assertEquals((long) (2.5 * SR), r[0]);
        assertEquals((long) (3.5 * SR), r[1]);
        assertTrue(rig.e.undo());
        assertTrue(Rig.maxDiff(a, rig.read(0), 0, a.length) == 0);

        // Growing a region only moves the boundary; no audio changes.
        Ops.trimRegion(rig.e, 0, 2 * SR, 4 * SR, SR, 5 * SR, null);
        assertTrue(Rig.maxDiff(a, rig.read(0), 0, a.length) == 0);
        r = Ops.regionAt(rig.s, 0, 3 * SR);
        assertEquals(SR, r[0]);
        assertEquals(5 * SR, r[1]);
    }

    @Test public void movingARegionLeavesSilenceBehindIt() throws Exception {
        float[] a = Rig.sine(6 * SR, 440, 0.5);
        rig.fill(0, a);
        Ops.splitAt(rig.e, 0, SR);
        Ops.splitAt(rig.e, 0, 2 * SR);
        Ops.moveRegion(rig.e, 0, SR, 2 * SR, 4 * SR, null);
        float[] got = rig.read(0);
        assertEquals(6 * SR, got.length);
        assertTrue("where it was is silent", Rig.rms(got, SR + 300, 2 * SR - 300) == 0);
        assertEquals("and it is where it was put", 0.5, Rig.tone(got, 4 * SR + 2000, 5 * SR - 2000, 440), 0.02);
        for (int i = 4 * SR - 400; i < 4 * SR + 400; i++) {
            assertTrue("jump at " + i, Math.abs(got[i] - got[i - 1]) < 0.12);
        }
        long[] r = Ops.regionAt(rig.s, 0, (long) (4.5 * SR));
        assertEquals(4 * SR, r[0]);
        assertEquals(5 * SR, r[1]);
        assertTrue(rig.e.undo());
        assertTrue(Rig.maxDiff(a, rig.read(0), 0, a.length) == 0);
    }

    @Test public void aRegionCanBeRepeatedEndToEnd() throws Exception {
        float[] a = new float[2 * SR];
        System.arraycopy(Rig.sine(SR, 440, 0.5), 0, a, 0, SR);
        rig.fill(0, a);
        Ops.splitAt(rig.e, 0, SR);
        Ops.repeatRegion(rig.e, 0, 0, SR, 3, null);
        float[] got = rig.read(0);
        assertEquals(4 * SR, got.length);
        for (int c = 0; c < 4; c++) {
            assertEquals("copy " + c, 0.5, Rig.tone(got, c * SR + 3000, (c + 1) * SR - 3000, 440), 0.02);
        }
        assertEquals(4, Regions.count(rig.s.state.tracks[0].splits, 4 * SR));
        assertTrue(rig.e.undo());
        assertEquals(2 * SR, rig.read(0).length);
    }

    @Test public void fadesFollowTheirAudioThroughAnEdit() throws Exception {
        rig.fill(0, Rig.sine(6 * SR, 300, 0.4));
        Ops.splitAt(rig.e, 0, 2 * SR);
        Ops.setFade(rig.e, 0, 2 * SR, 6 * SR, SR, 0, 0, 0);
        assertEquals(SR, Fades.inLen(rig.s.state.tracks[0].fades, 2 * SR, 6 * SR));
        Ops.cutRange(rig.e, new int[] {0}, 0, SR, null);
        assertEquals("the fade moved with its region", SR, Fades.inLen(rig.s.state.tracks[0].fades, SR, 5 * SR));
        assertTrue(rig.e.undo());
        assertEquals(SR, Fades.inLen(rig.s.state.tracks[0].fades, 2 * SR, 6 * SR));
    }

    @Test public void deletingARegionLeavesTheGapItFilled() throws Exception {
        float[] a = Rig.signal(6 * SR);
        rig.fill(0, a);
        Ops.splitAt(rig.e, 0, 2 * SR);
        Ops.splitAt(rig.e, 0, 4 * SR);
        long[] r = Ops.regionAt(rig.s, 0, 3 * SR);
        Ops.deleteRegion(rig.e, 0, r[0], r[1], null);
        float[] got = rig.read(0);
        assertEquals("nothing else moves", 6 * SR, got.length);
        assertTrue("the region is gone", Rig.rms(got, 2 * SR + 300, 4 * SR - 300) == 0);
        assertTrue(Rig.maxDiff(a, got, 0, 2 * SR - 300) == 0);
        assertTrue(Rig.maxDiff(a, got, 4 * SR + 300, 6 * SR) == 0);
        assertEquals("its boundaries stay, so the gap is a region of its own",
                3, Regions.count(rig.s.state.tracks[0].splits, 6 * SR));
        for (int i = 2 * SR - 400; i < 2 * SR + 400; i++) {
            assertTrue("click at " + i, Math.abs(got[i] - got[i - 1]) < 0.12);
        }
        assertTrue(rig.e.undo());
        assertTrue(Rig.maxDiff(a, rig.read(0), 0, a.length) == 0);
    }

    @Test public void aFadeCanBeBentEitherWay() throws Exception {
        rig.fill(0, Rig.sine(4 * SR, 300, 0.5));
        // The even curve is half way up at the half way point.
        Ops.setFade(rig.e, 0, 0, 4 * SR, 2 * SR, 0, 0, 0);
        assertEquals(0.5f, Fades.gainAt(rig.s.state.tracks[0].fades, SR), 0.02);

        // Bent one way it comes up sooner, the other way it holds back.
        Ops.setFade(rig.e, 0, 0, 4 * SR, 2 * SR, 0, 80, 0);
        float early = Fades.gainAt(rig.s.state.tracks[0].fades, SR);
        Ops.setFade(rig.e, 0, 0, 4 * SR, 2 * SR, 0, -80, 0);
        float late = Fades.gainAt(rig.s.state.tracks[0].fades, SR);
        assertTrue("sooner: " + early, early > 0.7);
        assertTrue("later: " + late, late < 0.3);

        // However it is bent, it still starts at silence and ends at full.
        for (int shape : new int[] {-100, -40, 0, 40, 100}) {
            assertEquals(0f, Fades.curve(0, shape), 0);
            assertEquals(1f, Fades.curve(1, shape), 0);
            float prev = 0;
            for (int i = 1; i <= 50; i++) {
                float g = Fades.curve(i / 50.0, shape);
                assertTrue("rises all the way, shape " + shape, g >= prev - 1e-6);
                prev = g;
            }
        }
    }

    @Test public void theOlderFadeFormatStillLoads() throws Exception {
        // Sessions written before fades could be bent stored threes.
        java.util.List<Object> old = new java.util.ArrayList<>();
        old.add(1000.0); old.add(500.0); old.add(1.0);
        old.add(8000.0); old.add(400.0); old.add(-1.0);
        long[] f = Fades.fromList(old);
        assertEquals(8, f.length);
        assertEquals(1000, f[0]);
        assertEquals(500, f[1]);
        assertEquals(1, f[2]);
        assertEquals("with no bend", 0, f[3]);
        assertEquals(8000, f[4]);
        assertEquals(-1, f[6]);
        assertEquals(0f, Fades.gainAt(f, 1000), 1e-6);
        assertEquals(1f, Fades.gainAt(f, 1500), 1e-6);
    }

    @Test public void recordingLeavesTheTakeAsItsOwnRegion() throws Exception {
        rig.fill(0, Rig.signal(6 * SR));
        rig.fill(1, Rig.sine(6 * SR, 300, 0.3));
        rig.s.state.countIn = com.alonmeller.slil.core.model.SessionState.COUNT_OFF;
        rig.s.state.tracks[1].arm = true;
        rig.e.locate(SR);
        rig.e.record();
        rig.runSeconds(2.0);
        rig.stopAndSettle();
        long[] sp = splits(1);
        assertEquals("a take dropped into a track is bounded on both sides", 2, sp.length);
        assertEquals(SR, sp[0], 2000);
        assertEquals(3 * SR, sp[1], 4000);
        assertEquals(3, Regions.count(sp, rig.read(1).length));
        long[] r = Ops.regionAt(rig.s, 1, 2 * SR);
        assertEquals(sp[0], r[0]);
        assertEquals(sp[1], r[1]);
        assertTrue(rig.e.undo());
        assertEquals("undoing the take takes its region with it", 0, splits(1).length);
        assertTrue(rig.e.redo());
        assertEquals(2, splits(1).length);
    }

    @Test public void aTakeAtTheEndOfATrackLeavesOneBoundary() throws Exception {
        rig.s.state.countIn = com.alonmeller.slil.core.model.SessionState.COUNT_OFF;
        rig.s.state.tracks[0].arm = true;
        rig.source = t -> 0.3 * Math.sin(2 * Math.PI * 440 * t / SR);
        rig.e.locate(SR);
        rig.e.record();
        rig.runSeconds(1.5);
        rig.stopAndSettle();
        // Silence up to where it began, then the take; the end of the tape is not a split.
        assertEquals(1, splits(0).length);
        assertEquals(2, Regions.count(splits(0), rig.read(0).length));
    }
}
