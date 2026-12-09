package com.alonmeller.slil.ui;

import com.alonmeller.slil.core.Const;
import com.alonmeller.slil.core.engine.Engine;
import com.alonmeller.slil.core.model.Laws;
import com.alonmeller.slil.core.model.Session;
import com.alonmeller.slil.core.model.SessionState;
import com.alonmeller.slil.core.model.TrackState;

import java.util.Locale;

/**
 * The whole front panel: top bar, tape window, the four channel strips, the
 * master page, and the transport. It talks to the engine directly and asks
 * the {@link Host} for everything that needs the phone (menus, permissions).
 */
public final class Panel extends Ui {
    /** What the panel needs from the app around it. */
    public interface Host {
        /** The user tapped a track's record-arm button. */
        void toggleArm(int track);
        void undo();
        void redo();
        void openMenu();
        void openTrackMenu(int track);
        void openSessions();
        void openHelp();
        void openInputMenu();
        void editTempo();
        /** Open the editing menu for the stretch between the marks; -1 means every track. */
        void openEdit(int track);
        /** Open the menu for the region of {@code track} at {@code frame}. */
        void openRegion(int track, long frame);
        /** A fade handle was dragged: shape the region's start and end. */
        void regionFade(int track, long from, long to, long inLen, long outLen, int inShape, int outShape);
        /** An edge was dragged: the region now runs from {@code newFrom} to {@code newTo}. */
        void regionTrim(int track, long from, long to, long newFrom, long newTo);
        /** The region was dragged somewhere else on its own track. */
        void regionMove(int track, long from, long to, long newStart);
        /** The repeat handle was dragged: lay this many copies after it. */
        void regionRepeat(int track, long from, long to, int copies);
        /** Take a region out. With ripple on, what follows moves up to fill the gap. */
        void regionDelete(int track, long from, long to);
        void regionCopy(int track, long from, long to, boolean andDelete);
        /** Lay the copied region down. With ripple on, it pushes what follows along. */
        void regionPaste(int track, long at);
        void regionDuplicate(int track, long from, long to);
        void regionSplit(int track, long frame);
        /** Everything the app can do, with its shortcut, in a list that can be searched. */
        void openActionList();
        /** Shows a short message; {@code key} is a {@link Strings} key. */
        void toast(String key);
        void haptic();
    }

    public final Engine engine;
    public final Host host;
    /** Which page the body shows on a phone: 0 = tracks, 1 = master. */
    public int tab;
    /** Strips and the master page side by side (a tablet). */
    public boolean wide;
    /** Tracks as rows across the screen, for a screen with more width than height. */
    public boolean rows;
    /** A desk: a big screen with a pointer and a keyboard, such as a phone in DeX. */
    public boolean desk;
    /** Name of the input in use, shown on the master page. */
    public String inputName = "MIC";
    public boolean canUndo, canRedo;
    /** True while a long operation (merge, export, undo) has the tape. */
    public boolean busy;
    /** The region the finger last landed on: its track, or -1 for none. */
    public int selTrack = -1;
    public long selFrom, selTo;

    /** Everything the panel can be asked to do, by key, by button or from the list. */
    private final java.util.List<Command> commands = new java.util.ArrayList<>();

    private final double[] taps = new double[5];
    private int tapCount;
    private int windDir;
    private double windSince;
    private float lastW, lastH, lastDensity;

    public Panel(Engine engine, Host host) {
        this.engine = engine;
        this.host = host;
    }

    public Session session() { return engine.session(); }

    public java.util.List<Command> commands() {
        if (commands.isEmpty()) buildCommands();
        return commands;
    }

    /** A key was pressed. Returns true when the panel used it. */
    public boolean key(int key, int mods) {
        for (Command c : commands()) {
            if (c.matches(key, mods)) {
                if (!c.usable()) {
                    if (c.note != null) host.toast(c.note);
                    return true;
                }
                c.run.run();
                invalidate();
                return true;
            }
        }
        return false;
    }

    /**
     * The wheel turned over the panel. With the control key it zooms, otherwise
     * it slides the tape along.
     */
    public boolean wheel(float px, float py, float amount, boolean ctrl) {
        for (int i = widgets.size() - 1; i >= 0; i--) {
            Widget w = widgets.get(i);
            if (w.visible && w instanceof Timeline && w.contains(px, py)) {
                ((Timeline) w).wheel(this, px, amount, ctrl);
                return true;
            }
        }
        return false;
    }

    /** The other mouse button was pressed: open whatever belongs to that spot. */
    public boolean secondaryClick(float px, float py) {
        for (int i = widgets.size() - 1; i >= 0; i--) {
            Widget w = widgets.get(i);
            if (!w.visible || !w.contains(px, py)) continue;
            if (w instanceof Timeline) { ((Timeline) w).openMenuAt(this, px, py); return true; }
            return false;
        }
        return false;
    }

    private void buildCommands() {
        commands.clear();
        add("cmd_play", Keys.SPACE, 0, () -> { if (engine.isRolling()) engine.stop(); else engine.play(); });
        add("cmd_record", Keys.R, 0, engine::record);
        add("cmd_stop", Keys.ENTER, 0, engine::stop);
        add("cmd_start", Keys.HOME, 0, () -> engine.locate(0));
        add("cmd_end", Keys.END, 0, () -> engine.locate(session().songFrames()));
        add("cmd_back", Keys.LEFT, 0, () -> nudge(-1));
        add("cmd_forward", Keys.RIGHT, 0, () -> nudge(1));
        add("cmd_back_bar", Keys.LEFT, Keys.SHIFT, () -> nudgeBars(-1));
        add("cmd_forward_bar", Keys.RIGHT, Keys.SHIFT, () -> nudgeBars(1));
        add("cmd_mark_a", Keys.BRACKET_L, 0, () -> setMark(true));
        add("cmd_mark_b", Keys.BRACKET_R, 0, () -> setMark(false));
        add("cmd_loop", Keys.L, 0, this::toggleLoop, null, () -> st().loop && st().marksValid());
        add("cmd_click", Keys.C, 0, () -> { st().click = !st().click; changed(); }, null, () -> st().click);
        add("cmd_snap", Keys.G, 0, () -> { st().snap = !st().snap; changed(); }, null, () -> st().snap);
        add("cmd_grid", Keys.G, Keys.SHIFT, () -> {
            st().grid = (st().grid + 1) % SessionState.GRID.length;
            changed();
        });
        add("cmd_ripple", Keys.F, 0, () -> {
            st().ripple = !st().ripple;
            host.toast(st().ripple ? "ripple_on" : "ripple_off");
            changed();
        }, null, () -> st().ripple);
        add("cmd_undo", Keys.Z, Keys.CTRL, host::undo, () -> canUndo && !engine.isRolling(), null);
        add("cmd_redo", Keys.Z, Keys.CTRL | Keys.SHIFT, host::redo, () -> canRedo && !engine.isRolling(), null);
        add("cmd_split", Keys.S, 0, () -> {
            if (selTrack < 0) { host.toast("pick_a_region"); return; }
            host.regionSplit(selTrack, (long) Math.max(0, engine.position()));
        }, () -> selTrack >= 0, null).note("pick_a_region");
        add("cmd_delete", Keys.DEL, 0, () -> withRegion(r -> host.regionDelete(selTrack, r[0], r[1])), this::hasRegion, null).note("pick_a_region");
        add("cmd_cut", Keys.X, Keys.CTRL, () -> withRegion(r -> host.regionCopy(selTrack, r[0], r[1], true)), this::hasRegion, null).note("pick_a_region");
        add("cmd_copy", Keys.C, Keys.CTRL, () -> withRegion(r -> host.regionCopy(selTrack, r[0], r[1], false)), this::hasRegion, null).note("pick_a_region");
        add("cmd_paste", Keys.V, Keys.CTRL, () -> {
            int t = selTrack >= 0 ? selTrack : 0;
            host.regionPaste(t, (long) Math.max(0, engine.position()));
        });
        add("cmd_duplicate", Keys.D, Keys.CTRL, () -> withRegion(r -> host.regionDuplicate(selTrack, r[0], r[1])), this::hasRegion, null).note("pick_a_region");
        add("cmd_region_menu", Keys.ENTER, Keys.CTRL, () -> withRegion(r -> host.openRegion(selTrack, r[0])), this::hasRegion, null).note("pick_a_region");
        add("cmd_zoom_in", Keys.PLUS, 0, () -> zoomBy(0.6f));
        add("cmd_zoom_out", Keys.MINUS, 0, () -> zoomBy(1 / 0.6f));
        add("cmd_zoom_fit", Keys.N0, 0, this::zoomFit);
        for (int i = 0; i < Const.TRACKS; i++) {
            final int t = i;
            add("cmd_track_" + (i + 1), Keys.N1 + i, 0, () -> pickTrack(t));
            add("cmd_arm_" + (i + 1), Keys.N1 + i, Keys.CTRL, () -> host.toggleArm(t));
        }
        add("cmd_mute", Keys.M, 0, () -> {
            if (selTrack < 0) { host.toast("pick_a_region"); return; }
            ts(selTrack).mute = !ts(selTrack).mute;
            changed();
        }, () -> selTrack >= 0, null).note("pick_a_region");
        add("cmd_solo", Keys.M, Keys.SHIFT, () -> {
            if (selTrack < 0) { host.toast("pick_a_region"); return; }
            ts(selTrack).solo = !ts(selTrack).solo;
            changed();
        }, () -> selTrack >= 0, null).note("pick_a_region");
        add("cmd_track_menu", Keys.T, 0, () -> host.openTrackMenu(Math.max(0, selTrack)));
        add("cmd_actions", Keys.SLASH, 0, host::openActionList);
        add("cmd_help", Keys.SLASH, Keys.SHIFT, host::openHelp);
        add("cmd_menu", Keys.M, Keys.CTRL, host::openMenu);
    }

