package com.alonmeller.slil.ui;

/**
 * A stand-in for the real canvas: it draws nothing but records every piece of
 * text, so tests can check what a screen says without needing a phone.
 * Text widths follow a simple rule, close enough for layout checks.
 */
public final class TestGfx implements Gfx {
    public final StringBuilder texts = new StringBuilder();
    /** The same text without separators, so digits drawn one by one can be found. */
    public final StringBuilder raw = new StringBuilder();
    public int shapes;

    @Override public void save() { }
    @Override public void restore() { }
    @Override public void clip(float l, float t, float r, float b) { }
    @Override public void fillRect(float l, float t, float r, float b, int c) { shapes++; }
    @Override public void fillRound(float l, float t, float r, float b, float rad, int c) { shapes++; }
    @Override public void strokeRound(float l, float t, float r, float b, float rad, float w, int c) { shapes++; }
    @Override public void fillCircle(float cx, float cy, float r, int c) { shapes++; }
    @Override public void strokeCircle(float cx, float cy, float r, float w, int c) { shapes++; }
    @Override public void line(float x1, float y1, float x2, float y2, float w, int c) { shapes++; }
    @Override public void lines(float[] p, int n, float w, int c) { shapes++; }
    @Override public void arc(float cx, float cy, float r, float s, float sw, float w, int c) { shapes++; }
    @Override public void poly(float[] xy, int points, int c) { shapes++; }

    @Override public void text(String s, float x, float cy, float size, int c, int align, int weight) {
        if (s == null || s.isEmpty()) return;
        texts.append(s).append('\n');
        raw.append(s);
        shapes++;
    }

    @Override public float textWidth(String s, float size, int weight) {
        if (s == null) return 0;
        float w = 0;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == ' ') w += 0.3f;
            else if (ch >= 'A' && ch <= 'Z') w += 0.64f;
            else if ("iljt.,:'\u2026".indexOf(ch) >= 0) w += 0.3f;
            else w += 0.54f;
        }
        return w * size;
    }
}
