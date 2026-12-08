package com.alonmeller.slil.core.io;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;

/**
 * Reads WAV audio from a stream: 8/16/24/32-bit integer and 32/64-bit float,
 * any channel count and sample rate.
 */
public final class WavReader implements Closeable {
    private final InputStream in;
    public final int channels, sampleRate, bits;
    public final boolean isFloat;
    /** Frames announced by the header; -1 when the file does not say. */
    public final long frames;
    private final int bytesPerFrame;
    private long framesLeft;
    private byte[] raw = new byte[0];

    public WavReader(InputStream stream) throws IOException {
        in = stream instanceof BufferedInputStream ? stream : new BufferedInputStream(stream, 1 << 16);
        byte[] h = new byte[12];
        readFully(h, 12);
        if (!tag(h, 0, "RIFF") && !tag(h, 0, "RF64")) throw new IOException("Not a WAV file");
        if (!tag(h, 8, "WAVE")) throw new IOException("Not a WAV file");
        int ch = 0, sr = 0, bt = 0, fmt = 0;
        long dataBytes = -1;
        byte[] c = new byte[8];
        while (true) {
            readFully(c, 8);
            long size = u32(c, 4);
            if (tag(c, 0, "fmt ")) {
                byte[] f = new byte[(int) Math.min(size, 64)];
                readFully(f, f.length);
                skip(size - f.length + (size & 1));
                fmt = u16(f, 0); ch = u16(f, 2); sr = (int) u32(f, 4); bt = u16(f, 14);
                if (fmt == 0xFFFE && f.length >= 26) fmt = u16(f, 24);      // WAVE_FORMAT_EXTENSIBLE
            } else if (tag(c, 0, "data")) {
                dataBytes = size;
                break;
            } else {
                skip(size + (size & 1));
            }
        }
        if (ch < 1 || sr < 1000) throw new IOException("Unsupported WAV file");
        if (!((fmt == 1 && (bt == 8 || bt == 16 || bt == 24 || bt == 32)) || (fmt == 3 && (bt == 32 || bt == 64)))) {
            throw new IOException("Unsupported WAV encoding");
        }
        channels = ch; sampleRate = sr; bits = bt; isFloat = fmt == 3;
        bytesPerFrame = ch * (bt / 8);
        // A size of 0 or 0xFFFFFFFF means "until the end of the stream".
        frames = (dataBytes <= 0 || dataBytes >= 0xFFFFFFFFL) ? -1 : dataBytes / bytesPerFrame;
        framesLeft = frames < 0 ? Long.MAX_VALUE : frames;
    }

    /**
     * Reads up to {@code n} frames. {@code dst[c]} receives channel {@code c};
     * channels beyond {@code dst.length} are dropped.
     * @return frames read, or -1 at the end
     */
    public int read(float[][] dst, int off, int n) throws IOException {
        if (framesLeft <= 0) return -1;
        n = (int) Math.min(n, framesLeft);
        int want = n * bytesPerFrame;
        if (raw.length < want) raw = new byte[want];
        int got = 0;
        while (got < want) {
            int r = in.read(raw, got, want - got);
            if (r < 0) break;
            got += r;
        }
        int fr = got / bytesPerFrame;
        if (fr == 0) { framesLeft = 0; return -1; }
        framesLeft -= fr;
        if (fr < n) framesLeft = 0;
        int bps = bits / 8, use = Math.min(channels, dst.length);
        for (int ch = 0; ch < use; ch++) {
            float[] d = dst[ch];
            int p = ch * bps;
            for (int i = 0; i < fr; i++, p += bytesPerFrame) d[off + i] = sample(p);
        }
        return fr;
    }

    private float sample(int p) {
        byte[] b = raw;
        if (isFloat) {
            if (bits == 32) {
                return Float.intBitsToFloat((b[p] & 0xFF) | (b[p + 1] & 0xFF) << 8 | (b[p + 2] & 0xFF) << 16 | (b[p + 3] & 0xFF) << 24);
            }
            long v = 0;
            for (int k = 7; k >= 0; k--) v = (v << 8) | (b[p + k] & 0xFF);
            return (float) Double.longBitsToDouble(v);
        }
        switch (bits) {
            case 8: return ((b[p] & 0xFF) - 128) / 128f;
            case 16: return (short) ((b[p] & 0xFF) | (b[p + 1] << 8)) / 32768f;
            case 24: return ((b[p] & 0xFF) | (b[p + 1] & 0xFF) << 8 | (b[p + 2] << 16)) / 8388608f;
            default: return ((b[p] & 0xFF) | (b[p + 1] & 0xFF) << 8 | (b[p + 2] & 0xFF) << 16 | (b[p + 3] << 24)) / 2147483648f;
        }
    }

    private void readFully(byte[] b, int n) throws IOException {
        int got = 0;
        while (got < n) {
            int r = in.read(b, got, n - got);
            if (r < 0) throw new EOFException("Unexpected end of WAV file");
            got += r;
        }
    }

    private void skip(long n) throws IOException {
        while (n > 0) {
            long s = in.skip(n);
            if (s <= 0) { if (in.read() < 0) throw new EOFException("Unexpected end of WAV file"); s = 1; }
            n -= s;
        }
    }

    private static boolean tag(byte[] b, int o, String t) {
        return b[o] == t.charAt(0) && b[o + 1] == t.charAt(1) && b[o + 2] == t.charAt(2) && b[o + 3] == t.charAt(3);
    }
    private static int u16(byte[] b, int o) { return (b[o] & 0xFF) | (b[o + 1] & 0xFF) << 8; }
    private static long u32(byte[] b, int o) { return (u16(b, o) | ((long) u16(b, o + 2) << 16)) & 0xFFFFFFFFL; }

    @Override public void close() throws IOException { in.close(); }
}