    private Command add(String id, int key, int mods, Runnable run) { return add(id, key, mods, run, null, null); }

    private Command add(String id, int key, int mods, Runnable run, Btn.Bool enabled, Btn.Bool lit) {
        Command c = new Command(id, key, mods, run, enabled, lit);
        commands.add(c);
        return c;
    }

    private interface WithRegion { void run(long[] region); }

    private boolean hasRegion() { return selTrack >= 0 && selTo > selFrom; }

    private void withRegion(WithRegion r) {
        if (!hasRegion()) { host.toast("pick_a_region"); return; }
        r.run(new long[] {selFrom, selTo});
    }

    /** Picks a track and the region of it under the playback head. */
    private void pickTrack(int t) {
        Session s = session();
        long len = s.tracks[t].frames();
        if (len == 0) { clearSelection(); return; }
        long[] r = com.alonmeller.slil.core.model.Regions.at(
                st().tracks[t].splits, len, (long) Math.max(0, engine.position()));
        if (r != null) select(t, r[0], r[1]);
    }

    private void nudge(int dir) {
        SessionState s = st();
        double step = s.snap ? s.gridFrames() : Const.SR / 2.0;
        engine.locate((long) Math.max(0, Math.rint(engine.position() / step) * step + dir * step));
    }

    private void nudgeBars(int dir) {
        double bar = st().barFrames();
        engine.locate((long) Math.max(0, Math.rint(engine.position() / bar) * bar + dir * bar));
    }

    private void zoomBy(float k) {
        st().zoom = Math.max(Timeline.ZOOM_MIN, Math.min(Timeline.ZOOM_MAX, st().zoom * k));
        changed();
    }

    private void zoomFit() {
        long song = Math.max(session().songFrames(), 10L * Const.SR);
        st().zoom = Math.max(Timeline.ZOOM_MIN, Math.min(Timeline.ZOOM_MAX, song / (width / u * 0.55)));
        changed();
    }
    public SessionState st() { return engine.session().state; }

    /** Remembers which region was last touched, so it can be shown picked out. */
    public void select(int track, long from, long to) {
        selTrack = track; selFrom = from; selTo = to;
        invalidate();
    }

    public void clearSelection() {
        if (selTrack >= 0) { selTrack = -1; invalidate(); }
    }

    /** Keeps the shown region in step with a track whose audio has just changed. */
    public void refreshSelection() {
        if (selTrack < 0) return;
        Session s = engine.session();
        if (s == null || selTrack >= Const.TRACKS || s.tracks[selTrack].frames() == 0) { clearSelection(); return; }
        long[] r = com.alonmeller.slil.core.model.Regions.at(
                s.state.tracks[selTrack].splits, s.tracks[selTrack].frames(), selFrom);
        if (r == null) { clearSelection(); return; }
        selFrom = r[0]; selTo = r[1];
        invalidate();
    }

    /** Call after any change to the session's settings: it will be saved, and the panel redrawn. */
    public void changed() {
        Session s = engine.session();
        if (s != null) s.markDirty();
        invalidate();
    }

    /** True when the panel should be redrawn every frame. */
    public boolean animating() {
        return engine.isRolling() || anyPointerDown() || busy || meterBusy || engine.isCalibrating();
    }

    private boolean meterBusy;

    @Override public void frame(float dt) {
        super.frame(dt);
        canUndo = engine.undoStack().canUndo();
        canRedo = engine.undoStack().canRedo();
        if (windDir != 0) {
            // Winding starts gently and speeds up the longer the button is held.
            double held = time - windSince;
            if (held > 0.3) {
                double rate = Math.min(60, 6 + (held - 0.3) * 18);
                long to = (long) (engine.position() + windDir * rate * dt * Const.SR);
                engine.locate(Math.max(0, to));
            }
        }
        meterBusy = false;
        for (TrackState t : st().tracks) meterBusy |= t.arm;
    }

    // ---------------------------------------------------------------- layout

    public void layout(float wPx, float hPx, float density) {
        if (wPx == lastW && hPx == lastH && density == lastDensity && !widgets.isEmpty()) return;
        lastW = wPx; lastH = hPx; lastDensity = density;
        relayout();
    }

    /** Rebuilds all widgets for the current size. */
    public void relayout() {
        commands.clear();
        float wPx = lastW, hPx = lastH, density = lastDensity;
        if (wPx <= 0 || hPx <= 0) return;
        width = wPx; height = hPx;
        float wDp = wPx / density, hDp = hPx / density;
        // A screen on its side has width to spare and little height, so the
        // tracks lie down as rows instead of standing as strips.
        rows = !desk && hDp < 500 && wDp >= 560;
        wide = desk || (!rows && wDp >= 600);
        float refW = desk ? 1180 : (rows ? 760 : (wide ? 720 : 360));
        float refH = desk ? 760 : (rows ? 400 : 560);
        float scale = Math.max(0.5f, Math.min(desk ? 1.5f : 1.6f, Math.min(wDp / refW, hDp / refH)));
        u = density * scale;
        clear();
        build(wPx / u, hPx / u);
        invalidate();
    }

