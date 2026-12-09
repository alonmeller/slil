package com.alonmeller.slil.ui;

import com.alonmeller.slil.core.Const;
import com.alonmeller.slil.core.engine.Engine;
import com.alonmeller.slil.core.io.PeakData;
import com.alonmeller.slil.core.model.Fades;
import com.alonmeller.slil.core.model.Regions;
import com.alonmeller.slil.core.model.Session;
import com.alonmeller.slil.core.model.SessionState;

/**
 * The tape window: a ruler with the two marks, and the four tracks as regions
 * you can work on with your fingers. The playback head stays put and the tape
 * slides under it.
 *
 * On a track: a tap picks a region out, two taps open its menu, and holding
 * still takes hold of it so it can be dragged somewhere else. The region that
 * is picked out grows handles — the top corners draw its fades, the bottom
 * right corner repeats it, and the edges shorten or lengthen it.
 */
public class Timeline extends Widget {
    public static final double ZOOM_MIN = 24, ZOOM_MAX = 400000;

    private final Panel p;

    private static final int IDLE = 0, SCRUB = 1, MARK_A = 2, MARK_B = 3, PINCH = 4, DEAD = 5,
            FADE_IN = 6, FADE_OUT = 7, TRIM_L = 8, TRIM_R = 9, REPEAT = 10, MOVE = 11;
    /** How long a finger must rest on a region before it can be dragged away. */
    private static final double HOLD = 0.45;

    private int mode;
    private int p1 = -1, p2 = -1;
    private float p1x, p2x, startX, travel, grabOff, downY;
    private double startPos, pinchZoom, lastTap = -10, zoomBeforeFit = -1, downAt;
    private float pinchDist;
    private boolean inRuler;
    private float[] pts = new float[4096];

    // What the drag in progress would do, shown while the finger is still down.
    private int liveTrack = -1;
    private long liveFrom, liveTo, liveIn, liveOut;
    private int liveCopies, liveInShape, liveOutShape;
    private float liveDownY;
    private long[] liveFades;

    public Timeline(Panel p) { this.p = p; }

    private float rulerH(Ui ui) { return 20 * ui.u; }
    private float headX() { return x + w * 0.34f; }
    private float laneH(Ui ui) { return (h - rulerH(ui)) / Const.TRACKS; }
    private float laneTop(Ui ui, int t) { return y + rulerH(ui) + t * laneH(ui); }
    private double fpp(Ui ui) { return p.st().zoom / ui.u; }
    private double frameAt(Ui ui, float px) { return p.engine.position() + (px - headX()) * fpp(ui); }
    private float xOf(Ui ui, double frame) { return (float) (headX() + (frame - p.engine.position()) / fpp(ui)); }

    // ------------------------------------------------------------- drawing

