package com.alonmeller.slil.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.view.Choreographer;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

import com.alonmeller.slil.ui.Keys;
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
        setFocusableInTouchMode(true);
        requestFocus();
    }

    // ------------------------------------------------- keyboard and pointer

    @Override public boolean onKeyDown(int code, KeyEvent e) {
        int key = mapKey(code);
        if (key != Keys.NONE) {
            int mods = (e.isCtrlPressed() ? Keys.CTRL : 0)
                    | (e.isShiftPressed() ? Keys.SHIFT : 0)
                    | (e.isAltPressed() ? Keys.ALT : 0);
            if (panel.key(key, mods)) { invalidate(); return true; }
        }
        return super.onKeyDown(code, e);
    }

    @Override public boolean onGenericMotionEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_SCROLL) {
            float amount = e.getAxisValue(MotionEvent.AXIS_VSCROLL);
            if (amount == 0) amount = e.getAxisValue(MotionEvent.AXIS_HSCROLL);
            boolean ctrl = (e.getMetaState() & KeyEvent.META_CTRL_ON) != 0;
            if (amount != 0 && panel.wheel(e.getX(), e.getY(), amount, ctrl)) { invalidate(); return true; }
        }
        return super.onGenericMotionEvent(e);
    }

    /** The panel's own key names, from the phone's. */
    private static int mapKey(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_SPACE: return Keys.SPACE;
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER: return Keys.ENTER;
            case KeyEvent.KEYCODE_DEL:
            case KeyEvent.KEYCODE_FORWARD_DEL: return Keys.DEL;
            case KeyEvent.KEYCODE_ESCAPE: return Keys.ESC;
            case KeyEvent.KEYCODE_TAB: return Keys.TAB;
            case KeyEvent.KEYCODE_DPAD_LEFT: return Keys.LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return Keys.RIGHT;
            case KeyEvent.KEYCODE_DPAD_UP: return Keys.UP;
            case KeyEvent.KEYCODE_DPAD_DOWN: return Keys.DOWN;
            case KeyEvent.KEYCODE_MOVE_HOME: return Keys.HOME;
            case KeyEvent.KEYCODE_MOVE_END: return Keys.END;
            case KeyEvent.KEYCODE_PLUS:
            case KeyEvent.KEYCODE_EQUALS:
            case KeyEvent.KEYCODE_NUMPAD_ADD: return Keys.PLUS;
            case KeyEvent.KEYCODE_MINUS:
            case KeyEvent.KEYCODE_NUMPAD_SUBTRACT: return Keys.MINUS;
            case KeyEvent.KEYCODE_LEFT_BRACKET: return Keys.BRACKET_L;
            case KeyEvent.KEYCODE_RIGHT_BRACKET: return Keys.BRACKET_R;
            case KeyEvent.KEYCODE_SLASH: return Keys.SLASH;
            case KeyEvent.KEYCODE_COMMA: return Keys.COMMA;
            case KeyEvent.KEYCODE_PERIOD: return Keys.PERIOD;
            case KeyEvent.KEYCODE_A: return Keys.A;
            case KeyEvent.KEYCODE_B: return Keys.B;
            case KeyEvent.KEYCODE_C: return Keys.C;
            case KeyEvent.KEYCODE_D: return Keys.D;
            case KeyEvent.KEYCODE_E: return Keys.E;
            case KeyEvent.KEYCODE_F: return Keys.F;
            case KeyEvent.KEYCODE_G: return Keys.G;
            case KeyEvent.KEYCODE_I: return Keys.I;
            case KeyEvent.KEYCODE_J: return Keys.J;
            case KeyEvent.KEYCODE_L: return Keys.L;
            case KeyEvent.KEYCODE_M: return Keys.M;
            case KeyEvent.KEYCODE_N: return Keys.N;
            case KeyEvent.KEYCODE_O: return Keys.O;
            case KeyEvent.KEYCODE_P: return Keys.P;
            case KeyEvent.KEYCODE_R: return Keys.R;
            case KeyEvent.KEYCODE_S: return Keys.S;
            case KeyEvent.KEYCODE_T: return Keys.T;
            case KeyEvent.KEYCODE_V: return Keys.V;
            case KeyEvent.KEYCODE_X: return Keys.X;
            case KeyEvent.KEYCODE_Y: return Keys.Y;
            case KeyEvent.KEYCODE_Z: return Keys.Z;
            case KeyEvent.KEYCODE_0: return Keys.N0;
            case KeyEvent.KEYCODE_1: return Keys.N1;
            case KeyEvent.KEYCODE_2: return Keys.N2;
            case KeyEvent.KEYCODE_3: return Keys.N3;
            case KeyEvent.KEYCODE_4: return Keys.N4;
            default: return Keys.NONE;
        }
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
                requestFocus();
                // The other mouse button opens the menu for whatever is under it.
                if ((e.getButtonState() & MotionEvent.BUTTON_SECONDARY) != 0
                        && panel.secondaryClick(e.getX(i), e.getY(i))) {
                    invalidate();
                    return true;
                }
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