    private void build(float W, float H) {
        final Theme th = theme;
        float cw = Math.min(W, desk ? 1240 : (rows ? 1040 : (wide ? 900 : 440)));   // content width
        float ox = (W - cw) / 2;                                            // left edge of the content
        float pad = 8;
        float barH = rows ? 38 : 46;
        float toolH = desk ? 34 : 0;

        // ---- top bar
        Btn menu = new Btn(null, Btn.MENU);
        menu.flat = true;
        menu.onTap = host::openMenu;
        place(menu, ox + 4, (barH - 36) / 2, 40, 36);
        Btn help = new Btn("?", Btn.NONE);
        help.flat = true; help.textSize = 15;
        help.onTap = host::openHelp;
        place(help, ox + cw - 42, (barH - 36) / 2, 38, 36);
        float nameRight = ox + cw - 46;
        if (!wide) {
            Btn mix = new Btn("TRACKS", Btn.NONE), mas = new Btn("MASTER", Btn.NONE);
            mix.textSize = 9; mas.textSize = 9;
            mix.litColor = th.ink; mas.litColor = th.ink;
            mix.lit = () -> tab == 0; mas.lit = () -> tab == 1;
            mix.onTap = () -> { tab = 0; applyTab(); };
            mas.onTap = () -> { tab = 1; applyTab(); };
            place(mix, ox + cw - 160, (barH - 28) / 2, 56, 28);
            place(mas, ox + cw - 102, (barH - 28) / 2, 56, 28);
            nameRight = ox + cw - 164;
        }
        add(placed(new NameBar(), ox + 46, (barH - 36) / 2, nameRight - (ox + 46), 36));

        // ---- the row of switches a big screen has room for
        if (desk) buildToolbar(ox + pad, barH, cw - 2 * pad, toolH - 4);

        // ---- tape window
        float counterH = rows ? 34 : 40;
        float screenH = desk ? Math.max(200, Math.min(430, H * 0.34f))
                : (rows ? Math.max(104, Math.min(150, H * 0.30f)) : Math.max(150, Math.min(240, H * 0.27f)));
        float sy = barH + toolH;
        add(placed(new ScreenBack(), ox + pad, sy, cw - 2 * pad, screenH));
        add(placed(new Counter(counterH), ox + pad, sy, cw - 2 * pad, counterH));
        add(placed(new Timeline(this), ox + pad + 4, sy + counterH, cw - 2 * pad - 8, screenH - counterH - 6));

        // ---- transport and the mode buttons, from the bottom up.
        // On a desk the status line sits under them, so it is set aside first.
        float statusH = desk ? 22 : 0;
        float bottom = H - statusH;
        float by;
        if (rows) {
            // One row across the bottom: the mode buttons on the left, transport on the right.
            float h = Math.max(42, Math.min(52, H * 0.13f));
            float y = bottom - 6 - h;
            float split = cw * 0.52f;
            buildModeBar(ox + pad, y, split - pad, h);
            buildTransport(ox + split + 4, y, cw - split - pad - 4, h);
            by = y - 6;
        } else {
            float trH = 58, moH = 40;
            float trY = bottom - 8 - trH, moY = trY - 6 - moH;
            buildTransport(ox + pad, trY, cw - 2 * pad, trH);
            buildModeBar(ox + pad, moY, cw - 2 * pad, moH);
            by = moY - 6;
        }

        if (desk) add(placed(new StatusBar(), ox + pad, H - 21, cw - 2 * pad, 20));

        // ---- body
        float top = sy + screenH + 6, bh = by - top;
        if (rows) {
            buildRows(ox, top, cw, bh);
            buildMaster(ox, top, cw, bh, true);
            applyTab();
        } else if (wide) {
            float stripsW = Math.min(desk ? 430 : 400, cw * (desk ? 0.4f : 0.5f));
            buildStrips(ox, top, stripsW, bh);
            buildMaster(ox + stripsW, top, cw - stripsW, bh, false);
        } else {
            buildStrips(ox, top, cw, bh);
            buildMaster(ox, top, cw, bh, false);
            applyTab();
        }
    }

    /** The switches a desk has room to keep in sight. */
    private void buildToolbar(float x, float y, float w, float h) {
        final Theme th = theme;
        Btn snap = new Btn(Strings.get("snap_label"), Btn.NONE);
        snap.textSize = 9; snap.litColor = th.blue;
        snap.lit = () -> st().snap;
        snap.onTap = () -> { st().snap = !st().snap; changed(); };
        Btn grid = new Btn(st().gridName(), Btn.NONE) {
            @Override public void draw(Gfx g, Ui ui) { text = st().gridName(); super.draw(g, ui); }
        };
        grid.textSize = 10;
        grid.enabled = () -> st().snap;
        grid.onTap = () -> { st().grid = (st().grid + 1) % SessionState.GRID.length; changed(); };
        Btn ripple = new Btn(Strings.get("ripple_label"), Btn.NONE);
        ripple.textSize = 9; ripple.litColor = th.amber;
        ripple.lit = () -> st().ripple;
        ripple.onTap = () -> {
            st().ripple = !st().ripple;
            host.toast(st().ripple ? "ripple_on" : "ripple_off");
            changed();
        };
        Btn out = new Btn("\u2212", Btn.NONE), in = new Btn("+", Btn.NONE), fit = new Btn("\u2039\u203A", Btn.NONE);
        out.textSize = 14; in.textSize = 14; fit.textSize = 12;
        out.onTap = () -> zoomBy(1 / 0.6f);
        in.onTap = () -> zoomBy(0.6f);
        fit.onTap = this::zoomFit;
        Btn actions = new Btn(Strings.get("actions_label"), Btn.NONE);
        actions.textSize = 9;
        actions.onTap = host::openActionList;
        Widget[] ws = {snap, grid, ripple, out, in, fit, actions};
        float[] wt = {1.1f, 0.8f, 1.2f, 0.6f, 0.6f, 0.7f, 1.2f};
        float total = 0;
        for (float v : wt) total += v;
        float avail = Math.min(w, 420) - 5 * (ws.length - 1), at = x;
        for (int i = 0; i < ws.length; i++) {
            float ww = avail * wt[i] / total;
            place(ws[i], at, y, ww, h);
            at += ww + 5;
        }
    }

    private final java.util.ArrayList<Widget> stripWidgets = new java.util.ArrayList<>(), masterWidgets = new java.util.ArrayList<>();
    private java.util.ArrayList<Widget> group;

    private <T extends Widget> T placed(T w, float x, float y, float ww, float hh) {
        w.bounds(x * u, y * u, ww * u, hh * u);
        if (group != null) group.add(w);
        return w;
    }

    private void place(Widget w, float x, float y, float ww, float hh) { add(placed(w, x, y, ww, hh)); }

    private void applyTab() {
        if (wide) return;
        for (Widget w : stripWidgets) w.visible = tab == 0;
        for (Widget w : masterWidgets) w.visible = tab == 1;
        invalidate();
    }

    @Override public void clear() {
        super.clear();
        stripWidgets.clear();
        masterWidgets.clear();
        group = null;
    }

    // ---------------------------------------------------------------- strips

