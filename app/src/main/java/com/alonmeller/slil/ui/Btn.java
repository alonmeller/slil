package com.alonmeller.slil.ui;

/** A push button with a word or a symbol on it. It can light up, and can react to a long press. */
public class Btn extends Widget {
    public interface Bool { boolean get(); }

    public static final int NONE = 0, PLAY = 1, STOP = 2, REC = 3, RTZ = 4, REW = 5, FF = 6, MENU = 7, UNDO = 8, REDO = 9;

    public String text;
    public int icon;
    public float textSize = 10;
    public int litColor;
    /** Symbol colour when not lit; 0 = the normal ink. */
    public int tint;
    public Bool lit, enabled;
    /** Draw without a frame (for quiet controls on the top bar). */
    public boolean flat;
    public Runnable onTap, onLong, onPress, onRelease;

    private boolean pressed, longFired;
    private double downAt;

    public Btn(String text, int icon) { this.text = text; this.icon = icon; }

    public boolean isPressed() { return pressed; }

    @Override public void tick(Ui ui, float dt) {
        if (pressed && onLong != null && !longFired && ui.time - downAt > 0.45) {
            longFired = true;
            onLong.run();
        }
    }

    @Override public void draw(Gfx g, Ui ui) {
        Theme th = ui.theme;
        float u = ui.u;
        boolean on = lit != null && lit.get();
        boolean able = enabled == null || enabled.get();
        float rad = Math.min(8 * u, h / 2);
        if (on) {
            g.fillRound(x, y, x + w, y + h, rad, pressed ? Theme.mix(litColor, th.ink, 0.25f) : litColor);
        } else if (!flat) {
            g.fillRound(x, y, x + w, y + h, rad, pressed ? th.faceDown : th.face);
            g.strokeRound(x, y, x + w, y + h, rad, 1.2f * u, able ? th.ink : th.inkFaint);
        } else if (pressed) {
            g.fillRound(x, y, x + w, y + h, rad, th.faceDown);
        }
        int c = on ? 0xFFFFFFFF : (!able ? th.inkFaint : (tint != 0 ? tint : th.ink));
        float cx = x + w / 2, cy = y + h / 2;
        if (icon != NONE) drawIcon(g, cx, cy, Math.min(w, h) * 0.5f, c, u);
        else if (text != null) g.text(text, cx, cy, textSize * u, c, Gfx.CENTER, Gfx.BOLD);
    }

    private final float[] tri = new float[6];

    private void tri(Gfx g, float x1, float y1, float x2, float y2, float x3, float y3, int c) {
        tri[0] = x1; tri[1] = y1; tri[2] = x2; tri[3] = y2; tri[4] = x3; tri[5] = y3;
        g.poly(tri, 3, c);
    }

    private void drawIcon(Gfx g, float cx, float cy, float s, int c, float u) {
        switch (icon) {
            case PLAY:
                tri(g, cx - 0.30f * s, cy - 0.42f * s, cx - 0.30f * s, cy + 0.42f * s, cx + 0.44f * s, cy, c);
                break;
            case STOP:
                g.fillRound(cx - 0.34f * s, cy - 0.34f * s, cx + 0.34f * s, cy + 0.34f * s, 0.06f * s, c);
                break;
            case REC:
                g.fillCircle(cx, cy, 0.38f * s, c);
                break;
            case RTZ:
                g.fillRect(cx - 0.42f * s, cy - 0.38f * s, cx - 0.28f * s, cy + 0.38f * s, c);
                tri(g, cx + 0.42f * s, cy - 0.38f * s, cx + 0.42f * s, cy + 0.38f * s, cx - 0.22f * s, cy, c);
                break;
            case REW:
                tri(g, cx - 0.02f * s, cy - 0.34f * s, cx - 0.02f * s, cy + 0.34f * s, cx - 0.52f * s, cy, c);
                tri(g, cx + 0.48f * s, cy - 0.34f * s, cx + 0.48f * s, cy + 0.34f * s, cx - 0.02f * s, cy, c);
                break;
            case FF:
                tri(g, cx + 0.02f * s, cy - 0.34f * s, cx + 0.02f * s, cy + 0.34f * s, cx + 0.52f * s, cy, c);
                tri(g, cx - 0.48f * s, cy - 0.34f * s, cx - 0.48f * s, cy + 0.34f * s, cx + 0.02f * s, cy, c);
                break;
            case MENU:
                for (int i = -1; i <= 1; i++) g.line(cx - 0.36f * s, cy + i * 0.26f * s, cx + 0.36f * s, cy + i * 0.26f * s, 1.8f * u, c);
                break;
            case UNDO:
            case REDO: {
                // A three-quarter circle with an arrow head at its open end.
                float m = icon == UNDO ? 1 : -1, r = 0.30f * s;
                float start = icon == UNDO ? 200 : -20, sweep = icon == UNDO ? 250 : -250;
                g.arc(cx, cy + 0.04f * s, r, start, sweep, 1.8f * u, c);
                double a = Math.toRadians(start);
                float px = cx + (float) Math.cos(a) * r, py = cy + 0.04f * s + (float) Math.sin(a) * r;
                tri(g, px - m * 0.22f * s, py - 0.02f * s, px + m * 0.10f * s, py - 0.26f * s, px + m * 0.16f * s, py + 0.10f * s, c);
                break;
            }
            default:
                break;
        }
    }

    @Override public boolean down(Ui ui, int id, float px, float py) {
        if (pressed) return false;
        if (enabled != null && !enabled.get()) return false;
        pressed = true; longFired = false; downAt = ui.time;
        if (onPress != null) onPress.run();
        return true;
    }

    @Override public void up(Ui ui, int id, float px, float py, boolean cancelled) {
        pressed = false;
        if (onRelease != null) onRelease.run();
        if (!cancelled && !longFired && contains(px, py) && onTap != null) onTap.run();
    }
}
