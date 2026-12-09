package com.alonmeller.slil.core.engine;

import com.alonmeller.slil.core.Const;
import com.alonmeller.slil.core.io.TapeFile;
import com.alonmeller.slil.core.io.TapeIo;
import com.alonmeller.slil.core.io.WavReader;
import com.alonmeller.slil.core.io.WavWriter;
import com.alonmeller.slil.core.model.Laws;
import com.alonmeller.slil.core.model.Fades;
import com.alonmeller.slil.core.model.Regions;
import com.alonmeller.slil.core.model.Session;
import com.alonmeller.slil.core.model.SessionState;
import com.alonmeller.slil.core.model.SessionStore;
import com.alonmeller.slil.core.model.Track;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Everything that works on the tape while it stands still: clearing, erasing,
 * reversing and merging tracks, importing audio, and rendering the mix.
 * Operations that change audio can be undone.
 */
public final class Ops {
    private Ops() {}

    /** Reports progress of a long operation and lets the user cancel it. */
    public interface Progress {
        void update(float fraction);
        boolean cancelled();
    }

    /** Receives the rendered stereo mix. */
    public interface MixSink {
        void write(float[] left, float[] right, int n) throws IOException;
    }

    public static final class Cancelled extends IOException {
        public Cancelled() { super("cancelled"); }
    }

    private static final int BLOCK = Const.MAX_BLOCK;

    /** Thrown when an operation needs the tape and it is moving. */
    public static final class Busy extends IOException {
        public Busy() { super("busy"); }
    }

    private static void exclusive(Engine e) throws IOException {
        if (!e.beginExclusive()) throw new Busy();
    }

    /**
     * Swaps new audio files in for the given tracks and makes the change undoable.
     * Each new file must be on the same storage as the session.
     */
    private static void replace(Engine e, int kind, int[] tracks, File[] fresh, String stateBefore) throws IOException {
        Session s = e.session();
        TapeIo io = new TapeIo(1 << 15);
        File[] parked = new File[tracks.length];
        for (int i = 0; i < tracks.length; i++) {
            Track tr = s.tracks[tracks[i]];
            File live = s.trackFile(tracks[i]);
            parked[i] = e.undoStack().newFile(".wav");
            tr.tape.close();
            if (!live.renameTo(parked[i])) {
                tr.tape = TapeFile.open(live);
                throw new IOException("Cannot move " + live.getName());
            }
            if (!fresh[i].renameTo(live)) {
                parked[i].renameTo(live);
                tr.tape = TapeFile.open(live);
                throw new IOException("Cannot place " + live.getName());
            }
            tr.tape = TapeFile.open(live);
            tr.peaks.rebuild(tr.tape, io);
        }
        e.undoStack().push(new UndoStack.FileAction(kind, tracks, parked, stateBefore));
        s.markDirty();
    }

    private static File emptyTape(Engine e) throws IOException {
        File f = e.undoStack().newFile(".new");
        TapeFile.open(f).close();
        return f;
    }

    // ------------------------------------------------------------- editing

    /** Length of the cross-fade at a splice, in frames (5 ms). */
    private static final int SPLICE = 240;
    /** In a list of pieces, a piece that runs to the end of the track. */
    public static final long END = Long.MAX_VALUE;
    /** Where a piece's audio comes from: the track itself, the extra tape, or nowhere. */
    public static final int SELF = 0, EXTRA = 1, SILENCE = -1;

    /**
     * Rewrites tracks as a list of pieces of themselves, which is every edit
     * there is: a piece is frames {@code [from, to)} of the track, or silence
     * of length {@code to} when {@code from} is negative. Each join is
     * cross-faded, so a cut never clicks.
     */
    private static void rebuild(Engine e, int kind, int[] tracks, long[][] pieces, Progress pg) throws IOException {
        rebuild(e, kind, tracks, pieces, null, pg);
    }

