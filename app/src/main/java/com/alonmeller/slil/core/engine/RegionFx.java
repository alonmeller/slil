package com.alonmeller.slil.core.engine;

import com.alonmeller.slil.core.Const;
import com.alonmeller.slil.core.dsp.TapeChar;
import com.alonmeller.slil.core.dsp.TapeEcho;
import com.alonmeller.slil.core.io.TapeFile;
import com.alonmeller.slil.core.io.TapeIo;
import com.alonmeller.slil.core.model.SessionState;

/**
 * What can be done to one region of a track. Each effect reads the region
 * frame by frame and gives back the treated version; the caller mixes the two
 * so that the region's edges meet what is around them without a click.
 */
public abstract class RegionFx {
    /** How long the edges take to blend with the untreated audio, in frames. */
    public static final int EDGE = 240;

    /** Frames after the region that this effect also writes into, for a tail. */
    public long tail() { return 0; }

    /** False where the effect is the edge treatment itself, as a fade is. */
    public boolean blendEdges() { return true; }

    /** A first look at the region, for anything that must know it as a whole. */
    public void prepare(TapeFile tape, TapeIo io, long from, long to) throws java.io.IOException { }

    /**
     * Treats {@code n} frames in place.
     *
     * @param offset frames from the start of the region
     * @param len    the region's length
     */
    public abstract void process(float[] buf, int n, long offset, long len);

    // ------------------------------------------------------------- the effects

    /** Rises from silence over {@code fadeLen} frames. */
    public static RegionFx fadeIn(final long fadeLen) {
        return new RegionFx() {
            @Override public boolean blendEdges() { return false; }
            @Override public void process(float[] buf, int n, long offset, long len) {
                long f = Math.max(1, Math.min(fadeLen, len));
                for (int i = 0; i < n; i++) {
                    long k = offset + i;
                    if (k >= f) return;
                    buf[i] *= (float) curve(k / (double) f);
                }
            }
        };
    }

    /** Falls to silence over the last {@code fadeLen} frames. */
    public static RegionFx fadeOut(final long fadeLen) {
        return new RegionFx() {
            @Override public boolean blendEdges() { return false; }
            @Override public void process(float[] buf, int n, long offset, long len) {
                long f = Math.max(1, Math.min(fadeLen, len));
                long start = len - f;
                for (int i = 0; i < n; i++) {
                    long k = offset + i;
                    if (k < start) continue;
                    buf[i] *= (float) curve((len - k) / (double) f);
                }
            }
        };
    }

    /** An even rise, a touch slow at the bottom, the way a fader feels. */
    private static double curve(double x) {
        if (x <= 0) return 0;
        if (x >= 1) return 1;
        return Math.sin(x * Math.PI / 2) * Math.sin(x * Math.PI / 2);
    }

    public static RegionFx gain(final double db) {
        final float g = (float) Math.pow(10, db / 20.0);
        return new RegionFx() {
            @Override public void process(float[] buf, int n, long offset, long len) {
                for (int i = 0; i < n; i++) buf[i] *= g;
            }
        };
    }

    /** Lifts the region so its loudest peak sits just under full scale. */
    public static RegionFx normalize() {
        return new RegionFx() {
            private float g = 1;

            @Override public void prepare(TapeFile tape, TapeIo io, long from, long to) throws java.io.IOException {
                float[] buf = new float[4096];
                float peak = 0;
                for (long p = from; p < to; ) {
                    int c = (int) Math.min(buf.length, to - p);
                    io.read(tape, p, buf, 0, c);
                    for (int i = 0; i < c; i++) {
                        float v = buf[i] < 0 ? -buf[i] : buf[i];
                        if (v > peak) peak = v;
                    }
                    p += c;
                }
                g = peak > 1e-6f ? (float) (Math.pow(10, -1.0 / 20.0) / peak) : 1f;
            }

            @Override public void process(float[] buf, int n, long offset, long len) {
                for (int i = 0; i < n; i++) buf[i] *= g;
            }
        };
    }

    public static RegionFx silence() {
        return new RegionFx() {
            @Override public void process(float[] buf, int n, long offset, long len) {
                java.util.Arrays.fill(buf, 0, n, 0f);
            }
        };
    }

    /** The character of a worn cassette, printed into the region. */
    public static RegionFx wear(final float amount) {
        return new RegionFx() {
            private final TapeChar tc = new TapeChar();
            private final TapeChar.Wobble wob = new TapeChar.Wobble(Const.SR);

            @Override public void process(float[] buf, int n, long offset, long len) {
                int done = 0;
                while (done < n) {
                    int c = Math.min(Const.MAX_BLOCK, n - done);
                    wob.prepare(c, Math.max(0.05f, amount));
                    tc.process(buf, done, c, wob, Const.SR);
                    done += c;
                }
            }
        };
    }

    /** The echo and spring, printed into the region and ringing on past its end. */
    public static RegionFx echo(final SessionState st) {
        final double seconds = st.echoSeconds();
        final double repeat = st.echoRepeat;
        final double spring = st.echoReverb;
        final float level = com.alonmeller.slil.core.model.Laws.faderGain(st.echoReturn);
        final long ring = (long) Math.min(8.0 * Const.SR, Math.max(2.0, seconds * 6) * Const.SR);
        return new RegionFx() {
            private final TapeEcho fx = new TapeEcho(Const.SR);
            private final float[] send = new float[Const.MAX_BLOCK];
            private final float[] wetL = new float[Const.MAX_BLOCK], wetR = new float[Const.MAX_BLOCK];
            private boolean ready;

            @Override public long tail() { return ring; }

            @Override public void process(float[] buf, int n, long offset, long len) {
                if (!ready) { fx.setParams(seconds, repeat, spring); fx.reset(); ready = true; }
                int done = 0;
                while (done < n) {
                    int c = Math.min(Const.MAX_BLOCK, n - done);
                    // Past the end of the region nothing new is fed in; what is
                    // heard there is the tail still coming off the echo's tape.
                    boolean inside = offset + done < len;
                    for (int i = 0; i < c; i++) {
                        send[i] = inside ? buf[done + i] : 0f;
                        wetL[i] = 0; wetR[i] = 0;
                    }
                    fx.process(send, c, wetL, wetR, level, level);
                    for (int i = 0; i < c; i++) buf[done + i] += (wetL[i] + wetR[i]) * 0.5f;
                    done += c;
                }
            }
        };
    }
}
