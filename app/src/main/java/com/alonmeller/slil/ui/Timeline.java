package com.alonmeller.slil.ui;

import com.alonmeller.slil.core.Const;
import com.alonmeller.slil.core.engine.Engine;
import com.alonmeller.slil.core.io.PeakData;
import com.alonmeller.slil.core.model.Regions;
import com.alonmeller.slil.core.model.Session;
import com.alonmeller.slil.core.model.SessionState;

/**
 * The tape window: a ruler with the two marks, and the four tracks as
 * waveforms. The playback head stays put and the tape slides under it.
 * Drag to move the tape, pinch to zoom, drag a mark to move it, tap the ruler
 * to jump there, tap the tracks twice to see the whole song.
 */
public class Timeline extends Widget {
    public static final double ZOOM_MIN = 24, ZOOM_MAX = 400000;

    private final Panel p;
    private static final int IDLE = 0, SCRUB = 1, MARK_A = 2, MARK_B = 3, PINCH = 4, DEAD = 5;
    /** How long a finger must rest on the tape to open the editing menu. */
    private static final double HOLD = 0.5;
    private int mode;
    private int p1 = -1, p2 = -1;
    private float p1x, p2x, startX, travel, grabOff;
    private double startPos, pinchZoom, lastTap = -10, zoomBeforeFit = -1, downAt;
    private float downY;
    private float pinchDist;
    private boolean inRuler;
    private float[] pts = new float[4096];

    public Timeline(Panel p) { this.p = p; }

    @Override public void tick(Ui ui, float dt) {
        // Resting a finger on a track opens the menu for the region under it.
        if (mode == SCRUB && !inRuler && p1 >= 0 && travel <= 6 * ui.u && ui.time - downAt > HOLD) {
            mode = DEAD;
            int t = laneAt(ui, downY);
            long f = (long) Math.max(0, frameAt(ui, p1x));
            if (t >= 0) {
                pick(ui, t, f);
                p.host.openRegion(t, f);
            } else {
                p.host.openEdit(-1);
            }
        }
    }

    /** Which track's lane a point falls in, or -1 for the ruler. */
    private int laneAt(Ui ui, float py) {
        float rh = rulerH(ui);
        if (py < y + rh) return -1;
        int t = (int) ((py - y - rh) / ((h - rh) / Const.TRACKS));
        return t < 0 ? -1 : Math.min(Const.TRACKS - 1, t);
    }

    /** Marks the region under a point as the one being worked on. */
    private void pick(Ui ui, int track, long frame) {
        Session s = p.session();
        long len = s.tracks[track].frames();
        if (len == 0) { p.clearSelection(); return; }
        long[] r = Regions.at(p.st().tracks[track].splits, len, frame);
        if (r != null) p.select(track, r[0], r[1]);
    }

    private float rulerH(Ui ui) { return 20 * ui.u; }
    private float headX() { return x + w * 0.34f; }
    private double fpp(Ui ui) { return p.st().zoom / ui.u; }
    private double frameAt(Ui ui, float px) { return p.engine.position() + (px - headX()) * fpp(ui); }
    private float xOf(Ui ui, double frame) { return (float) (headX() + (frame - p.engine.position()) / fpp(ui)); }

