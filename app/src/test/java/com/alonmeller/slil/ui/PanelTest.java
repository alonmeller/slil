package com.alonmeller.slil.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import com.alonmeller.slil.core.Const;
import com.alonmeller.slil.core.Rig;
import com.alonmeller.slil.core.engine.Engine;
import com.alonmeller.slil.core.model.SessionState;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/** Draws the panel into images and pokes at it the way fingers would. */
public class PanelTest implements Panel.Host {
    private static final int SR = Const.SR;
    private Rig rig;
    private Panel panel;
    private final List<String> calls = new ArrayList<>();

    @Override public void toggleArm(int t) { calls.add("arm" + t); rig.e.setArm(t, !rig.s.state.tracks[t].arm); }
    @Override public void undo() { calls.add("undo"); }
    @Override public void redo() { calls.add("redo"); }
    @Override public void openMenu() { calls.add("menu"); }
    @Override public void openTrackMenu(int t) { calls.add("track" + t); }
    @Override public void openSessions() { calls.add("sessions"); }
    @Override public void openHelp() { calls.add("help"); }
    @Override public void openInputMenu() { calls.add("input"); }
    @Override public void editTempo() { calls.add("tempo"); }
    @Override public void openEdit(int track) { calls.add("edit" + track); }
    @Override public void openRegion(int track, long frame) { calls.add("region" + track + "@" + frame); }
    @Override public void regionFade(int t, long a, long b, long i, long o, int si, int so) {
        calls.add("fade" + t + ":" + i + ":" + o);
        calls.add("shape" + t + ":" + si + ":" + so);
    }
    @Override public void regionTrim(int t, long a, long b, long f, long e) { calls.add("trim" + t + ":" + f + ":" + e); }
    @Override public void regionMove(int t, long a, long b, long s) { calls.add("move" + t + ":" + s); }
    @Override public void regionRepeat(int t, long a, long b, int c) { calls.add("repeat" + t + ":" + c); }
    @Override public void regionDelete(int t, long a, long b) { calls.add("del" + t + ":" + a + ":" + b); }
    @Override public void regionCopy(int t, long a, long b, boolean d) { calls.add((d ? "cut" : "copy") + t + ":" + a + ":" + b); }
    @Override public void regionPaste(int t, long at) { calls.add("paste" + t + ":" + at); }
    @Override public void regionDuplicate(int t, long a, long b) { calls.add("dup" + t + ":" + a + ":" + b); }
    @Override public void regionSplit(int t, long f) { calls.add("split" + t + ":" + f); }
    @Override public void openActionList() { calls.add("actions"); }
    @Override public void toast(String key) { calls.add("toast:" + key); }
    @Override public void haptic() { }