    @Override public void draw(Gfx g, Ui ui) {
        Theme th = ui.theme;
        SessionState st = p.st();
        Session s = p.session();
        Engine e = p.engine;
        float u = ui.u, rh = rulerH(ui), hx = headX();
        double fpp = fpp(ui), pos = e.position();
        float laneH = laneH(ui);
        g.save();
        g.clip(x, y, x + w, y + h);

        // Before the start of the tape there is nothing: draw it darker.
        float x0 = xOf(ui, 0);
        if (x0 > x) g.fillRect(x, y + rh, Math.min(x0, x + w), y + h, Theme.mix(th.screen, 0xFF000000, 0.45f));

        drawRuler(g, ui, st, fpp, pos);
        if (p.desk) drawGrid(g, ui);

        boolean anySolo = false;
        for (int t = 0; t < Const.TRACKS; t++) anySolo |= st.tracks[t].solo;
        boolean recording = e.state() == Engine.RECORDING;
        float step = Math.max(1.5f, 2 * u);
        for (int t = 0; t < Const.TRACKS; t++) {
            float ly = laneTop(ui, t), cy = ly + laneH / 2;
            g.fillRect(x, ly, x + w, ly + Math.max(1, 0.7f * u), th.screenGrid);
            boolean armed = st.tracks[t].arm;
            if (armed && recording) g.fillRect(x, ly + 1, x + w, ly + laneH, Theme.alpha(th.rec, 38));
            boolean heard = !st.tracks[t].mute && (!anySolo || st.tracks[t].solo);
            int col = heard ? th.track[t] : Theme.alpha(th.track[t], 90);
            PeakData pk = s.tracks[t].peaks;
            long len = pk.frames();
            long[] fades = t == liveTrack && liveFades != null ? liveFades : st.tracks[t].fades;

            if (len > 0) drawRegionBacks(g, ui, t, len, ly, laneH);

            int n = 0;
            float amp = laneH / 2 - 2 * u;
            for (float px = x; px < x + w && len > 0; px += step) {
                double f0 = pos + (px - hx) * fpp, f1 = f0 + step * fpp;
                if (f1 <= 0) continue;
                if (f0 >= len) break;
                float a = pk.peak((long) Math.max(0, f0), (long) Math.max(1, Math.ceil(f1)));
                if (a <= 0) continue;
                a *= Fades.gainAt(fades, (f0 + f1) / 2);
                if (a <= 0) continue;
                float hgt = Math.max(0.6f * u, (float) Math.pow(a, 0.55) * amp);
                if (n + 4 > pts.length) pts = java.util.Arrays.copyOf(pts, pts.length * 2);
                float mx = px + step / 2;
                pts[n++] = mx; pts[n++] = cy - hgt; pts[n++] = mx; pts[n++] = cy + hgt;
            }
            if (n > 0) g.lines(pts, n, step * 0.72f, col);
            else if (len == 0) g.line(Math.max(x0, x), cy, x + w, cy, Math.max(1, 0.7f * u), th.screenGrid);

            if (len > 0) drawRegionFront(g, ui, t, ly, laneH, fades);

            g.text(String.valueOf(t + 1), x + 8 * u, ly + 9 * u, 9 * u, armed ? th.rec : th.screenSoft, Gfx.CENTER, Gfx.BOLD);
            if (armed) g.fillCircle(x + 8 * u, ly + 20 * u, 2.6f * u, th.rec);
        }

        long song = s.songFrames();
        if (song > 0) {
            float xe = xOf(ui, song);
            if (xe > x && xe < x + w) g.fillRect(xe, y + rh, xe + Math.max(1, u), y + h, th.screenFaint);
        }

        if (st.markA >= 0) {
            int mc = markColor(th, st);
            float xa = xOf(ui, st.markA);
            if (xa > x - 2 && xa < x + w) g.fillRect(xa, y + rh, xa + Math.max(1, u), y + h, Theme.alpha(mc, 150));
            if (st.markB > st.markA) {
                float xb = xOf(ui, st.markB);
                if (xb > x - 2 && xb < x + w) g.fillRect(xb, y + rh, xb + Math.max(1, u), y + h, Theme.alpha(mc, 150));
            }
        }

        g.fillRect(hx - 0.8f * u, y + rh - 3 * u, hx + 0.8f * u, y + h, th.screenInk);
        float[] tri = {hx - 5 * u, y + rh - 8 * u, hx + 5 * u, y + rh - 8 * u, hx, y + rh - 1 * u};
        g.poly(tri, 3, th.screenInk);
        g.restore();
    }

    /** The tint and the region boundaries behind a track's waveform. */
    private void drawRegionBacks(Gfx g, Ui ui, int t, long len, float ly, float laneH) {
        Theme th = ui.theme;
        float u = ui.u;
        SessionState st = p.st();
        boolean picked = p.selTrack == t;
        long from = p.selFrom, to = p.selTo;
        if (picked && liveTrack == t && (mode == TRIM_L || mode == TRIM_R || mode == MOVE)) {
            if (mode == MOVE) {
                // Where it came from stays marked out, faintly.
                float ga = xOf(ui, p.selFrom), gb = xOf(ui, p.selTo);
                g.fillRect(Math.max(x, ga), ly + 1, Math.min(x + w, gb), ly + laneH, Theme.alpha(th.screenInk, 20));
            }
            from = liveFrom; to = liveTo;
        }
        if (picked) {
            float ra = xOf(ui, from), rb = xOf(ui, to);
            if (rb > x && ra < x + w) {
                g.fillRect(Math.max(x, ra), ly + 1, Math.min(x + w, rb), ly + laneH, Theme.alpha(th.track[t], 44));
            }
        }
        for (long sp : Regions.inside(st.tracks[t].splits, len)) {
            float bx = xOf(ui, sp);
            if (bx <= x || bx >= x + w) continue;
            g.fillRect(bx, ly + 2 * u, bx + Math.max(1, 0.8f * u), ly + laneH - 2 * u, Theme.alpha(th.screenInk, 110));
        }
    }