    private void buildStrips(float x0, float y0, float w, float h) {
        group = stripWidgets;
        final Theme th = theme;
        float sw = w / Const.TRACKS;
        float headH = 26, msH = 28, armH = 36, gap = 4;
        float mainH = h - headH - msH - armH - 3 * gap;
        for (int i = 0; i < Const.TRACKS; i++) {
            final int t = i;
            float sx = x0 + t * sw;
            if (t > 0) add(placed(new Rule(), sx, y0 + 2, 0, h - 4));
            add(placed(new StripHead(t), sx + 3, y0, sw - 6, headH));

            float my = y0 + headH + gap;
            Fader f = new Fader(th.track[t], () -> ts(t).level, v -> ts(t).level = v, () -> engine.takeTrackMeter(t));
            f.onChange = this::changed;
            place(f, sx + 2, my, sw * 0.44f, mainH);

            float kx = sx + sw * 0.46f, kw = sw * 0.54f - 3, kh = mainH / 5;
            Knob[] ks = stripKnobs(t);
            for (int k = 0; k < ks.length; k++) place(ks[k], kx, my + k * kh, kw, kh);

            float by = my + mainH + gap, bw = (sw - 6 - 4) / 2;
            Btn mute = new Btn("M", Btn.NONE), solo = new Btn("S", Btn.NONE);
            mute.litColor = th.amber; solo.litColor = th.green;
            mute.lit = () -> ts(t).mute; solo.lit = () -> ts(t).solo;
            mute.onTap = () -> { ts(t).mute = !ts(t).mute; changed(); };
            solo.onTap = () -> { ts(t).solo = !ts(t).solo; changed(); };
            place(mute, sx + 3, by, bw, msH);
            place(solo, sx + 3 + bw + 4, by, bw, msH);

            add(placed(new ArmBtn(t), sx + 3, by + msH + gap, sw - 6, armH));
        }
        group = null;
    }

    /** Each track as a row across the screen: name, record, mute, solo, fader, knobs. */
    private void buildRows(float x0, float y0, float w, float h) {
        group = stripWidgets;
        final Theme th = theme;
        float rowH = h / Const.TRACKS, gap = 3;
        float inner = rowH - gap;
        float pad = 8, rw = w - 2 * pad;
        // Shares of the row's width.
        float headW = rw * 0.165f, recW = rw * 0.115f, msW = rw * 0.052f, fadW = rw * 0.215f;
        float knobsW = rw - headW - recW - 2 * msW - fadW - 5 * 4;
        for (int i = 0; i < Const.TRACKS; i++) {
            final int t = i;
            float ry = y0 + t * rowH;
            if (t > 0) add(placed(new HRule(), x0 + pad, ry - gap / 2, rw, 0));
            float at = x0 + pad;
            add(placed(new StripHead(t), at, ry, headW, inner));
            at += headW + 4;
            add(placed(new ArmBtn(t), at, ry + 2, recW, inner - 4));
            at += recW + 4;
            Btn mute = new Btn("M", Btn.NONE), solo = new Btn("S", Btn.NONE);
            mute.litColor = th.amber; solo.litColor = th.green;
            mute.lit = () -> ts(t).mute; solo.lit = () -> ts(t).solo;
            mute.onTap = () -> { ts(t).mute = !ts(t).mute; changed(); };
            solo.onTap = () -> { ts(t).solo = !ts(t).solo; changed(); };
            place(mute, at, ry + 3, msW, inner - 6);
            at += msW + 4;
            place(solo, at, ry + 3, msW, inner - 6);
            at += msW + 4;
            Fader f = new Fader(th.track[t], () -> ts(t).level, v -> ts(t).level = v, () -> engine.takeTrackMeter(t));
            f.horizontal = true;
            f.onChange = this::changed;
            place(f, at, ry, fadW, inner);
            at += fadW + 4;
            Knob[] ks = stripKnobs(t);
            float kw = knobsW / ks.length;
            for (int k = 0; k < ks.length; k++) place(ks[k], at + k * kw, ry, kw, inner);
        }
        group = null;
    }

    /** The five knobs of a channel strip, in their usual order. */
    private Knob[] stripKnobs(final int t) {
        final Theme th = theme;
        Knob hi = new Knob("HI", th.track[t], -1, 1, 0, () -> ts(t).hi, v -> ts(t).hi = v, Panel::fmtEq);
        Knob lo = new Knob("LO", th.track[t], -1, 1, 0, () -> ts(t).lo, v -> ts(t).lo = v, Panel::fmtEq);
        Knob comp = new Knob("COMP", th.track[t], 0, 1, 0, () -> ts(t).comp, v -> ts(t).comp = v, Panel::fmtPct);
        Knob echo = new Knob("ECHO", th.track[t], 0, 1, 0, () -> ts(t).echo, v -> ts(t).echo = v, Panel::fmtPct);
        Knob pan = new Knob("PAN", th.track[t], -1, 1, 0, () -> ts(t).pan, v -> ts(t).pan = v, Panel::fmtPan);
        Knob[] ks = {hi, lo, comp, echo, pan};
        for (Knob k : ks) k.onChange = this::changed;
        return ks;
    }

    private TrackState ts(int t) { return st().tracks[t]; }

    // ---------------------------------------------------------------- master

    /**
     * The master page: echo, tape and master, metronome, input. Stacked in a
     * column, or in two columns when the screen is wider than it is tall.
     */
    private void buildMaster(float x0, float y0, float w, float h, boolean grid) {
        group = masterWidgets;
        float pad = 10, capH = 15;
        if (grid) {
            float cellW = w / 2, cellH = h / 2;
            float gap = Math.max(2, Math.min(10, cellH * 0.06f));
            float contentH = cellH - capH - 2 * gap;
            for (int i = 0; i < 4; i++) {
                float cx = x0 + (i % 2) * cellW + pad;
                float cy = y0 + (i / 2) * cellH + gap;
                float cwid = cellW - 2 * pad;
                section(i, cx, cy, cwid, capH, contentH);
            }
            if (wide) add(placed(new Rule(), x0, y0 + 2, 0, h - 4));
            add(placed(new Rule(), x0 + w / 2 - pad / 2, y0 + 4, 0, h - 8));
            group = null;
            return;
        }
        // What each block needs at the very least, then whatever is left over
        // shared out between them and the gaps.
        final float[] least = {40, 44, 58, 30};
        final float[] weight = {0.25f, 0.28f, 0.28f, 0.19f};
        float leastSum = least[0] + least[1] + least[2] + least[3];
        float gap = Math.max(2, Math.min(20, (h - leastSum - 4 * capH) / 8));
        float body = h - 4 * capH - 4 * gap;
        float extra = Math.max(0, body - leastSum);
        float x = x0 + pad, cw = w - 2 * pad, y = y0 + gap / 2;
        if (wide) add(placed(new Rule(), x0, y0 + 2, 0, h - 4));
        for (int i = 0; i < 4; i++) {
            float contentH = least[i] + extra * weight[i];
            section(i, x, y, cw, capH, contentH);
            y += capH + contentH + gap;
        }
        group = null;
    }

    private void section(int which, float x, float y, float cw, float capH, float contentH) {
        switch (which) {
            case 0: sectionEcho(x, y, cw, capH, contentH); break;
            case 1: sectionTape(x, y, cw, capH, contentH); break;
            case 2: sectionClick(x, y, cw, capH, contentH); break;
            default: sectionInput(x, y, cw, capH, contentH); break;
        }
    }

