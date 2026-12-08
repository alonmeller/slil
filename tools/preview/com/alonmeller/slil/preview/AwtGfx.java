package com.alonmeller.slil.preview;

import com.alonmeller.slil.ui.Gfx;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayDeque;

/** Draws the panel into an image, so tests can check the screens without a phone. */
public final class AwtGfx implements Gfx {
    public final BufferedImage image;
    private final Graphics2D g;
    private final ArrayDeque<Shape> clips = new ArrayDeque<>();
    /** Every piece of text drawn, for tests that look for labels. */
    public final StringBuilder texts = new StringBuilder();
    /** The same text without separators, so digits drawn one by one can be found. */
    public final StringBuilder raw = new StringBuilder();

    public AwtGfx(int w, int h) {
        image = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
    }

    private void color(int c) { g.setColor(new Color(c, true)); }

    @Override public void save() { clips.push(g.getClip() == null ? new Rectangle2D.Float(0, 0, image.getWidth(), image.getHeight()) : g.getClip()); }
    @Override public void restore() { g.setClip(clips.pop()); }
    @Override public void clip(float l, float t, float r, float b) { g.clip(new Rectangle2D.Float(l, t, r - l, b - t)); }

    @Override public void fillRect(float l, float t, float r, float b, int c) {
        color(c); g.fill(new Rectangle2D.Float(l, t, r - l, b - t));
    }
    @Override public void fillRound(float l, float t, float r, float b, float rad, int c) {
        color(c); g.fill(new RoundRectangle2D.Float(l, t, r - l, b - t, rad * 2, rad * 2));
    }
    @Override public void strokeRound(float l, float t, float r, float b, float rad, float w, int c) {
        color(c); g.setStroke(new BasicStroke(w));
        g.draw(new RoundRectangle2D.Float(l + w / 2, t + w / 2, r - l - w, b - t - w, rad * 2 - w, rad * 2 - w));
    }
    @Override public void fillCircle(float cx, float cy, float r, int c) {
        color(c); g.fill(new Ellipse2D.Float(cx - r, cy - r, 2 * r, 2 * r));
    }
    @Override public void strokeCircle(float cx, float cy, float r, float w, int c) {
        color(c); g.setStroke(new BasicStroke(w));
        g.draw(new Ellipse2D.Float(cx - r, cy - r, 2 * r, 2 * r));
    }
    @Override public void line(float x1, float y1, float x2, float y2, float w, int c) {
        color(c); g.setStroke(new BasicStroke(w, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(new Line2D.Float(x1, y1, x2, y2));
    }
    @Override public void lines(float[] p, int n, float w, int c) {
        color(c); g.setStroke(new BasicStroke(w, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER));
        for (int i = 0; i + 3 < n; i += 4) g.draw(new Line2D.Float(p[i], p[i + 1], p[i + 2], p[i + 3]));
    }
    @Override public void arc(float cx, float cy, float r, float start, float sweep, float w, int c) {
        color(c); g.setStroke(new BasicStroke(w, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        // Java2D measures angles counter-clockwise; the panel (like Android) clockwise.
        g.draw(new Arc2D.Float(cx - r, cy - r, 2 * r, 2 * r, -start, -sweep, Arc2D.OPEN));
    }
    @Override public void poly(float[] xy, int points, int c) {
        color(c);
        Path2D.Float p = new Path2D.Float();
        p.moveTo(xy[0], xy[1]);
        for (int i = 1; i < points; i++) p.lineTo(xy[i * 2], xy[i * 2 + 1]);
        p.closePath();
        g.fill(p);
    }

    private Font font(String s, float size, int weight) {
        boolean hebrew = false;
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) >= 0x0590 && s.charAt(i) <= 0x05FF) hebrew = true;
        String family = hebrew ? "DejaVu Sans" : (weight == BOLD ? "Inter SemiBold" : weight == MEDIUM ? "Inter Medium" : "Inter");
        return new Font(family, hebrew && weight == BOLD ? Font.BOLD : Font.PLAIN, 1).deriveFont(size);
    }

    @Override public void text(String s, float x, float cy, float size, int c, int align, int weight) {
        if (s == null || s.isEmpty()) return;
        texts.append(s).append('\n');
        raw.append(s);
        color(c);
        Font f = font(s, size, weight);
        g.setFont(f);
        float w = (float) f.getStringBounds(s, g.getFontRenderContext()).getWidth();
        float left = align == CENTER ? x - w / 2 : align == RIGHT ? x - w : x;
        g.drawString(s, left, cy + size * 0.36f);
    }
    @Override public float textWidth(String s, float size, int weight) {
        if (s == null || s.isEmpty()) return 0;
        return (float) font(s, size, weight).getStringBounds(s, g.getFontRenderContext()).getWidth();
    }
}
