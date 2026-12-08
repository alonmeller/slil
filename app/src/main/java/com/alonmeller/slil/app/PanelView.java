package com.alonmeller.slil.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.View;

import com.alonmeller.slil.ui.Panel;

/** The view that shows the panel and passes fingers to it. */
public final class PanelView extends View implements Choreographer.FrameCallback {
    private final Panel panel;
    private final AndroidGfx gfx = new AndroidGfx();
    private long lastFrame;
    private boolean scheduled, attached;

    public PanelView(Context c, Panel panel) {
        super(c);
        this.panel = panel;
        setFocusable(true);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attached = true;
        schedule();
    }

    @Override protected void onDetachedFromWindow() {
        attached = false;
        if (scheduled) { Choreographer.getInstance().removeFrameCallback(this); scheduled = false; }
        super.onDetachedFromWindow();
    }

    private void schedule() {
        if (!scheduled && attached) {
            scheduled = true;
            Choreographer.getInstance().postFrameCallback(this);
        }
    }

    @Override public void doFrame(long nanos) {
        scheduled = false;
        float dt = lastFrame == 0 ? 1 / 60f : Math.min(0.25f, (nanos - lastFrame) / 1e9f);
        lastFrame = nanos;
        panel.frame(dt);
        if (panel.animating() || panel.takeDirty()) invalidate();
        if (attached) schedule();
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        panel.layout(w, h, getResources().getDisplayMetrics().density);
    }

    @Override protected void onDraw(Canvas canvas) {
        panel.layout(getWidth(), getHeight(), getResources().getDisplayMetrics().density);
        gfx.begin(canvas);
        panel.draw(gfx);
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                int i = e.getActionIndex();
                getParent().requestDisallowInterceptTouchEvent(true);
                panel.pointerDown(e.getPointerId(i), e.getX(i), e.getY(i));
                break;
            }
            case MotionEvent.ACTION_MOVE:
                for (int i = 0; i < e.getPointerCount(); i++) panel.pointerMove(e.getPointerId(i), e.getX(i), e.getY(i));
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                int i = e.getActionIndex();
                panel.pointerUp(e.getPointerId(i), e.getX(i), e.getY(i), false);
                break;
            }
            case MotionEvent.ACTION_CANCEL:
                panel.cancelAll();
                break;
            default:
                return false;
        }
        invalidate();
        return true;
    }
}
