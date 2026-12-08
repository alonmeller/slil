package com.alonmeller.slil.ui;

/** A vertical fader with a level meter beside it. Drag anywhere on it; tap twice for 0 dB. */
public class Fader extends Widget {
    public Knob.Get get;
    public Knob.Set set;
    /** Returns the loudest sample since the last call (1 = full scale). */
    public Knob.Get meter;
    public int color;
    public float def = 0.75f;
    public Runnable onChange;

    private int pid = -1;
    private float lastY, raw, travel;
    private double downAt, lastTap = -10;
    private float level, hold;
    private double clipUntil;

    public Fader(int color, Knob.Get get, Knob.Set set, Knob.Get meter) {
        this.color = color; this.get = get; this.set = set; this.meter = meter;
    }

    /** Maps a linear level to the height of the meter: -48 dB .. +3 dB. */
    public static float meterHeight(float peak) {
        if (peak <= 0.004f) return 0;
        float db = (float) (20 * Math.log10(peak));
        return Math.max(0, Math.min(1, (db + 48) / 51f));
    }

    private float capHalf(Ui ui) { return 9 * ui.u; }

    @Override public void tick(Ui ui, float dt) {
        if (meter == null) return;
        float p = meter.get();
        if (p >= 1f) clipUntil = ui.time + 1.2;
        float fall = (float) Math.exp(-dt / 0.28);
        level = Math.max(p, level * fall);
        if (level < 0.001f) level = 0;
        hold = Math.max(level, hold - dt * 0.35f * Math.max(hold, 0.05f));
    }

    @Override public void draw(Gfx g, Ui ui) {
        Theme th = ui.theme;
        float u = ui.u, ch = capHalf(ui);
        boolean meterOn = meter != null;
        float sx = meterOn ? x + w * 0.36f : x + w / 2;
        float top = y + ch + 2 * u, bottom = y + h - ch - 2 * u, len = bottom - top;
        // The groove the cap slides in.
        g.fillRound(sx - 3f * u, top - 4 * u, sx + 3f * u, bottom + 4 * u, 3f * u, th.slot);
        g.fillRound(sx - 1.2f * u, top - 2 * u, sx + 1.2f * u, bottom + 2 * u, 1.2f * u, Theme.mix(th.slot, th.ink, 0.25f));
        // One mark for 0 dB, so the resting point is easy to find.
        float uy = bottom - len * def;
        g.fillRect(sx - 10 * u, uy - 0.6f * u, sx - 5 * u, uy + 0.6f * u, th.inkFaint);
        if (meterOn) {
            float mx = x + w - 7.5f * u, mw = 5 * u;
            float mtop = top - 4 * u, mbot = bottom + 4 * u;
            g.fillRound(mx, mtop, mx + mw, mbot, 2.5f * u, th.slot);
            float mh = meterHeight(level) * (mbot - mtop);
            boolean clip = ui.time < clipUntil;
            if (mh > 1) g.fillRound(mx, mbot - mh, mx + mw, mbot, 2.5f * u, clip ? th.rec : color);
            float hh = meterHeight(hold) * (mbot - mtop);
            if (hh > 2 * u) g.fillRect(mx, mbot - hh, mx + mw, mbot - hh + 1.6f * u, clip ? th.rec : th.ink);
        }
        float v = Math.max(0, Math.min(1, get.get()));
        float cy = bottom - len * v, cw = Math.min(14 * u, w * 0.34f);
        boolean held = pid >= 0;
        g.fillRound(sx - cw, cy - ch, sx + cw, cy + ch, 3.5f * u, held ? th.inkSoft : th.ink);
        g.line(sx - cw + 4 * u, cy, sx + cw - 4 * u, cy, 1.8f * u, Theme.alpha(th.face, 210));
    }

    @Override public boolean down(Ui ui, int id, float px, float py) {
        if (pid >= 0) return false;
        pid = id; lastY = py; travel = 0; downAt = ui.time;
        raw = get.get();
        if (ui.time - lastTap < 0.35) {
            set.set(def);
            raw = def;
            lastTap = -10;
            if (onChange != null) onChange.run();
        }
        return true;
    }

    @Override public void move(Ui ui, int id, float px, float py) {
        if (id != pid) return;
        float dy = lastY - py;
        lastY = py;
        travel += Math.abs(dy);
        if (travel < 3 * ui.u) return;
        float len = h - 2 * capHalf(ui) - 4 * ui.u;
        raw = Math.max(0, Math.min(1, raw + dy / len));
        float v = raw;
        if (Math.abs(v - def) < 0.012f) v = def;       // settle on 0 dB
        if (v != get.get()) {
            set.set(v);
            if (onChange != null) onChange.run();
        }
    }

    @Override public void up(Ui ui, int id, float px, float py, boolean cancelled) {
        if (id != pid) return;
        pid = -1;
        if (!cancelled && travel < 6 * ui.u && ui.time - downAt < 0.3) lastTap = ui.time;
    }
}