    /**
     * Rewrites tracks as a list of pieces, which is every edit there is: a
     * piece is a stretch of the track itself, a stretch of the extra tape, or
     * silence. Joins are cross-faded, so a cut never clicks, and the split
     * points follow their audio.
     *
     * @param pieces each one {@code {source, from, to}}; silence carries its length in {@code to}
     * @param extra  the tape that {@link #EXTRA} pieces come from, or null
     */
    private static void rebuild(Engine e, int kind, int[] tracks, long[][] pieces, File extra, Progress pg) throws IOException {
        Session s = e.session();
        String before = s.state.toJson();
        TapeIo io = new TapeIo(BLOCK);
        float[] buf = new float[BLOCK], left = new float[SPLICE], right = new float[SPLICE];
        int[] used = new int[tracks.length];
        File[] fresh = new File[tracks.length];
        long[][] newSplits = new long[tracks.length][];
        long[][] newFades = new long[tracks.length][];
        int count = 0;
        TapeFile ex = extra == null ? null : TapeFile.open(extra);
        try {
            for (int k = 0; k < tracks.length; k++) {
                int t = tracks[k];
                TapeFile src = s.tracks[t].tape;
                long len = src.frames();
                if (len == 0 && ex == null) continue;
                File f = e.undoStack().newFile(".new");
                // Each join: where it sits in the result, the source frame on each
                // side, and which tape that side came from (-1 where it is silence).
                long[][] joins = new long[pieces.length][5];
                int nJoins = 0;
                // Where each piece of the track's own audio ended up, for the splits.
                long[][] moved = new long[pieces.length][3];
                int nMoved = 0;
                long firstFrom = -1, lastTo = -1, outLen;
                try (TapeFile dst = TapeFile.open(f)) {
                    long at = 0;
                    boolean started = false;
                    long prevSrcEnd = -1;
                    int prevSrcKind = SILENCE;
                    for (long[] piece : pieces) {
                        int source = (int) piece[0];
                        long from = piece[1], to = piece[2];
                        TapeFile tape = source == EXTRA ? ex : src;
                        long n;
                        if (source == SILENCE) {
                            n = to;
                        } else {
                            if (tape == null) continue;
                            long cap = tape.frames();
                            if (to == END || to > cap) to = cap;
                            if (from >= to) continue;
                            n = to - from;
                            if (source == SELF) {
                                if (!started) firstFrom = from;
                                lastTo = to;
                            }
                        }
                        if (n <= 0) continue;
                        if (at + n > Const.MAX_TAPE_FRAMES) n = Const.MAX_TAPE_FRAMES - at;
                        if (n <= 0) break;
                        if (started) {
                            joins[nJoins][0] = at;
                            joins[nJoins][1] = prevSrcEnd;
                            joins[nJoins][2] = source == SILENCE ? -1 : from;
                            joins[nJoins][3] = prevSrcKind;
                            joins[nJoins][4] = source;
                            nJoins++;
                        }
                        if (source == SELF) {
                            moved[nMoved][0] = from; moved[nMoved][1] = from + n; moved[nMoved][2] = at;
                            nMoved++;
                        } else {
                            moved[nMoved][0] = -1; moved[nMoved][1] = 0; moved[nMoved][2] = at;
                            nMoved++;
                        }
                        for (long done = 0; done < n; ) {
                            if (pg != null && pg.cancelled()) throw new Cancelled();
                            int c = (int) Math.min(BLOCK, n - done);
                            if (source == SILENCE) java.util.Arrays.fill(buf, 0, c, 0f);
                            else io.read(tape, from + done, buf, 0, c);
                            io.write(dst, at + done, buf, 0, c);
                            done += c;
                        }
                        at += n;
                        prevSrcEnd = source == SILENCE ? -1 : from + n;
                        prevSrcKind = source;
                        started = true;
                        if (pg != null) pg.update(Math.min(1f, (k + at / (float) Math.max(1, len)) / tracks.length));
                    }
                    outLen = at;
                    for (int j = 0; j < nJoins; j++) {
                        long pos = joins[j][0], lEnd = joins[j][1], rStart = joins[j][2];
                        int lKind = (int) joins[j][3], rKind = (int) joins[j][4];
                        int fl = (int) Math.min(SPLICE, Math.min(pos, outLen - pos));
                        if (fl <= 1) continue;
                        boolean sameTape = lKind == rKind && lKind != SILENCE;
                        if (sameTape && lEnd >= fl && rStart >= fl) {
                            // Both sides come off the same tape, so the material that
                            // ran up to the right side can be faded in under the left.
                            TapeFile tape = lKind == EXTRA ? ex : src;
                            io.read(tape, lEnd - fl, left, 0, fl);
                            io.read(tape, rStart - fl, right, 0, fl);
                        } else {
                            // Otherwise the left simply gives way to the right.
                            io.read(dst, pos - fl, left, 0, fl);
                            java.util.Arrays.fill(right, 0, fl, 0f);
                            for (int i = 0; i < fl; i++) {
                                double th = Math.PI / 2 * (i + 1) / (fl + 1);
                                buf[i] = (float) (left[i] * Math.cos(th));
                            }
                            io.write(dst, pos - fl, buf, 0, fl);
                            int fr = (int) Math.min(fl, outLen - pos);
                            io.read(dst, pos, left, 0, fr);
                            for (int i = 0; i < fr; i++) {
                                double th = Math.PI / 2 * (i + 1) / (fr + 1);
                                buf[i] = (float) (left[i] * Math.sin(th));
                            }
                            io.write(dst, pos, buf, 0, fr);
                            continue;
                        }
                        for (int i = 0; i < fl; i++) {
                            double th = Math.PI / 2 * (i + 1) / (fl + 1);
                            buf[i] = (float) (left[i] * Math.cos(th) + right[i] * Math.sin(th));
                        }
                        io.write(dst, pos - fl, buf, 0, fl);
                    }
                    // A new edge gets a short fade, so a trimmed start or end is clean.
                    if (firstFrom > 0) fadeEdge(io, dst, 0, outLen, true);
                    if (lastTo >= 0 && lastTo < len) fadeEdge(io, dst, outLen, outLen, false);
                }
                long[][] map = java.util.Arrays.copyOf(moved, nMoved);
                newSplits[count] = Regions.remap(s.state.tracks[t].splits, len, map, outLen);
                newFades[count] = Fades.remap(s.state.tracks[t].fades, map, outLen);
                fresh[count] = f;
                used[count] = t;
                count++;
            }
            if (count == 0) return;
            replace(e, kind, java.util.Arrays.copyOf(used, count), java.util.Arrays.copyOf(fresh, count), before);
            for (int i = 0; i < count; i++) {
                s.state.tracks[used[i]].splits = newSplits[i];
                s.state.tracks[used[i]].fades = newFades[i];
            }
        } catch (IOException | RuntimeException ex2) {
            for (int i = 0; i < count; i++) if (fresh[i] != null) fresh[i].delete();
            throw ex2;
        } finally {
            if (ex != null) ex.close();
        }
    }

    private static void fadeEdge(TapeIo io, TapeFile dst, long edge, long outLen, boolean in) throws IOException {
        int fl = (int) Math.min(SPLICE, outLen);
        if (fl <= 1) return;
        float[] buf = new float[fl];
        long at = in ? 0 : edge - fl;
        io.read(dst, at, buf, 0, fl);
        for (int i = 0; i < fl; i++) {
            double th = Math.PI / 2 * (in ? i + 1 : fl - i) / (fl + 1);
            buf[i] *= (float) Math.sin(th);
        }
        io.write(dst, at, buf, 0, fl);
    }

    /** Takes the stretch out and closes the gap, the way a splice does. */
    public static void cutRange(Engine e, int[] tracks, long a, long b, Progress pg) throws IOException {
        exclusive(e);
        try {
            if (b <= a) return;
            rebuild(e, UndoStack.CUT, tracks, new long[][] {{SELF, 0, a}, {SELF, b, END}}, pg);
            afterEdit(e, a, false);
        } finally {
            e.endExclusive();
        }
    }

    /** Throws away everything outside the stretch. */
    public static void trimTo(Engine e, int[] tracks, long a, long b, Progress pg) throws IOException {
        exclusive(e);
        try {
            if (b <= a) return;
            rebuild(e, UndoStack.TRIM, tracks, new long[][] {{SELF, a, b}}, pg);
            afterEdit(e, 0, false);
        } finally {
            e.endExclusive();
        }
    }

