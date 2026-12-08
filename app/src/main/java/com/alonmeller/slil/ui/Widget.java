package com.alonmeller.slil.ui;

/** Something on the panel that draws itself and may react to fingers. */
public abstract class Widget {
    public float x, y, w, h;
    public boolean visible = true;

    public void bounds(float x, float y, float w, float h) { this.x = x; this.y = y; this.w = w; this.h = h; }

    public boolean contains(float px, float py) { return px >= x && px < x + w && py >= y && py < y + h; }

    public abstract void draw(Gfx g, Ui ui);

    /** A finger went down inside. Return true to follow this finger until it lifts. */
    public boolean down(Ui ui, int id, float px, float py) { return false; }
    public void move(Ui ui, int id, float px, float py) { }
    public void up(Ui ui, int id, float px, float py, boolean cancelled) { }
    /** Called once per frame while the panel is animating. */
    public void tick(Ui ui, float dt) { }
}