    /** The picked-out region's edges, fade lines and handles, over the waveform. */
    private void drawRegionFront(Gfx g, Ui ui, int t, float ly, float laneH, long[] fades) {
        Theme th = ui.theme;
        float u = ui.u;
        if (p.selTrack != t) return;
        long from = p.selFrom, to = p.selTo;
        if (liveTrack == t && (mode == TRIM_L || mode == TRIM_R || mode == MOVE)) { from = liveFrom; to = liveTo; }
        float ra = xOf(ui, from), rb = xOf(ui, to);
        if (rb < x || ra > x + w) return;
        float top = ly + 2 * u, bottom = ly + laneH - 1;

        // The fades, drawn as the curves they are.
        long fin = Fades.inLen(fades, from, to), fout = Fades.outLen(fades, from, to);
        int fc = Theme.alpha(th.screenInk, 170);
        if (fin > 0) fadeLine(g, ui, fades, from, from + fin, top, bottom, fc);
        if (fout > 0) fadeLine(g, ui, fades, to - fout, to, top, bottom, fc);

        if (ra > x) g.fillRect(ra, ly + 1, ra + Math.max(1, 1.4f * u), ly + laneH, th.track[t]);
        if (rb < x + w) g.fillRect(rb - Math.max(1, 1.4f * u), ly + 1, rb, ly + laneH, th.track[t]);

        // What a repeat drag would lay down.
        if (mode == REPEAT && liveTrack == t && liveCopies > 0) {
            long n = to - from;
            for (int c = 0; c < liveCopies; c++) {
                float ca = xOf(ui, to + (long) c * n), cb = xOf(ui, to + (long) (c + 1) * n);
                if (cb < x || ca > x + w) continue;
                g.fillRect(Math.max(x, ca), ly + 1, Math.min(x + w, cb), ly + laneH, Theme.alpha(th.track[t], 30));
                g.fillRect(cb - Math.max(1, u), ly + 1, cb, ly + laneH, Theme.alpha(th.track[t], 160));
            }
        }

        // The handles: two on top for the fades, one below for repeats.
        float hs = Math.min(12 * u, (rb - ra) / 3f);
        if (hs < 4 * u) return;
        int hc = Theme.alpha(th.screenInk, 200);
        g.fillRound(ra, top, ra + hs, top + hs, hs * 0.28f, hc);
        g.fillRound(rb - hs, top, rb, top + hs, hs * 0.28f, hc);
        g.fillRound(rb - hs, bottom - hs, rb, bottom, hs * 0.28f, Theme.alpha(th.track[t], 235));
    }

    /** The shape of one ramp, drawn across the top of its region. */
    private void fadeLine(Gfx g, Ui ui, long[] fades, long a, long b, float top, float bottom, int color) {
        float xa = xOf(ui, a), xb = xOf(ui, b);
        if (xb < x - 4 || xa > x + w + 4) return;
        final int steps = 14;
        float[] seg = new float[steps * 4];
        float px = xa, py = bottom;
        int n = 0;
        for (int i = 1; i <= steps; i++) {
            double f = a + (b - a) * (i / (double) steps);
            float gx = xOf(ui, f);
            float gy = bottom - (bottom - top) * Fades.gainAt(fades, Math.min(f, b - 1));
            seg[n++] = px; seg[n++] = py; seg[n++] = gx; seg[n++] = gy;
            px = gx; py = gy;
        }
        g.lines(seg, n, 1.4f * ui.u, color);
    }

    private static int markColor(Theme th, SessionState st) {
        if (st.punch && st.marksValid()) return th.rec;
        if (st.loop && st.marksValid()) return th.amber;
        return th.screenSoft;
    }

