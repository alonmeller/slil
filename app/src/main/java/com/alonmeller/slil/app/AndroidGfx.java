package com.alonmeller.slil.app;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;

import com.alonmeller.slil.ui.Gfx;

/** Draws the panel on an Android canvas. */
public final class AndroidGfx implements Gfx {
    private Canvas c;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final Path path = new Path();
    private final Typeface[] faces = new Typeface[3];
    private final Paint.FontMetrics fm = new Paint.FontMetrics();

    public AndroidGfx() {
        fill.setStyle(Paint.Style.FILL);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        faces[REGULAR] = Typeface.create("sans-serif", Typeface.NORMAL);
        faces[MEDIUM] = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        faces[BOLD] = Typeface.create("sans-serif-medium", Typeface.BOLD);
        text.setSubpixelText(true);
    }

    public void begin(Canvas canvas) { c = canvas; }

    @Override public void save() { c.save(); }
    @Override public void restore() { c.restore(); }
    @Override public void clip(float l, float t, float rr, float b) { c.clipRect(l, t, rr, b); }

    @Override public void fillRect(float l, float t, float rr, float b, int color) {
        fill.setColor(color);
        c.drawRect(l, t, rr, b, fill);
    }
    @Override public void fillRound(float l, float t, float rr, float b, float rad, int color) {
        fill.setColor(color);
        r.set(l, t, rr, b);
        c.drawRoundRect(r, rad, rad, fill);
    }
    @Override public void strokeRound(float l, float t, float rr, float b, float rad, float w, int color) {
        stroke.setColor(color);
        stroke.setStrokeWidth(w);
        r.set(l + w / 2, t + w / 2, rr - w / 2, b - w / 2);
        c.drawRoundRect(r, rad - w / 2, rad - w / 2, stroke);
    }
    @Override public void fillCircle(float cx, float cy, float rad, int color) {
        fill.setColor(color);
        c.drawCircle(cx, cy, rad, fill);
    }
    @Override public void strokeCircle(float cx, float cy, float rad, float w, int color) {
        stroke.setColor(color);
        stroke.setStrokeWidth(w);
        c.drawCircle(cx, cy, rad, stroke);
    }
    @Override public void line(float x1, float y1, float x2, float y2, float w, int color) {
        stroke.setColor(color);
        stroke.setStrokeWidth(w);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        c.drawLine(x1, y1, x2, y2, stroke);
    }
    @Override public void lines(float[] pts, int n, float w, int color) {
        stroke.setColor(color);
        stroke.setStrokeWidth(w);
        stroke.setStrokeCap(Paint.Cap.BUTT);
        c.drawLines(pts, 0, n, stroke);
        stroke.setStrokeCap(Paint.Cap.ROUND);
    }
    @Override public void arc(float cx, float cy, float rad, float start, float sweep, float w, int color) {
        stroke.setColor(color);
        stroke.setStrokeWidth(w);
        r.set(cx - rad, cy - rad, cx + rad, cy + rad);
        c.drawArc(r, start, sweep, false, stroke);
    }
    @Override public void poly(float[] xy, int points, int color) {
        fill.setColor(color);
        path.rewind();
        path.moveTo(xy[0], xy[1]);
        for (int i = 1; i < points; i++) path.lineTo(xy[i * 2], xy[i * 2 + 1]);
        path.close();
        c.drawPath(path, fill);
    }

    private void prepare(float size, int weight) {
        text.setTypeface(faces[weight]);
        text.setTextSize(size);
    }

    @Override public void text(String s, float x, float cy, float size, int color, int align, int weight) {
        if (s == null || s.isEmpty()) return;
        prepare(size, weight);
        text.setColor(color);
        text.setTextAlign(align == CENTER ? Paint.Align.CENTER : align == RIGHT ? Paint.Align.RIGHT : Paint.Align.LEFT);
        text.getFontMetrics(fm);
        // Centre the capital letters on cy, so rows of labels line up.
        c.drawText(s, x, cy - (fm.ascent + fm.descent) / 2 - fm.descent * 0.12f, text);
    }

    @Override public float textWidth(String s, float size, int weight) {
        if (s == null || s.isEmpty()) return 0;
        prepare(size, weight);
        return text.measureText(s);
    }
}
