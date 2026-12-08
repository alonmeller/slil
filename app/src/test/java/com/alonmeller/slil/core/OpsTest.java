package com.alonmeller.slil.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import com.alonmeller.slil.core.engine.Ops;
import com.alonmeller.slil.core.engine.UndoStack;
import com.alonmeller.slil.core.io.TapeFile;
import com.alonmeller.slil.core.io.TapeIo;
import com.alonmeller.slil.core.io.WavReader;
import com.alonmeller.slil.core.io.WavWriter;
import com.alonmeller.slil.core.model.Laws;
import com.alonmeller.slil.core.model.Session;
import com.alonmeller.slil.core.model.SessionState;
import com.alonmeller.slil.core.model.SessionStore;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.util.List;

public class OpsTest {
    private static final int SR = Const.SR;
    private Rig rig;

    @Before public void setUp() throws Exception { rig = new Rig(); }
    @After public void tearDown() { rig.close(); }

    private static float[] readWav(File f, int channel) throws Exception {
        try (WavReader r = new WavReader(new FileInputStream(f))) {
            float[][] d = new float[r.channels][(int) r.frames];
            int got = 0, n;
            while ((n = r.read(d, got, (int) r.frames - got)) > 0) got += n;
            assertEquals(r.frames, got);
            return d[channel];
        }
    }

    @Test public void clearCanBeUndone() throws Exception {
        float[] a = Rig.signal(SR);
        rig.fill(1, a);
        Ops.clearTrack(rig.e, 1);
        assertEquals(0, rig.read(1).length);
        assertEquals(UndoStack.CLEAR, rig.e.undoStack().undoKind());
        assertTrue(rig.e.undo());
        assertTrue(Rig.maxDiff(a, rig.read(1), 0, SR) == 0);
        assertTrue(rig.e.redo());
        assertEquals(0, rig.read(1).length);
        // Clearing an empty track does nothing and leaves nothing to undo.
        rig.e.undoStack().clear();
        Ops.clearTrack(rig.e, 2);
        assertFalse(rig.e.undoStack().canUndo());
    }

    @Test public void reverseTwiceIsTheOriginal() throws Exception {
        float[] a = Rig.signal(SR + 777);
        rig.fill(0, a);
        Ops.reverseTrack(rig.e, 0);
        float[] rev = rig.read(0);
        assertEquals(a.length, rev.length);
        for (int i = 0; i < a.length; i += 97) assertEquals(a[i], rev[a.length - 1 - i], 0);
        Ops.reverseTrack(rig.e, 0);
        assertTrue(Rig.maxDiff(a, rig.read(0), 0, a.length) == 0);
    }

    @Test public void eraseSilencesOnlyTheRange() throws Exception {
        float[] a = Rig.sine(3 * SR, 300, 0.4);
        rig.fill(2, a);
        Ops.eraseRange(rig.e, 2, SR, 2 * SR);
        float[] got = rig.read(2);
        assertTrue(Rig.maxDiff(a, got, 0, SR) == 0);
        assertTrue(Rig.maxDiff(a, got, 2 * SR, 3 * SR) == 0);
        assertTrue(Rig.rms(got, SR + 300, 2 * SR - 300) == 0);
        for (int i = SR - 5; i < 2 * SR + 5; i++) assertTrue("click at " + i, Math.abs(got[i] - got[i - 1]) < 0.03);
        assertTrue(rig.e.undo());
        assertTrue(Rig.maxDiff(a, rig.read(2), 0, a.length) == 0);
    }