    private void drawRuler(Gfx g, Ui ui, SessionState st, double fpp, double pos) {
        Theme th = ui.theme;
        float u = ui.u, rh = rulerH(ui), hx = headX();
        double fl = pos - (hx - x) * fpp, fr = pos + (x + w - hx) * fpp;
        float base = y + rh;
        g.fillRect(x, base - Math.max(1, 0.7f * u), x + w, base, th.screenFaint);
        if (st.barsCounter) {
            double beat = st.beatFrames(), bar = st.barFrames();
            int every = 1;
            while (every * bar / fpp < 46 * u && every < 4096) every *= 2;
            boolean beats = beat / fpp >= 7 * u;
            long b0 = (long) Math.max(0, Math.floor(fl / bar)), b1 = (long) Math.floor(fr / bar);
            for (long b = b0; b <= b1; b++) {
                float bx = (float) (hx + (b * bar - pos) / fpp);
                boolean major = b % every == 0;
                g.fillRect(bx, base - (major ? 7 : 4) * u, bx + Math.max(1, 0.8f * u), base, major ? th.screenSoft : th.screenFaint);
                if (major) g.text(String.valueOf(b + 1), bx + 3 * u, y + 7 * u, 8.5f * u, th.screenSoft, Gfx.LEFT, Gfx.MEDIUM);
                if (beats) {
                    for (int k = 1; k < st.beats; k++) {
                        float kx = (float) (bx + k * beat / fpp);
                        g.fillRect(kx, base - 2.5f * u, kx + Math.max(1, 0.7f * u), base, th.screenFaint);
                    }
                }
            }
        } else {
            double[] steps = {0.1, 0.2, 0.5, 1, 2, 5, 10, 15, 30, 60, 120, 300, 600, 1200};
            int[] subs = {2, 2, 5, 4, 4, 5, 5, 3, 6, 6, 4, 5, 5, 4};
            double need = 64 * u * fpp / Const.SR;
            int si = 0;
            while (si < steps.length - 1 && steps[si] < need) si++;
            double stepF = steps[si] * Const.SR, minor = stepF / subs[si];
            long k0 = (long) Math.max(0, Math.ceil(fl / minor)), k1 = (long) Math.floor(fr / minor);
            for (long k = k0; k <= k1; k++) {
                float tx = (float) (hx + (k * minor - pos) / fpp);
                boolean major = k % subs[si] == 0;
                g.fillRect(tx, base - (major ? 7 : 3) * u, tx + Math.max(1, 0.8f * u), base, major ? th.screenSoft : th.screenFaint);
                if (major) g.text(clock(k * minor / Const.SR, steps[si] < 1), tx + 3 * u, y + 7 * u, 8.5f * u, th.screenSoft, Gfx.LEFT, Gfx.MEDIUM);
            }
        }
        if (st.markA >= 0) {
            int mc = markColor(th, st);
            float xa = xOf(ui, st.markA);
            if (st.markB > st.markA) {
                float xb = xOf(ui, st.markB);
                g.fillRect(Math.max(x, xa), base - 3.2f * u, Math.min(x + w, xb), base, Theme.alpha(mc, st.marksValid() ? 255 : 120));
                flag(g, ui, xb, "B", mc, true);
            }
            flag(g, ui, xa, "A", mc, false);
        }
    }

    private void flag(Gfx g, Ui ui, float fx, String name, int color, boolean leftOf) {
        float u = ui.u, fw = 13 * u, fh = 12 * u, top = y + 1.5f * u;
        float l = leftOf ? fx - fw : fx;
        if (l > x + w || l + fw < x) return;
        g.fillRound(l, top, l + fw, top + fh, 2.5f * u, color);
        g.fillRect(fx, top, fx + Math.max(1, u), y + rulerH(ui), color);
        g.text(name, l + fw / 2, top + fh / 2, 8.5f * u, ui.theme.screen, Gfx.CENTER, Gfx.BOLD);
    }

    /** Minutes and seconds, e.g. 1:05 or 1:05.5. */
    public static String clock(double sec, boolean tenths) {
        boolean neg = sec < 0;
        if (neg) sec = -sec;
        long t = Math.round(sec * 10);
        long m = t / 600, s = (t / 10) % 60, d = t % 10;
        String out = m + ":" + (s < 10 ? "0" : "") + s + (tenths ? "." + d : "");
        return neg ? "-" + out : out;
    }

    // ------------------------------------------------------------- fingers

