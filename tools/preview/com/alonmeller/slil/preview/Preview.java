package com.alonmeller.slil.preview;

import com.alonmeller.slil.core.Const;
import com.alonmeller.slil.core.engine.Engine;
import com.alonmeller.slil.core.io.TapeIo;
import com.alonmeller.slil.core.model.Session;
import com.alonmeller.slil.core.model.SessionState;
import com.alonmeller.slil.ui.Panel;
import com.alonmeller.slil.ui.Theme;

import java.io.File;
import java.nio.file.Files;
import java.util.Random;

import javax.imageio.ImageIO;

/**
 * Writes pictures of the app's screens, so they can be looked at without a
 * phone. Not part of the app or of its tests.
 *
 * Usage: Preview &lt;output folder&gt;
 */
public final class Preview {
    private static final int SR = Const.SR;

    public static void main(String[] args) throws Exception {
        File out = new File(args.length > 0 ? args[0] : "previews");
        out.mkdirs();
        File dir = Files.createTempDirectory("slil-preview").toFile();
        Session s = Session.open(new File(dir, "session"));
        Engine e = new Engine(new File(dir, "undo"));
        e.attach(s);
        fill(s, 0, music(20 * SR, 1, 0));
        fill(s, 1, music(18 * SR, 2, 1.0));
        fill(s, 2, music(12 * SR, 3, 4.0));
        SessionState st = s.state;
        st.name = "Night Drive demo";
        st.tracks[0].name = "Drums"; st.tracks[1].name = "Bass"; st.tracks[2].name = "Guitar";
        st.tracks[1].pan = -0.4f; st.tracks[2].pan = 0.5f; st.tracks[2].echo = 0.45f; st.tracks[0].comp = 0.3f;
        st.tracks[1].lo = 0.35f; st.tracks[2].hi = 0.25f; st.tracks[1].level = 0.62f;
        st.zoom = 1500; st.markA = 4 * SR; st.markB = 9 * SR; st.loop = true;
        st.tracks[0].splits = new long[] {6 * SR, 13 * SR};
        st.tracks[1].splits = new long[] {(long) (3.5 * SR), 10 * SR};
        st.tracks[2].splits = new long[] {8 * SR};
        e.locate(5 * SR + 12000);

        Panel p = new Panel(e, new NoHost());
        p.inputName = "PHONE MIC";
        p.select(1, (long) (3.5 * SR), 10 * SR);
        st.tracks[1].fades = com.alonmeller.slil.core.model.Fades.set(
                st.tracks[1].fades, (long) (3.5 * SR), 10 * SR, (long) (1.2 * SR), (long) (1.6 * SR));
        shot(p, out, "phone-tracks", 1080, 2130, 3f);
        p.tab = 1;
        shot(p, out, "phone-master", 1080, 2130, 3f);
        p.tab = 0;
        p.theme = Theme.dark();
        st.tracks[3].name = "Vocal";
        st.tracks[3].arm = true;
        st.speed = 0.5f + 3 / 24f;
        st.barsCounter = true;
        fill(s, 3, music(6 * SR, 4, 0.5));
        shot(p, out, "phone-dark", 1080, 2340, 3f);
        p.theme = Theme.light();
        shot(p, out, "tablet", 1600, 2000, 2f);
        shot(p, out, "phone-small", 720, 1184, 2f);
        st.tracks[3].arm = false;
        shot(p, out, "landscape", 2340, 1080, 3f);
        p.tab = 1;
        shot(p, out, "landscape-master", 2340, 1080, 3f);
        p.tab = 0;

        // A phone on a monitor through Samsung DeX: the toolbar, the grid and the status line.
        p.desk = true;
        st.ripple = true;
        shot(p, out, "desk", 1920, 1080, 1f);
        p.theme = Theme.dark();
        shot(p, out, "desk-dark", 2560, 1440, 1.25f);
        p.theme = Theme.light();
        p.desk = false;
        st.ripple = false;

        e.shutdown();
        s.close();
        deleteTree(dir);
        System.out.println("previews written to " + out.getAbsolutePath());
    }

    private static void shot(Panel p, File out, String name, int w, int h, float density) throws Exception {
        p.layout(w, h, density);
        p.relayout();
        p.frame(1 / 60f);
        AwtGfx g = new AwtGfx(w, h);
        p.draw(g);
        ImageIO.write(g.image, "png", new File(out, name + ".png"));
    }

    private static void fill(Session s, int track, float[] data) throws Exception {
        new TapeIo(4096).write(s.tracks[track].tape, 0, data, 0, data.length);
        s.tracks[track].peaks.rebuild(s.tracks[track].tape, new TapeIo(4096));
    }

    private static float[] music(int n, int seed, double start) {
        float[] d = new float[n];
        Random r = new Random(seed);
        int at = (int) (start * SR);
        while (at < n) {
            int len = (int) ((0.15 + r.nextDouble() * 0.5) * SR);
            double f = 110 * Math.pow(2, r.nextInt(24) / 12.0), amp = 0.15 + r.nextDouble() * 0.6;
            for (int i = 0; i < len && at + i < n; i++) {
                d[at + i] += (float) (amp * Math.exp(-3.5 * i / len) * Math.sin(2 * Math.PI * f * i / SR));
            }
            at += (int) (len * (0.7 + r.nextDouble() * 0.8));
        }
        return d;
    }

    private static void deleteTree(File f) {
        File[] k = f.listFiles();
        if (k != null) for (File c : k) deleteTree(c);
        f.delete();
    }

    private static final class NoHost implements Panel.Host {
        @Override public void toggleArm(int track) { }
        @Override public void undo() { }
        @Override public void redo() { }
        @Override public void openMenu() { }
        @Override public void openTrackMenu(int track) { }
        @Override public void openSessions() { }
        @Override public void openHelp() { }
        @Override public void openInputMenu() { }
        @Override public void editTempo() { }
        @Override public void openEdit(int track) { }
        @Override public void openRegion(int track, long frame) { }
        @Override public void regionFade(int t, long a, long b, long i, long o, int si, int so) { }
        @Override public void regionTrim(int t, long a, long b, long f, long e) { }
        @Override public void regionMove(int t, long a, long b, long s) { }
        @Override public void regionRepeat(int t, long a, long b, int c) { }
        @Override public void regionDelete(int t, long a, long b) { }
        @Override public void regionCopy(int t, long a, long b, boolean d) { }
        @Override public void regionPaste(int t, long at) { }
        @Override public void regionDuplicate(int t, long a, long b) { }
        @Override public void regionSplit(int t, long f) { }
        @Override public void openActionList() { }
        @Override public void toast(String key) { }
        @Override public void haptic() { }
    }
}