    @Test public void cutClosesTheGapOnEveryTrack() throws Exception {
        float[] a = Rig.signal(4 * SR), b = Rig.sine(4 * SR, 300, 0.3);
        rig.fill(0, a); rig.fill(1, b);
        rig.s.state.markA = SR; rig.s.state.markB = 2 * SR; rig.s.state.loop = true;
        Ops.cutRange(rig.e, new int[] {0, 1}, SR, 2 * SR, null);
        float[] g0 = rig.read(0), g1 = rig.read(1);
        assertEquals(3 * SR, g0.length);
        assertEquals(3 * SR, g1.length);
        // Before the cut, untouched apart from the cross-faded splice; after it,
        // the second half has moved one second earlier, on both tracks together.
        assertTrue(Rig.maxDiff(a, g0, 0, SR - 300) == 0);
        for (int i = SR + 300; i < 3 * SR; i++) assertEquals(a[i + SR], g0[i], 0);
        for (int i = SR + 300; i < 3 * SR; i++) assertEquals(b[i + SR], g1[i], 0);
        // No click at the splice.
        for (int i = SR - 400; i < SR + 400; i++) {
            assertTrue("click at " + i, Math.abs(g0[i] - g0[i - 1]) < 0.1);
        }
        assertEquals("the marks no longer mean anything", -1, rig.s.state.markA);
        assertFalse(rig.s.state.loop);
        assertEquals(SR, rig.s.state.position);

        assertTrue(rig.e.undo());
        assertTrue(Rig.maxDiff(a, rig.read(0), 0, a.length) == 0);
        assertTrue(Rig.maxDiff(b, rig.read(1), 0, b.length) == 0);
        assertEquals(SR, rig.s.state.markA);
        assertTrue(rig.s.state.loop);
        assertTrue(rig.e.redo());
        assertEquals(3 * SR, rig.read(0).length);
    }

    @Test public void trimKeepsOnlyTheMarkedStretch() throws Exception {
        float[] a = Rig.signal(4 * SR);
        rig.fill(0, a);
        Ops.trimTo(rig.e, new int[] {0}, SR, 3 * SR, null);
        float[] got = rig.read(0);
        assertEquals(2 * SR, got.length);
        for (int i = 300; i < 2 * SR - 300; i++) assertEquals(a[i + SR], got[i], 0);
        // Both new edges fade in and out instead of starting on a jump.
        assertTrue(Math.abs(got[0]) < Math.abs(a[SR]) * 0.1 + 1e-4);
        assertTrue(Math.abs(got[got.length - 1]) < 0.02);
        assertEquals(0, rig.s.state.position);
        assertTrue(rig.e.undo());
        assertEquals(4 * SR, rig.read(0).length);
    }

    @Test public void duplicateRepeatsTheStretchInPlace() throws Exception {
        float[] a = Rig.signal(4 * SR);
        rig.fill(0, a);
        rig.s.state.markA = SR; rig.s.state.markB = 2 * SR;
        Ops.duplicateRange(rig.e, new int[] {0}, SR, 2 * SR, null);
        float[] got = rig.read(0);
        assertEquals(5 * SR, got.length);
        for (int i = 300; i < 2 * SR - 300; i++) assertEquals(a[i], got[i], 0);
        // The copy sits straight after the original ...
        for (int i = 2 * SR + 300; i < 3 * SR - 300; i++) assertEquals(a[i - SR], got[i], 0);
        // ... and the rest of the song follows it.
        for (int i = 3 * SR + 300; i < 5 * SR; i++) assertEquals(a[i - SR], got[i], 0);
        assertEquals("the marks still cover the original, so it can be done again", SR, rig.s.state.markA);
        assertEquals(2 * SR, rig.s.state.markB);
        Ops.duplicateRange(rig.e, new int[] {0}, SR, 2 * SR, null);
        assertEquals(6 * SR, rig.read(0).length);
    }

