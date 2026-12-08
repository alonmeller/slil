package com.alonmeller.slil.core.engine;

import com.alonmeller.slil.core.Const;
import com.alonmeller.slil.core.dsp.Sinc;
import com.alonmeller.slil.core.io.TapeFile;
import com.alonmeller.slil.core.io.TapeIo;
import com.alonmeller.slil.core.model.Regions;
import com.alonmeller.slil.core.model.Session;
import com.alonmeller.slil.core.model.Track;

import java.io.IOException;
import java.util.ArrayList;

/**
 * Puts recorded input onto the tape. It runs on its own thread, behind the
 * audio thread, so slow storage never interrupts the sound.
 *
 * What it takes care of:
 * - every chunk lands at the tape position the engine worked out for it;
 * - at any tape speed other than 1 the input is resampled, exactly as a tape
 *   deck records "slower" or "faster" sound;
 * - the start and end of each stretch of recording are cross-faded with what
 *   was there, so punching in and out never clicks;
 * - the audio that gets overwritten is saved first, so the take can be undone.
 */
final class RecWriter {
    interface Events {
        /** A take ended. {@code recorded} tells whether anything was written. */
        void takeFinished(boolean recorded);
        void failed(String code);
    }

    /** Length of the punch cross-fades, in frames (8 ms). */
    static final int FADE = 384;
    private static final long MIN_FREE_BYTES = 48L * 1024 * 1024;

    private final RecQueue queue;
    private final UndoStack undo;
    private final Events events;
    private final TapeIo io = new TapeIo(4096);
    private final float[] cur = new float[4096], out = new float[4096], gen = new float[4096];
    private final float[] peakScratch = new float[4096];
    private final Tr[] trs = new Tr[Const.TRACKS];

    private volatile Session session;
    private UndoStack.RegionAction action;
    private boolean failed, wroteAny;
    /** Sound-on-sound for the current take: add to the tape instead of replacing. */
    private boolean layer;
    private int blocksSinceSpaceCheck;
    private volatile boolean busy;

    /** Recording state of one track within the current take. */
    private static final class Tr {
        boolean inRun;
        double expect;                   // tape position the next chunk should start at
        long runFrames;                  // frames written in this stretch
        long lastEnd;                    // tape frame after the last one written
        final float[] before = new float[FADE], after = new float[FADE];   // last FADE frames: old and new content
        final StreamRing ring = new StreamRing(8192);
        boolean resampling;
        long nextK;                      // next tape frame the resampler will produce
        final ArrayList<double[]> segs = new ArrayList<>();   // {input start index, frames, tape start, speed}
        final ArrayList<long[]> saved = new ArrayList<>();    // tape ranges already saved for undo
        long takeFrom = -1, takeTo = -1;                      // what this take covered, for its region
    }

    RecWriter(RecQueue queue, UndoStack undo, Events events) {
        this.queue = queue; this.undo = undo; this.events = events;
        for (int i = 0; i < trs.length; i++) trs[i] = new Tr();
    }

    void setSession(Session s) { session = s; }

    /** True while a take is open or blocks are waiting. */
    boolean isBusy() { return busy || queue.size() > 0; }

    /** Handles everything waiting in the queue. Returns true if it did any work. */
    boolean drain() {
        boolean did = false;
        RecBlock b;
        while ((b = queue.peek()) != null) {
            did = true;
            try {
                handle(b);
            } catch (IOException | RuntimeException e) {
                fail(e instanceof IOException ? "disk" : "internal");
            }
            queue.release();
        }
        return did;
    }

    private void fail(String code) {
        if (!failed) { failed = true; events.failed(code); }
    }