    private void sectionEcho(float x, float y0, float cw, float capH, float contentH) {
        final Theme th = theme;
        add(placed(new Caption("ECHO"), x, y0, cw, capH));
        float y = y0 + capH;
        float syncW = Math.min(58, cw * 0.17f), kw = (cw - syncW - 6) / 4;
        Knob time = new Knob("TIME", th.blue, 0, 1, 0.6f, () -> st().echoTime, v -> st().echoTime = v, this::fmtEchoTime);
        Knob rep = new Knob("REPEAT", th.blue, 0, 1, 0.35f, () -> st().echoRepeat, v -> st().echoRepeat = v, Panel::fmtPct);
        Knob spr = new Knob("SPRING", th.blue, 0, 1, 0.3f, () -> st().echoReverb, v -> st().echoReverb = v, Panel::fmtPct);
        Knob ret = new Knob("LEVEL", th.blue, 0, 1, Laws.UNITY, () -> st().echoReturn, v -> st().echoReturn = v, Panel::fmtFader);
        Knob[] ek = {time, rep, spr, ret};
        for (int k = 0; k < ek.length; k++) { ek[k].onChange = this::changed; place(ek[k], x + k * kw, y, kw, contentH); }
        Btn sync = new Btn("SYNC", Btn.NONE);
        sync.textSize = 9; sync.litColor = th.blue;
        sync.lit = () -> st().echoSync;
        sync.onTap = () -> { st().echoSync = !st().echoSync; changed(); };
        float sh = Math.min(30, contentH - 13);
        place(sync, x + cw - syncW, y + (contentH - 13 - sh) / 2, syncW, sh);
    }

    private void sectionTape(float x, float y0, float cw, float capH, float contentH) {
        final Theme th = theme;
        add(placed(new Caption("TAPE"), x, y0, cw * 0.55f, capH));
        add(placed(new Caption("MASTER"), x + cw * 0.58f, y0, cw * 0.42f, capH));
        float y = y0 + capH;
        Knob speed = new Knob("SPEED", th.rec, 0, 1, 0.5f, () -> st().speed, v -> st().speed = v, Panel::fmtSpeed);
        speed.bipolar = true; speed.showValue = true; speed.onChange = this::changed;
        place(speed, x, y, cw * 0.30f, contentH);
        Knob tape = new Knob("WEAR", th.ink, 0, 1, 0, () -> st().tape, v -> st().tape = v, Panel::fmtPct);
        tape.onChange = this::changed;
        place(tape, x + cw * 0.30f, y + contentH * 0.12f, cw * 0.24f, contentH * 0.88f);
        Knob master = new Knob("VOLUME", th.ink, 0, 1, Laws.UNITY, () -> st().master, v -> st().master = v, Panel::fmtFader);
        master.onChange = this::changed;
        place(master, x + cw * 0.58f, y + contentH * 0.12f, cw * 0.24f, contentH * 0.88f);
        add(placed(new StereoMeter(), x + cw * 0.84f, y + 2, cw * 0.16f, contentH - 6));
    }

    private void sectionClick(float x, float y0, float cw, float capH, float contentH) {
        final Theme th = theme;
        add(placed(new Caption("METRONOME"), x, y0, cw, capH));
        float y = y0 + capH;
        float rowH = Math.max(26, (contentH - 6) / 2), volW = Math.min(62, cw * 0.18f), left = cw - volW - 6;
        float bw = (left - 3 * 5) / 4.6f;
        Btn minus = new Btn("\u2212", Btn.NONE), plus = new Btn("+", Btn.NONE), tap = new Btn("TAP", Btn.NONE);
        minus.textSize = 15; plus.textSize = 15;
        minus.onTap = () -> nudgeBpm(-1); minus.onLong = () -> nudgeBpm(-10);
        plus.onTap = () -> nudgeBpm(1); plus.onLong = () -> nudgeBpm(10);
        tap.onPress = this::tapTempo;
        place(minus, x, y, bw * 0.8f, rowH);
        add(placed(new BpmBox(), x + bw * 0.8f + 5, y, bw * 1.6f, rowH));
        place(plus, x + bw * 2.4f + 10, y, bw * 0.8f, rowH);
        place(tap, x + bw * 3.2f + 15, y, bw * 1.4f, rowH);
        Btn sig = new Btn(st().beats + "/" + st().unit, Btn.NONE) {
            @Override public void draw(Gfx g, Ui ui) { text = st().beats + "/" + st().unit; super.draw(g, ui); }
        };
        sig.textSize = 11;
        sig.onTap = this::nextSignature;
        place(sig, x, y + rowH + 6, bw * 1.3f, rowH);
        Btn count = new Btn(COUNT_NAMES[Math.max(0, Math.min(3, st().countIn))], Btn.NONE) {
            @Override public void draw(Gfx g, Ui ui) { text = COUNT_NAMES[Math.max(0, Math.min(3, st().countIn))]; super.draw(g, ui); }
        };
        count.textSize = 9;
        count.onTap = () -> { st().countIn = (st().countIn + 1) % 4; changed(); };
        place(count, x + bw * 1.3f + 5, y + rowH + 6, left - bw * 1.3f - 5, rowH);
        Knob vol = new Knob("CLICK", th.blue, 0, 1, 0.7f, () -> st().clickLevel, v -> st().clickLevel = v, Panel::fmtPct);
        vol.onChange = this::changed;
        place(vol, x + cw - volW, y, volW, contentH);
    }

    private void sectionInput(float x, float y0, float cw, float capH, float contentH) {
        final Theme th = theme;
        add(placed(new Caption("INPUT"), x, y0, cw, capH));
        float y = y0 + capH;
        float gainW = Math.min(62, cw * 0.18f), rest = cw - gainW - 6;
        float ih = Math.max(26, Math.min(34, contentH - 6)), iy = y + (contentH - ih) / 2;
        Btn source = new Btn(inputName, Btn.NONE) {
            @Override public void draw(Gfx g, Ui ui) {
                text = Ui.fit(g, inputName, w - 10 * ui.u, textSize * ui.u, Gfx.BOLD);
                super.draw(g, ui);
            }
        };
        source.textSize = 9;
        source.onTap = host::openInputMenu;
        place(source, x, iy, rest * 0.46f, ih);
        Btn mon = new Btn("MONITOR", Btn.NONE);
        mon.textSize = 9; mon.litColor = th.green;
        mon.lit = () -> st().monitor;
        mon.onTap = () -> {
            st().monitor = !st().monitor;
            if (st().monitor && !engine.monitorAllowed()) host.toast("monitor_needs_phones");
            changed();
        };
        place(mon, x + rest * 0.46f + 5, iy, rest * 0.30f - 5, ih);
        Btn layer = new Btn("LAYER", Btn.NONE);
        layer.textSize = 9; layer.litColor = th.amber;
        layer.lit = () -> st().layer;
        layer.enabled = () -> !engine.isRecording();
        layer.onTap = () -> {
            st().layer = !st().layer;
            host.toast(st().layer ? "layer_on" : "layer_off");
            changed();
        };
        place(layer, x + rest * 0.76f + 5, iy, rest * 0.24f - 5, ih);
        Knob gain = new Knob("GAIN", th.green, 0, 1, 1f / 3f, () -> st().inputGain, v -> st().inputGain = v, Panel::fmtInput);
        gain.onChange = this::changed;
        place(gain, x + cw - gainW, y, gainW, contentH);
    }

    private static final String[] COUNT_NAMES = {"COUNT-IN OFF", "COUNT-IN 1 BAR", "COUNT-IN 2 BARS", "RUN-UP"};
    private static final int[][] SIGNATURES = {{4, 4}, {3, 4}, {2, 4}, {6, 8}, {5, 4}, {7, 8}, {12, 8}};

    private void nextSignature() {
        SessionState s = st();
        int at = 0;
        for (int i = 0; i < SIGNATURES.length; i++) if (SIGNATURES[i][0] == s.beats && SIGNATURES[i][1] == s.unit) at = i;
        int[] n = SIGNATURES[(at + 1) % SIGNATURES.length];
        s.beats = n[0]; s.unit = n[1];
        changed();
    }

