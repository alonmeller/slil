package com.alonmeller.slil.ui;

/**
 * A rotary control. Drag up or right to turn it up, down or left to turn it
 * down; tap twice to return to its resting value. While a finger is on it the
 * label shows the current value.
 */
public class Knob extends Widget {
    public interface Get { float get(); }
    public interface Set { void set(float v); }
    public interface Fmt { String text(float v); }

    public String label = "";
    public int color;
    public Get get;
    public Set set;
    public Fmt fmt;
    public float min = 0, max = 1, def = 0;
    /** The arc grows from the middle (pan, tone, speed) instead of from the left. */
    public boolean bipolar;
    /** Always show the value under the knob, not only while it is being turned. */
    public boolean showValue;
    public Runnable onChange;

    private int pid = -1;
    private float lastX, lastY, raw, travel;
    private double downAt, lastTap = -10;

    public Knob(String label, int color, float min, float max, float def, Get get, Set set, Fmt fmt) {
        this.label = label; this.color = color; this.min = min; this.max = max; this.def = def;
        this.get = get; this.set = set; this.fmt = fmt;
        bipolar = min < 0;
    }

    public boolean active() { return pid >= 0; }

    @Override public void draw(Gfx g, Ui ui) {
        Theme th = ui.theme;
        float u = ui.u, labelH = Math.min(13 * u, h * 0.3f);
        float d = Math.max(12 * u, Math.min(Math.min(w, h - labelH) - 2 * u, 64 * u)), r = d / 2;
        float cx = x + w / 2, cy = y + (h - labelH) / 2;
        float v = Math.max(0, Math.min(1, (get.get() - min) / (max - min)));
        float ringR = r - 2 * u, ringW = 3 * u;
        g.arc(cx, cy, ringR, 135, 270, ringW, th.slot);
        if (bipolar) {
            float sweep = 270 * (v - 0.5f);
            if (Math.abs(sweep) > 0.5f) g.arc(cx, cy, ringR, 270, sweep, ringW, color);
            else g.fillCircle(cx, cy - ringR, 1.6f * u, color);
        } else if (v > 0.002f) {
            g.arc(cx, cy, ringR, 135, 270 * v, ringW, color);
        }
        float faceR = r - 6.5f * u;
        g.fillCircle(cx, cy, faceR, active() ? th.faceDown : th.face);
        g.strokeCircle(cx, cy, faceR, 1.3f * u, th.ink);
        double a = Math.toRadians(135 + 270 * v);
        float dx = (float) Math.cos(a), dy = (float) Math.sin(a);
        g.line(cx + dx * faceR * 0.38f, cy + dy * faceR * 0.38f, cx + dx * (faceR - 2.2f * u), cy + dy * (faceR - 2.2f * u), 2.2f * u, th.ink);
        boolean val = (active() || showValue) && fmt != null;
        String t = val ? fmt.text(get.get()) : label;
        float size = Math.min(9.5f * u, labelH * 0.82f);
        g.text(Ui.fit(g, t, w, size, Gfx.MEDIUM), cx, y + h - labelH / 2, size, active() ? th.ink : th.inkSoft, Gfx.CENTER, Gfx.MEDIUM);
    }

    @Override public boolean down(Ui ui, int id, float px, float py) {
        if (pid >= 0) return false;
        pid = id; lastX = px; lastY = py; travel = 0; downAt = ui.time;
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
        float dx = px - lastX, dy = lastY - py;
        lastX = px; lastY = py;
        travel += Math.abs(dx) + Math.abs(dy);
        if (travel < 3 * ui.u) return;
        raw += (dy + dx * 0.6f) / (170 * ui.u) * (max - min);
        raw = Math.max(min, Math.min(max, raw));
        float v = raw;
        if (bipolar && Math.abs(v - (min + max) / 2) < 0.035f * (max - min)) v = (min + max) / 2;   // rest in the middle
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
