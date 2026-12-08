package com.alonmeller.slil.core.model;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * A track is cut into regions by its split points. A region is simply the
 * stretch between two of them, with the start of the tape and the end of the
 * recorded audio closing the ends.
 */
public final class Regions {
    /** Two split points closer than this are the same point. */
    public static final long MIN = 240;

    private Regions() {}

    /** Split points that actually fall inside a track of this length, in order and without repeats. */
    public static long[] inside(long[] splits, long len) {
        if (splits == null || splits.length == 0) return new long[0];
        long[] a = splits.clone();
        Arrays.sort(a);
        long[] out = new long[a.length];
        int n = 0;
        for (long s : a) {
            if (s <= 0 || s >= len) continue;
            if (n > 0 && s - out[n - 1] < MIN) continue;
            out[n++] = s;
        }
        return Arrays.copyOf(out, n);
    }

    /** How many regions a track of this length has. */
    public static int count(long[] splits, long len) {
        if (len <= 0) return 0;
        return inside(splits, len).length + 1;
    }

    /** The region holding {@code frame}, as {start, end}. Null when the track is empty. */
    public static long[] at(long[] splits, long len, long frame) {
        if (len <= 0) return null;
        if (frame < 0) frame = 0;
        if (frame >= len) frame = len - 1;
        long[] in = inside(splits, len);
        long start = 0, end = len;
        for (long s : in) {
            if (s <= frame) start = s;
            else { end = s; break; }
        }
        return new long[] {start, end};
    }

    /** Which region holds {@code frame}, counting from 1. */
    public static int indexAt(long[] splits, long len, long frame) {
        long[] in = inside(splits, len);
        int i = 1;
        for (long s : in) {
            if (s <= frame) i++; else break;
        }
        return i;
    }

    /** Adds a split, unless it sits on top of one or on a region edge. */
    public static long[] add(long[] splits, long len, long frame) {
        if (frame <= MIN || frame >= len - MIN) return splits == null ? new long[0] : splits;
        long[] in = inside(splits, len);
        for (long s : in) if (Math.abs(s - frame) < MIN) return in;
        long[] out = Arrays.copyOf(in, in.length + 1);
        out[in.length] = frame;
        Arrays.sort(out);
        return out;
    }

    /** Removes the split at the end of the region holding {@code frame}, joining it to the next. */
    public static long[] joinForward(long[] splits, long len, long frame) {
        long[] r = at(splits, len, frame);
        if (r == null || r[1] >= len) return splits == null ? new long[0] : splits;
        return remove(splits, len, r[1]);
    }

    public static long[] remove(long[] splits, long len, long frame) {
        long[] in = inside(splits, len);
        List<Long> out = new ArrayList<>(in.length);
        for (long s : in) if (Math.abs(s - frame) >= MIN) out.add(s);
        long[] a = new long[out.size()];
        for (int i = 0; i < a.length; i++) a[i] = out.get(i);
        return a;
    }

    /**
     * Follows the split points through an edit. Each piece of the result says
     * where it came from, so a split inside a piece moves with it, and the
     * joins between pieces become splits of their own.
     *
     * @param pieces {sourceStart, sourceEnd, outStart} for each piece of audio
     *               taken from the track; a piece of silence has a source start of -1
     */
    public static long[] remap(long[] splits, long len, long[][] pieces, long newLen) {
        List<Long> out = new ArrayList<>();
        long[] in = inside(splits, len);
        for (long[] p : pieces) {
            long from = p[0], to = p[1], at = p[2];
            if (at > 0) out.add(at);
            if (from < 0) continue;
            for (long s : in) {
                if (s > from && s < to) out.add(at + (s - from));
            }
        }
        long[] a = new long[out.size()];
        for (int i = 0; i < a.length; i++) a[i] = out.get(i);
        return inside(a, newLen);
    }
}