    /** Puts a second copy of the stretch straight after it. */
    public static void duplicateRange(Engine e, int[] tracks, long a, long b, Progress pg) throws IOException {
        exclusive(e);
        try {
            if (b <= a) return;
            rebuild(e, UndoStack.DUPLICATE, tracks, new long[][] {{SELF, 0, b}, {SELF, a, b}, {SELF, b, END}}, pg);
            afterEdit(e, b, true);
        } finally {
            e.endExclusive();
        }
    }

    /** Pushes everything from {@code at} later, leaving silence behind. */
    public static void insertSilence(Engine e, int[] tracks, long at, long len, Progress pg) throws IOException {
        exclusive(e);
        try {
            if (len <= 0) return;
            rebuild(e, UndoStack.INSERT, tracks, new long[][] {{SELF, 0, at}, {SILENCE, 0, len}, {SELF, at, END}}, pg);
            afterEdit(e, at, false);
        } finally {
            e.endExclusive();
        }
    }

    // -------------------------------------------------------------- regions

    /** The region of {@code track} holding {@code frame}, as {start, end}; null if the track is empty. */
    public static long[] regionAt(Session s, int track, long frame) {
        return Regions.at(s.state.tracks[track].splits, s.tracks[track].frames(), frame);
    }

    /** Cuts a track in two at {@code frame}, making two regions out of one. */
    public static boolean splitAt(Engine e, int track, long frame) throws IOException {
        exclusive(e);
        try {
            Session s = e.session();
            long len = s.tracks[track].frames();
            long[] now = s.state.tracks[track].splits;
            long[] next = Regions.add(now, len, frame);
            if (next.length == now.length) return false;
            String before = s.state.toJson();
            s.state.tracks[track].splits = next;
            e.undoStack().push(new UndoStack.FileAction(UndoStack.SPLIT, new int[0], new File[0], before));
            s.markDirty();
            return true;
        } finally {
            e.endExclusive();
        }
    }

    /** Joins the region holding {@code frame} to the one after it. */
    public static boolean joinAt(Engine e, int track, long frame) throws IOException {
        exclusive(e);
        try {
            Session s = e.session();
            long len = s.tracks[track].frames();
            long[] now = s.state.tracks[track].splits;
            long[] next = Regions.joinForward(now, len, frame);
            if (next.length == now.length) return false;
            String before = s.state.toJson();
            s.state.tracks[track].splits = next;
            e.undoStack().push(new UndoStack.FileAction(UndoStack.JOIN, new int[0], new File[0], before));
            s.markDirty();
            return true;
        } finally {
            e.endExclusive();
        }
    }

