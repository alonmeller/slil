package com.alonmeller.slil.core.engine;

import com.alonmeller.slil.core.dsp.Sinc;

/** The most recent samples of a stream, addressable by their absolute index. */
final class StreamRing {
    private final float[] ring;
    private final int mask;
    private long count;

    StreamRing(int sizePow2) { ring = new float[sizePow2]; mask = sizePow2 - 1; }

    void clear() { java.util.Arrays.fill(ring, 0); count = 0; }

    /** Number of samples appended so far. */
    long count() { return count; }

    void append(float[] src, int off, int n) {
        for (int i = 0; i < n; i++) ring[(int) ((count + i) & mask)] = src[off + i];
        count += n;
    }

    void appendZeros(int n) {
        for (int i = 0; i < n; i++) ring[(int) ((count + i) & mask)] = 0;
        count += n;
    }

    /** True when the stream holds everything the kernel needs around {@code pos}. */
    boolean ready(double pos, double ratio) {
        return (long) Math.floor(pos) + Sinc.reach(ratio) + 1 <= count;
    }

    /** The stream's value at a fractional index. */
    float at(double pos, double ratio) {
        long base = (long) Math.floor(pos);
        return Sinc.interpRing(ring, mask, base, pos - base, ratio);
    }
}