    @Test public void insertSilencePushesTheRestLater() throws Exception {
        float[] a = Rig.signal(3 * SR);
        rig.fill(0, a);
        Ops.insertSilence(rig.e, new int[] {0}, SR, SR / 2, null);
        float[] got = rig.read(0);
        assertEquals(3.5 * SR, got.length, 0);
        assertTrue(Rig.maxDiff(a, got, 0, SR - 300) == 0);
        assertTrue("the gap is silent", Rig.rms(got, SR + 300, (int) (1.5 * SR) - 300) == 0);
        for (int i = (int) (1.5 * SR) + 300; i < 3.5 * SR; i++) assertEquals(a[i - SR / 2], got[i], 0);
        for (int i = SR - 400; i < 1.6 * SR; i++) {
            assertTrue("click at " + i, Math.abs(got[i] - got[i - 1]) < 0.1);
        }
        assertTrue(rig.e.undo());
        assertEquals(3 * SR, rig.read(0).length);
    }

    @Test public void editingSkipsEmptyTracksAndKeepsTheOthersInStep() throws Exception {
        float[] a = Rig.signal(3 * SR);
        rig.fill(0, a);
        Ops.cutRange(rig.e, new int[] {0, 1, 2, 3}, SR, 2 * SR, null);
        assertEquals(2 * SR, rig.read(0).length);
        assertEquals(0, rig.read(1).length);
        assertTrue(rig.e.undo());
        assertEquals(3 * SR, rig.read(0).length);
    }

    @Test public void editingIsRefusedWhileTheTapeRolls() throws Exception {
        rig.fill(0, Rig.signal(2 * SR));
        rig.e.play();
        rig.runSeconds(0.1);
        try {
            Ops.cutRange(rig.e, new int[] {0}, 0, SR, null);
            throw new AssertionError("should have been refused");
        } catch (Ops.Busy expected) {
            // The tape has to be stopped first.
        }
        rig.e.stop();
        rig.settle();
        Ops.cutRange(rig.e, new int[] {0}, 0, SR, null);
        assertEquals(SR, rig.read(0).length);
    }

    @Test public void mergeBouncesTracksAndResetsTheirStrips() throws Exception {
        float[] a = Rig.sine(2 * SR, 500, 0.3), b = Rig.sine(SR, 2000, 0.2), c = Rig.sine(SR, 100, 0.1);
        rig.fill(0, a); rig.fill(1, b); rig.fill(3, c);
        SessionState st = rig.s.state;
        st.tracks[0].level = 0.5f;                       // quieter than unity
        st.tracks[0].pan = -1f;                          // pan must not matter
        st.tracks[1].mute = true;                        // nor must mute: the choice of sources decides
        float g0 = Laws.faderGain(0.5f);

        Ops.merge(rig.e, new boolean[] {true, true, false, false}, 1, false, null);

        float[] m = rig.read(1);
        assertEquals(2 * SR, m.length);
        assertEquals(0.3 * g0, Rig.tone(m, 4800, SR - 4800, 500), 0.003);
        assertEquals(0.2, Rig.tone(m, 4800, SR - 4800, 2000), 0.003);
        assertEquals(0.3 * g0, Rig.tone(m, SR + 4800, 2 * SR - 4800, 500), 0.003);
        assertTrue(Rig.tone(m, SR + 4800, 2 * SR - 4800, 2000) < 0.002);
        assertEquals("source that is not the destination is wiped", 0, rig.read(0).length);
        assertTrue("uninvolved track is untouched", Rig.maxDiff(c, rig.read(3), 0, SR) == 0);
        assertEquals(Laws.UNITY, st.tracks[0].level, 0);
        assertEquals(0f, st.tracks[0].pan, 0);
        assertFalse(st.tracks[1].mute);

        assertTrue(rig.e.undo());
        assertTrue(Rig.maxDiff(a, rig.read(0), 0, a.length) == 0);
        assertTrue(Rig.maxDiff(b, rig.read(1), 0, b.length) == 0);
        assertEquals(0.5f, st.tracks[0].level, 0);
        assertEquals(-1f, st.tracks[0].pan, 0);
        assertTrue(st.tracks[1].mute);

        assertTrue(rig.e.redo());
        assertEquals(0, rig.read(0).length);
        assertEquals(2 * SR, rig.read(1).length);
        assertEquals(Laws.UNITY, st.tracks[0].level, 0);
    }