    /**
     * Treats one region and writes the result back in its place. The edges are
     * mixed with the untreated audio, so the region still meets its neighbours
     * without a click, and an effect with a tail rings on past the region's end.
     */
    public static void applyFx(Engine e, int track, long from, long to, RegionFx fx, Progress pg) throws IOException {
        exclusive(e);
        try {
            Session s = e.session();
            long len = s.tracks[track].frames();
            from = Math.max(0, from);
            to = Math.min(len, to);
            if (to <= from) return;
            String before = s.state.toJson();
            File f = e.undoStack().newFile(".new");
            Files.copy(s.trackFile(track).toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            long region = to - from;
            try (TapeFile dst = TapeFile.open(f)) {
                fx.prepare(dst, new TapeIo(4096), from, to);
                TapeIo io = new TapeIo(BLOCK);
                float[] dry = new float[BLOCK], wet = new float[BLOCK];
                long end = Math.min(len, to + fx.tail());
                int edge = (int) Math.min(RegionFx.EDGE, region / 2);
                for (long p = from; p < end; ) {
                    if (pg != null && pg.cancelled()) throw new Cancelled();
                    int n = (int) Math.min(BLOCK, end - p);
                    io.read(dst, p, dry, 0, n);
                    System.arraycopy(dry, 0, wet, 0, n);
                    fx.process(wet, n, p - from, region);
                    for (int i = 0; i < n; i++) {
                        long k = p - from + i;
                        float w = 1f;
                        if (fx.blendEdges() && edge > 1) {
                            if (k < edge) w = (float) Math.sin(Math.PI / 2 * (k + 1) / (edge + 1));
                            else if (k >= region - edge && k < region) w = (float) Math.sin(Math.PI / 2 * (region - k) / (edge + 1));
                        }
                        // A tail fades back into what was already there.
                        long past = k - region;
                        if (past >= 0) {
                            long tail = Math.max(1, end - to);
                            if (past > tail - RegionFx.EDGE) w = (float) Math.sin(Math.PI / 2 * Math.max(0, tail - past) / (double) RegionFx.EDGE);
                        }
                        dry[i] += (wet[i] - dry[i]) * w;
                    }
                    io.write(dst, p, dry, 0, n);
                    p += n;
                    if (pg != null) pg.update((p - from) / (float) Math.max(1, end - from));
                }
            } catch (IOException | RuntimeException ex) {
                f.delete();
                throw ex;
            }
            replace(e, UndoStack.FX, new int[] {track}, new File[] {f}, before);
        } finally {
            e.endExclusive();
        }
    }

    /** Turns one region back to front, keeping its place and length. */
    public static void reverseRegion(Engine e, int track, long from, long to, Progress pg) throws IOException {
        exclusive(e);
        try {
            Session s = e.session();
            long len = s.tracks[track].frames();
            from = Math.max(0, from);
            to = Math.min(len, to);
            if (to <= from) return;
            String before = s.state.toJson();
            File f = e.undoStack().newFile(".new");
            Files.copy(s.trackFile(track).toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            long n = to - from;
            try (TapeFile dst = TapeFile.open(f); TapeFile src = TapeFile.open(s.trackFile(track))) {
                TapeIo io = new TapeIo(BLOCK);
                float[] buf = new float[BLOCK], dryBuf = new float[BLOCK];
                int edge = (int) Math.min(RegionFx.EDGE, n / 2);
                for (long done = 0; done < n; ) {
                    if (pg != null && pg.cancelled()) throw new Cancelled();
                    int c = (int) Math.min(BLOCK, n - done);
                    io.read(src, to - done - c, buf, 0, c);
                    for (int i = 0, j = c - 1; i < j; i++, j--) { float x = buf[i]; buf[i] = buf[j]; buf[j] = x; }
                    io.read(src, from + done, dryBuf, 0, c);
                    for (int i = 0; i < c; i++) {
                        long k = done + i;
                        float w = 1f;
                        if (edge > 1) {
                            if (k < edge) w = (float) Math.sin(Math.PI / 2 * (k + 1) / (edge + 1));
                            else if (k >= n - edge) w = (float) Math.sin(Math.PI / 2 * (n - k) / (edge + 1));
                        }
                        buf[i] = dryBuf[i] + (buf[i] - dryBuf[i]) * w;
                    }
                    io.write(dst, from + done, buf, 0, c);
                    done += c;
                    if (pg != null) pg.update(done / (float) n);
                }
            } catch (IOException | RuntimeException ex) {
                f.delete();
                throw ex;
            }
            replace(e, UndoStack.REVERSE, new int[] {track}, new File[] {f}, before);
        } finally {
            e.endExclusive();
        }
    }

    /**
     * Copies a region out to its own file, with a short fade at each end so it
     * can be laid down anywhere without a click.
     */
    public static long copyRegion(Session s, int track, long from, long to, File dst) throws IOException {
        long len = s.tracks[track].frames();
        from = Math.max(0, from);
        to = Math.min(len, to);
        if (to <= from) return 0;
        long n = to - from;
        if (dst.exists() && !dst.delete()) throw new IOException("Cannot replace " + dst.getName());
        TapeIo io = new TapeIo(BLOCK);
        float[] buf = new float[BLOCK];
        try (TapeFile out = TapeFile.open(dst)) {
            int edge = (int) Math.min(RegionFx.EDGE, n / 2);
            for (long done = 0; done < n; ) {
                int c = (int) Math.min(BLOCK, n - done);
                io.read(s.tracks[track].tape, from + done, buf, 0, c);
                Fades.apply(s.state.tracks[track].fades, buf, c, from + done, 1.0);
                for (int i = 0; i < c; i++) {
                    long k = done + i;
                    if (edge > 1) {
                        if (k < edge) buf[i] *= (float) Math.sin(Math.PI / 2 * (k + 1) / (edge + 1));
                        else if (k >= n - edge) buf[i] *= (float) Math.sin(Math.PI / 2 * (n - k) / (edge + 1));
                    }
                }
                io.write(out, done, buf, 0, c);
                done += c;
            }
            out.flushHeader();
        }
        return n;
    }

    /**
     * Lays a copied region down at {@code at}. It either takes the place of
     * what is there, or pushes everything after it later.
     */
    public static void pasteAt(Engine e, int track, long at, File clip, boolean insert, Progress pg) throws IOException {
        if (insert) {
            exclusive(e);
            try {
                rebuild(e, UndoStack.PASTE, new int[] {track},
                        new long[][] {{SELF, 0, at}, {EXTRA, 0, END}, {SELF, at, END}}, clip, pg);
                afterEdit(e, at, false);
            } finally {
                e.endExclusive();
            }
            return;
        }
        exclusive(e);
        try {
            Session s = e.session();
            String before = s.state.toJson();
            File f = e.undoStack().newFile(".new");
            Files.copy(s.trackFile(track).toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            try (TapeFile dst = TapeFile.open(f); TapeFile src = TapeFile.open(clip)) {
                TapeIo io = new TapeIo(BLOCK);
                float[] buf = new float[BLOCK], old = new float[BLOCK];
                long n = Math.min(src.frames(), Const.MAX_TAPE_FRAMES - at);
                int edge = (int) Math.min(RegionFx.EDGE, n / 2);
                for (long done = 0; done < n; ) {
                    if (pg != null && pg.cancelled()) throw new Cancelled();
                    int c = (int) Math.min(BLOCK, n - done);
                    io.read(src, done, buf, 0, c);
                    io.read(dst, at + done, old, 0, c);
                    for (int i = 0; i < c; i++) {
                        long k = done + i;
                        float w = 1f;
                        if (edge > 1) {
                            if (k < edge) w = (float) Math.sin(Math.PI / 2 * (k + 1) / (edge + 1));
                            else if (k >= n - edge) w = (float) Math.sin(Math.PI / 2 * (n - k) / (edge + 1));
                        }
                        buf[i] = old[i] + (buf[i] - old[i]) * w;
                    }
                    io.write(dst, at + done, buf, 0, c);
                    done += c;
                    if (pg != null) pg.update(done / (float) n);
                }
                // The new audio becomes a region of its own.
                long newLen = dst.frames();
                s.state.tracks[track].splits = Regions.add(
                        Regions.add(s.state.tracks[track].splits, newLen, at), newLen, at + n);
            } catch (IOException | RuntimeException ex) {
                f.delete();
                throw ex;
            }
            replace(e, UndoStack.PASTE, new int[] {track}, new File[] {f}, before);
        } finally {
            e.endExclusive();
        }
    }

    /**
     * Sets a region's fades. Nothing is written to the tape: the shape is kept
     * beside it, so a fade handle can be dragged back and forth freely.
     */
    public static void setFade(Engine e, int track, long from, long to, long inLen, long outLen,
                               int inShape, int outShape) {
        Session s = e.session();
        if (s == null) return;
        String before = s.state.toJson();
        long[] next = Fades.set(s.state.tracks[track].fades, from, to, inLen, outLen, inShape, outShape);
        if (java.util.Arrays.equals(next, s.state.tracks[track].fades)) return;
        s.state.tracks[track].fades = next;
        e.undoStack().push(new UndoStack.FileAction(UndoStack.FADE, new int[0], new File[0], before));
        s.markDirty();
    }

    /** Deletes a region, leaving the gap it filled: what is around it does not move. */
    public static void deleteRegion(Engine e, int track, long from, long to, Progress pg) throws IOException {
        exclusive(e);
        try {
            Session s = e.session();
            long len = s.tracks[track].frames();
            from = Math.max(0, from);
            to = Math.min(len, to);
            if (to <= from) return;
            String before = s.state.toJson();
            File f = e.undoStack().newFile(".new");
            Files.copy(s.trackFile(track).toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            try (TapeFile dst = TapeFile.open(f)) {
                silence(dst, from, to, pg);
            } catch (IOException | RuntimeException ex) {
                f.delete();
                throw ex;
            }
            long[] fd = Fades.without(s.state.tracks[track].fades, from, to);
            replace(e, UndoStack.DELETE, new int[] {track}, new File[] {f}, before);
            s.state.tracks[track].fades = fd;
        } finally {
            e.endExclusive();
        }
    }

    /**
     * Shortens or lengthens a region by moving its edges. Audio the region
     * gives up is silenced, so it leaves the song; audio it takes back comes
     * from the neighbour it borders.
     */
    public static void trimRegion(Engine e, int track, long from, long to, long newFrom, long newTo, Progress pg) throws IOException {
        exclusive(e);
        try {
            Session s = e.session();
            long len = s.tracks[track].frames();
            newFrom = Math.max(0, Math.min(newFrom, len));
            newTo = Math.max(newFrom + Regions.MIN, Math.min(newTo, len));
            if (newFrom == from && newTo == to) return;
            String before = s.state.toJson();
            File f = e.undoStack().newFile(".new");
            Files.copy(s.trackFile(track).toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            try (TapeFile dst = TapeFile.open(f)) {
                if (newFrom > from) silence(dst, from, newFrom, pg);
                if (newTo < to) silence(dst, newTo, to, pg);
            } catch (IOException | RuntimeException ex) {
                f.delete();
                throw ex;
            }
            long[] sp = s.state.tracks[track].splits;
            if (from > 0) sp = Regions.remove(sp, len, from);
            if (to < len) sp = Regions.remove(sp, len, to);
            sp = Regions.add(sp, len, newFrom);
            sp = Regions.add(sp, len, newTo);
            long[] fd = Fades.set(Fades.without(s.state.tracks[track].fades, from, to), newFrom, newTo,
                    Math.min(Fades.inLen(s.state.tracks[track].fades, from, to), newTo - newFrom),
                    Math.min(Fades.outLen(s.state.tracks[track].fades, from, to), newTo - newFrom));
            replace(e, UndoStack.TRIM, new int[] {track}, new File[] {f}, before);
            s.state.tracks[track].splits = sp;
            s.state.tracks[track].fades = fd;
        } finally {
            e.endExclusive();
        }
    }

    /** Lifts a region out and lays it down somewhere else, leaving silence behind. */
    public static void moveRegion(Engine e, int track, long from, long to, long newStart, Progress pg) throws IOException {
        exclusive(e);
        try {
            Session s = e.session();
            long len = s.tracks[track].frames();
            long n = to - from;
            newStart = Math.max(0, Math.min(newStart, Const.MAX_TAPE_FRAMES - n));
            if (newStart == from || n <= 0) return;
            String before = s.state.toJson();
            File clip = e.undoStack().newFile(".clip");
            copyRegion(s, track, from, to, clip);
            File f = e.undoStack().newFile(".new");
            Files.copy(s.trackFile(track).toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            try (TapeFile dst = TapeFile.open(f); TapeFile src = TapeFile.open(clip)) {
                silence(dst, from, to, pg);
                layOver(dst, src, newStart, 0, src.frames(), pg);
            } catch (IOException | RuntimeException ex) {
                f.delete();
                clip.delete();
                throw ex;
            }
            clip.delete();
            long newLen = Math.max(len, newStart + n);
            long[] sp = s.state.tracks[track].splits;
            sp = Regions.add(Regions.add(sp, newLen, newStart), newLen, newStart + n);
            long[] fd = Fades.moved(s.state.tracks[track].fades, from, to, newStart);
            replace(e, UndoStack.MOVE, new int[] {track}, new File[] {f}, before);
            s.state.tracks[track].splits = sp;
            s.state.tracks[track].fades = fd;
            afterEdit(e, newStart, true);
        } finally {
            e.endExclusive();
        }
    }

    /** Lays copies of a region end to end after it, over whatever is there. */
    public static void repeatRegion(Engine e, int track, long from, long to, int copies, Progress pg) throws IOException {
        exclusive(e);
        try {
            Session s = e.session();
            long n = to - from;
            if (n <= 0 || copies <= 0) return;
            String before = s.state.toJson();
            File clip = e.undoStack().newFile(".clip");
            copyRegion(s, track, from, to, clip);
            File f = e.undoStack().newFile(".new");
            Files.copy(s.trackFile(track).toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            long end = to;
            try (TapeFile dst = TapeFile.open(f); TapeFile src = TapeFile.open(clip)) {
                for (int c = 0; c < copies; c++) {
                    long at = to + (long) c * n;
                    if (at + n > Const.MAX_TAPE_FRAMES) break;
                    layOver(dst, src, at, 0, src.frames(), pg);
                    end = at + n;
                }
            } catch (IOException | RuntimeException ex) {
                f.delete();
                clip.delete();
                throw ex;
            }
            clip.delete();
            long newLen = Math.max(s.tracks[track].frames(), end);
            long[] sp = s.state.tracks[track].splits;
            long[] fd = s.state.tracks[track].fades;
            long inLen = Fades.inLen(fd, from, to), outLen = Fades.outLen(fd, from, to);
            for (int c = 0; c < copies; c++) {
                long at = to + (long) c * n;
                if (at + n > newLen) break;
                sp = Regions.add(Regions.add(sp, newLen, at), newLen, at + n);
                fd = Fades.set(fd, at, at + n, inLen, outLen);
            }
            replace(e, UndoStack.REPEAT, new int[] {track}, new File[] {f}, before);
            s.state.tracks[track].splits = sp;
            s.state.tracks[track].fades = fd;
        } finally {
            e.endExclusive();
        }
    }

    /** Silences a stretch of an open tape, easing in and out so it does not click. */
    private static void silence(TapeFile dst, long from, long to, Progress pg) throws IOException {
        TapeIo io = new TapeIo(BLOCK);
        float[] buf = new float[BLOCK];
        long n = to - from;
        int edge = (int) Math.min(RegionFx.EDGE, n / 2);
        for (long p = from; p < to; ) {
            if (pg != null && pg.cancelled()) throw new Cancelled();
            int c = (int) Math.min(BLOCK, to - p);
            io.read(dst, p, buf, 0, c);
            for (int i = 0; i < c; i++) {
                long k = p - from + i;
                float w = 0f;
                if (edge > 1) {
                    if (k < edge) w = 1f - Fades.curve((k + 1) / (double) (edge + 1));
                    else if (k >= n - edge) w = 1f - Fades.curve((n - k) / (double) (edge + 1));
                }
                buf[i] *= w;
            }
            io.write(dst, p, buf, 0, c);
            p += c;
        }
    }

    /** Writes a clip over an open tape, easing it in and out at both ends. */
    private static void layOver(TapeFile dst, TapeFile src, long at, long from, long to, Progress pg) throws IOException {
        TapeIo io = new TapeIo(BLOCK);
        float[] buf = new float[BLOCK], old = new float[BLOCK];
        long n = Math.min(to - from, Const.MAX_TAPE_FRAMES - at);
        int edge = (int) Math.min(RegionFx.EDGE, n / 2);
        for (long done = 0; done < n; ) {
            if (pg != null && pg.cancelled()) throw new Cancelled();
            int c = (int) Math.min(BLOCK, n - done);
            io.read(src, from + done, buf, 0, c);
            io.read(dst, at + done, old, 0, c);
            for (int i = 0; i < c; i++) {
                long k = done + i;
                float w = 1f;
                if (edge > 1) {
                    if (k < edge) w = Fades.curve((k + 1) / (double) (edge + 1));
                    else if (k >= n - edge) w = Fades.curve((n - k) / (double) (edge + 1));
                }
                buf[i] = old[i] + (buf[i] - old[i]) * w;
            }
            io.write(dst, at + done, buf, 0, c);
            done += c;
        }
    }

    /** Where the tape stands after an edit, and whether the marks still mean anything. */
    private static void afterEdit(Engine e, long position, boolean keepMarks) {
        SessionState st = e.session().state;
        if (!keepMarks) { st.markA = -1; st.markB = -1; st.loop = false; st.punch = false; }
        st.position = Math.max(0, Math.min(position, e.session().songFrames()));
    }

    /** Wipes a track. */
    public static void clearTrack(Engine e, int t) throws IOException {
        exclusive(e);
        try {
            if (e.session().tracks[t].frames() == 0) return;
            replace(e, UndoStack.CLEAR, new int[] {t}, new File[] {emptyTape(e)}, null);
        } finally {
            e.endExclusive();
        }
    }

    /** Silences a track between two tape positions; the edges are faded so nothing clicks. */
    public static void eraseRange(Engine e, int t, long from, long to) throws IOException {
        exclusive(e);
        try {
            Session s = e.session();
            long len = s.tracks[t].frames();
            from = Math.max(0, from); to = Math.min(len, to);
            if (to <= from) return;
            File f = e.undoStack().newFile(".new");
            Files.copy(s.trackFile(t).toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            try (TapeFile tape = TapeFile.open(f)) {
                TapeIo io = new TapeIo(BLOCK);
                float[] buf = new float[BLOCK];
                int fade = (int) Math.min(240, (to - from) / 2);
                for (long p = from; p < to; ) {
                    int n = (int) Math.min(BLOCK, to - p);
                    io.read(tape, p, buf, 0, n);
                    for (int i = 0; i < n; i++) {
                        long k = p + i;
                        float w = 0;
                        if (fade > 0 && k - from < fade && from > 0) w = 1f - (k - from + 1) / (float) (fade + 1);
                        else if (fade > 0 && to - 1 - k < fade && to < len) w = 1f - (to - k) / (float) (fade + 1);
                        buf[i] *= w;
                    }
                    io.write(tape, p, buf, 0, n);
                    p += n;
                }
            }
            replace(e, UndoStack.ERASE, new int[] {t}, new File[] {f}, null);
        } finally {
            e.endExclusive();
        }
    }

    /** Turns the tape of one track around, so it plays backwards. */
    public static void reverseTrack(Engine e, int t) throws IOException {
        exclusive(e);
        try {
            Session s = e.session();
            TapeFile src = s.tracks[t].tape;
            long len = src.frames();
            if (len == 0) return;
            File f = e.undoStack().newFile(".new");
            try (TapeFile dst = TapeFile.open(f)) {
                TapeIo io = new TapeIo(BLOCK);
                float[] buf = new float[BLOCK];
                for (long done = 0; done < len; ) {
                    int n = (int) Math.min(BLOCK, len - done);
                    io.read(src, len - done - n, buf, 0, n);
                    for (int i = 0, j = n - 1; i < j; i++, j--) { float x = buf[i]; buf[i] = buf[j]; buf[j] = x; }
                    io.write(dst, done, buf, 0, n);
                    done += n;
                }
            }
            replace(e, UndoStack.REVERSE, new int[] {t}, new File[] {f}, null);
        } finally {
            e.endExclusive();
        }
    }

    /**
     * Bounces several tracks onto one, the way you free up tracks on a 4-track:
     * the sources are mixed with their tone, compressor and fader settings (and
     * optionally the echo), the result lands on {@code dest}, the other sources
     * are wiped, and the strips involved return to neutral.
     */
    public static void merge(Engine e, boolean[] sources, int dest, boolean withEcho, Progress pg) throws IOException {
        exclusive(e);
        try {
            Session s = e.session();
            long len = 0;
            int count = 0;
            for (int t = 0; t < Const.TRACKS; t++) {
                if (sources[t]) { len = Math.max(len, s.tracks[t].frames()); count++; }
            }
            if (count == 0 || len == 0) return;
            String before = s.state.toJson();
            SessionState st = new SessionState();
            st.fromJson(before);
            st.tape = 0;                       // the tape character is added on playback, not printed twice
            Mixer mx = new Mixer();
            mx.monoSum = true; mx.masterStage = false; mx.forceAudible = sources.clone(); mx.noEcho = !withEcho;
            File f = e.undoStack().newFile(".new");
            try (TapeFile dst = TapeFile.open(f)) {
                TapeIo io = new TapeIo(BLOCK);
                float[][] bufs = new float[Const.TRACKS][BLOCK], in = new float[Const.TRACKS][];
                float[] l = new float[BLOCK], r = new float[BLOCK];
                long maxLen = Math.min(Const.MAX_TAPE_FRAMES, len + (withEcho ? 10L * Const.SR : 0));
                int quiet = 0;
                for (long p = 0; p < maxLen; ) {
                    if (pg != null && pg.cancelled()) throw new Cancelled();
                    int n = (int) Math.min(BLOCK, maxLen - p);
                    for (int t = 0; t < Const.TRACKS; t++) {
                        in[t] = null;
                        if (sources[t] && p < s.tracks[t].frames()) {
                            io.read(s.tracks[t].tape, p, bufs[t], 0, n);
                            Fades.apply(st.tracks[t].fades, bufs[t], n, p, 1.0);
                            in[t] = bufs[t];
                        }
                    }
                    mx.render(st, in, null, n, l, r);
                    if (p >= len) {
                        // Past the end of the audio: keep going only while the echo is still ringing.
                        float pk = 0;
                        for (int i = 0; i < n; i++) pk = Math.max(pk, Math.abs(l[i]));
                        quiet = pk < 1e-4f ? quiet + n : 0;
                        if (quiet > Const.SR / 2) break;
                    }
                    io.write(dst, p, l, 0, n);
                    p += n;
                    if (pg != null) pg.update(Math.min(1f, p / (float) len));
                }
            } catch (IOException | RuntimeException ex) {
                f.delete();
                throw ex;
            }
            int extra = sources[dest] ? 0 : 1;
            int[] tracks = new int[count + extra];
            File[] fresh = new File[count + extra];
            int i = 0;
            tracks[i] = dest; fresh[i++] = f;
            for (int t = 0; t < Const.TRACKS; t++) {
                if (sources[t] && t != dest) { tracks[i] = t; fresh[i++] = emptyTape(e); }
            }
            replace(e, UndoStack.MERGE, tracks, fresh, before);
            for (int t : tracks) s.state.tracks[t].resetStrip();
        } finally {
            e.endExclusive();
        }
    }

    /**
     * Puts imported audio (already in tape format) onto tracks, starting at {@code at}.
     * What was on the tape in that stretch is replaced.
     */
    public static void importToTracks(Engine e, int[] tracks, File[] audio, long at) throws IOException {
        exclusive(e);
        try {
            Session s = e.session();
            File[] fresh = new File[tracks.length];
            TapeIo io = new TapeIo(BLOCK);
            float[] buf = new float[BLOCK];
            for (int i = 0; i < tracks.length; i++) {
                Track tr = s.tracks[tracks[i]];
                if (tr.frames() == 0 && at == 0) {
                    fresh[i] = audio[i];             // empty track: the imported file simply becomes the tape
                    continue;
                }
                File f = e.undoStack().newFile(".new");
                Files.copy(s.trackFile(tracks[i]).toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                try (TapeFile dst = TapeFile.open(f); TapeFile src = TapeFile.open(audio[i])) {
                    long len = Math.min(src.frames(), Const.MAX_TAPE_FRAMES - at);
                    for (long p = 0; p < len; ) {
                        int n = (int) Math.min(BLOCK, len - p);
                        io.read(src, p, buf, 0, n);
                        io.write(dst, at + p, buf, 0, n);
                        p += n;
                    }
                }
                audio[i].delete();
                fresh[i] = f;
            }
            replace(e, UndoStack.IMPORT, tracks, fresh, null);
        } finally {
            e.endExclusive();
        }
    }

    /** Converts a WAV stream to tape files (one for a mono mix-down, two for left and right). */
    public static long wavToTape(InputStream wav, File[] dst, Progress pg) throws IOException {
        try (WavReader r = new WavReader(wav); TapeBuilder b = new TapeBuilder(dst, r.sampleRate, r.channels)) {
            float[][] planar = new float[Math.min(r.channels, 2)][4096];
            long total = r.frames, done = 0;
            int n;
            while ((n = r.read(planar, 0, 4096)) > 0) {
                if (pg != null && pg.cancelled()) throw new Cancelled();
                b.write(planar, n);
                done += n;
                if (pg != null && total > 0) pg.update(Math.min(1f, done / (float) total));
                if (b.frames() >= Const.MAX_TAPE_FRAMES) break;
            }
            b.finish();
            return b.frames();
        }
    }

    /** How many channels a WAV stream has; lets the app offer a stereo import. */
    public static int wavChannels(InputStream wav) throws IOException {
        try (WavReader r = new WavReader(wav)) { return r.channels; }
    }

    /** Length of the finished mix in output frames, including room for the echo to die away. */
    public static long mixFrames(Session s) {
        double speed = Laws.speedRatio(s.state.speed);
        return (long) Math.ceil(s.songFrames() / speed);
    }

    /**
     * Renders the stereo mix exactly as it sounds: strips, echo, tape character,
     * master fader, limiter, and the current tape speed. The metronome is not part of it.
     */
    public static long renderMix(Session s, MixSink sink, Progress pg) throws IOException {
        SessionState st = new SessionState();
        st.fromJson(s.state.toJson());
        double speed = Laws.speedRatio(st.speed);
        long song = s.songFrames();
        if (song == 0) return 0;
        long body = (long) Math.ceil(song / speed);
        long maxOut = body + 12L * Const.SR;
        Mixer mx = new Mixer();
        TapeIo io = new TapeIo(4096);
        float[][] bufs = new float[Const.TRACKS][BLOCK], in = new float[Const.TRACKS][];
        float[] l = new float[BLOCK], r = new float[BLOCK], scratch = new float[4096];
        long rendered = 0, written = 0;
        int skip = Mixer.LATENCY;                 // the limiter's look-ahead is not part of the song
        int quiet = 0;
        double pos = 0;
        while (rendered < maxOut) {
            if (pg != null && pg.cancelled()) throw new Cancelled();
            int n = (int) Math.min(BLOCK, maxOut - rendered);
            for (int t = 0; t < Const.TRACKS; t++) {
                in[t] = TapeRead.read(io, s.tracks[t].tape, st.tracks[t].fades, pos, speed, n, bufs[t], scratch) ? bufs[t] : null;
            }
            mx.render(st, in, null, n, l, r);
            mx.finish(l, r, n);
            pos += n * speed;
            rendered += n;
            int off = 0, cnt = n;
            if (skip > 0) { int k = Math.min(skip, n); off = k; cnt = n - k; skip -= k; }
            if (rendered > body + Mixer.LATENCY) {
                float pk = 0;
                for (int i = 0; i < n; i++) pk = Math.max(pk, Math.max(Math.abs(l[i]), Math.abs(r[i])));
                quiet = pk < 2e-4f ? quiet + n : 0;
            }
            if (cnt > 0) {
                if (off > 0) { System.arraycopy(l, off, l, 0, cnt); System.arraycopy(r, off, r, 0, cnt); }
                sink.write(l, r, cnt);
                written += cnt;
            }
            if (pg != null) pg.update(Math.min(1f, rendered / (float) body));
            if (quiet > Const.SR * 3 / 10) break;
        }
        return written;
    }

    /** Renders the mix into a WAV file. */
    public static long exportMixWav(Session s, File dst, int format, Progress pg) throws IOException {
        try (WavWriter w = new WavWriter(dst, Const.SR, 2, format)) {
            return renderMix(s, (l, r, n) -> w.write(l, r, 0, n), pg);
        } catch (IOException | RuntimeException ex) {
            dst.delete();
            throw ex;
        }
    }

    /**
     * Writes one track as it is on tape (no strip settings) to a WAV file, padded
     * to the length of the song so that all tracks line up in another program.
     */
    public static void exportTrackWav(Session s, int t, File dst, int format, Progress pg) throws IOException {
        long song = s.songFrames();
        TapeFile tape = s.tracks[t].tape;
        TapeIo io = new TapeIo(BLOCK);
        float[] buf = new float[BLOCK];
        try (WavWriter w = new WavWriter(dst, Const.SR, 1, format)) {
            for (long p = 0; p < song; ) {
                if (pg != null && pg.cancelled()) throw new Cancelled();
                int n = (int) Math.min(BLOCK, song - p);
                io.read(tape, p, buf, 0, n);
                Fades.apply(s.state.tracks[t].fades, buf, n, p, 1.0);
                w.write(buf, null, 0, n);
                p += n;
                if (pg != null) pg.update(p / (float) song);
            }
        } catch (IOException | RuntimeException ex) {
            dst.delete();
            throw ex;
        }
    }

    /** Packs the session (settings and the four track files) into one ZIP. */
    public static void exportSessionZip(Session s, OutputStream out, Progress pg) throws IOException {
        s.save();
        try (ZipOutputStream z = new ZipOutputStream(new BufferedOutputStream(out, 1 << 16))) {
            z.setLevel(Deflater.BEST_SPEED);
            byte[] buf = new byte[1 << 16];
            String[] names = new String[Const.TRACKS + 1];
            names[0] = Session.STATE_FILE;
            for (int t = 0; t < Const.TRACKS; t++) names[t + 1] = Session.trackFileName(t);
            long total = 1, done = 0;
            for (String nm : names) total += new File(s.dir, nm).length();
            for (String nm : names) {
                File f = new File(s.dir, nm);
                if (!f.isFile()) continue;
                z.putNextEntry(new ZipEntry(nm));
                try (InputStream in = new FileInputStream(f)) {
                    int r;
                    while ((r = in.read(buf)) > 0) {
                        if (pg != null && pg.cancelled()) throw new Cancelled();
                        z.write(buf, 0, r);
                        done += r;
                        if (pg != null) pg.update(done / (float) total);
                    }
                }
                z.closeEntry();
            }
        }
    }

    /**
     * Unpacks a session ZIP into a new session and returns its id. Track files
     * from other programs (any WAV) are converted to tape format.
     */
    public static String importSessionZip(SessionStore store, InputStream in, String fallbackName) throws IOException {
        Session created = store.create(fallbackName);
        File dir = created.dir;
        created.close();
        boolean any = false;
        try (ZipInputStream z = new ZipInputStream(new BufferedInputStream(in, 1 << 16))) {
            ZipEntry en;
            byte[] buf = new byte[1 << 16];
            while ((en = z.getNextEntry()) != null) {
                // Only the known file names are accepted, whatever path the archive claims.
                String nm = new File(en.getName()).getName();
                boolean track = false;
                for (int t = 0; t < Const.TRACKS; t++) track |= nm.equals(Session.trackFileName(t));
                if (en.isDirectory() || !(track || nm.equals(Session.STATE_FILE))) continue;
                File dst = new File(dir, nm);
                try (OutputStream o = new FileOutputStream(dst)) {
                    int r;
                    while ((r = z.read(buf)) > 0) o.write(buf, 0, r);
                }
                any = true;
                if (track) {
                    try {
                        TapeFile.open(dst).close();
                    } catch (IOException notOurs) {
                        File conv = new File(dir, nm + ".conv");
                        try (InputStream wav = new FileInputStream(dst)) {
                            wavToTape(wav, new File[] {conv}, null);
                        } catch (IOException bad) {
                            conv.delete();
                            dst.delete();
                            continue;
                        }
                        dst.delete();
                        if (!conv.renameTo(dst)) throw new IOException("Cannot place " + nm);
                    }
                }
            }
        } catch (IOException | RuntimeException ex) {
            SessionStore.deleteTree(dir);
            throw ex;
        }
        if (!any) {
            SessionStore.deleteTree(dir);
            throw new IOException("No session found in this file");
        }
        // Open once to make sure everything loads, and to give it a name if it has none.
        Session s = Session.open(dir);
        if (s.state.name == null || s.state.name.isEmpty()) s.state.name = fallbackName;
        s.save();
        s.close();
        return dir.getName();
    }
}