    private double snap(Ui ui, double frame) {
        SessionState st = p.st();
        if (!st.snap) return frame;
        double step = st.gridFrames();
        double near = Math.rint(frame / step) * step;
        // Only when the grid line is close enough to have been aimed at.
        return Math.abs(near - frame) / fpp(ui) < 14 * ui.u ? near : frame;
    }

    private int laneAt(Ui ui, float py) {
        float rh = rulerH(ui);
        if (py < y + rh) return -1;
        int t = (int) ((py - y - rh) / laneH(ui));
        return t < 0 ? -1 : Math.min(Const.TRACKS - 1, t);
    }

    /** Marks the region under a point as the one being worked on. */
    private boolean pick(Ui ui, int track, long frame) {
        Session s = p.session();
        long len = s.tracks[track].frames();
        if (len == 0) { p.clearSelection(); return false; }
        long[] r = Regions.at(p.st().tracks[track].splits, len, frame);
        if (r == null) return false;
        p.select(track, r[0], r[1]);
        return true;
    }

    /** Which handle of the picked-out region a press landed on, if any. */
    private int handleAt(Ui ui, int track, float px, float py) {
        if (p.selTrack != track) return IDLE;
        if (p.session().tracks[track].frames() == 0) return IDLE;
        float ra = xOf(ui, p.selFrom), rb = xOf(ui, p.selTo);
        if (rb - ra < 12 * ui.u) return IDLE;
        float reach = Math.max(14 * ui.u, Math.min(22 * ui.u, (rb - ra) / 3f));
        float ly = laneTop(ui, track), lh = laneH(ui);
        boolean top = py < ly + lh * 0.42f, bottom = py > ly + lh * 0.58f;
        if (Math.abs(px - ra) <= reach) return top ? FADE_IN : TRIM_L;
        if (Math.abs(px - rb) <= reach) return top ? FADE_OUT : (bottom ? REPEAT : TRIM_R);
        return IDLE;
    }

    @Override public void tick(Ui ui, float dt) {
        // Holding still on a track takes hold of its region, ready to drag.
        if (mode == SCRUB && !inRuler && p1 >= 0 && travel <= 6 * ui.u && ui.time - downAt > HOLD) {
            int t = laneAt(ui, downY);
            if (t >= 0 && pick(ui, t, (long) Math.max(0, frameAt(ui, startX)))) {
                mode = MOVE;
                liveTrack = t; liveFrom = p.selFrom; liveTo = p.selTo;
                grabOff = startX - xOf(ui, p.selFrom);
                p.host.haptic();
            } else {
                mode = DEAD;
            }
        }
    }

    @Override public boolean down(Ui ui, int id, float px, float py) {
        SessionState st = p.st();
        if (p1 < 0) {
            p1 = id; p1x = px; startX = px; travel = 0; downAt = ui.time; downY = py;
            startPos = Math.max(0, p.engine.position());
            inRuler = py < y + rulerH(ui) + 10 * ui.u;
            mode = SCRUB;
            if (inRuler && st.markA >= 0) {
                float da = Math.abs(px - (xOf(ui, st.markA) + 6 * ui.u));
                float db = st.markB > st.markA ? Math.abs(px - (xOf(ui, st.markB) - 6 * ui.u)) : Float.MAX_VALUE;
                float reach = 20 * ui.u;
                if (da < reach && da <= db) { mode = MARK_A; grabOff = px - xOf(ui, st.markA); }
                else if (db < reach) { mode = MARK_B; grabOff = px - xOf(ui, st.markB); }
                return true;
            }
            int t = laneAt(ui, py);
            if (t >= 0) {
                int handle = handleAt(ui, t, px, py);
                if (handle != IDLE) {
                    mode = handle;
                    liveTrack = t;
                    liveFrom = p.selFrom; liveTo = p.selTo;
                    liveIn = Fades.inLen(st.tracks[t].fades, liveFrom, liveTo);
                    liveOut = Fades.outLen(st.tracks[t].fades, liveFrom, liveTo);
                    liveInShape = Fades.inShape(st.tracks[t].fades, liveFrom, liveTo);
                    liveOutShape = Fades.outShape(st.tracks[t].fades, liveFrom, liveTo);
                    liveCopies = 0;
                    liveDownY = py;
                    liveFades = st.tracks[t].fades;
                }
            }
            return true;
        }
        if (p2 < 0) {
            p2 = id; p2x = px;
            mode = PINCH;
            pinchDist = Math.max(24 * ui.u, Math.abs(p2x - p1x));
            pinchZoom = st.zoom;
            clearLive();
            return true;
        }
        return false;
    }