    @Test public void mergeOntoAnEmptyTrackKeepsNothingElse() throws Exception {
        float[] a = Rig.sine(SR, 500, 0.3), b = Rig.sine(SR, 2000, 0.2);
        rig.fill(0, a); rig.fill(1, b);
        Ops.merge(rig.e, new boolean[] {true, true, false, false}, 3, false, null);
        assertEquals(0, rig.read(0).length);
        assertEquals(0, rig.read(1).length);
        float[] m = rig.read(3);
        assertEquals(0.3, Rig.tone(m, 4800, SR - 4800, 500), 0.003);
        assertEquals(0.2, Rig.tone(m, 4800, SR - 4800, 2000), 0.003);
    }

    @Test public void mergeWithEchoPrintsTheTail() throws Exception {
        float[] a = new float[SR / 2];
        for (int i = 0; i < 2000; i++) a[i] = (float) (0.6 * Math.sin(2 * Math.PI * 800 * i / SR));
        rig.fill(0, a);
        rig.s.state.tracks[0].echo = 1f;
        rig.s.state.echoRepeat = 0.5f;
        rig.s.state.echoReverb = 0f;
        Ops.merge(rig.e, new boolean[] {true, false, false, false}, 0, true, null);
        float[] m = rig.read(0);
        assertTrue("the echo tail makes the track longer: " + m.length, m.length > SR);
        assertTrue(Rig.rms(m, SR / 2, SR) > 0.005);
        assertEquals("the echo is printed, so the send goes back to zero", 0f, rig.s.state.tracks[0].echo, 0);
    }

    @Test public void wavImportConvertsRateAndChannels() throws Exception {
        // A 44.1 kHz stereo 16-bit file: 440 Hz on the left, 1000 Hz on the right.
        File wav = new File(rig.dir, "in.wav");
        int n = 44100 * 2;
        float[] l = new float[n], r = new float[n];
        for (int i = 0; i < n; i++) {
            l[i] = (float) (0.5 * Math.sin(2 * Math.PI * 440 * i / 44100.0));
            r[i] = (float) (0.25 * Math.sin(2 * Math.PI * 1000 * i / 44100.0));
        }
        try (WavWriter w = new WavWriter(wav, 44100, 2, WavWriter.PCM16)) { w.write(l, r, 0, n); }

        File tl = rig.e.undoStack().newFile(".imp"), tr = rig.e.undoStack().newFile(".imp");
        long frames = Ops.wavToTape(new FileInputStream(wav), new File[] {tl, tr}, null);
        assertEquals(2 * SR, frames, 2);
        Ops.importToTracks(rig.e, new int[] {2, 3}, new File[] {tl, tr}, 0);
        float[] a = rig.read(2), b = rig.read(3);
        assertEquals(0.5, Rig.tone(a, 4800, a.length - 4800, 440), 0.003);
        assertEquals(0.25, Rig.tone(b, 4800, b.length - 4800, 1000), 0.003);
        assertTrue(Rig.tone(a, 4800, a.length - 4800, 1000) < 0.001);

        // Mono mix-down of the same file onto a track that already has audio, one second in.
        File tm = rig.e.undoStack().newFile(".imp");
        Ops.wavToTape(new FileInputStream(wav), new File[] {tm}, null);
        float[] before = Rig.sine(SR / 2, 300, 0.3);
        rig.fill(0, before);
        Ops.importToTracks(rig.e, new int[] {0}, new File[] {tm}, SR);
        float[] m = rig.read(0);
        assertEquals(3 * SR, m.length, 2);
        assertTrue(Rig.maxDiff(before, m, 0, before.length) == 0);
        assertTrue(Rig.rms(m, SR / 2, SR) == 0);
        assertEquals(0.25, Rig.tone(m, SR + 4800, 3 * SR - 4800, 440), 0.003);
        assertEquals(0.125, Rig.tone(m, SR + 4800, 3 * SR - 4800, 1000), 0.003);
        assertTrue(rig.e.undo());
        assertTrue(Rig.maxDiff(before, rig.read(0), 0, before.length) == 0);
        assertEquals(before.length, rig.read(0).length);
    }

