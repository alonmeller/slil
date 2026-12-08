package com.alonmeller.slil.core.io;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Writes a mono or stereo WAV file as 16-bit, 24-bit or 32-bit float. */
public final class WavWriter implements Closeable {
    public static final int PCM16 = 16, PCM24 = 24, FLOAT32 = 32;

    private final RandomAccessFile raf;
    private final int channels, format, sampleRate;
    private final ByteBuffer buf;
    private long frames;
    private long seed = 0x2545F4914F6CDD1DL;
    private boolean closed;

    public WavWriter(File f, int sampleRate, int channels, int format) throws IOException {
        if (channels < 1 || channels > 2) throw new IllegalArgumentException("channels");
        if (format != PCM16 && format != PCM24 && format != FLOAT32) throw new IllegalArgumentException("format");
        this.channels = channels; this.format = format; this.sampleRate = sampleRate;
        raf = new RandomAccessFile(f, "rw");
        raf.setLength(0);
        raf.write(header(0));
        buf = ByteBuffer.allocate(1 << 16).order(ByteOrder.LITTLE_ENDIAN);
    }

    private int headerSize() { return format == FLOAT32 ? 58 : 44; }

    private byte[] header(long n) {
        int bytes = format / 8;
        long data = Math.min(n * channels * bytes, 0xFFFFFFFFL - 64);
        ByteBuffer b = ByteBuffer.allocate(headerSize()).order(ByteOrder.LITTLE_ENDIAN);
        b.put(new byte[] {'R', 'I', 'F', 'F'}).putInt((int) (data + headerSize() - 8));
        b.put(new byte[] {'W', 'A', 'V', 'E', 'f', 'm', 't', ' '}).putInt(format == FLOAT32 ? 18 : 16);
        b.putShort((short) (format == FLOAT32 ? 3 : 1)).putShort((short) channels).putInt(sampleRate);
        b.putInt(sampleRate * channels * bytes).putShort((short) (channels * bytes)).putShort((short) format);
        if (format == FLOAT32) {
            b.putShort((short) 0);
            b.put(new byte[] {'f', 'a', 'c', 't'}).putInt(4).putInt((int) Math.min(n, 0xFFFFFFFFL));
        }
        b.put(new byte[] {'d', 'a', 't', 'a'}).putInt((int) data);
        return b.array();
    }

    /** Triangular dither of one 16-bit step, so quiet tails fade into noise instead of grit. */
    private float dither() {
        seed ^= seed << 13; seed ^= seed >>> 7; seed ^= seed << 17;
        float a = (seed & 0xFFFF) / 65536f, b = ((seed >>> 16) & 0xFFFF) / 65536f;
        return a - b;
    }

    /** Appends {@code n} frames. For mono files {@code r} is ignored and may be null. */
    public void write(float[] l, float[] r, int off, int n) throws IOException {
        for (int i = off, end = off + n; i < end; i++) {
            if (buf.remaining() < 16) flush();
            put(l[i]);
            if (channels == 2) put(r[i]);
        }
        frames += n;
    }

    private void put(float x) {
        switch (format) {
            case FLOAT32: buf.putFloat(x); break;
            case PCM24: {
                double v = Math.rint(x * 8388608.0);
                int s = v > 8388607 ? 8388607 : (v < -8388608 ? -8388608 : (int) v);
                buf.put((byte) s).put((byte) (s >> 8)).put((byte) (s >> 16));
                break;
            }
            default: {
                double v = Math.rint(x * 32768.0 + dither());
                buf.putShort((short) (v > 32767 ? 32767 : (v < -32768 ? -32768 : (int) v)));
            }
        }
    }

    private void flush() throws IOException {
        raf.write(buf.array(), 0, buf.position());
        buf.clear();
    }

    public long frames() { return frames; }

    @Override public void close() throws IOException {
        if (closed) return;
        closed = true;
        try {
            flush();
            raf.seek(0);
            raf.write(header(frames));
        } finally {
            raf.close();
        }
    }
}