    @Override public void draw(Gfx g, Ui ui) {
        Theme th = ui.theme;
        SessionState st = p.st();
        Session s = p.session();
        Engine e = p.engine;
        float u = ui.u, rh = rulerH(ui), hx = headX();
        double fpp = fpp(ui), pos = e.position();
        float laneH = (h - rh) / Const.TRACKS;
        g.save();
        g.clip(x, y, x + w, y + h);

        // Before the start of the tape there is nothing: draw it darker.
        float x0 = xOf(ui, 0);
        if (x0 > x) g.fillRect(x, y + rh, Math.min(x0, x + w), y + h, Theme.mix(th.screen, 0xFF000000, 0.45f));

        drawRuler(g, ui, st, fpp, pos);

        boolean anySolo = false;
        for (int t = 0; t < Const.TRACKS; t++) anySolo |= st.tracks[t].solo;
        boolean recording = e.state() == Engine.RECORDING;
        float step = Math.max(1.5f, 2 * u);
        for (int t = 0; t < Const.TRACKS; t++) {
            float ly = y + rh + t * laneH, cy = ly + laneH / 2;
            g.fillRect(x, ly, x + w, ly + Math.max(1, 0.7f * u), th.screenGrid);
            boolean armed = st.tracks[t].arm;
            if (armed && recording) g.fillRect(x, ly + 1, x + w, ly + laneH, Theme.alpha(th.rec, 38));
            boolean heard = !st.tracks[t].mute && (!anySolo || st.tracks[t].solo);
            int col = heard ? th.track[t] : Theme.alpha(th.track[t], 90);
            PeakData pk = s.tracks[t].peaks;
            long len = pk.frames();
            // Where this track is cut into regions, and which one was last touched.
            if (len > 0) {
                long[] splits = Regions.inside(st.tracks[t].splits, len);
                boolean picked = p.selTrack == t;
                if (picked) {
                    float ra = xOf(ui, p.selFrom), rb = xOf(ui, p.selTo);
                    if (rb > x && ra < x + w) {
                        float l = Math.max(x, ra), r = Math.min(x + w, rb);
                        g.fillRect(l, ly + 1, r, ly + laneH, Theme.alpha(th.track[t], 44));
                        if (ra > x) g.fillRect(ra, ly + 1, ra + Math.max(1, 1.4f * u), ly + laneH, th.track[t]);
                        if (rb < x + w) g.fillRect(rb - Math.max(1, 1.4f * u), ly + 1, rb, ly + laneH, th.track[t]);
                    }
                }
                for (long sp : splits) {
                    float bx = xOf(ui, sp);
                    if (bx <= x || bx >= x + w) continue;
                    g.fillRect(bx, ly + 2 * u, bx + Math.max(1, 0.8f * u), ly + laneH - 2 * u, Theme.alpha(th.screenInk, 110));
                }
            }
            int n = 0;
            float amp = laneH / 2 - 2 * u;
            for (float px = x; px < x + w && len > 0; px += step) {
                double f0 = pos + (px - hx) * fpp, f1 = f0 + step * fpp;
                if (f1 <= 0) continue;
                if (f0 >= len) break;
                float a = pk.peak((long) Math.max(0, f0), (long) Math.max(1, Math.ceil(f1)));
                if (a <= 0) continue;
                float hgt = Math.max(0.6f * u, (float) Math.pow(a, 0.55) * amp);
                if (n + 4 > pts.length) pts = java.util.Arrays.copyOf(pts, pts.length * 2);
                float mx = px + step / 2;
                pts[n++] = mx; pts[n++] = cy - hgt; pts[n++] = mx; pts[n++] = cy + hgt;
            }
            if (n > 0) g.lines(pts, n, step * 0.72f, col);
            else if (len == 0) g.line(Math.max(x0, x), cy, x + w, cy, Math.max(1, 0.7f * u), th.screenGrid);
            // Track number, and a red dot when the track is armed.
            g.text(String.valueOf(t + 1), x + 8 * u, ly + 9 * u, 9 * u, armed ? th.rec : th.screenSoft, Gfx.CENTER, Gfx.BOLD);
            if (armed) g.fillCircle(x + 8 * u, ly + 20 * u, 2.6f * u, th.rec);
        }

        // End of the song.
        long song = s.songFrames();
        if (song > 0) {
            float xe = xOf(ui, song);
            if (xe > x && xe < x + w) g.fillRect(xe, y + rh, xe + Math.max(1, u), y + h, th.screenFaint);
        }

        // Marks reach down through the tracks.
        if (st.markA >= 0) {
            int mc = markColor(th, st);
            float xa = xOf(ui, st.markA);
            if (xa > x - 2 && xa < x + w) g.fillRect(xa, y + rh, xa + Math.max(1, u), y + h, Theme.alpha(mc, 150));
            if (st.markB > st.markA) {
                float xb = xOf(ui, st.markB);
                if (xb > x - 2 && xb < x + w) g.fillRect(xb, y + rh, xb + Math.max(1, u), y + h, Theme.alpha(mc, 150));
            }
        }

        // The head.
        g.fillRect(hx - 0.8f * u, y + rh - 3 * u, hx + 0.8f * u, y + h, th.screenInk);
        float[] tri = {hx - 5 * u, y + rh - 8 * u, hx + 5 * u, y + rh - 8 * u, hx, y + rh - 1 * u};
        g.poly(tri, 3, th.screenInk);
        g.restore();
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
            double step = steps[si] * Const.SR, minor = step / subs[si];
            long k0 = (long) Math.max(0, Math.ceil(fl / minor)), k1 = (long) Math.floor(fr / minor);
            for (long k = k0; k <= k1; k++) {
                float tx = (float) (hx + (k * minor - pos) / fpp);
                boolean major = k % subs[si] == 0;
                g.fillRect(tx, base - (major ? 7 : 3) * u, tx + Math.max(1, 0.8f * u), base, major ? th.screenSoft : th.screenFaint);
                if (major) g.text(clock(k * minor / Const.SR, steps[si] < 1), tx + 3 * u, y + 7 * u, 8.5f * u, th.screenSoft, Gfx.LEFT, Gfx.MEDIUM);
            }
        }
        // The two marks and the stretch between them.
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
        if (!(st.click || st.barsCounter)) return frame;
        double beat = st.beatFrames();
        double near = Math.rint(frame / beat) * beat;
        return Math.abs(near - frame) / fpp(ui) < 10 * ui.u ? near : frame;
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
            }
            return true;
        }
        if (p2 < 0) {
            p2 = id; p2x = px;
            mode = PINCH;
            pinchDist = Math.max(24 * ui.u, Math.abs(p2x - p1x));
            pinchZoom = st.zoom;
            return true;
        }
        return false;
    }

    @Override public void move(Ui ui, int id, float px, float py) {
        SessionState st = p.st();
        if (id == p1) p1x = px; else if (id == p2) p2x = px; else return;
        switch (mode) {
            case SCRUB:
                if (id != p1) break;
                travel = Math.max(travel, Math.abs(px - startX));
                if (travel > 6 * ui.u) {
                    double np = startPos - (px - startX) * fpp(ui);
                    p.engine.locate((long) Math.max(0, np));
                }
                break;
            case MARK_A: {
                travel = Math.max(travel, Math.abs(px - startX));
                long f = (long) Math.max(0, snap(ui, frameAt(ui, px - grabOff)));
                if (st.markB > 0) f = Math.min(f, st.markB - Const.SR / 5);
                st.markA = Math.max(0, f);
                p.changed();
                break;
            }
            case MARK_B: {
                travel = Math.max(travel, Math.abs(px - startX));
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
            default:
                break;
        }
    }

    @Override public void up(Ui ui, int id, float px, float py, boolean cancelled) {
        if (id == p2) { p2 = -1; mode = DEAD; return; }
        if (id != p1) return;
        if (p2 >= 0) { p1 = p2; p1x = p2x; p2 = -1; mode = DEAD; return; }
        p1 = -1;
        boolean tap = mode == SCRUB && travel <= 6 * ui.u && !cancelled;
        mode = IDLE;
        if (!tap) return;
        if (inRuler) {
            p.engine.locate((long) Math.max(0, snap(ui, frameAt(ui, px))));
        } else if (ui.time - lastTap < 0.35) {
            lastTap = -10;
            toggleFit(ui);
        } else {
            lastTap = ui.time;
            int t = laneAt(ui, py);
            if (t >= 0) pick(ui, t, (long) Math.max(0, frameAt(ui, px)));
        }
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