    @Override public void move(Ui ui, int id, float px, float py) {
        SessionState st = p.st();
        if (id == p1) { p1x = px; travel = Math.max(travel, Math.abs(px - startX)); }
        else if (id == p2) p2x = px;
        else return;
        switch (mode) {
            case SCRUB:
                if (id != p1) break;
                if (travel > 6 * ui.u) p.engine.locate((long) Math.max(0, startPos - (px - startX) * fpp(ui)));
                break;
            case MARK_A: {
                long f = (long) Math.max(0, snap(ui, frameAt(ui, px - grabOff)));
                if (st.markB > 0) f = Math.min(f, st.markB - Const.SR / 5);
                st.markA = Math.max(0, f);
                p.changed();
                break;
            }
            case MARK_B: {
                long f = (long) snap(ui, frameAt(ui, px - grabOff));
                st.markB = Math.min(Const.MAX_TAPE_FRAMES, Math.max(st.markA + Const.SR / 5, f));
                p.changed();
                break;
            }
            case PINCH: {
                float d = Math.max(24 * ui.u, Math.abs(p2x - p1x));
                st.zoom = Math.max(ZOOM_MIN, Math.min(ZOOM_MAX, pinchZoom * pinchDist / d));
                zoomBeforeFit = -1;
                p.changed();
                break;
            }
            case FADE_IN:
            case FADE_OUT: {
                long region = p.selTo - p.selFrom;
                long f = (long) frameAt(ui, px);
                // Sideways sets how long the fade is; up and down bends its curve.
                int bend = Math.round((liveDownY - py) / (34 * ui.u) * Fades.SHAPE);
                bend = Fades.clampShape(bend);
                if (mode == FADE_IN) {
                    liveIn = Math.max(0, Math.min(f - p.selFrom, region));
                    liveInShape = bend;
                } else {
                    liveOut = Math.max(0, Math.min(p.selTo - f, region));
                    liveOutShape = bend;
                }
                liveFades = Fades.set(st.tracks[liveTrack].fades, p.selFrom, p.selTo,
                        liveIn, liveOut, liveInShape, liveOutShape);
                p.invalidate();
                break;
            }
            case TRIM_L: {
                long f = (long) Math.max(0, snap(ui, frameAt(ui, px)));
                liveFrom = Math.min(f, p.selTo - Regions.MIN);
                liveTo = p.selTo;
                p.invalidate();
                break;
            }
            case TRIM_R: {
                long len = p.session().tracks[liveTrack].frames();
                long f = (long) snap(ui, frameAt(ui, px));
                liveFrom = p.selFrom;
                liveTo = Math.max(p.selFrom + Regions.MIN, Math.min(f, len));
                p.invalidate();
                break;
            }
            case REPEAT: {
                long n = Math.max(1, p.selTo - p.selFrom);
                double past = frameAt(ui, px) - p.selTo;
                // A region is often wider than the screen, so a short pull to the
                // right is already one copy; every region length beyond adds another.
                double first = Math.min(n * 0.4, 20 * ui.u * fpp(ui));
                liveCopies = past < first ? 0 : (int) Math.min(16, 1 + Math.floor((past - first) / n));
                p.invalidate();
                break;
            }
            case MOVE: {
                long n = p.selTo - p.selFrom;
                long f = (long) Math.max(0, snap(ui, frameAt(ui, px - grabOff)));
                liveFrom = f;
                liveTo = f + n;
                p.invalidate();
                break;
            }
            default:
                break;
        }
    }

