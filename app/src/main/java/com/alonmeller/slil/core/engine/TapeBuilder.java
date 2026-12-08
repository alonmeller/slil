package com.alonmeller.slil.core.engine;

import com.alonmeller.slil.core.Const;
import com.alonmeller.slil.core.io.TapeFile;
import com.alonmeller.slil.core.io.TapeIo;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;

/**
 * Turns audio at any sample rate and channel count into tape files: either
 * one mono mix-down, or the left and right channels as two tapes.
 */
public final class TapeBuilder implements Closeable {
    private final TapeFile[] tapes;
    private final StreamRing[] rings;
    private final TapeIo io = new TapeIo(4096);
    private final float[] buf = new float[4096], mono = new float[4096];
    private final int srcChannels;
    private final boolean mixDown;
    private final double step, ratio;
    private final boolean direct;
    private double readPos;
    private long written;
    private boolean finished;

    /**
     * @param dst one file (all channels mixed to mono) or two files (left, right)
     */
    public TapeBuilder(File[] dst, int srcRate, int srcChannels) throws IOException {
        if (dst.length < 1 || dst.length > 2 || srcChannels < 1 || srcRate < 1000) throw new IllegalArgumentException();
        this.srcChannels = srcChannels;
        mixDown = dst.length == 1;
        tapes = new TapeFile[dst.length];
        rings = new StreamRing[dst.length];
        for (int i = 0; i < dst.length; i++) {
            if (dst[i].exists() && !dst[i].delete()) throw new IOException("Cannot replace " + dst[i].getName());
            tapes[i] = TapeFile.open(dst[i]);
            rings[i] = new StreamRing(1 << 15);
        }
        step = srcRate / (double) Const.SR;
        ratio = Math.max(1.0, step);
        direct = srcRate == Const.SR;
    }

    /** Appends {@code n} frames; {@code planar[c]} holds channel {@code c}. At most 4096 frames per call. */
    public void write(float[][] planar, int n) throws IOException {
        if (n > buf.length) throw new IllegalArgumentException("too many frames");
        for (int o = 0; o < tapes.length; o++) {
            float[] chunk;
            if (mixDown) {
                int use = Math.min(srcChannels, planar.length);
                // Stereo files fold down as (L+R)/2; more channels are averaged.
                for (int i = 0; i < n; i++) {
                    float s = 0;
                    for (int c = 0; c < use; c++) s += planar[c][i];
                    mono[i] = s / use;
                }
                chunk = mono;
            } else {
                chunk = planar[Math.min(o, Math.min(srcChannels, planar.length) - 1)];
            }
            if (direct) io.write(tapes[o], written, chunk, 0, n);
            else rings[o].append(chunk, 0, n);
        }
        if (direct) written += n; else convert();
    }

    private void convert() throws IOException {
        while (rings[0].ready(readPos, ratio)) {
            int m = 0;
            double p = readPos;
            while (m < buf.length && rings[0].ready(p, ratio)) { m++; p += step; }
            for (int o = 0; o < tapes.length; o++) {
                double q = readPos;
                for (int i = 0; i < m; i++, q += step) buf[i] = rings[o].at(q, ratio);
                io.write(tapes[o], written, buf, 0, m);
            }
            written += m;
            readPos += m * step;
        }
    }

    /** Flushes what is still inside the converter. */
    public void finish() throws IOException {
        if (finished) return;
        finished = true;
        if (!direct) {
            long srcFrames = rings[0].count();
            for (StreamRing r : rings) r.appendZeros(com.alonmeller.slil.core.dsp.Sinc.reach(ratio) + 2);
            convert();
            // Do not keep the padding that only served to flush the filter.
            long want = (long) Math.ceil(srcFrames / step);
            if (written > want) {
                for (TapeFile t : tapes) t.setFrames(want);
                written = want;
            }
        }
        for (TapeFile t : tapes) t.flushHeader();
    }

    /** Frames on each tape so far. */
    public long frames() { return written; }

    @Override public void close() {
        for (TapeFile t : tapes) t.close();
    }
}