    /** Something that looks like music: notes with a decay, different on every track. */
    private static float[] music(int n, int seed, double start) {
        float[] d = new float[n];
        java.util.Random r = new java.util.Random(seed);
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

    @Before public void setUp() throws Exception {
        rig = new Rig();
        SessionState st = rig.s.state;
        st.name = "Night Drive demo";
        st.countIn = SessionState.COUNT_OFF;
        st.tracks[0].name = "Drums"; st.tracks[1].name = "Bass"; st.tracks[2].name = "Guitar";
        rig.fill(0, music(20 * SR, 1, 0));
        rig.fill(1, music(18 * SR, 2, 1.0));
        rig.fill(2, music(12 * SR, 3, 4.0));
        st.tracks[1].pan = -0.4f; st.tracks[2].pan = 0.5f; st.tracks[2].echo = 0.45f; st.tracks[0].comp = 0.3f;
        st.tracks[1].lo = 0.35f; st.tracks[2].hi = 0.25f; st.tracks[1].level = 0.62f;
        st.zoom = 1500;
        panel = new Panel(rig.e, this);
        panel.inputName = "PHONE MIC";
    }

    @After public void tearDown() { rig.close(); }

    /** Draws the panel and returns everything it put on the screen. */
    private TestGfx render(String name) {
        panel.frame(1 / 60f);
        TestGfx g = new TestGfx();
        panel.draw(g);
        assertTrue(name + ": nothing was drawn", g.shapes > 50);
        return g;
    }

    private Widget find(Class<?> type, int index) {
        int k = 0;
        for (Widget w : panel.widgets) if (type.isInstance(w) && w.visible && k++ == index) return w;
        throw new AssertionError("no " + type.getSimpleName() + " #" + index);
    }

    private Btn button(String text) {
        for (Widget w : panel.widgets) if (w instanceof Btn && w.visible && text.equals(((Btn) w).text)) return (Btn) w;
        throw new AssertionError("no button " + text);
    }

    private Btn icon(int icon) {
        for (Widget w : panel.widgets) if (w instanceof Btn && w.visible && ((Btn) w).icon == icon) return (Btn) w;
        throw new AssertionError("no icon " + icon);
    }

    private Knob knob(String label, int index) {
        int k = 0;
        for (Widget w : panel.widgets) if (w instanceof Knob && w.visible && label.equals(((Knob) w).label) && k++ == index) return (Knob) w;
        throw new AssertionError("no knob " + label);
    }

    private void tap(Widget w) {
        float cx = w.x + w.w / 2, cy = w.y + w.h / 2;
        panel.pointerDown(0, cx, cy);
        panel.frame(0.05f);
        panel.pointerUp(0, cx, cy, false);
        panel.frame(0.4f);        // long enough that the next tap is not a double tap
    }

    private void drag(Widget w, float dx, float dy) {
        float cx = w.x + w.w / 2, cy = w.y + w.h / 2;
        panel.pointerDown(0, cx, cy);
        for (int i = 1; i <= 10; i++) panel.pointerMove(0, cx + dx * i / 10, cy + dy * i / 10);
        panel.pointerUp(0, cx + dx, cy + dy, false);
        panel.frame(0.4f);
    }

    @Test public void phoneScreens() {
        panel.layout(1080, 2130, 3f);
        rig.s.state.markA = 4 * SR; rig.s.state.markB = 9 * SR; rig.s.state.loop = true;
        rig.e.locate(5 * SR + 12000);
        TestGfx g = render("phone-tracks");
        String t = g.texts.toString();
        assertTrue("counter shows the position: " + g.raw, g.raw.toString().contains("0:05.3"));
        for (String want : new String[] {"Night Drive demo", "Drums", "Bass", "Guitar", "TRACK", "HI", "LO", "COMP", "ECHO", "PAN", "REC", "LOOP", "PUNCH", "CLICK", "STOP"}) {
            assertTrue("missing on screen: " + want, t.contains(want));
        }
        tap(button("MASTER"));
        g = render("phone-master");
        t = g.texts.toString();
        for (String want : new String[] {"ECHO", "TAPE", "MASTER", "METRONOME", "INPUT", "TIME", "REPEAT", "SPRING", "SPEED", "WEAR", "TAP", "4/4", "MONITOR", "LAYER", "GAIN", "PHONE MIC"}) {
            assertTrue("missing on master page: " + want, t.contains(want));
        }
        assertFalse("strips are hidden on the master page", t.contains("COMP"));
    }

    @Test public void darkRecordingScreen() throws Exception {
        panel.theme = Theme.dark();
        panel.layout(1080, 2340, 3f);
        rig.s.state.tracks[3].name = "Vocal";
        rig.s.state.tracks[0].mute = true;
        rig.s.state.speed = 0.5f + 3 / 24f;
        rig.s.state.barsCounter = true;
        rig.s.state.click = true;
        rig.source = t -> 0.3 * Math.sin(2 * Math.PI * 220 * t / SR) * (0.5 + 0.5 * Math.sin(2 * Math.PI * 2 * t / SR));
        rig.e.locate(3 * SR);
        tap(find(Panel.class.getDeclaredClasses()[0].getDeclaringClass() == null ? Widget.class : armClass(), 3));
        assertTrue(rig.s.state.tracks[3].arm);
        tap(icon(Btn.REC));
        assertEquals(Engine.RECORDING, rig.e.state());
        rig.runSeconds(2.5);
        TestGfx g = render("phone-dark-recording");
        assertTrue(g.texts.toString().contains("REC"));
        assertTrue(g.texts.toString().contains("+3.0 st"));
        tap(icon(Btn.STOP));
        assertEquals(Engine.STOPPED, rig.e.state());
        rig.settle();
        assertTrue(rig.read(3).length > SR);
    }

    private static Class<?> armClass() {
        for (Class<?> c : Panel.class.getDeclaredClasses()) if (c.getSimpleName().equals("ArmBtn")) return c;
        throw new AssertionError();
    }

    @Test public void onItsSideTheTracksBecomeRows() {
        panel.layout(2340, 1080, 3f);            // 780 x 360 dp
        assertTrue("short and wide means rows", panel.rows);
        assertFalse("not side by side: there is no height for it", panel.wide);
        TestGfx g = render("landscape-rows");
        String t = g.texts.toString();
        for (String want : new String[] {"Drums", "Bass", "Guitar", "HI", "LO", "COMP", "ECHO", "PAN", "REC", "M", "S", "LOOP", "CLICK"}) {
            assertTrue("missing in landscape: " + want, t.contains(want));
        }
        // One fader per track, lying down.
        int flat = 0;
        for (Widget w : panel.widgets) if (w instanceof Fader && w.visible && ((Fader) w).horizontal) flat++;
        assertEquals(4, flat);
        // Every row is wider than it is tall.
        for (Widget w : panel.widgets) {
            if (w instanceof Fader) assertTrue("fader is not lying down", w.w > w.h);
        }
        tap(button("MASTER"));
        g = render("landscape-master");
        t = g.texts.toString();
        for (String want : new String[] {"ECHO", "TAPE", "MASTER", "METRONOME", "INPUT", "SPEED", "TAP", "GAIN"}) {
            assertTrue("missing on the landscape master page: " + want, t.contains(want));
        }
    }

    @Test public void tabletScreen() {
        panel.layout(1600, 2000, 2f);            // 800 x 1000 dp: strips and master side by side
        assertTrue(panel.wide);
        TestGfx g = render("tablet");
        String t = g.texts.toString();
        assertTrue(t.contains("COMP") && t.contains("METRONOME"));
    }

    @Test public void smallPhoneStillFits() {
        panel.layout(720, 1184, 2f);             // 360 x 592 dp
        render("phone-small");
        for (Widget w : panel.widgets) {
            assertTrue("widget outside the screen: " + w.getClass().getSimpleName(),
                    w.x >= -1 && w.y >= -1 && w.x + w.w <= panel.width + 1 && w.y + w.h <= panel.height + 1);
        }
    }

    @Test public void nothingOverlapsOnAnyScreenSize() {
        float[][] sizes = {{1080, 2130, 3}, {1080, 2340, 3}, {720, 1184, 2}, {1440, 2900, 3.5f}, {1600, 2000, 2},
                {2560, 1500, 2}, {1812, 2000, 2.35f},
                // and the same phones lying on their side
                {2130, 1080, 3}, {2340, 1080, 3}, {1184, 720, 2}, {2900, 1440, 3.5f}, {1080, 2130, 3}};
        for (float[] sz : sizes) {
            for (int tab = 0; tab < 2; tab++) {
                panel.tab = tab;
                panel.layout(sz[0], sz[1], sz[2]);
                panel.relayout();
                List<Widget> ws = new ArrayList<>();
                for (Widget w : panel.widgets) {
                    String n = w.getClass().getSimpleName();
                    // Backgrounds and dividers are meant to sit behind or between things.
                    if (w.visible && !n.equals("ScreenBack") && !n.equals("Rule") && !n.equals("HRule") && !n.equals("Caption")) ws.add(w);
                }
                for (int i = 0; i < ws.size(); i++) {
                    Widget a = ws.get(i);
                    assertTrue(sz[0] + "x" + sz[1] + ": too small: " + a.getClass().getSimpleName() + " " + a.w / panel.u + "x" + a.h / panel.u,
                            a.w >= 20 * panel.u && a.h >= 20 * panel.u);
                    for (int j = i + 1; j < ws.size(); j++) {
                        Widget b = ws.get(j);
                        float ox = Math.min(a.x + a.w, b.x + b.w) - Math.max(a.x, b.x);
                        float oy = Math.min(a.y + a.h, b.y + b.h) - Math.max(a.y, b.y);
                        assertFalse(sz[0] + "x" + sz[1] + " tab " + tab + ": " + a.getClass().getSimpleName() + " overlaps " + b.getClass().getSimpleName(),
                                ox > 0.6f * panel.u && oy > 0.6f * panel.u);
                    }
                }
            }
        }
    }

    @Test public void knobsFadersAndButtonsWork() {
        panel.layout(1080, 2130, 3f);
        SessionState st = rig.s.state;

        Knob echo = knob("ECHO", 0);
        drag(echo, 0, -200);
        assertTrue("dragging up turns the knob up: " + st.tracks[0].echo, st.tracks[0].echo > 0.3f);
        drag(echo, 0, 2000);
        assertEquals(0f, st.tracks[0].echo, 0);

        Knob pan = knob("PAN", 1);
        drag(pan, 300, 0);
        assertTrue(st.tracks[1].pan > 0.2f);
        // Two quick taps bring it back to the centre.
        float cx = pan.x + pan.w / 2, cy = pan.y + pan.h / 2;
        for (int i = 0; i < 2; i++) {
            panel.pointerDown(0, cx, cy); panel.frame(0.03f); panel.pointerUp(0, cx, cy, false); panel.frame(0.08f);
        }
        assertEquals(0f, st.tracks[1].pan, 0);

        Fader f = (Fader) find(Fader.class, 2);
        float before = st.tracks[2].level;
        drag(f, 0, -150);
        assertTrue(st.tracks[2].level > before);
        drag(f, 0, 5000);
        assertEquals(0f, st.tracks[2].level, 0);

        tap(button("M"));
        assertTrue(st.tracks[0].mute);
        tap(button("S"));
        assertTrue(st.tracks[0].solo);
        assertTrue("changes are queued for saving", rig.s.isDirty());

        tap(button("CLICK"));
        assertTrue(st.click);
        tap(icon(Btn.MENU));
        tap(button("?"));
        assertTrue(calls.contains("menu") && calls.contains("help"));
    }

    @Test public void twoFingersMoveTwoControlsAtOnce() {
        panel.layout(1080, 2130, 3f);
        SessionState st = rig.s.state;
        Fader a = (Fader) find(Fader.class, 0), b = (Fader) find(Fader.class, 3);
        float a0 = st.tracks[0].level, b0 = st.tracks[3].level;
        panel.pointerDown(0, a.x + a.w / 2, a.y + a.h / 2);
        panel.pointerDown(1, b.x + b.w / 2, b.y + b.h / 2);
        for (int i = 1; i <= 10; i++) {
            panel.pointerMove(0, a.x + a.w / 2, a.y + a.h / 2 - 12 * i);
            panel.pointerMove(1, b.x + b.w / 2, b.y + b.h / 2 + 12 * i);
        }
        panel.pointerUp(0, 0, 0, false);
        panel.pointerUp(1, 0, 0, false);
        assertTrue(st.tracks[0].level > a0);
        assertTrue(st.tracks[3].level < b0);
    }

    @Test public void transportButtons() {
        panel.layout(1080, 2130, 3f);
        tap(icon(Btn.PLAY));
        assertEquals(Engine.PLAYING, rig.e.state());
        rig.runSeconds(1.0);
        tap(icon(Btn.STOP));
        assertEquals(Engine.STOPPED, rig.e.state());
        assertTrue(rig.e.position() > 0.9 * SR);
        tap(icon(Btn.RTZ));
        assertEquals(0, rig.e.position(), 0);

        // Record without an armed track only explains what to do.
        tap(icon(Btn.REC));
        assertEquals(Engine.STOPPED, rig.e.state());
        assertTrue(rig.sawEvent("error:arm"));

        // A and B, then loop.
        SessionState st = rig.s.state;
        rig.e.locate(2 * SR);
        tap(button("A"));
        rig.e.locate(5 * SR);
        tap(button("B"));
        assertEquals(2 * SR, st.markA);
        assertEquals(5 * SR, st.markB);
        tap(button("LOOP"));
        assertTrue(st.loop);
        tap(button("PUNCH"));
        assertTrue(st.punch);

        // LOOP with no marks makes its own.
        st.markA = -1; st.markB = -1; st.loop = false;
        rig.e.locate(3 * SR);
        tap(button("LOOP"));
        assertTrue(st.loop && st.marksValid());
        assertEquals(3 * SR, st.markA);

        // Forward steps by two seconds when there is no click.
        st.click = false; st.barsCounter = false;
        rig.e.locate(0);
        tap(icon(Btn.FF));
        assertEquals(2 * SR, rig.e.position(), 0);
        tap(icon(Btn.REW));
        assertEquals(0, rig.e.position(), 0);
    }

    @Test public void timelineGestures() {
        panel.layout(1080, 2130, 3f);
        SessionState st = rig.s.state;
        Timeline tl = (Timeline) find(Timeline.class, 0);
        rig.e.locate(5 * SR);
        float lanesY = tl.y + tl.h * 0.6f, mid = tl.x + tl.w / 2;
        float rulerY = tl.y + 8 * panel.u;

        // Dragging the tape to the left moves forward in time.
        panel.pointerDown(0, mid, lanesY);
        for (int i = 1; i <= 10; i++) panel.pointerMove(0, mid - 30 * i, lanesY);
        panel.pointerUp(0, mid - 300, lanesY, false);
        double moved = rig.e.position() - 5 * SR;
        assertEquals(300 * st.zoom / panel.u, moved, SR * 0.01);

        // Pinching out zooms in.
        double z0 = st.zoom;
        panel.pointerDown(0, mid - 100, lanesY);
        panel.pointerDown(1, mid + 100, lanesY);
        for (int i = 1; i <= 10; i++) { panel.pointerMove(0, mid - 100 - 20 * i, lanesY); panel.pointerMove(1, mid + 100 + 20 * i, lanesY); }
        panel.pointerUp(1, 0, 0, false);
        panel.pointerUp(0, 0, 0, false);
        assertEquals(z0 * 200 / 600, st.zoom, z0 * 0.02);

        // A tap on the ruler jumps there.
        double pos = rig.e.position();
        float tapX = tl.x + tl.w * 0.8f;
        panel.pointerDown(0, tapX, rulerY);
        panel.frame(0.05f);
        panel.pointerUp(0, tapX, rulerY, false);
        panel.frame(0.5f);
        double want = pos + (tapX - (tl.x + tl.w * 0.34f)) * st.zoom / panel.u;
        assertEquals(want, rig.e.position(), 2);

        // Dragging mark B.
        st.markA = (long) rig.e.position();
        st.markB = st.markA + (long) (150 * st.zoom / panel.u);
        float bx = tl.x + tl.w * 0.34f + 150 - 6 * panel.u;
        panel.pointerDown(0, bx, rulerY);
        for (int i = 1; i <= 10; i++) panel.pointerMove(0, bx + 12 * i, rulerY);
        panel.pointerUp(0, bx + 120, rulerY, false);
        assertEquals(st.markA + (150 + 120) * st.zoom / panel.u, st.markB, 1.5 * st.zoom / panel.u);

        // Two taps on the ruler show the whole song; two more go back.
        double z1 = st.zoom;
        for (int k = 0; k < 2; k++) {
            panel.pointerDown(0, mid, rulerY); panel.frame(0.03f); panel.pointerUp(0, mid, rulerY, false); panel.frame(0.08f);
        }
        assertNotEquals(z1, st.zoom, 1e-9);
        assertTrue("the whole song fits", 20.0 * SR / (st.zoom / panel.u) <= tl.w * 0.66f);
        panel.frame(0.5f);
        for (int k = 0; k < 2; k++) {
            panel.pointerDown(0, mid, rulerY); panel.frame(0.03f); panel.pointerUp(0, mid, rulerY, false); panel.frame(0.08f);
        }
        assertEquals(z1, st.zoom, 1e-9);
    }

    /** The middle of track {@code t}'s lane. */
    private float laneY(Timeline tl, int t) {
        float laneH = (tl.h - 20 * panel.u) / 4;
        return tl.y + 20 * panel.u + laneH * (t + 0.5f);
    }

    private float frameX(Timeline tl, long frame) {
        return tl.x + tl.w * 0.34f + (float) ((frame - rig.e.position()) / (rig.s.state.zoom / panel.u));
    }

    /**
     * Checks the one thing the panel asked for. Frames worked out from a finger
     * position land within a sample or two of the intended one, so the numbers
     * are compared with a little room.
     */
    private void assertCall(String want) {
        assertFalse("nothing happened", calls.isEmpty());
        String got = calls.get(0);
        String[] a = want.replace('@', ':').split(":"), b = got.replace('@', ':').split(":");
        assertEquals(want + " vs " + got, a.length, b.length);
        assertEquals(want + " vs " + got, a[0], b[0]);
        for (int i = 1; i < a.length; i++) {
            assertEquals(want + " vs " + got, Double.parseDouble(a[i]), Double.parseDouble(b[i]), 600);
        }
    }

    private void press(float x, float y) { panel.pointerDown(0, x, y); panel.frame(0.05f); }

    private void dragTo(float x, float y, int steps) {
        for (int i = 1; i <= steps; i++) { panel.pointerMove(0, x, y); panel.frame(0.02f); }
    }

    private void release(float x, float y) { panel.pointerUp(0, x, y, false); panel.frame(0.4f); }

    @Test public void tapPicksARegionAndTwoTapsOpenItsMenu() {
        panel.layout(1080, 2130, 3f);
        rig.s.state.tracks[1].splits = new long[] {4 * SR, 9 * SR};
        rig.e.locate(4 * SR);
        Timeline tl = (Timeline) find(Timeline.class, 0);
        float px = frameX(tl, 6 * SR), py = laneY(tl, 1);

        press(px, py);
        release(px, py);
        assertEquals("one tap picks it out", 1, panel.selTrack);
        assertEquals(4 * SR, panel.selFrom);
        assertEquals(9 * SR, panel.selTo);
        assertTrue("and opens nothing: " + calls, calls.isEmpty());

        // Two taps in quick succession open the menu.
        panel.pointerDown(0, px, py); panel.frame(0.03f); panel.pointerUp(0, px, py, false); panel.frame(0.08f);
        panel.pointerDown(0, px, py); panel.frame(0.03f); panel.pointerUp(0, px, py, false); panel.frame(0.08f);
        assertCall("region1@" + 6 * SR);
    }

    @Test public void holdingARegionLetsItBeDraggedElsewhere() {
        panel.layout(1080, 2130, 3f);
        rig.s.state.tracks[1].splits = new long[] {4 * SR, 9 * SR};
        rig.e.locate(4 * SR);
        Timeline tl = (Timeline) find(Timeline.class, 0);
        float py = laneY(tl, 1);
        float from = frameX(tl, 6 * SR);
        press(from, py);
        release(from, py);                       // pick it out first
        calls.clear();

        press(from, py);
        for (int i = 0; i < 30; i++) panel.frame(0.02f);   // hold still
        float to = frameX(tl, 8 * SR);                      // then drag two seconds later
        dragTo(to, py, 8);
        release(to, py);
        assertEquals("one move, no scrub", 1, calls.size());
        assertCall("move1:" + 6 * SR);
    }

    @Test public void theCornerHandlesDrawFadesAndRepeats() {
        panel.layout(1080, 2130, 3f);
        rig.s.state.tracks[1].splits = new long[] {4 * SR, 9 * SR};
        rig.e.locate(4 * SR);
        Timeline tl = (Timeline) find(Timeline.class, 0);
        float laneH = (tl.h - 20 * panel.u) / 4;
        float laneTop = tl.y + 20 * panel.u + laneH;
        float mid = laneY(tl, 1);
        press(frameX(tl, 6 * SR), mid);
        release(frameX(tl, 6 * SR), mid);
        calls.clear();

        // Top left corner: fade in.
        float topY = laneTop + laneH * 0.2f;
        press(frameX(tl, 4 * SR), topY);
        dragTo(frameX(tl, 5 * SR), topY, 6);
        release(frameX(tl, 5 * SR), topY);
        assertCall("fade1:" + SR + ":0");
        calls.clear();

        // Top right corner: fade out.
        press(frameX(tl, 9 * SR), topY);
        dragTo(frameX(tl, 8 * SR), topY, 6);
        release(frameX(tl, 8 * SR), topY);
        assertCall("fade1:0:" + SR);
        calls.clear();

        // Bottom right corner: repeat it twice over.
        float lowY = laneTop + laneH * 0.8f;
        press(frameX(tl, 9 * SR), lowY);
        dragTo(frameX(tl, 19 * SR), lowY, 6);
        release(frameX(tl, 19 * SR), lowY);
        assertCall("repeat1:2");
    }

    @Test public void ashortPullOnTheRepeatHandleIsAlreadyOneCopy() {
        // A region is often wider than the screen, so asking for a full region
        // length of drag would put the first copy out of reach.
        panel.layout(1080, 2130, 3f);
        rig.s.state.tracks[1].splits = new long[] {4 * SR, 10 * SR};
        rig.e.locate(4 * SR);
        Timeline tl = (Timeline) find(Timeline.class, 0);
        float laneH = (tl.h - 20 * panel.u) / 4;
        float laneTop = tl.y + 20 * panel.u + laneH;
        float mid = laneY(tl, 1);
        press(frameX(tl, 6 * SR), mid);
        release(frameX(tl, 6 * SR), mid);
        calls.clear();

        float lowY = laneTop + laneH * 0.8f;
        float at = frameX(tl, 10 * SR);
        press(at, lowY);
        dragTo(at + 70, lowY, 6);
        release(at + 70, lowY);
        assertCall("repeat1:1");
    }

    @Test public void draggingAFadeHandleUpAndDownBendsIt() {
        panel.layout(1080, 2130, 3f);
        rig.s.state.tracks[1].splits = new long[] {4 * SR, 9 * SR};
        rig.e.locate(4 * SR);
        Timeline tl = (Timeline) find(Timeline.class, 0);
        float laneH = (tl.h - 20 * panel.u) / 4;
        float laneTop = tl.y + 20 * panel.u + laneH;
        float topY = laneTop + laneH * 0.2f;
        press(frameX(tl, 6 * SR), laneY(tl, 1));
        release(frameX(tl, 6 * SR), laneY(tl, 1));
        calls.clear();

        // Sideways still sets the length; upwards bends the curve.
        press(frameX(tl, 4 * SR), topY);
        dragTo(frameX(tl, 5 * SR), topY - 34 * panel.u, 6);
        release(frameX(tl, 5 * SR), topY - 34 * panel.u);
        assertCall("fade1:" + SR + ":0");
        String shape = null;
        for (String c : calls) if (c.startsWith("shape1:")) shape = c;
        assertEquals("shape1:100:0", shape);
    }

    @Test public void theEdgesShortenAndLengthenARegion() {
        panel.layout(1080, 2130, 3f);
        rig.s.state.tracks[1].splits = new long[] {4 * SR, 9 * SR};
        rig.e.locate(4 * SR);
        Timeline tl = (Timeline) find(Timeline.class, 0);
        float mid = laneY(tl, 1);
        press(frameX(tl, 6 * SR), mid);
        release(frameX(tl, 6 * SR), mid);
        calls.clear();

        // The right edge, dragged in.
        press(frameX(tl, 9 * SR), mid);
        dragTo(frameX(tl, 7 * SR), mid, 6);
        release(frameX(tl, 7 * SR), mid);
        assertCall("trim1:" + 4 * SR + ":" + 7 * SR);
        calls.clear();

        // The left edge, dragged out.
        press(frameX(tl, 4 * SR), mid);
        dragTo(frameX(tl, 2 * SR), mid, 6);
        release(frameX(tl, 2 * SR), mid);
        assertCall("trim1:" + 2 * SR + ":" + 9 * SR);
    }

    @Test public void handlesBelongToThePickedRegionOnly() {
        panel.layout(1080, 2130, 3f);
        rig.s.state.tracks[1].splits = new long[] {4 * SR, 9 * SR};
        rig.e.locate(4 * SR);
        Timeline tl = (Timeline) find(Timeline.class, 0);
        float mid = laneY(tl, 1);
        // Nothing picked out yet, so an edge drag scrubs the tape as it always did.
        double before = rig.e.position();
        press(frameX(tl, 9 * SR), mid);
        dragTo(frameX(tl, 9 * SR) - 200, mid, 6);
        release(frameX(tl, 9 * SR) - 200, mid);
        assertTrue("it scrubbed instead: " + calls, calls.isEmpty());
        assertTrue(rig.e.position() > before);
    }

    @Test public void aLongPressOnTheStripHeadOpensTheTrackMenu() {
        panel.layout(1080, 2130, 3f);
        Widget head = null;
        for (Widget w : panel.widgets) {
            if (w.getClass().getSimpleName().equals("StripHead")) { head = w; break; }
        }
        assertTrue(head != null);
        panel.pointerDown(0, head.x + head.w / 2, head.y + head.h / 2);
        for (int i = 0; i < 40; i++) panel.frame(0.02f);
        panel.pointerUp(0, head.x + head.w / 2, head.y + head.h / 2, false);
        assertTrue(calls.contains("track0"));
        // And it opens only once, not again on release.
        int n = 0;
        for (String c : calls) if (c.equals("track0")) n++;
        assertEquals(1, n);
    }

    @Test public void theKeyboardDrivesTheTransportAndTheGrid() {
        panel.layout(1080, 2130, 3f);
        SessionState st = rig.s.state;
        st.bpm = 120;                       // a quarter note is half a second
        st.snap = true; st.grid = 2;        // and the grid is set to quarter notes

        assertTrue(panel.key(Keys.SPACE, 0));
        assertEquals(Engine.PLAYING, rig.e.state());
        panel.key(Keys.SPACE, 0);
        assertEquals(Engine.STOPPED, rig.e.state());

        rig.e.locate(5 * SR);
        panel.key(Keys.HOME, 0);
        assertEquals(0, rig.e.position(), 0);

        // One grid step at a time, then a whole bar at a time.
        panel.key(Keys.RIGHT, 0);
        assertEquals("a quarter note on", SR / 2, rig.e.position(), 1);
        panel.key(Keys.RIGHT, Keys.SHIFT);
        assertEquals("the next bar", 2 * SR, rig.e.position(), 1);
        panel.key(Keys.LEFT, 0);
        assertEquals("a quarter note back", 1.5 * SR, rig.e.position(), 1);

        // The marks and the loop.
        rig.e.locate(2 * SR);
        panel.key(Keys.BRACKET_L, 0);
        assertEquals(2 * SR, st.markA, 1);
        rig.e.locate(6 * SR);
        panel.key(Keys.BRACKET_R, 0);
        assertEquals(6 * SR, st.markB, 1);
        panel.key(Keys.L, 0);
        assertTrue("the loop is on between the marks", st.loop);

        // The grid, snapping and ripple edit.
        panel.key(Keys.G, 0);
        assertFalse(st.snap);
        int before = st.grid;
        panel.key(Keys.G, Keys.SHIFT);
        assertNotEquals(before, st.grid);
        panel.key(Keys.F, 0);
        assertTrue(st.ripple);
        assertTrue(calls.contains("toast:ripple_on"));

        // Zoom out and back in again.
        double z = st.zoom;
        panel.key(Keys.MINUS, 0);
        assertTrue("it zoomed out", st.zoom > z);
        panel.key(Keys.PLUS, 0);
        assertEquals(z, st.zoom, z * 0.01);

        assertTrue(panel.key(Keys.SLASH, 0));
        assertTrue(calls.contains("actions"));
        assertFalse("a key the panel has no use for is left alone", panel.key(Keys.J, 0));
    }

    @Test public void theKeyboardWorksOnTheRegionThatIsPickedOut() {
        panel.layout(1080, 2130, 3f);
        rig.s.state.tracks[1].splits = new long[] {4 * SR, 9 * SR};
        rig.e.locate(4 * SR);
        Timeline tl = (Timeline) find(Timeline.class, 0);
        float py = laneY(tl, 1);
        press(frameX(tl, 6 * SR), py);
        release(frameX(tl, 6 * SR), py);
        assertEquals(1, panel.selTrack);
        calls.clear();

        panel.key(Keys.DEL, 0);
        assertCall("del1:" + 4 * SR + ":" + 9 * SR);
        calls.clear();
        panel.key(Keys.C, Keys.CTRL);
        assertCall("copy1:" + 4 * SR + ":" + 9 * SR);
        calls.clear();
        panel.key(Keys.X, Keys.CTRL);
        assertCall("cut1:" + 4 * SR + ":" + 9 * SR);
        calls.clear();
        panel.key(Keys.D, Keys.CTRL);
        assertCall("dup1:" + 4 * SR + ":" + 9 * SR);
        calls.clear();
        panel.key(Keys.ENTER, Keys.CTRL);
        assertCall("region1@" + 4 * SR);
        calls.clear();

        rig.e.locate(6 * SR);
        panel.key(Keys.S, 0);
        assertCall("split1:" + 6 * SR);
        calls.clear();
        panel.key(Keys.V, Keys.CTRL);
        assertCall("paste1:" + 6 * SR);
        calls.clear();

        // Mute and solo follow the track that is picked out.
        panel.key(Keys.M, 0);
        assertTrue(rig.s.state.tracks[1].mute);
        panel.key(Keys.M, Keys.SHIFT);
        assertTrue(rig.s.state.tracks[1].solo);

        // A number key picks a track; with control it arms it.
        panel.key(Keys.N1, 0);
        assertEquals("the first track, all of it", 0, panel.selTrack);
        assertEquals(0, panel.selFrom);
        panel.key(Keys.N4, 0);
        assertEquals("an empty track has no region to pick", -1, panel.selTrack);
        calls.clear();
        panel.key(Keys.N3, Keys.CTRL);
        assertTrue(calls.contains("arm2"));

        // With nothing picked out, the region keys say so rather than acting.
        panel.clearSelection();
        calls.clear();
        panel.key(Keys.DEL, 0);
        assertTrue(calls.contains("toast:pick_a_region"));
    }

    @Test public void theWheelSlidesTheTapeAndZoomsWithControl() {
        panel.layout(1080, 2130, 3f);
        Timeline tl = (Timeline) find(Timeline.class, 0);
        rig.e.locate(10 * SR);
        float px = tl.x + tl.w / 2, py = laneY(tl, 0);

        double pos = rig.e.position();
        assertTrue(panel.wheel(px, py, 1f, false));
        assertTrue("it slid back", rig.e.position() < pos - SR * 0.01);
        panel.wheel(px, py, -1f, false);
        assertEquals("and forward again", pos, rig.e.position(), 2);

        double z = rig.s.state.zoom;
        double under = frameUnder(tl, px);
        panel.wheel(px, py, 1f, true);
        assertTrue("it zoomed in", rig.s.state.zoom < z);
        assertEquals("what was under the pointer stayed there", under, frameUnder(tl, px), SR * 0.02);

        assertFalse("the wheel over the strips is not ours", panel.wheel(px, panel.height - 10, 1f, false));
    }

    /** The frame the tape shows at screen position {@code px}. */
    private double frameUnder(Timeline tl, float px) {
        return rig.e.position() + (px - (tl.x + tl.w * 0.34f)) * rig.s.state.zoom / panel.u;
    }

    @Test public void theOtherMouseButtonOpensTheRegionMenu() {
        panel.layout(1080, 2130, 3f);
        rig.s.state.tracks[1].splits = new long[] {4 * SR, 9 * SR};
        rig.e.locate(4 * SR);
        Timeline tl = (Timeline) find(Timeline.class, 0);
        assertTrue(panel.secondaryClick(frameX(tl, 6 * SR), laneY(tl, 1)));
        assertCall("region1@" + 6 * SR);
        assertEquals(1, panel.selTrack);
    }

    @Test public void aDeskGetsItsToolbarAndAStatusLine() {
        panel.desk = true;
        panel.layout(1920, 1080, 1f);
        assertTrue("side by side, not rows", panel.wide);
        assertFalse(panel.rows);

        rig.s.state.tracks[1].splits = new long[] {4 * SR, 9 * SR};
        panel.select(1, 4 * SR, 9 * SR);
        rig.s.state.markA = 0; rig.s.state.markB = 8 * SR;
        TestGfx g = render("desk");
        String t = g.texts.toString();
        assertTrue("the grid is on the status line", t.contains("SNAP 1/4"));
        assertTrue("so is the picked region", t.contains("Bass"));
        assertTrue("and the A–B span", t.contains("A–B"));

        tap(button("SNAP"));
        assertFalse(rig.s.state.snap);
        tap(button("RIPPLE"));
        assertTrue(rig.s.state.ripple);
        tap(button(Strings.get("actions_label")));
        assertTrue(calls.contains("actions"));
    }

    @Test public void metronomeControls() {
        panel.layout(1080, 2130, 3f);
        SessionState st = rig.s.state;
        tap(button("MASTER"));
        tap(button("+"));
        assertEquals(121.0, st.bpm, 0);
        tap(button("−"));
        tap(button("−"));
        assertEquals(119.0, st.bpm, 0);
        // Four taps half a second apart are 120 BPM.
        Btn tapBtn = button("TAP");
        for (int i = 0; i < 4; i++) {
            panel.pointerDown(0, tapBtn.x + 5, tapBtn.y + 5);
            panel.pointerUp(0, tapBtn.x + 5, tapBtn.y + 5, false);
            panel.frame(0.5f);
        }
        assertEquals(120.0, st.bpm, 0.5);
        tap(button("4/4"));
        assertEquals(3, st.beats);
        int c0 = st.countIn;
        tap(button("COUNT-IN OFF"));
        assertEquals((c0 + 1) % 4, st.countIn);
        tap(button("SYNC"));
        assertTrue(st.echoSync);
        tap(button("LAYER"));
        assertTrue(st.layer);
        tap(button("MONITOR"));
        assertTrue(st.monitor);
        assertTrue("warns that monitoring needs headphones", calls.contains("toast:monitor_needs_phones"));
    }
}
