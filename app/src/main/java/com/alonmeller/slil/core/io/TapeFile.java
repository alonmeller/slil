package com.alonmeller.slil.core.io;

import com.alonmeller.slil.core.Const;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;

/**
 * One track of tape: a mono 32-bit float WAV file at 48 kHz that can be read
 * and overwritten at any position. Positions are in frames from the start of
 * the tape. Reading outside the recorded part returns silence.
 */
public final class TapeFile implements Closeable {
    /** Bytes of WAV header before the first sample. */
    public static final int HEADER = 58;

    private final File file;
    private final RandomAccessFile raf;
    final FileChannel ch;
    private volatile long frames;
    private volatile boolean closed;

    private TapeFile(File file, RandomAccessFile raf, long frames) {
        this.file = file; this.raf = raf; this.ch = raf.getChannel(); this.frames = frames;
    }

    /** Opens the tape, creating an empty one if the file does not exist. */
    public static TapeFile open(File f) throws IOException {
        boolean fresh = !f.exists() || f.length() == 0;
        RandomAccessFile raf = new RandomAccessFile(f, "rw");
        try {
            if (fresh) {
                raf.setLength(0);
                raf.write(header(0));
                return new TapeFile(f, raf, 0);
            }
            byte[] h = new byte[HEADER];
            raf.seek(0);
            if (raf.length() < HEADER) throw new IOException("Not a tape file: " + f.getName());
            raf.readFully(h);
            if (h[0] != 'R' || h[1] != 'I' || h[2] != 'F' || h[3] != 'F' || h[20] != 3 || h[22] != 1
                    || h[50] != 'd' || h[51] != 'a' || h[52] != 't' || h[53] != 'a') {
                throw new IOException("Not a tape file: " + f.getName());
            }
            return new TapeFile(f, raf, (raf.length() - HEADER) / 4);
        } catch (IOException e) {
            try { raf.close(); } catch (IOException ignored) { }
            throw e;
        }
    }

    static byte[] header(long frames) {
        long data = Math.min(frames * 4, 0xFFFFFFFFL - HEADER);
        ByteBuffer b = ByteBuffer.allocate(HEADER).order(ByteOrder.LITTLE_ENDIAN);
        b.put(new byte[] {'R', 'I', 'F', 'F'}).putInt((int) (data + HEADER - 8));
        b.put(new byte[] {'W', 'A', 'V', 'E', 'f', 'm', 't', ' '}).putInt(18);
        b.putShort((short) 3).putShort((short) 1).putInt(Const.SR).putInt(Const.SR * 4);
        b.putShort((short) 4).putShort((short) 32).putShort((short) 0);
        b.put(new byte[] {'f', 'a', 'c', 't'}).putInt(4).putInt((int) Math.min(frames, 0xFFFFFFFFL));
        b.put(new byte[] {'d', 'a', 't', 'a'}).putInt((int) data);
        return b.array();
    }

    public File file() { return file; }

    /** Number of frames on the tape. */
    public long frames() { return frames; }

    public boolean isClosed() { return closed; }

    void grow(long newFrames) { if (newFrames > frames) frames = newFrames; }

    /** Cuts the tape to {@code n} frames, or extends it with silence. */
    public synchronized void setFrames(long n) throws IOException {
        raf.setLength(HEADER + n * 4);
        frames = n;
    }

    /** Brings the sizes in the WAV header up to date, so other programs can open the file. */
    public synchronized void flushHeader() throws IOException {
        if (closed) return;
        ByteBuffer b = ByteBuffer.wrap(header(frames));
        while (b.hasRemaining()) ch.write(b, b.position());
    }

    @Override public synchronized void close() {
        if (closed) return;
        try { flushHeader(); } catch (IOException ignored) { }
        closed = true;
        try { raf.close(); } catch (IOException ignored) { }
    }
}