    @Test public void wavFormatsRoundTrip() throws Exception {
        float[] x = Rig.signal(5000);
        int[] formats = {WavWriter.PCM16, WavWriter.PCM24, WavWriter.FLOAT32};
        double[] tol = {1.6 / 32768, 1.0 / 8388608, 0};
        for (int i = 0; i < formats.length; i++) {
            File f = new File(rig.dir, "f" + formats[i] + ".wav");
            try (WavWriter w = new WavWriter(f, SR, 1, formats[i])) { w.write(x, null, 0, x.length); }
            float[] y = readWav(f, 0);
            assertEquals(x.length, y.length);
            assertTrue("format " + formats[i], Rig.maxDiff(x, y, 0, x.length) <= tol[i]);
        }
    }

    @Test public void mixExportMatchesWhatPlays() throws Exception {
        float[] a = Rig.sine(2 * SR, 500, 0.3), b = Rig.sine(SR, 2000, 0.2);
        rig.fill(0, a); rig.fill(1, b);
        rig.s.state.tracks[0].pan = -1f;
        rig.s.state.tracks[1].pan = 1f;
        File out = new File(rig.dir, "mix.wav");
        long frames = Ops.exportMixWav(rig.s, out, WavWriter.PCM24, null);
        float[] l = readWav(out, 0), r = readWav(out, 1);
        assertEquals(frames, l.length);
        assertTrue("about the length of the song: " + frames, frames >= 2 * SR && frames < 2 * SR + SR);
        assertEquals(0.3, Rig.tone(l, 4800, SR - 4800, 500), 0.003);
        assertTrue(Rig.tone(r, 4800, SR - 4800, 500) < 0.001);
        assertEquals(0.2, Rig.tone(r, 4800, SR - 4800, 2000), 0.003);
        // The song starts at the first sample: no gap from the limiter's look-ahead.
        assertEquals(a[1], l[1], 1e-4);
        assertEquals(a[100], l[100], 1e-4);
    }

    @Test public void mixExportFollowsTheTapeSpeed() throws Exception {
        rig.fill(0, Rig.sine(2 * SR, 440, 0.3));
        rig.s.state.speed = 1f;                           // double speed
        File out = new File(rig.dir, "fast.wav");
        long frames = Ops.exportMixWav(rig.s, out, WavWriter.FLOAT32, null);
        assertTrue("half as long: " + frames, frames >= SR && frames < SR + SR / 2);
        float[] l = readWav(out, 0);
        assertEquals(0.3 * Laws.panLeft(0), Rig.tone(l, 4800, SR - 4800, 880), 0.003);
    }

    @Test public void stemsAreRawAndEquallyLong() throws Exception {
        float[] a = Rig.signal(2 * SR), b = Rig.sine(SR, 2000, 0.2);
        rig.fill(0, a); rig.fill(1, b);
        rig.s.state.tracks[1].level = 0.1f;               // strip settings do not affect a stem
        File f = new File(rig.dir, "t2.wav");
        Ops.exportTrackWav(rig.s, 1, f, WavWriter.FLOAT32, null);
        float[] y = readWav(f, 0);
        assertEquals(2 * SR, y.length);
        assertTrue(Rig.maxDiff(b, y, 0, SR) == 0);
        assertTrue(Rig.rms(y, SR, 2 * SR) == 0);
    }

