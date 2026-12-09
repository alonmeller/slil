package com.alonmeller.slil.core.engine;

import com.alonmeller.slil.core.Const;
import com.alonmeller.slil.core.io.TapeFile;
import com.alonmeller.slil.core.io.TapeIo;
import com.alonmeller.slil.core.model.Session;
import com.alonmeller.slil.core.model.Track;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.List;

/**
 * Undo and redo for everything that changes audio. Each action can swap the
 * tape between "before" and "after", so undoing and redoing are the same move.
 */
public final class UndoStack {
    /** What kind of thing was done; the app shows a matching label. */
    public static final int RECORD = 1, CLEAR = 2, MERGE = 3, IMPORT = 4, REVERSE = 5, ERASE = 6,
            CUT = 7, TRIM = 8, DUPLICATE = 9, INSERT = 10,
            SPLIT = 11, JOIN = 12, FX = 13, PASTE = 14, FADE = 15, MOVE = 16, REPEAT = 17, DELETE = 18;

    public abstract static class Action {
        public final int kind;
        Action(int kind) { this.kind = kind; }
        /** Flips the session between the state before and after this action. */
        abstract void swap(Session s, TapeIo io) throws IOException;
        abstract void dispose();
        abstract long bytes();
    }

    private static final int MAX_DEPTH = 30;
    private static final long MAX_BYTES = 1500L * 1024 * 1024;

    private final File dir;
    private final ArrayList<Action> undo = new ArrayList<>(), redo = new ArrayList<>();
    private int counter;

    public UndoStack(File dir) {
        this.dir = dir;
        clearDir();
    }

    private void clearDir() {
        File[] old = dir.listFiles();
        if (old != null) for (File f : old) f.delete();
        dir.mkdirs();
    }

    /** A fresh file name inside the undo folder. */
    public synchronized File newFile(String suffix) {
        dir.mkdirs();
        return new File(dir, "u" + (counter++) + suffix);
    }

    public synchronized void push(Action a) {
        for (Action r : redo) r.dispose();
        redo.clear();
        undo.add(a);
        long total = 0;
        for (Action x : undo) total += x.bytes();
        while (undo.size() > 1 && (undo.size() > MAX_DEPTH || total > MAX_BYTES)) {
            Action old = undo.remove(0);
            total -= old.bytes();
            old.dispose();
        }
    }

    public synchronized boolean canUndo() { return !undo.isEmpty(); }
    public synchronized boolean canRedo() { return !redo.isEmpty(); }
    public synchronized int undoKind() { return undo.isEmpty() ? 0 : undo.get(undo.size() - 1).kind; }
    public synchronized int redoKind() { return redo.isEmpty() ? 0 : redo.get(redo.size() - 1).kind; }

    /** Takes back the last action. The transport must be stopped. */
    public synchronized boolean undo(Session s, TapeIo io) throws IOException {
        if (undo.isEmpty()) return false;
        Action a = undo.remove(undo.size() - 1);
        a.swap(s, io);
        redo.add(a);
        return true;
    }

    public synchronized boolean redo(Session s, TapeIo io) throws IOException {
        if (redo.isEmpty()) return false;
        Action a = redo.remove(redo.size() - 1);
        a.swap(s, io);
        undo.add(a);
        return true;
    }

    public synchronized void clear() {
        for (Action a : undo) a.dispose();
        for (Action a : redo) a.dispose();
        undo.clear(); redo.clear();
        clearDir();
    }

    /**
     * A recording: the tape regions it overwrote are kept in a side file.
     * Swapping exchanges those regions between the tape and the side file.
     */
    static final class RegionAction extends Action {
        private final File log;
        private RandomAccessFile raf;
        private FileChannel ch;
        private long logFrames;
        /** Each entry: track, first frame, frame count, position in the side file. */
        private final List<long[]> regions = new ArrayList<>();
        final long[] lenBefore = new long[Const.TRACKS], lenAfter = new long[Const.TRACKS];
        /** Where each track was cut into regions before the take; swapped with it. */
        final long[][] splitsOther = new long[Const.TRACKS][];
        private final long[] tailAt = new long[Const.TRACKS];
        private boolean applied = true;
        private final ByteBuffer bb = ByteBuffer.allocateDirect(8192 * 4).order(ByteOrder.LITTLE_ENDIAN);
        private final FloatBuffer fb = bb.asFloatBuffer();
        private final float[] tmpA = new float[8192], tmpB = new float[8192];

        RegionAction(File log) throws IOException {
            super(RECORD);
            this.log = log;
            raf = new RandomAccessFile(log, "rw");
            raf.setLength(0);
            ch = raf.getChannel();
            java.util.Arrays.fill(tailAt, -1);
        }

        boolean isEmpty() {
            if (!regions.isEmpty()) return false;
            for (int t = 0; t < Const.TRACKS; t++) if (lenAfter[t] != lenBefore[t]) return false;
            return true;
        }

        /** Remembers what the tape holds at {@code [start, start+n)} before it is overwritten. */
        void save(int track, long start, float[] data, int off, int n) throws IOException {
            regions.add(new long[] {track, start, n, logFrames});
            put(logFrames, data, off, n);
            logFrames += n;
        }

        private void put(long at, float[] src, int off, int n) throws IOException {
            int i = 0;
            while (i < n) {
                int c = Math.min(n - i, 8192);
                fb.clear(); fb.put(src, off + i, c);
                bb.clear(); bb.limit(c * 4);
                long pos = (at + i) * 4;
                while (bb.hasRemaining()) ch.write(bb, pos + bb.position());
                i += c;
            }
        }

