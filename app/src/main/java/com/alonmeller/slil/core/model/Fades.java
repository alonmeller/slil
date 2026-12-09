package com.alonmeller.slil.core.model;

import java.util.ArrayList;
import java.util.List;

/**
 * The fades on a track, kept beside the audio rather than printed into it, so
 * a fade handle can be dragged back and forth as often as you like.
 *
 * A track's fades are a flat list of fours: where the ramp starts, how long it
 * is, which way it goes (1 rising from silence, -1 falling to it), and how it
 * is bent — 0 is the even curve, below that it holds back at the start, above
 * that it gets going at once. Everywhere else the gain is 1.
 */
public final class Fades {
    private Fades() {}

    public static final long[] NONE = new long[0];
    /** Numbers per fade in the flat list. */
    public static final int N = 4;
    /** How far the bend can go either way. */
    public static final int SHAPE = 100;

    /** The gain at a frame, from every ramp that covers it. */
    public static float gainAt(long[] f, double frame) {
        if (f == null || f.length == 0) return 1f;
        float g = 1f;
        for (int i = 0; i + N - 1 < f.length; i += N) {
            long start = f[i], len = f[i + 1];
            if (len <= 0) continue;
            if (frame < start || frame >= start + len) continue;
            double t = (frame - start) / (double) len;
            g *= curve(f[i + 2] > 0 ? t : 1 - t, (int) f[i + 3]);
        }
        return g;
    }

    /** The default rise: even, and flat at both ends so it leaves no step. */
    public static float curve(double x) { return curve(x, 0); }

    /**
     * The rise, bent by {@code shape}. At 0 it is the even curve; above that
     * the sound comes up sooner, below that it holds back and arrives late.
     */
    public static float curve(double x, int shape) {
        if (x <= 0) return 0f;
        if (x >= 1) return 1f;
        double s = Math.sin(x * Math.PI / 2);
        double base = s * s;
        if (shape == 0) return (float) base;
        double bend = Math.pow(2, -Math.max(-SHAPE, Math.min(SHAPE, shape)) / 45.0);
        return (float) Math.pow(base, bend);
    }

    /** True where no ramp touches {@code [from, to)}, so the audio passes through as it is. */
    public static boolean untouched(long[] f, double from, double to) {
        if (f == null || f.length == 0) return true;
        for (int i = 0; i + N - 1 < f.length; i += N) {
            long start = f[i], len = f[i + 1];
            if (len > 0 && to > start && from < start + len) return false;
        }
        return true;
    }

    /** Shapes {@code n} frames read from {@code startFrame} onward at {@code speed}. */
    public static void apply(long[] f, float[] buf, int n, double startFrame, double speed) {
        if (f == null || f.length == 0) return;
        double end = startFrame + n * speed;
        if (untouched(f, Math.min(startFrame, end), Math.max(startFrame, end))) return;
        for (int i = 0; i < n; i++) buf[i] *= gainAt(f, startFrame + i * speed);
    }

    /** The fades on a track with the ones covering {@code [from, to)} taken out. */
    public static long[] without(long[] f, long from, long to) {
        if (f == null || f.length == 0) return NONE;
        List<Long> out = new ArrayList<>();
        for (int i = 0; i + N - 1 < f.length; i += N) {
            long start = f[i], len = f[i + 1];
            if (len > 0 && start + len > from && start < to) continue;
            out.add(start); out.add(len); out.add(f[i + 2]); out.add(f[i + 3]);
        }
        return toArray(out);
    }

    /** The fades of a region replaced, keeping the bends they already had. */
    public static long[] set(long[] f, long from, long to, long inLen, long outLen) {
        return set(f, from, to, inLen, outLen, inShape(f, from, to), outShape(f, from, to));
    }

    /** The fades of a region replaced by a rise and a fall of the given lengths and bends. */
    public static long[] set(long[] f, long from, long to, long inLen, long outLen, int inShape, int outShape) {
        long room = Math.max(0, to - from);
        inLen = Math.max(0, Math.min(inLen, room));
        outLen = Math.max(0, Math.min(outLen, room));
        // Two fades that would cross share the region between them.
        if (inLen + outLen > room) {
            double k = room / (double) (inLen + outLen);
            inLen = (long) (inLen * k);
            outLen = (long) (outLen * k);
        }
        List<Long> out = new ArrayList<>();
        for (long v : without(f, from, to)) out.add(v);
        if (inLen > 0) { out.add(from); out.add(inLen); out.add(1L); out.add((long) clampShape(inShape)); }
        if (outLen > 0) { out.add(to - outLen); out.add(outLen); out.add(-1L); out.add((long) clampShape(outShape)); }
        return toArray(out);
    }

