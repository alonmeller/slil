package com.alonmeller.slil.core.io;

/**
 * The outline of a track for drawing: the loudest sample in every small slice
 * of tape, kept at three resolutions so any zoom level is quick to draw.
 */
public final class PeakData {
    /** Frames per slice at the finest level. */
    public static final int BIN = 128;
    private static final int FAN = 16;
    private static final int[] SIZE = {BIN, BIN * FAN, BIN * FAN * FAN};

    private volatile byte[][] lv = {new byte[0], new byte[0], new byte[0]};
    private volatile long frames;
    private volatile int version;

    /** Changes whenever the outline changes; lets a view know it must redraw. */
    public int version() { return version; }

    public long frames() { return frames; }

    public synchronized void clear() {
        lv = new byte[][] {new byte[0], new byte[0], new byte[0]};
        frames = 0; version++;
    }

    private void ensure(long n) {
        byte[][] cur = lv;
        boolean grow = false;
        for (int l = 0; l < 3; l++) if (cur[l].length < (n + SIZE[l] - 1) / SIZE[l]) grow = true;
        if (!grow) return;
        byte[][] nw = new byte[3][];
        for (int l = 0; l < 3; l++) {
            long need = (n + SIZE[l] - 1) / SIZE[l];
            int capNow = cur[l].length;
            int cap = (int) Math.max(need, Math.min(Integer.MAX_VALUE - 8, capNow + (capNow >> 1) + 64));
            nw[l] = java.util.Arrays.copyOf(cur[l], cap);
        }
        lv = nw;
    }

    /** Recomputes the slices that cover {@code [from, to)} from the tape itself. */
    public synchronized void update(TapeFile t, TapeIo io, long from, long to, float[] scratch) {
        long len = t.frames();
        if (to > len) to = len;
        if (from < 0) from = 0;
        if (len != frames) {
            if (len < frames) truncateTo(len);
            ensure(len);
            frames = len;
        }
        if (to <= from) { version++; return; }
        ensure(len);
        byte[][] a = lv;
        long b0 = from / BIN, b1 = (to - 1) / BIN;
        int per = Math.max(1, scratch.length / BIN);
        for (long b = b0; b <= b1; b += per) {
            int nb = (int) Math.min(per, b1 - b + 1);
            io.read(t, b * BIN, scratch, 0, nb * BIN);
            for (int k = 0; k < nb; k++) {
                float m = 0;
                long binStart = (b + k) * BIN;
                int lim = (int) Math.min(BIN, len - binStart);
                for (int i = k * BIN, e = k * BIN + lim; i < e; i++) {
                    float v = scratch[i] < 0 ? -scratch[i] : scratch[i];
                    if (v > m) m = v;
                }
                a[0][(int) (b + k)] = enc(m);
            }
        }
        for (int l = 1; l < 3; l++) {
            long p0 = from / SIZE[l], p1 = (to - 1) / SIZE[l];
            for (long p = p0; p <= p1; p++) {
                int c0 = (int) (p * FAN), c1 = (int) Math.min(c0 + FAN, (len + SIZE[l - 1] - 1) / SIZE[l - 1]);
                int m = 0;
                for (int c = c0; c < c1; c++) { int v = a[l - 1][c] & 0xFF; if (v > m) m = v; }
                a[l][(int) p] = (byte) m;
            }
        }
        version++;
    }

    public void rebuild(TapeFile t, TapeIo io) {
        clear();
        float[] scratch = new float[BIN * 256];
        update(t, io, 0, t.frames(), scratch);
    }

    private void truncateTo(long n) {
        byte[][] a = lv;
        for (int l = 0; l < 3; l++) {
            int keep = (int) Math.min(a[l].length, (n + SIZE[l] - 1) / SIZE[l]);
            for (int i = keep; i < a[l].length; i++) a[l][i] = 0;
        }
    }

    private static byte enc(float m) {
        if (m >= 1f) return (byte) 255;
        return (byte) (int) (Math.sqrt(m) * 255 + 0.5);
    }

    /** Loudest magnitude (0..1) between two tape positions. */
    public float peak(long from, long to) {
        long len = frames;
        if (from < 0) from = 0;
        if (to > len) to = len;
        if (to <= from) return 0;
        long span = to - from;
        int l = span <= (long) BIN * FAN ? 0 : (span <= (long) BIN * FAN * FAN ? 1 : 2);
        byte[] a = lv[l];
        long b0 = from / SIZE[l], b1 = (to - 1) / SIZE[l];
        if (b1 >= a.length) b1 = a.length - 1;
        int m = 0;
        for (long b = b0; b <= b1; b++) { int v = a[(int) b] & 0xFF; if (v > m) m = v; }
        float f = m / 255f;
        return f * f;
    }
}