        private void get(long at, float[] dst, int n) throws IOException {
            bb.clear(); bb.limit(n * 4);
            long pos = at * 4;
            while (bb.hasRemaining()) {
                int r = ch.read(bb, pos + bb.position());
                if (r <= 0) throw new IOException("Undo data is incomplete");
            }
            fb.clear(); fb.get(dst, 0, n);
        }

        private void exchange(Track tr, TapeIo io, long start, long n, long at, float[] scratch) throws IOException {
            TapeFile tape = tr.tape;
            for (long done = 0; done < n; ) {
                int c = (int) Math.min(8192, n - done);
                io.read(tape, start + done, tmpA, 0, c);      // what is on the tape now
                get(at + done, tmpB, c);                       // what the side file holds
                io.write(tape, start + done, tmpB, 0, c);
                put(at + done, tmpA, 0, c);
                done += c;
            }
            tr.peaks.update(tape, io, start, start + n, scratch);
        }

        @Override void swap(Session s, TapeIo io) throws IOException {
            float[] scratch = new float[8192];
            if (applied) {
                // Undo: put the old audio back, then cut off whatever the take added at the end.
                for (int i = regions.size() - 1; i >= 0; i--) {
                    long[] r = regions.get(i);
                    exchange(s.tracks[(int) r[0]], io, r[1], r[2], r[3], scratch);
                }
                for (int t = 0; t < Const.TRACKS; t++) {
                    if (lenAfter[t] <= lenBefore[t]) continue;
                    Track tr = s.tracks[t];
                    long n = lenAfter[t] - lenBefore[t];
                    if (tailAt[t] < 0) { tailAt[t] = logFrames; logFrames += n; }
                    for (long done = 0; done < n; ) {
                        int c = (int) Math.min(8192, n - done);
                        io.read(tr.tape, lenBefore[t] + done, tmpA, 0, c);
                        put(tailAt[t] + done, tmpA, 0, c);
                        done += c;
                    }
                    tr.tape.setFrames(lenBefore[t]);
                    tr.peaks.update(tr.tape, io, lenBefore[t], lenBefore[t], scratch);
                }
            } else {
                // Redo: bring the added tail back, then swap the regions again.
                for (int t = 0; t < Const.TRACKS; t++) {
                    if (lenAfter[t] <= lenBefore[t]) continue;
                    Track tr = s.tracks[t];
                    long n = lenAfter[t] - lenBefore[t];
                    for (long done = 0; done < n; ) {
                        int c = (int) Math.min(8192, n - done);
                        get(tailAt[t] + done, tmpB, c);
                        io.write(tr.tape, lenBefore[t] + done, tmpB, 0, c);
                        done += c;
                    }
                    tr.peaks.update(tr.tape, io, lenBefore[t], lenAfter[t], scratch);
                }
                for (long[] r : regions) exchange(s.tracks[(int) r[0]], io, r[1], r[2], r[3], scratch);
            }
            for (int t = 0; t < Const.TRACKS; t++) {
                s.tracks[t].tape.flushHeader();
                if (splitsOther[t] != null) {
                    long[] now = s.state.tracks[t].splits;
                    s.state.tracks[t].splits = splitsOther[t];
                    splitsOther[t] = now;
                }
            }
            applied = !applied;
        }

        @Override void dispose() {
            try { if (raf != null) raf.close(); } catch (IOException ignored) { }
            raf = null;
            log.delete();
        }

        @Override long bytes() { return logFrames * 4; }
    }

    /**
     * A whole-track change (clear, merge, import, reverse): the previous files
     * are parked in the undo folder and simply trade places with the current ones.
     */
    public static final class FileAction extends Action {
        private final int[] tracks;
        private final File[] parked;
        private String stateOther;      // the settings to restore on the next swap; null = leave settings alone

        /**
         * @param tracks which tracks changed
         * @param parked for each of them, the file holding its previous audio
         * @param stateBefore session settings before the change, or null if they did not change
         */
        public FileAction(int kind, int[] tracks, File[] parked, String stateBefore) {
            super(kind);
            this.tracks = tracks; this.parked = parked; this.stateOther = stateBefore;
        }

        @Override void swap(Session s, TapeIo io) throws IOException {
            for (int i = 0; i < tracks.length; i++) {
                Track tr = s.tracks[tracks[i]];
                File live = s.trackFile(tracks[i]);
                File tmp = new File(parked[i].getPath() + ".swap");
                tr.tape.close();
                if (!live.renameTo(tmp)) throw new IOException("Cannot move " + live.getName());
                if (!parked[i].renameTo(live)) {
                    tmp.renameTo(live);
                    tr.tape = TapeFile.open(live);
                    throw new IOException("Cannot restore " + live.getName());
                }
                tmp.renameTo(parked[i]);
                tr.tape = TapeFile.open(live);
                tr.peaks.rebuild(tr.tape, io);
            }
            if (stateOther != null) {
                String now = s.state.toJson();
                boolean[] arm = new boolean[Const.TRACKS];
                for (int t = 0; t < Const.TRACKS; t++) arm[t] = s.state.tracks[t].arm;
                long pos = s.state.position;
                s.state.fromJson(stateOther);
                // The transport position and the arm switches are not part of the action.
                for (int t = 0; t < Const.TRACKS; t++) s.state.tracks[t].arm = arm[t];
                s.state.position = pos;
                stateOther = now;
            }
            s.markDirty();
        }

        @Override void dispose() { for (File f : parked) f.delete(); }

        @Override long bytes() {
            long b = 0;
            for (File f : parked) b += f.length();
            return b;
        }
    }
}
