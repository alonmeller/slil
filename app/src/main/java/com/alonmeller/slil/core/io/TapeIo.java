package com.alonmeller.slil.core.io;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/**
 * Reads and writes tape frames. It owns a transfer buffer, so each thread uses
 * its own instance; then no memory is allocated while audio is running.
 */
public final class TapeIo {
    private final ByteBuffer bb;
    private final FloatBuffer fb;
    private final int cap;

    public TapeIo(int maxFrames) {
        cap = maxFrames;
        bb = ByteBuffer.allocateDirect(maxFrames * 4).order(ByteOrder.LITTLE_ENDIAN);
        fb = bb.asFloatBuffer();
    }

    /** Reads {@code n} frames starting at {@code frame}; silence where there is no tape. Never throws. */
    public void read(TapeFile t, long frame, float[] dst, int off, int n) {
        int i = 0;
        if (frame < 0) {
            int z = (int) Math.min(n, -frame);
            for (int k = 0; k < z; k++) dst[off + k] = 0;
            i = z;
        }
        final long len = t == null ? 0 : t.frames();
        while (i < n) {
            long f = frame + i;
            if (f >= len) {
                for (int k = i; k < n; k++) dst[off + k] = 0;
                return;
            }
            int c = (int) Math.min(Math.min(n - i, cap), len - f);
            int got = 0;
            try {
                bb.clear();
                bb.limit(c * 4);
                long pos = TapeFile.HEADER + f * 4;
                while (bb.hasRemaining()) {
                    int r = t.ch.read(bb, pos + bb.position());
                    if (r <= 0) break;
                }
                got = bb.position() / 4;
                fb.clear();
                fb.get(dst, off + i, got);
            } catch (IOException | RuntimeException e) {
                got = 0;
            }
            for (int k = got; k < c; k++) dst[off + i + k] = 0;
            i += c;
        }
    }

    /** Writes {@code n} frames at {@code frame}, extending the tape if needed. */
    public void write(TapeFile t, long frame, float[] src, int off, int n) throws IOException {
        if (frame < 0) {
            int skip = (int) Math.min(n, -frame);
            frame += skip; off += skip; n -= skip;
        }
        int i = 0;
        while (i < n) {
            int c = Math.min(n - i, cap);
            fb.clear();
            fb.put(src, off + i, c);
            bb.clear();
            bb.limit(c * 4);
            long pos = TapeFile.HEADER + (frame + i) * 4;
            while (bb.hasRemaining()) t.ch.write(bb, pos + bb.position());
            i += c;
        }
        if (n > 0) t.grow(frame + n);
    }
}