    public static int clampShape(int shape) { return Math.max(-SHAPE, Math.min(SHAPE, shape)); }

    /** How long the rise at the start of a region is, if there is one. */
    public static long inLen(long[] f, long from, long to) {
        int i = findIn(f, from, to);
        return i < 0 ? 0 : f[i + 1];
    }

    /** How long the fall at the end of a region is, if there is one. */
    public static long outLen(long[] f, long from, long to) {
        int i = findOut(f, from, to);
        return i < 0 ? 0 : f[i + 1];
    }

    public static int inShape(long[] f, long from, long to) {
        int i = findIn(f, from, to);
        return i < 0 ? 0 : (int) f[i + 3];
    }

    public static int outShape(long[] f, long from, long to) {
        int i = findOut(f, from, to);
        return i < 0 ? 0 : (int) f[i + 3];
    }

    private static int findIn(long[] f, long from, long to) {
        if (f == null) return -1;
        for (int i = 0; i + N - 1 < f.length; i += N) {
            if (f[i + 2] > 0 && f[i] == from && f[i + 1] <= to - from) return i;
        }
        return -1;
    }

    private static int findOut(long[] f, long from, long to) {
        if (f == null) return -1;
        for (int i = 0; i + N - 1 < f.length; i += N) {
            if (f[i + 2] < 0 && f[i] + f[i + 1] == to && f[i + 1] <= to - from) return i;
        }
        return -1;
    }

    /** Moves the fades of one stretch to another place, dropping the rest of that stretch's. */
    public static long[] moved(long[] f, long from, long to, long newStart) {
        long shift = newStart - from;
        List<Long> kept = new ArrayList<>();
        if (f != null) {
            for (int i = 0; i + N - 1 < f.length; i += N) {
                long start = f[i], len = f[i + 1];
                if (len > 0 && start >= from && start + len <= to) {
                    kept.add(start + shift); kept.add(len); kept.add(f[i + 2]); kept.add(f[i + 3]);
                }
            }
        }
        // Whatever was where it is going makes way; its own fades travel with it.
        List<Long> result = new ArrayList<>();
        for (long v : without(without(f, from, to), newStart, newStart + (to - from))) result.add(v);
        result.addAll(kept);
        return toArray(result);
    }

    /**
     * Follows the fades through an edit, the way the split points do. A ramp
     * that no longer sits whole inside one piece of the result is dropped.
     *
     * @param pieces {sourceStart, sourceEnd, outStart}; a piece of silence has a source start of -1
     */
    public static long[] remap(long[] f, long[][] pieces, long newLen) {
        if (f == null || f.length == 0) return NONE;
        List<Long> out = new ArrayList<>();
        for (int i = 0; i + N - 1 < f.length; i += N) {
            long start = f[i], len = f[i + 1], dir = f[i + 2], shape = f[i + 3];
            if (len <= 0) continue;
            for (long[] p : pieces) {
                if (p[0] < 0) continue;
                if (start >= p[0] && start + len <= p[1]) {
                    long at = p[2] + (start - p[0]);
                    if (at >= 0 && at + len <= newLen) {
                        out.add(at); out.add(len); out.add(dir); out.add(shape);
                    }
                }
            }
        }
        return toArray(out);
    }

    /** Reads a list that may be the older one without bends. */
    public static long[] fromList(List<?> l) {
        List<Long> raw = new ArrayList<>();
        for (Object v : l) if (v instanceof Number) raw.add((long) ((Number) v).doubleValue());
        int n = raw.size();
        if (n == 0) return NONE;
        boolean old = n % N != 0 && n % 3 == 0;
        List<Long> out = new ArrayList<>();
        int step = old ? 3 : N;
        for (int i = 0; i + step - 1 < n; i += step) {
            out.add(raw.get(i)); out.add(raw.get(i + 1)); out.add(raw.get(i + 2));
            out.add(old ? 0L : raw.get(i + 3));
        }
        return toArray(out);
    }

    private static long[] toArray(List<Long> l) {
        long[] a = new long[l.size()];
        for (int i = 0; i < a.length; i++) a[i] = l.get(i);
        return a;
    }
}
