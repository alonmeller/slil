package com.alonmeller.slil.core.engine;

import com.alonmeller.slil.core.Const;
import com.alonmeller.slil.core.io.TapeFile;
import com.alonmeller.slil.core.io.TapeIo;
import com.alonmeller.slil.core.io.WavReader;
import com.alonmeller.slil.core.io.WavWriter;
import com.alonmeller.slil.core.model.Laws;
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

    /**
     * Rewrites tracks as a list of pieces of themselves, which is every edit
     * there is: a piece is frames {@code [from, to)} of the track, or silence
     * of length {@code to} when {@code from} is negative. Each join is
     * cross-faded, so a cut never clicks.
     */
    private static void rebuild(Engine e, int kind, int[] tracks, long[][] pieces, Progress pg) throws IOException {
        Session s = e.session();
        String before = s.state.toJson();
        TapeIo io = new TapeIo(BLOCK);
        float[] buf = new float[BLOCK], left = new float[SPLICE], right = new float[SPLICE];
        int[] used = new int[tracks.length];
        File[] fresh = new File[tracks.length];
        int count = 0;
        try {
            for (int k = 0; k < tracks.length; k++) {
                int t = tracks[k];
                TapeFile src = s.tracks[t].tape;
                long len = src.frames();
                if (len == 0) continue;
                File f = e.undoStack().newFile(".new");
                // Each join: where it sits in the result, and the source frame on
                // each side (-1 where that side is silence).
                long[][] joins = new long[pieces.length][3];
                int nJoins = 0;
                long firstFrom = -1, lastTo = -1;
                try (TapeFile dst = TapeFile.open(f)) {
                    long at = 0;
                    boolean started = false;
                    long prevSrcEnd = -1;
                    for (long[] piece : pieces) {
                        long from = piece[0], to = piece[1];
                        long n;
                        if (from < 0) {
                            n = to;
                        } else {
                            if (to == END || to > len) to = len;
                            if (from >= to) continue;
                            n = to - from;
                            if (!started) firstFrom = from;
                            lastTo = to;
                        }
                        if (n <= 0) continue;
                        if (at + n > Const.MAX_TAPE_FRAMES) n = Const.MAX_TAPE_FRAMES - at;
                        if (n <= 0) break;
                        if (started) {
                            joins[nJoins][0] = at;
                            joins[nJoins][1] = prevSrcEnd;
                            joins[nJoins][2] = from < 0 ? -1 : from;
                            nJoins++;
                        }
                        for (long done = 0; done < n; ) {
                            if (pg != null && pg.cancelled()) throw new Cancelled();
                            int c = (int) Math.min(BLOCK, n - done);
                            if (from < 0) java.util.Arrays.fill(buf, 0, c, 0f);
                            else io.read(src, from + done, buf, 0, c);
                            io.write(dst, at + done, buf, 0, c);
                            done += c;
                        }
                        at += n;
                        prevSrcEnd = from < 0 ? -1 : from + n;
                        started = true;
                        if (pg != null) pg.update(Math.min(1f, (k + at / (float) Math.max(1, len)) / tracks.length));
                    }
                    long outLen = at;
                    // Cross-fade every join: the tail of the left side against the
                    // material that ran up to the right side in the original.
                    for (int j = 0; j < nJoins; j++) {
                        long pos = joins[j][0], lEnd = joins[j][1], rStart = joins[j][2];
                        int fl = (int) Math.min(SPLICE, Math.min(pos, outLen - pos));
                        if (lEnd >= 0) fl = (int) Math.min(fl, lEnd);
                        if (rStart >= 0) fl = (int) Math.min(fl, rStart);
                        if (fl <= 1) continue;
                        if (lEnd >= 0) io.read(src, lEnd - fl, left, 0, fl);
                        else java.util.Arrays.fill(left, 0, fl, 0f);
                        if (rStart >= 0) io.read(src, rStart - fl, right, 0, fl);
                        else java.util.Arrays.fill(right, 0, fl, 0f);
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
                fresh[count] = f;
                used[count] = t;
                count++;
            }
            if (count == 0) return;
            replace(e, kind, java.util.Arrays.copyOf(used, count), java.util.Arrays.copyOf(fresh, count), before);
        } catch (IOException | RuntimeException ex) {
            for (int i = 0; i < count; i++) if (fresh[i] != null) fresh[i].delete();
            throw ex;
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
            rebuild(e, UndoStack.CUT, tracks, new long[][] {{0, a}, {b, END}}, pg);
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
            rebuild(e, UndoStack.TRIM, tracks, new long[][] {{a, b}}, pg);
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
            rebuild(e, UndoStack.DUPLICATE, tracks, new long[][] {{0, b}, {a, b}, {b, END}}, pg);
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
            rebuild(e, UndoStack.INSERT, tracks, new long[][] {{0, at}, {-1, len}, {at, END}}, pg);
            afterEdit(e, at, false);
        } finally {
            e.endExclusive();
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
                in[t] = TapeRead.read(io, s.tracks[t].tape, pos, speed, n, bufs[t], scratch) ? bufs[t] : null;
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
