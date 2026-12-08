package com.alonmeller.slil.ui;

import java.util.ArrayList;
import java.util.List;

/**
 * The panel as a whole: holds the widgets, routes each finger to the widget
 * it landed on, and knows the scale and colours. One unit ({@link #u}) is one
 * density-independent pixel of the reference layout.
 */
public class Ui {
    public Theme theme = Theme.light();
    /** Pixels per layout unit. */
    public float u = 1;
    public float width, height;
    /** Seconds since the panel was created; advanced by {@link #frame}. */
    public double time;

    protected final List<Widget> widgets = new ArrayList<>();
    private final Widget[] captured = new Widget[16];
    private boolean dirty = true;

    public void add(Widget w) { widgets.add(w); }

    public void clear() {
        widgets.clear();
        java.util.Arrays.fill(captured, null);
    }

    /** Asks for a redraw. */
    public void invalidate() { dirty = true; }

    public boolean takeDirty() { boolean d = dirty; dirty = false; return d; }

    public boolean anyPointerDown() {
        for (Widget w : captured) if (w != null) return true;
        return false;
    }

    public void pointerDown(int id, float px, float py) {
        if (id < 0 || id >= captured.length) return;
        for (int i = widgets.size() - 1; i >= 0; i--) {
            Widget w = widgets.get(i);
            if (w.visible && w.contains(px, py)) {
                if (w.down(this, id, px, py)) captured[id] = w;
                break;
            }
        }
        invalidate();
    }

    public void pointerMove(int id, float px, float py) {
        if (id < 0 || id >= captured.length || captured[id] == null) return;
        captured[id].move(this, id, px, py);
        invalidate();
    }

    public void pointerUp(int id, float px, float py, boolean cancelled) {
        if (id < 0 || id >= captured.length || captured[id] == null) return;
        Widget w = captured[id];
        captured[id] = null;
        w.up(this, id, px, py, cancelled);
        invalidate();
    }

    public void cancelAll() {
        for (int i = 0; i < captured.length; i++) {
            if (captured[i] != null) { Widget w = captured[i]; captured[i] = null; w.up(this, i, 0, 0, true); }
        }
        invalidate();
    }

    /** Advances time by {@code dt} seconds and lets the widgets animate. */
    public void frame(float dt) {
        time += dt;
        for (int i = 0; i < widgets.size(); i++) {
            Widget w = widgets.get(i);
            if (w.visible) w.tick(this, dt);
        }
    }

    public void draw(Gfx g) {
        g.fillRect(0, 0, width, height, theme.panel);
        for (int i = 0; i < widgets.size(); i++) {
            Widget w = widgets.get(i);
            if (w.visible) w.draw(g, this);
        }
    }

    /** Shortens text with an ellipsis so it fits {@code max} pixels. */
    public static String fit(Gfx g, String s, float max, float size, int weight) {
        if (s == null) return "";
        if (g.textWidth(s, size, weight) <= max) return s;
        int n = s.length();
        while (n > 1 && g.textWidth(s.substring(0, n) + "…", size, weight) > max) n--;
        return s.substring(0, n) + "…";
    }
}