    private void handle(RecBlock b) throws IOException {
        Session s = session;
        if (s == null) return;
        switch (b.type) {
            case RecBlock.BEGIN:
                busy = true;
                failed = false; wroteAny = false; blocksSinceSpaceCheck = 0;
                layer = b.layer;
                if (s.dir.getUsableSpace() < MIN_FREE_BYTES) { action = null; fail("full"); break; }
                action = new UndoStack.RegionAction(undo.newFile(".pre"));
                for (int t = 0; t < Const.TRACKS; t++) {
                    Tr tr = trs[t];
                    tr.inRun = false; tr.resampling = false; tr.segs.clear(); tr.saved.clear();
                    tr.takeFrom = -1; tr.takeTo = -1;
                    action.lenBefore[t] = s.tracks[t].frames();
                    action.splitsOther[t] = s.state.tracks[t].splits.clone();
                }
                break;
            case RecBlock.DATA:
                if (action == null || failed) break;
                if (++blocksSinceSpaceCheck >= 200) {
                    blocksSinceSpaceCheck = 0;
                    if (s.dir.getUsableSpace() < MIN_FREE_BYTES) { fail("full"); break; }
                }
                for (int t = 0; t < Const.TRACKS; t++) {
                    if ((b.mask & (1 << t)) != 0) chunk(s, t, b);
                }
                break;
            case RecBlock.END:
                if (action != null) {
                    for (int t = 0; t < Const.TRACKS; t++) {
                        if (trs[t].inRun) endRun(s, t);
                        action.lenAfter[t] = s.tracks[t].frames();
                        s.tracks[t].tape.flushHeader();
                    }
                    boolean recorded = wroteAny && !action.isEmpty();
                    // What was just put down becomes a region of its own.
                    if (recorded) {
                        for (int t = 0; t < Const.TRACKS; t++) {
                            Tr tr = trs[t];
                            if (tr.takeFrom < 0) continue;
                            long len = s.tracks[t].frames();
                            long[] sp = s.state.tracks[t].splits;
                            sp = Regions.add(sp, len, tr.takeFrom);
                            sp = Regions.add(sp, len, tr.takeTo);
                            s.state.tracks[t].splits = sp;
                        }
                    }
                    if (recorded) undo.push(action); else action.dispose();
                    action = null;
                    if (recorded) s.markDirty();
                    busy = false;
                    events.takeFinished(recorded);
                }
                busy = false;
                break;
            default:
                break;
        }
    }

    private void chunk(Session s, int t, RecBlock b) throws IOException {
        Tr tr = trs[t];
        double start = b.tapeStart;
        if (tr.inRun) {
            if (Math.abs(start - tr.expect) > 0.01) endRun(s, t);
            else start = tr.expect;       // continue exactly where the last chunk ended
        }
        if (!tr.inRun) {
            tr.inRun = true; tr.runFrames = 0; tr.resampling = false; tr.segs.clear();
            tr.ring.clear();
            tr.nextK = (long) Math.ceil(start - 1e-9);
            tr.lastEnd = tr.nextK;
        }
        float[] data = b.data[t];
        boolean direct = !tr.resampling && b.speed == 1.0 && start == Math.rint(start);
        if (direct) {
            long k = (long) start;
            for (int done = 0; done < b.n; ) {
                int c = Math.min(b.n - done, cur.length);
                put(s, t, k + done, data, done, c);
                done += c;
            }
            tr.ring.append(data, 0, b.n);
            tr.nextK = k + b.n;
        } else {
            tr.resampling = true;
            tr.segs.add(new double[] {tr.ring.count(), b.n, start, b.speed});
            tr.ring.append(data, 0, b.n);
            resample(s, t);
        }
        tr.expect = start + b.n * b.speed;
    }

    /** Produces every tape frame for which enough input has arrived. */
    private void resample(Session s, int t) throws IOException {
        Tr tr = trs[t];
        int m = 0;
        long first = tr.nextK;
        while (!tr.segs.isEmpty()) {
            double[] sg = tr.segs.get(0);
            double inStart = sg[0], frames = sg[1], tapeStart = sg[2], speed = sg[3];
            double tapeEnd = tapeStart + frames * speed;
            double ratio = 1.0 / speed;          // input samples per tape frame
            if (tr.nextK < tapeStart - 1e-9) tr.nextK = (long) Math.ceil(tapeStart - 1e-9);
            boolean waiting = false;
            while (tr.nextK < tapeEnd - 1e-9) {
                double tau = inStart + (tr.nextK - tapeStart) / speed;
                if (!tr.ring.ready(tau, ratio)) { waiting = true; break; }
                if (m == 0) first = tr.nextK;
                gen[m++] = tr.ring.at(tau, ratio);
                tr.nextK++;
                if (m == gen.length) { put(s, t, first, gen, 0, m); m = 0; }
            }
            if (waiting) break;
            tr.segs.remove(0);
        }
        if (m > 0) put(s, t, first, gen, 0, m);
    }