    private void nudgeBpm(int d) {
        st().bpm = Math.max(30, Math.min(300, Math.rint(st().bpm) + d));
        changed();
    }

    /** Sets the tempo from the rhythm of taps on the TAP button. */
    private void tapTempo() {
        if (tapCount > 0 && time - taps[(tapCount - 1) % taps.length] > 2.0) tapCount = 0;
        taps[tapCount % taps.length] = time;
        tapCount++;
        int n = Math.min(tapCount, taps.length);
        if (n >= 2) {
            double first = taps[(tapCount - n) % taps.length], last = taps[(tapCount - 1) % taps.length];
            double bpm = 60.0 * (n - 1) / (last - first);
            if (bpm >= 30 && bpm <= 300) { st().bpm = Math.rint(bpm * 2) / 2; changed(); }
        }
    }

    // ------------------------------------------------------------- transport

    private void buildModeBar(float x, float y, float w, float h) {
        final Theme th = theme;
        Btn undo = new Btn(null, Btn.UNDO), redo = new Btn(null, Btn.REDO);
        undo.enabled = () -> canUndo && !engine.isRolling();
        redo.enabled = () -> canRedo && !engine.isRolling();
        undo.onTap = host::undo;
        redo.onTap = host::redo;
        Btn a = new Btn("A", Btn.NONE), b = new Btn("B", Btn.NONE);
        a.textSize = 12; b.textSize = 12;
        a.onTap = () -> setMark(true);
        b.onTap = () -> setMark(false);
        Runnable clearMarks = () -> {
            SessionState s = st();
            s.markA = -1; s.markB = -1; s.loop = false; s.punch = false;
            host.toast("marks_cleared");
            changed();
        };
        a.onLong = clearMarks; b.onLong = clearMarks;
        Btn loop = new Btn("LOOP", Btn.NONE), punch = new Btn("PUNCH", Btn.NONE), click = new Btn("CLICK", Btn.NONE);
        loop.litColor = th.amber; punch.litColor = th.rec; click.litColor = th.ink;
        loop.lit = () -> st().loop && st().marksValid();
        punch.lit = () -> st().punch && st().marksValid();
        click.lit = () -> st().click;
        loop.onTap = () -> toggleLoop();
        punch.onTap = () -> {
            SessionState s = st();
            if (!ensureMarks()) return;
            s.punch = !s.punch;
            changed();
        };
        punch.enabled = () -> !engine.isRecording();
        click.onTap = () -> { st().click = !st().click; changed(); };
        click.onLong = () -> { if (!wide) { tab = 1; applyTab(); } };
        Widget[] ws = {undo, redo, a, b, loop, punch, click};
        float[] wt = {38, 38, 36, 36, 56, 62, 58};
        row(ws, wt, x, y, w, h, 4);
    }

    private void buildTransport(float x, float y, float w, float h) {
        final Theme th = theme;
        Btn rtz = new Btn(null, Btn.RTZ), rew = new Btn(null, Btn.REW), ff = new Btn(null, Btn.FF);
        Btn stop = new Btn(null, Btn.STOP), play = new Btn(null, Btn.PLAY), rec = new Btn(null, Btn.REC);
        rtz.onTap = engine::rewindToStart;
        rtz.onLong = this::toggleLoop;              // hold to loop, as on the original
        rew.onPress = () -> wind(-1);
        ff.onPress = () -> wind(1);
        rew.onRelease = () -> windDir = 0;
        ff.onRelease = () -> windDir = 0;
        stop.onTap = engine::stop;
        play.onTap = engine::play;
        play.litColor = th.green;
        play.lit = () -> engine.state() == Engine.PLAYING;
        rec.tint = th.rec;
        rec.litColor = th.rec;
        // Solid while recording, blinking during the count-in.
        rec.lit = () -> engine.state() == Engine.RECORDING || (engine.state() == Engine.PREROLL && (time * 3) % 1.0 < 0.6);
        rec.onTap = engine::record;
        Widget[] ws = {rtz, rew, ff, stop, play, rec};
        float[] wt = {1, 1, 1, 1, 1.15f, 1.15f};
        row(ws, wt, x, y, w, h, 6);
    }

    /** Lays widgets out in a row, sharing the width by weight. */
    private void row(Widget[] ws, float[] weights, float x, float y, float w, float h, float gap) {
        float total = 0;
        for (float v : weights) total += v;
        float avail = w - gap * (ws.length - 1), at = x;
        for (int i = 0; i < ws.length; i++) {
            float ww = avail * weights[i] / total;
            place(ws[i], at, y, ww, h);
            at += ww + gap;
        }
    }

    private void wind(int dir) {
        // One press steps by a bar (or two seconds); holding winds.
        SessionState s = st();
        double step = (s.click || s.barsCounter) ? s.barFrames() : 2.0 * Const.SR;
        double pos = Math.max(0, engine.position());
        double to = dir > 0 ? (Math.floor(pos / step + 1e-6) + 1) * step : (Math.ceil(pos / step - 1e-6) - 1) * step;
        engine.locate((long) Math.max(0, to));
        windDir = dir;
        windSince = time;
    }

    private void setMark(boolean first) {
        SessionState s = st();
        long pos = (long) Math.max(0, engine.position());
        if (first) {
            s.markA = pos;
            if (s.markB >= 0 && s.markB < pos + Const.SR / 5) s.markB = -1;
        } else {
            if (s.markA < 0) s.markA = 0;
            if (pos < s.markA + Const.SR / 5) { host.toast("b_after_a"); return; }
            s.markB = pos;
        }
        host.haptic();
        changed();
    }

    /** Makes sure there are two marks; if not, sets them around the current spot. */
    private boolean ensureMarks() {
        SessionState s = st();
        if (s.marksValid()) return true;
        long pos = (long) Math.max(0, engine.position());
        long len = (long) ((s.click || s.barsCounter) ? 4 * s.barFrames() : 8.0 * Const.SR);
        if (s.markA < 0 || s.markA > pos) s.markA = pos;
        s.markB = Math.max(s.markA + len, pos);
        if (s.markB - s.markA < Const.SR / 5) s.markB = s.markA + len;
        host.toast("marks_set");
        return true;
    }

    private void toggleLoop() {
        SessionState s = st();
        if (!s.loop && !ensureMarks()) return;
        s.loop = !s.loop;
        host.haptic();
        changed();
    }

    // -------------------------------------------------------------- formats

    public static String fmtPct(float v) { return Math.round(v * 100) + "%"; }

    public static String fmtEq(float v) {
        double db = Laws.eqDb(v);
        return Math.abs(db) < 0.05 ? "0 dB" : String.format(Locale.US, "%+.0f dB", db);
    }

    public static String fmtPan(float v) {
        int p = Math.round(Math.abs(v) * 100);
        return p == 0 ? "C" : (v < 0 ? "L" : "R") + p;
    }

    public static String fmtFader(float v) {
        float g = Laws.faderGain(v);
        if (g <= 0) return "-∞";
        double db = Laws.gainToDb(g);
        return Math.abs(db) < 0.05 ? "0 dB" : String.format(Locale.US, "%+.1f", db);
    }

    public static String fmtSpeed(float v) {
        double st = Laws.speedSemitones(v);
        if (st == 0) return "SPEED";
        return String.format(Locale.US, "%+.1f st", st);
    }

