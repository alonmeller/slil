package com.alonmeller.slil.core.model;

import java.util.ArrayList;
import java.util.List;

/**
 * The fades on a track, kept beside the audio rather than printed into it, so
 * a fade handle can be dragged back and forth as often as you like.
 *
 * A track's fades are a flat list of threes: where the ramp starts, how long
 * it is, and which way it goes (1 rising from silence, -1 falling to it).
 * Everywhere else the gain is 1.
 */
public final class Fades {
    private Fades() {}

    public static final long[] NONE = new long[0];

    /** The gain at a frame, from every ramp that covers it. */
    public static float gainAt(long[] f, double frame) {
        if (f == null || f.length == 0) return 1f;
        float g = 1f;
        for (int i = 0; i + 2 < f.length; i += 3) {
            long start = f[i], len = f[i + 1];
            if (len <= 0) continue;
            if (frame < start || frame >= start + len) continue;
            double t = (frame - start) / (double) len;
            g *= curve(f[i + 2] > 0 ? t : 1 - t);
        }
        return g;
    }

    /** An even rise that leaves no step at either end. */
    public static float curve(double x) {
        if (x <= 0) return 0f;
        if (x >= 1) return 1f;
        double s = Math.sin(x * Math.PI / 2);
        return (float) (s * s);
    }

    /** True where no ramp touches {@code [from, to)}, so the audio passes through as it is. */
    public static boolean untouched(long[] f, double from, double to) {
        if (f == null || f.length == 0) return true;
        for (int i = 0; i + 2 < f.length; i += 3) {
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
        for (int i = 0; i + 2 < f.length; i += 3) {
            long start = f[i], len = f[i + 1];
            if (len > 0 && start + len > from && start < to) continue;
            out.add(start); out.add(len); out.add(f[i + 2]);
        }
        return toArray(out);
    }

    /** The fades of a region replaced by a rise of {@code inLen} and a fall of {@code outLen}. */
    public static long[] set(long[] f, long from, long to, long inLen, long outLen) {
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
        if (inLen > 0) { out.add(from); out.add(inLen); out.add(1L); }
        if (outLen > 0) { out.add(to - outLen); out.add(outLen); out.add(-1L); }
        return toArray(out);
    }

    /** How long the rise at the start of a region is, if there is one. */
    public static long inLen(long[] f, long from, long to) {
        if (f == null) return 0;
        for (int i = 0; i + 2 < f.length; i += 3) {
            if (f[i + 2] > 0 && f[i] == from && f[i + 1] <= to - from) return f[i + 1];
        }
        return 0;
    }

    /** How long the fall at the end of a region is, if there is one. */
    public static long outLen(long[] f, long from, long to) {
        if (f == null) return 0;
        for (int i = 0; i + 2 < f.length; i += 3) {
            if (f[i + 2] < 0 && f[i] + f[i + 1] == to && f[i + 1] <= to - from) return f[i + 1];
        }
        return 0;
    }

    /** Moves the fades of one stretch to another place, dropping the rest of that stretch's. */
    public static long[] moved(long[] f, long from, long to, long newStart) {
        long shift = newStart - from;
        List<Long> out = new ArrayList<>();
        for (long v : without(f, newStart, newStart + (to - from))) out.add(v);
        List<Long> kept = new ArrayList<>();
        if (f != null) {
            for (int i = 0; i + 2 < f.length; i += 3) {
                long start = f[i], len = f[i + 1];
                if (len > 0 && start >= from && start + len <= to) {
                    kept.add(start + shift); kept.add(len); kept.add(f[i + 2]);
                }
            }
        }
        // The stretch's own fades travel with it; what was at the old place goes.
        List<Long> result = new ArrayList<>();
        for (int i = 0; i + 2 < out.size(); i += 3) {
            long start = out.get(i), len = out.get(i + 1);
            if (len > 0 && start >= from && start + len <= to) continue;
            result.add(start); result.add(len); result.add(out.get(i + 2));
        }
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
        for (int i = 0; i + 2 < f.length; i += 3) {
            long start = f[i], len = f[i + 1], dir = f[i + 2];
            if (len <= 0) continue;
            for (long[] p : pieces) {
                if (p[0] < 0) continue;
                if (start >= p[0] && start + len <= p[1]) {
                    long at = p[2] + (start - p[0]);
                    if (at >= 0 && at + len <= newLen) { out.add(at); out.add(len); out.add(dir); }
                }
            }
        }
        return toArray(out);
    }

    private static long[] toArray(List<Long> l) {
        long[] a = new long[l.size()];
        for (int i = 0; i < a.length; i++) a[i] = l.get(i);
        return a;
    }
}
