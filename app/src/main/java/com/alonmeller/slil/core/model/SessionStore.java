package com.alonmeller.slil.core.model;

import com.alonmeller.slil.core.Const;
import com.alonmeller.slil.core.io.Json;
import com.alonmeller.slil.core.io.TapeFile;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** The folder that holds all sessions. */
public final class SessionStore {
    public static final class Info {
        public final File dir;
        public final String name;
        public final long modified;
        public final double seconds;
        Info(File dir, String name, long modified, double seconds) {
            this.dir = dir; this.name = name; this.modified = modified; this.seconds = seconds;
        }
        public String id() { return dir.getName(); }
    }

    private final File root;

    public SessionStore(File root) {
        this.root = root;
        root.mkdirs();
    }

    public File root() { return root; }

    public File dirFor(String id) { return new File(root, id); }

    /** All sessions, most recently changed first. */
    public List<Info> list() {
        List<Info> out = new ArrayList<>();
        File[] dirs = root.listFiles();
        if (dirs == null) return out;
        for (File d : dirs) {
            if (!d.isDirectory()) continue;
            File sf = new File(d, Session.STATE_FILE);
            if (!sf.isFile()) continue;
            String name = d.getName();
            long mod = sf.lastModified();
            try {
                Map<String, Object> m = Json.parseObject(new String(Files.readAllBytes(sf.toPath()), StandardCharsets.UTF_8));
                name = Json.str(m, "name", name);
                mod = (long) Json.num(m, "modified", mod);
            } catch (IOException | RuntimeException ignored) { }
            long frames = 0;
            for (int t = 0; t < Const.TRACKS; t++) {
                File tf = new File(d, Session.trackFileName(t));
                if (tf.isFile()) frames = Math.max(frames, (tf.length() - TapeFile.HEADER) / 4);
            }
            out.add(new Info(d, name, mod, frames / (double) Const.SR));
        }
        Collections.sort(out, (a, b) -> Long.compare(b.modified, a.modified));
        return out;
    }

    private File freshDir() {
        long t = System.currentTimeMillis();
        File d;
        do { d = new File(root, "s" + Long.toString(t++, 36)); } while (d.exists());
        return d;
    }

    /** Creates and opens an empty session. */
    public Session create(String name) throws IOException {
        Session s = Session.open(freshDir());
        s.state.name = name;
        s.save();
        return s;
    }

    public Session open(String id) throws IOException { return Session.open(dirFor(id)); }

    /** Copies a (closed or saved) session under a new name; returns the new id. */
    public String duplicate(Info src, String newName) throws IOException {
        File d = freshDir();
        if (!d.mkdirs()) throw new IOException("Cannot create " + d);
        File[] files = src.dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isFile() && !f.getName().endsWith(".tmp")) Files.copy(f.toPath(), new File(d, f.getName()).toPath());
            }
        }
        File sf = new File(d, Session.STATE_FILE);
        SessionState st = new SessionState();
        try { st.fromJson(new String(Files.readAllBytes(sf.toPath()), StandardCharsets.UTF_8)); }
        catch (IOException | RuntimeException ignored) { }
        st.name = newName;
        st.created = System.currentTimeMillis();
        st.modified = st.created;
        Files.write(sf.toPath(), st.toJson().getBytes(StandardCharsets.UTF_8));
        return d.getName();
    }

    public void rename(Info info, String newName) throws IOException {
        File sf = new File(info.dir, Session.STATE_FILE);
        SessionState st = new SessionState();
        st.fromJson(new String(Files.readAllBytes(sf.toPath()), StandardCharsets.UTF_8));
        st.name = newName;
        Files.write(sf.toPath(), st.toJson().getBytes(StandardCharsets.UTF_8));
    }

    public void delete(Info info) { deleteTree(info.dir); }

    public static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
}
