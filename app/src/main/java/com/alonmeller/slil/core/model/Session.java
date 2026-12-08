package com.alonmeller.slil.core.model;

import com.alonmeller.slil.core.Const;
import com.alonmeller.slil.core.io.TapeFile;
import com.alonmeller.slil.core.io.TapeIo;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * An open session: a folder with session.json and one WAV file per track.
 */
public final class Session {
    public static final String STATE_FILE = "session.json";

    public final File dir;
    public final SessionState state = new SessionState();
    public final Track[] tracks = new Track[Const.TRACKS];
    private volatile boolean dirty;

    private Session(File dir) {
        this.dir = dir;
        for (int i = 0; i < tracks.length; i++) tracks[i] = new Track();
    }

    public static String trackFileName(int t) { return "track" + (t + 1) + ".wav"; }

    public File trackFile(int t) { return new File(dir, trackFileName(t)); }

    /** Opens the session in {@code dir}, creating whatever is missing. */
    public static Session open(File dir) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot create " + dir);
        Session s = new Session(dir);
        File sf = new File(dir, STATE_FILE);
        if (sf.isFile()) {
            try {
                s.state.fromJson(new String(Files.readAllBytes(sf.toPath()), StandardCharsets.UTF_8));
            } catch (RuntimeException e) {
                // A damaged settings file must not cost the recordings: fall back to defaults.
            }
        }
        if (s.state.created == 0) s.state.created = System.currentTimeMillis();
        TapeIo io = new TapeIo(1 << 15);
        try {
            for (int i = 0; i < s.tracks.length; i++) {
                s.tracks[i].tape = TapeFile.open(s.trackFile(i));
                s.tracks[i].peaks.rebuild(s.tracks[i].tape, io);
            }
        } catch (IOException e) {
            s.close();
            throw e;
        }
        // Never start with a track armed or the tape running.
        for (TrackState t : s.state.tracks) t.arm = false;
        long len = s.songFrames();
        if (s.state.position > len) s.state.position = len;
        return s;
    }

    /** Length of the song: the end of the longest track. */
    public long songFrames() {
        long m = 0;
        for (Track t : tracks) m = Math.max(m, t.frames());
        return m;
    }

    public boolean isEmpty() { return songFrames() == 0; }

    public void markDirty() { dirty = true; }

    public boolean isDirty() { return dirty; }

    /** Writes session.json (atomically) and brings the WAV headers up to date. */
    public synchronized void save() throws IOException {
        dirty = false;
        state.modified = System.currentTimeMillis();
        File tmp = new File(dir, STATE_FILE + ".tmp");
        try (FileOutputStream o = new FileOutputStream(tmp)) {
            o.write(state.toJson().getBytes(StandardCharsets.UTF_8));
            o.getFD().sync();
        }
        File dst = new File(dir, STATE_FILE);
        if (!tmp.renameTo(dst)) {
            Files.copy(tmp.toPath(), dst.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            tmp.delete();
        }
        for (Track t : tracks) {
            TapeFile f = t.tape;
            if (f != null) f.flushHeader();
        }
    }

    public synchronized void close() {
        for (Track t : tracks) {
            TapeFile f = t.tape;
            if (f != null) f.close();
            t.tape = null;
        }
    }
}