    @Override public void up(Ui ui, int id, float px, float py, boolean cancelled) {
        if (id == p2) { p2 = -1; mode = DEAD; return; }
        if (id != p1) return;
        if (p2 >= 0) { p1 = p2; p1x = p2x; p2 = -1; mode = DEAD; return; }
        p1 = -1;
        int was = mode;
        mode = IDLE;
        if (cancelled) { clearLive(); return; }
        switch (was) {
            case FADE_IN:
            case FADE_OUT:
                p.host.regionFade(liveTrack, p.selFrom, p.selTo, liveIn, liveOut, liveInShape, liveOutShape);
                clearLive();
                return;
            case TRIM_L:
            case TRIM_R:
                if (liveFrom != p.selFrom || liveTo != p.selTo) {
                    p.host.regionTrim(liveTrack, p.selFrom, p.selTo, liveFrom, liveTo);
                }
                clearLive();
                return;
            case REPEAT:
                if (liveCopies > 0) p.host.regionRepeat(liveTrack, p.selFrom, p.selTo, liveCopies);
                clearLive();
                return;
            case MOVE:
                if (liveFrom != p.selFrom) p.host.regionMove(liveTrack, p.selFrom, p.selTo, liveFrom);
                clearLive();
                return;
            case SCRUB:
                break;
            default:
                clearLive();
                return;
        }
        if (travel > 6 * ui.u) return;
        if (inRuler) {
            if (ui.time - lastTap < 0.35) { lastTap = -10; toggleFit(ui); }
            else { lastTap = ui.time; p.engine.locate((long) Math.max(0, snap(ui, frameAt(ui, px)))); }
            return;
        }
        int t = laneAt(ui, py);
        if (t < 0) return;
        long f = (long) Math.max(0, frameAt(ui, px));
        if (ui.time - lastTap < 0.35) {
            // Two taps open everything that can be done to the region.
            lastTap = -10;
            pick(ui, t, f);
            p.host.openRegion(t, f);
        } else {
            lastTap = ui.time;
            pick(ui, t, f);
        }
    }

    /** The wheel turned: slide the tape, or zoom about the pointer with the control key. */
    void wheel(Ui ui, float px, float amount, boolean ctrl) {
        SessionState st = p.st();
        if (ctrl) {
            double under = frameAt(ui, px);
            double k = amount > 0 ? 1 / 1.25 : 1.25;
            st.zoom = Math.max(ZOOM_MIN, Math.min(ZOOM_MAX, st.zoom * k));
            // Keep whatever was under the pointer where it was.
            double after = frameAt(ui, px);
            p.engine.locate((long) Math.max(0, p.engine.position() + (under - after)));
        } else {
            p.engine.locate((long) Math.max(0, p.engine.position() - amount * 8 * fpp(ui) * ui.u));
        }
        p.changed();
    }

    /** The other mouse button, or a long press on a desk: open the menu for this spot. */
    void openMenuAt(Ui ui, float px, float py) {
        int t = laneAt(ui, py);
        if (t < 0) return;
        long f = (long) Math.max(0, frameAt(ui, px));
        pick(ui, t, f);
        p.host.openRegion(t, f);
    }

    /** The grid, drawn behind the tracks on a big screen. */
    void drawGrid(Gfx g, Ui ui) {
        SessionState st = p.st();
        if (!st.snap) return;
        float u = ui.u, rh = rulerH(ui);
        double fpp = fpp(ui), step = st.gridFrames();
        if (step / fpp < 7 * u) return;
        double left = frameAt(ui, x), right = frameAt(ui, x + w);
        long k0 = (long) Math.max(0, Math.ceil(left / step)), k1 = (long) Math.floor(right / step);
        double bar = st.barFrames();
        for (long k = k0; k <= k1; k++) {
            float gx = xOf(ui, k * step);
            boolean onBar = Math.abs(Math.rint(k * step / bar) * bar - k * step) < step / 2;
            g.fillRect(gx, y + rh, gx + Math.max(1, 0.7f * u), y + h,
                    Theme.alpha(ui.theme.screenInk, onBar ? 36 : 18));
        }
    }

    private void clearLive() {
        liveTrack = -1;
        liveFades = null;
        liveCopies = 0;
        p.invalidate();
    }

    /** Zooms out to show the whole song, or back to where the zoom was. */
    private void toggleFit(Ui ui) {
        SessionState st = p.st();
        if (zoomBeforeFit > 0) {
            st.zoom = zoomBeforeFit;
            zoomBeforeFit = -1;
        } else {
            long song = Math.max(p.session().songFrames(), 10L * Const.SR);
            zoomBeforeFit = st.zoom;
            st.zoom = Math.max(ZOOM_MIN, Math.min(ZOOM_MAX, song / (double) (w * 0.62f / ui.u)));
        }
        p.changed();
    }
}