    public static String fmtInput(float v) {
        double db = Laws.inputDb(v);
        return Math.abs(db) < 0.05 ? "0 dB" : String.format(Locale.US, "%+.0f dB", db);
    }

    private String fmtEchoTime(float v) {
        SessionState s = st();
        if (s.echoSync) return Laws.ECHO_DIV_NAME[Laws.echoDivIndex(v)];
        return Math.round(s.echoSeconds() * 1000) + " ms";
    }

    // ---------------------------------------------------------- small parts

    /** The line along the bottom of a desk: where the tape is and what is picked out. */
    private final class StatusBar extends Widget {
        @Override public void draw(Gfx g, Ui ui) {
            Theme th = ui.theme;
            float u = ui.u, cy = y + h / 2;
            SessionState s = st();
            g.fillRect(x, y, x + w, y + Math.max(1, u), th.line);
            StringBuilder b = new StringBuilder();
            b.append(Timeline.clock(Math.max(0, engine.position()) / (double) Const.SR, true));
            double beat = s.beatFrames();
            long bt = (long) Math.floor(Math.max(0, engine.position()) / beat);
            b.append("   ").append(Math.floorDiv(bt, (long) s.beats) + 1).append('.').append(Math.floorMod(bt, (long) s.beats) + 1);
            if (s.marksValid()) {
                b.append("   A\u2013B ").append(Timeline.clock((s.markB - s.markA) / (double) Const.SR, true));
            }
            g.text(b.toString(), x + 4 * u, cy, 9.5f * u, th.inkSoft, Gfx.LEFT, Gfx.MEDIUM);

            StringBuilder r = new StringBuilder();
            if (selTrack >= 0) {
                String nm = st().tracks[selTrack].name;
                r.append(Strings.get("track_title", selTrack + 1));
                if (nm != null && !nm.isEmpty()) r.append(" \u00B7 ").append(nm);
                r.append("   ").append(Timeline.clock((selTo - selFrom) / (double) Const.SR, true));
            }
            r.append("   ").append(Strings.get("snap_label")).append(' ');
            r.append(s.snap ? s.gridName() : "\u2013");
            if (s.ripple) r.append("   ").append(Strings.get("ripple_label"));
            g.text(r.toString(), x + w - 4 * u, cy, 9.5f * u, th.inkSoft, Gfx.RIGHT, Gfx.MEDIUM);
        }
    }

    /** A thin horizontal divider between rows. */
    private static final class HRule extends Widget {
        @Override public void draw(Gfx g, Ui ui) { g.fillRect(x, y, x + w, y + Math.max(1, ui.u), ui.theme.line); }
    }

    /** A thin vertical divider. */
    private static final class Rule extends Widget {
        @Override public void draw(Gfx g, Ui ui) { g.fillRect(x, y, x + Math.max(1, ui.u), y + h, ui.theme.line); }
    }

    private static final class Caption extends Widget {
        private final String text;
        Caption(String text) { this.text = text; }
        @Override public void draw(Gfx g, Ui ui) {
            float u = ui.u;
            g.text(text, x, y + h / 2, 8.5f * u, ui.theme.inkSoft, Gfx.LEFT, Gfx.BOLD);
            float tw = g.textWidth(text, 8.5f * u, Gfx.BOLD);
            g.fillRect(x + tw + 6 * u, y + h / 2, x + w, y + h / 2 + Math.max(1, u), ui.theme.line);
        }
    }

    /** The dark window behind the counter and the tape. */
    private static final class ScreenBack extends Widget {
        @Override public void draw(Gfx g, Ui ui) { g.fillRound(x, y, x + w, y + h, 10 * ui.u, ui.theme.screen); }
    }

    /** The session name on the top bar; tap to open the list of sessions. */
    private final class NameBar extends Widget {
        private boolean pressed;
        @Override public void draw(Gfx g, Ui ui) {
            float u = ui.u;
            String name = st().name == null || st().name.isEmpty() ? "Slil" : st().name;
            String shown = Ui.fit(g, name, w - 22 * u, 14 * u, Gfx.BOLD);
            g.text(shown, x + 4 * u, y + h / 2, 14 * u, pressed ? ui.theme.inkSoft : ui.theme.ink, Gfx.LEFT, Gfx.BOLD);
            float tx = x + 4 * u + g.textWidth(shown, 14 * u, Gfx.BOLD) + 8 * u, ty = y + h / 2 + 1 * u;
            float[] tri = {tx - 3.5f * u, ty - 2 * u, tx + 3.5f * u, ty - 2 * u, tx, ty + 2.5f * u};
            g.poly(tri, 3, ui.theme.inkSoft);
        }
        @Override public boolean down(Ui ui, int id, float px, float py) { pressed = true; return true; }
        @Override public void up(Ui ui, int id, float px, float py, boolean cancelled) {
            pressed = false;
            if (!cancelled && contains(px, py)) host.openSessions();
        }
    }

    /** The big counter and the status line beside it. Tap the counter to switch between time and bars. */
    private final class Counter extends Widget {
        private final float designH;
        Counter(float designH) { this.designH = designH; }

        @Override public void draw(Gfx g, Ui ui) {
            Theme th = ui.theme;
            SessionState s = st();
            float u = ui.u;
            int state = engine.state();
            double pos = engine.position();
            String big;
            boolean counting = state == Engine.PREROLL && pos < s.position;
            if (s.barsCounter || (counting && s.countIn != SessionState.COUNT_RUNUP)) {
                double beat = s.beatFrames();
                long b = (long) Math.floor(pos / beat + 1e-9);
                long bar = Math.floorDiv(b, (long) s.beats), inBar = Math.floorMod(b, (long) s.beats);
                big = (bar + 1) + "." + (inBar + 1);
            } else {
                big = Timeline.clock(pos / Const.SR, true);
            }
            int col = state == Engine.RECORDING ? th.rec : th.screenInk;
            float k = designH / 40f;
            fixed(g, big, x + 12 * u, y + 22 * u * k, 25 * u * k, col);

            // Right side: tempo on top, what the machine is doing below.
            float rx = x + w - 12 * u;
            String tempo = fmtBpm(s.bpm) + " BPM  " + s.beats + "/" + s.unit;
            g.text(tempo, rx, y + 14 * u * k, 9.5f * u, th.screenSoft, Gfx.RIGHT, Gfx.MEDIUM);
            String status;
            int sc = th.screenSoft;
            if (busy) { status = "WORKING…"; sc = th.amber; }
            else if (engine.isCalibrating()) { status = "ALIGNING…"; sc = th.amber; }
            else if (state == Engine.RECORDING) { status = s.layer ? "REC · LAYER" : "REC"; sc = th.rec; }
            else if (state == Engine.PREROLL) { status = s.countIn == SessionState.COUNT_RUNUP ? "RUN-UP" : "COUNT-IN"; sc = th.amber; }
            else if (state == Engine.PLAYING) { status = "PLAY"; sc = th.green; }
            else status = "STOP";
            double semis = Laws.speedSemitones(s.speed);
            if (semis != 0) status += String.format(Locale.US, "  %+.1f st", semis);
            if (state == Engine.RECORDING && (ui.time * 2) % 1.0 < 0.5) {
                float tw = g.textWidth(status, 9.5f * u, Gfx.BOLD);
                g.fillCircle(rx - tw - 7 * u, y + 28 * u * k, 3 * u, th.rec);
            }
            g.text(status, rx, y + 28 * u * k, 9.5f * u, sc, Gfx.RIGHT, Gfx.BOLD);
        }