    /** Writes {@code n} frames to the tape at {@code k}, fading in at the start of a stretch. */
    private void put(Session s, int t, long k, float[] src, int off, int n) throws IOException {
        if (n <= 0) return;
        if (k < 0) {                          // nothing is ever recorded before the start of the tape
            int skip = (int) Math.min(n, -k);
            k += skip; off += skip; n -= skip;
            if (n <= 0) return;
        }
        if (k + n > Const.MAX_TAPE_FRAMES) {
            n = (int) Math.max(0, Const.MAX_TAPE_FRAMES - k);
            if (n <= 0) return;
        }
        Tr tr = trs[t];
        Track track = s.tracks[t];
        TapeFile tape = track.tape;
        io.read(tape, k, cur, 0, n);
        savePreImage(t, k, n);
        for (int i = 0; i < n; i++) {
            long idx = tr.runFrames + i;
            float w = idx < FADE ? (idx + 1) / (float) (FADE + 1) : 1f;
            float x = src[off + i];
            float nv = layer ? cur[i] + x * w : cur[i] + (x - cur[i]) * w;
            int ri = (int) (idx % FADE);
            tr.before[ri] = cur[i];
            tr.after[ri] = nv;
            out[i] = nv;
        }
        io.write(tape, k, out, 0, n);
        tr.runFrames += n;
        tr.lastEnd = k + n;
        if (tr.takeFrom < 0 || k < tr.takeFrom) tr.takeFrom = k;
        if (k + n > tr.takeTo) tr.takeTo = k + n;
        wroteAny = true;
        track.peaks.update(tape, io, k, k + n, peakScratch);
    }

    /** Saves the part of {@code [k, k+n)} (already read into {@code cur}) that has not been saved yet. */
    private void savePreImage(int t, long k, int n) throws IOException {
        long end = Math.min(k + n, action.lenBefore[t]);
        if (end <= k) return;
        ArrayList<long[]> saved = trs[t].saved;
        long at = k;
        // Walk the gaps between the ranges that are already saved.
        for (int i = 0; i < saved.size() && at < end; i++) {
            long[] r = saved.get(i);
            if (r[1] <= at) continue;
            if (r[0] >= end) break;
            if (r[0] > at) action.save(t, at, cur, (int) (at - k), (int) (r[0] - at));
            at = Math.max(at, r[1]);
        }
        if (at < end) action.save(t, at, cur, (int) (at - k), (int) (end - at));
        addRange(saved, k, end);
    }

    private static void addRange(ArrayList<long[]> set, long a, long b) {
        int i = 0;
        while (i < set.size() && set.get(i)[1] < a) i++;
        while (i < set.size() && set.get(i)[0] <= b) {
            long[] r = set.remove(i);
            a = Math.min(a, r[0]); b = Math.max(b, r[1]);
        }
        set.add(i, new long[] {a, b});
    }

    /** Ends a stretch of recording: flushes the resampler and fades the last frames back into the old audio. */
    private void endRun(Session s, int t) throws IOException {
        Tr tr = trs[t];
        if (tr.resampling) {
            tr.ring.appendZeros(Sinc.reach(2.0) + 2);
            resample(s, t);
            tr.segs.clear();
        }
        tr.inRun = false; tr.resampling = false;
        int len = (int) Math.min(FADE, tr.runFrames);
        if (len <= 0) return;
        Track track = s.tracks[t];
        long start = tr.lastEnd - len;
        for (int j = 0; j < len; j++) {
            int ri = (int) ((tr.runFrames - len + j) % FADE);
            float w = 1f - (j + 1) / (float) (len + 1);
            out[j] = tr.before[ri] + (tr.after[ri] - tr.before[ri]) * w;
        }
        io.write(track.tape, start, out, 0, len);
        track.peaks.update(track.tape, io, start, start + len, peakScratch);
        tr.runFrames = 0;
    }
}
