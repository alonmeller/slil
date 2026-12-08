package com.alonmeller.slil.ui;

/**
 * The few drawing operations the panel needs. The app draws through this on
 * an Android canvas; tests draw the same screens into an image.
 * Colours are 0xAARRGGBB. Angles are in degrees, clockwise from 3 o'clock.
 */
public interface Gfx {
    int LEFT = 0, CENTER = 1, RIGHT = 2;
    int REGULAR = 0, MEDIUM = 1, BOLD = 2;

    void save();
    void restore();
    void clip(float l, float t, float r, float b);

    void fillRect(float l, float t, float r, float b, int color);
    void fillRound(float l, float t, float r, float b, float radius, int color);
    void strokeRound(float l, float t, float r, float b, float radius, float width, int color);
    void fillCircle(float cx, float cy, float r, int color);
    void strokeCircle(float cx, float cy, float r, float width, int color);
    /** A line with round ends. */
    void line(float x1, float y1, float x2, float y2, float width, int color);
    /** Many separate segments at once: {@code pts} holds x1,y1,x2,y2 for each. */
    void lines(float[] pts, int floats, float width, int color);
    void arc(float cx, float cy, float r, float startDeg, float sweepDeg, float width, int color);
    void poly(float[] xy, int points, int color);

    /** Draws text; {@code cy} is the vertical middle of the capital letters. */
    void text(String s, float x, float cy, float size, int color, int align, int weight);
    float textWidth(String s, float size, int weight);
}