        /** Digits in equal-width cells, so the counter does not jitter while it runs. */
        private void fixed(Gfx g, String s, float left, float cy, float size, int color) {
            float cx = left;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                float cell = (c >= '0' && c <= '9') ? size * 0.62f : size * 0.32f;
                g.text(String.valueOf(c), cx + cell / 2, cy, size, color, Gfx.CENTER, Gfx.MEDIUM);
                cx += cell;
            }
        }

        @Override public boolean contains(float px, float py) { return super.contains(px, py) && px < x + w * 0.55f; }
        @Override public boolean down(Ui ui, int id, float px, float py) { return true; }
        @Override public void up(Ui ui, int id, float px, float py, boolean cancelled) {
            if (!cancelled && contains(px, py)) { st().barsCounter = !st().barsCounter; changed(); }
        }
    }

    public static String fmtBpm(double bpm) {
        return bpm == Math.rint(bpm) ? String.valueOf((long) bpm) : String.format(Locale.US, "%.1f", bpm);
    }

    /** The head of a channel strip: number and name. Tap for the track's menu. */
    private final class StripHead extends Widget {
        private final int t;
        private boolean pressed, opened;
        private double downAt;
        StripHead(int t) { this.t = t; }
        @Override public void draw(Gfx g, Ui ui) {
            Theme th = ui.theme;
            float u = ui.u, b = 17 * u, by = y + (h - b) / 2;
            if (pressed) g.fillRound(x, y + 2 * u, x + w, y + h - 2 * u, 6 * u, th.faceDown);
            g.fillRound(x + 2 * u, by, x + 2 * u + b, by + b, 4.5f * u, th.track[t]);
            g.text(String.valueOf(t + 1), x + 2 * u + b / 2, by + b / 2, 10.5f * u, 0xFF1F1E1C, Gfx.CENTER, Gfx.BOLD);
            String nm = ts(t).name == null || ts(t).name.isEmpty() ? "TRACK" : ts(t).name;
            float tx = x + 2 * u + b + 5 * u;
            g.text(Ui.fit(g, nm, x + w - tx - 2 * u, 9.5f * u, Gfx.MEDIUM), tx, y + h / 2, 9.5f * u, th.inkSoft, Gfx.LEFT, Gfx.MEDIUM);
        }
        @Override public boolean down(Ui ui, int id, float px, float py) {
            pressed = true; downAt = ui.time; opened = false;
            return true;
        }
        @Override public void tick(Ui ui, float dt) {
            // A long press opens the track's menu too, the way it does on a region.
            if (pressed && !opened && ui.time - downAt > 0.5) { opened = true; host.openTrackMenu(t); }
        }
        @Override public void up(Ui ui, int id, float px, float py, boolean cancelled) {
            pressed = false;
            if (!cancelled && !opened && contains(px, py)) host.openTrackMenu(t);
        }
    }

    /** The record-arm button of a track. When armed it shows the input level. */
    private final class ArmBtn extends Widget {
        private final int t;
        private boolean pressed;
        private float level;
        private double clipUntil;
        ArmBtn(int t) { this.t = t; }
        @Override public void tick(Ui ui, float dt) {
            if (!ts(t).arm) { level = 0; return; }
            float p = engine.takeInputMeter(t);
            if (engine.takeInputClip()) clipUntil = ui.time + 1.0;
            level = Math.max(p, level * (float) Math.exp(-dt / 0.25));
        }
        @Override public void draw(Gfx g, Ui ui) {
            Theme th = ui.theme;
            float u = ui.u, rad = 8 * u;
            boolean armed = ts(t).arm;
            boolean recording = armed && engine.state() == Engine.RECORDING;
            if (armed) {
                g.fillRound(x, y, x + w, y + h, rad, pressed ? Theme.mix(th.rec, th.ink, 0.25f) : th.rec);
            } else {
                g.fillRound(x, y, x + w, y + h, rad, pressed ? th.faceDown : th.face);
                g.strokeRound(x, y, x + w, y + h, rad, 1.2f * u, th.rec);
            }
            int c = armed ? 0xFFFFFFFF : th.rec;
            float cy = armed ? y + h * 0.40f : y + h / 2;
            g.fillCircle(x + w / 2 - 15 * u, cy, 3.6f * u, recording && (ui.time * 2) % 1.0 < 0.5 ? Theme.alpha(c, 90) : c);
            g.text("REC", x + w / 2 + 5 * u, cy, 10 * u, c, Gfx.CENTER, Gfx.BOLD);
            if (armed) {
                // Input level along the bottom edge.
                float bx = x + 8 * u, bw = w - 16 * u, byy = y + h - 9 * u;
                g.fillRound(bx, byy, bx + bw, byy + 3.5f * u, 1.7f * u, Theme.alpha(0xFFFFFFFF, 70));
                float lw = Fader.meterHeight(level) * bw;
                if (lw > 1) g.fillRound(bx, byy, bx + lw, byy + 3.5f * u, 1.7f * u, ui.time < clipUntil ? th.amber : 0xFFFFFFFF);
            }
        }
        @Override public boolean down(Ui ui, int id, float px, float py) { pressed = true; return true; }
        @Override public void up(Ui ui, int id, float px, float py, boolean cancelled) {
            pressed = false;
            if (!cancelled && contains(px, py)) host.toggleArm(t);
        }
    }

    /** Left and right output level. */
    private final class StereoMeter extends Widget {
        private float l, r;
        private double clipUntil;
        @Override public void tick(Ui ui, float dt) {
            float pl = engine.takeMasterL(), pr = engine.takeMasterR();
            if (pl >= 0.999f || pr >= 0.999f) clipUntil = ui.time + 1.2;
            float fall = (float) Math.exp(-dt / 0.28);
            l = Math.max(pl, l * fall); r = Math.max(pr, r * fall);
            if (l < 0.001f) l = 0;
            if (r < 0.001f) r = 0;
        }
        @Override public void draw(Gfx g, Ui ui) {
            Theme th = ui.theme;
            float u = ui.u, bw = 5 * u, gap = 4 * u;
            float cx = x + w / 2, top = y, bottom = y + h - 12 * u;
            float[] v = {l, r};
            for (int i = 0; i < 2; i++) {
                float bx = cx + (i == 0 ? -gap / 2 - bw : gap / 2);
                g.fillRound(bx, top, bx + bw, bottom, 2 * u, th.slot);
                float mh = Fader.meterHeight(v[i]) * (bottom - top);
                if (mh > 1) g.fillRound(bx, bottom - mh, bx + bw, bottom, 2 * u, ui.time < clipUntil ? th.rec : th.ink);
            }
            g.text("L  R", cx, y + h - 5 * u, 8 * u, th.inkSoft, Gfx.CENTER, Gfx.MEDIUM);
        }
    }

    /** The tempo readout; tap to type a tempo. */
    private final class BpmBox extends Widget {
        private boolean pressed;
        @Override public void draw(Gfx g, Ui ui) {
            Theme th = ui.theme;
            float u = ui.u;
            g.fillRound(x, y, x + w, y + h, 8 * u, pressed ? Theme.mix(th.screen, th.screenInk, 0.2f) : th.screen);
            g.text(fmtBpm(st().bpm), x + w / 2, y + h / 2, 15 * u, th.screenInk, Gfx.CENTER, Gfx.MEDIUM);
        }
        @Override public boolean down(Ui ui, int id, float px, float py) { pressed = true; return true; }
        @Override public void up(Ui ui, int id, float px, float py, boolean cancelled) {
            pressed = false;
            if (!cancelled && contains(px, py)) host.editTempo();
        }
    }
}