    @Test public void sessionZipRoundTrip() throws Exception {
        float[] a = Rig.signal(SR);
        rig.fill(0, a);
        rig.s.state.name = "שיר חדש";
        rig.s.state.bpm = 97;
        rig.s.state.tracks[0].name = "גיטרה";
        ByteArrayOutputStream zip = new ByteArrayOutputStream();
        Ops.exportSessionZip(rig.s, zip, null);

        SessionStore store = new SessionStore(new File(rig.dir, "store"));
        String id = Ops.importSessionZip(store, new ByteArrayInputStream(zip.toByteArray()), "Imported");
        Session s2 = store.open(id);
        try {
            assertEquals("שיר חדש", s2.state.name);
            assertEquals(97.0, s2.state.bpm, 0);
            assertEquals("גיטרה", s2.state.tracks[0].name);
            float[] got = new float[SR];
            new TapeIo(4096).read(s2.tracks[0].tape, 0, got, 0, SR);
            assertTrue(Rig.maxDiff(a, got, 0, SR) == 0);
        } finally {
            s2.close();
        }
    }

    @Test public void sessionStoreListsDuplicatesRenamesDeletes() throws Exception {
        SessionStore store = new SessionStore(new File(rig.dir, "store2"));
        Session s1 = store.create("One");
        new TapeIo(4096).write(s1.tracks[0].tape, 0, Rig.signal(SR), 0, SR);
        s1.save();
        s1.close();
        Session s2 = store.create("Two");
        s2.close();
        List<SessionStore.Info> list = store.list();
        assertEquals(2, list.size());
        SessionStore.Info one = list.get(0).name.equals("One") ? list.get(0) : list.get(1);
        assertEquals(1.0, one.seconds, 0.001);
        String copyId = store.duplicate(one, "One copy");
        assertNotEquals(one.id(), copyId);
        Session c = store.open(copyId);
        assertEquals("One copy", c.state.name);
        assertEquals(SR, c.tracks[0].frames());
        c.close();
        store.rename(one, "Uno");
        boolean found = false;
        for (SessionStore.Info i : store.list()) found |= i.name.equals("Uno");
        assertTrue(found);
        store.delete(one);
        assertEquals(2, store.list().size());
    }

    @Test public void settingsSurviveSavingAndADamagedFile() throws Exception {
        SessionState st = rig.s.state;
        st.name = "A \"quoted\" name\n"; st.bpm = 133.5; st.beats = 6; st.unit = 8; st.markA = 1234; st.markB = 99999;
        st.loop = true; st.tracks[2].pan = -0.25f; st.tracks[2].echo = 0.6f; st.echoSync = true; st.speed = 0.61f;
        rig.s.save();
        Session again = Session.open(rig.s.dir);
        try {
            SessionState b = again.state;
            assertEquals(st.name, b.name);
            assertEquals(133.5, b.bpm, 0);
            assertEquals(6, b.beats); assertEquals(8, b.unit);
            assertEquals(1234, b.markA); assertEquals(99999, b.markB);
            assertTrue(b.loop && b.echoSync);
            assertEquals(-0.25f, b.tracks[2].pan, 0);
            assertEquals(0.6f, b.tracks[2].echo, 0);
            assertEquals(0.61f, b.speed, 0);
        } finally {
            again.close();
        }
        // Garbage in session.json must not make the recordings unreachable.
        java.nio.file.Files.write(new File(rig.s.dir, Session.STATE_FILE).toPath(), "{not json".getBytes());
        Session broken = Session.open(rig.s.dir);
        assertEquals(120.0, broken.state.bpm, 0);
        broken.close();
    }

    @Test public void tapeFileRejectsForeignFiles() throws Exception {
        File f = new File(rig.dir, "x.wav");
        try (WavWriter w = new WavWriter(f, SR, 2, WavWriter.PCM16)) { w.write(new float[10], new float[10], 0, 10); }
        try {
            TapeFile.open(f);
            throw new AssertionError("should have been rejected");
        } catch (java.io.IOException expected) { }
    }
}
