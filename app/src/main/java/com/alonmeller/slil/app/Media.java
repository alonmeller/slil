package com.alonmeller.slil.app;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.os.Build;

import com.alonmeller.slil.core.Const;
import com.alonmeller.slil.core.engine.Ops;
import com.alonmeller.slil.core.engine.TapeBuilder;
import com.alonmeller.slil.core.model.Session;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;

/** Reading compressed audio (MP3, M4A, OGG...) and writing M4A, with the phone's own codecs. */
public final class Media {
    private Media() {}

    private static final long TIMEOUT = 20000;

    /**
     * Decodes any audio the phone can read into tape files.
     *
     * @param dst one file (mixed to mono) or two (left and right)
     * @return frames written
     */
    public static long decodeToTape(MediaExtractor ex, File[] dst, Ops.Progress pg) throws IOException {
        int track = -1;
        MediaFormat fmt = null;
        for (int i = 0; i < ex.getTrackCount(); i++) {
            MediaFormat f = ex.getTrackFormat(i);
            String mime = f.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("audio/")) { track = i; fmt = f; break; }
        }
        if (track < 0) throw new IOException("No audio in this file");
        ex.selectTrack(track);
        int rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
        int channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
        long durationUs = fmt.containsKey(MediaFormat.KEY_DURATION) ? fmt.getLong(MediaFormat.KEY_DURATION) : 0;

        MediaCodec codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME));
        codec.configure(fmt, null, null, 0);
        codec.start();
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        boolean sawInputEnd = false, sawOutputEnd = false;
        long frames = 0;
        float[][] planar = null;
        TapeBuilder out = null;
        try {
            out = new TapeBuilder(dst, rate, channels);
            while (!sawOutputEnd) {
                if (pg != null && pg.cancelled()) throw new Ops.Cancelled();
                if (!sawInputEnd) {
                    int ii = codec.dequeueInputBuffer(TIMEOUT);
                    if (ii >= 0) {
                        ByteBuffer buf = codec.getInputBuffer(ii);
                        int size = buf == null ? -1 : ex.readSampleData(buf, 0);
                        if (size < 0) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            sawInputEnd = true;
                        } else {
                            codec.queueInputBuffer(ii, 0, size, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }
                int oi = codec.dequeueOutputBuffer(info, TIMEOUT);
                if (oi >= 0) {
                    ByteBuffer buf = codec.getOutputBuffer(oi);
                    if (buf != null && info.size > 0) {
                        buf.position(info.offset);
                        buf.limit(info.offset + info.size);
                        MediaFormat of = codec.getOutputFormat();
                        int ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                        boolean isFloat = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N
                                && of.containsKey(MediaFormat.KEY_PCM_ENCODING)
                                && of.getInteger(MediaFormat.KEY_PCM_ENCODING) == android.media.AudioFormat.ENCODING_PCM_FLOAT;
                        int n = info.size / (ch * (isFloat ? 4 : 2));
                        int keep = Math.min(ch, 2);
                        if (planar == null || planar.length < keep || planar[0].length < n) planar = new float[Math.max(2, keep)][Math.max(4096, n)];
                        ByteBuffer bb = buf.slice().order(ByteOrder.LITTLE_ENDIAN);
                        if (isFloat) {
                            java.nio.FloatBuffer fb = bb.asFloatBuffer();
                            for (int i = 0; i < n; i++) {
                                for (int c = 0; c < ch; c++) {
                                    float v = fb.get(i * ch + c);
                                    if (c < keep) planar[c][i] = v;
                                }
                            }
                        } else {
                            ShortBuffer sb = bb.asShortBuffer();
                            for (int i = 0; i < n; i++) {
                                for (int c = 0; c < ch; c++) {
                                    short v = sb.get(i * ch + c);
                                    if (c < keep) planar[c][i] = v / 32768f;
                                }
                            }
                        }
                        for (int done = 0; done < n; ) {
                            int c = Math.min(4096, n - done);
                            float[][] slice = planar;
                            if (done > 0) {
                                slice = new float[planar.length][c];
                                for (int k = 0; k < planar.length; k++) System.arraycopy(planar[k], done, slice[k], 0, c);
                            }
                            out.write(slice, c);
                            done += c;
                        }
                        frames += n;
                        if (pg != null && durationUs > 0) {
                            pg.update(Math.min(1f, (float) (info.presentationTimeUs / (double) durationUs)));
                        }
                    }
                    codec.releaseOutputBuffer(oi, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) sawOutputEnd = true;
                } else if (oi == MediaCodec.INFO_TRY_AGAIN_LATER && sawInputEnd) {
                    // Keep draining until the end-of-stream flag arrives.
                    if (frames > Const.MAX_TAPE_FRAMES) break;
                }
                if (out.frames() >= Const.MAX_TAPE_FRAMES) break;
            }
            out.finish();
            return out.frames();
        } finally {
            try { codec.stop(); } catch (RuntimeException ignored) { }
            codec.release();
            if (out != null) out.close();
        }
    }

    /** Encodes a finished mix as M4A (AAC), straight from the session. */
    public static void renderMixToM4a(Session s, File dst, Ops.Progress pg) throws IOException {
        MediaFormat fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, Const.SR, 2);
        fmt.setInteger(MediaFormat.KEY_AAC_PROFILE, android.media.MediaCodecInfo.CodecProfileLevel.AACObjectLC);
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, 256000);
        fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024);
        MediaCodec codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
        codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        codec.start();
        MediaMuxer muxer = new MediaMuxer(dst.getPath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        final int[] muxTrack = {-1};
        final boolean[] muxing = {false};
        final long[] fed = {0};
        try {
            Ops.renderMix(s, (l, r, n) -> {
                int at = 0;
                while (at < n) {
                    int ii = codec.dequeueInputBuffer(TIMEOUT);
                    if (ii >= 0) {
                        ByteBuffer b = codec.getInputBuffer(ii);
                        if (b == null) break;
                        b.clear();
                        int room = b.remaining() / 4;
                        int c = Math.min(room, n - at);
                        ShortBuffer sb = b.asShortBuffer();
                        for (int i = 0; i < c; i++) {
                            sb.put(pcm(l[at + i]));
                            sb.put(pcm(r[at + i]));
                        }
                        long us = fed[0] * 1000000L / Const.SR;
                        codec.queueInputBuffer(ii, 0, c * 4, us, 0);
                        fed[0] += c;
                        at += c;
                    }
                    drain(codec, muxer, info, muxTrack, muxing, false);
                }
            }, pg);
            // Flush the encoder.
            int ii = codec.dequeueInputBuffer(TIMEOUT * 10);
            if (ii >= 0) codec.queueInputBuffer(ii, 0, 0, fed[0] * 1000000L / Const.SR, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            drain(codec, muxer, info, muxTrack, muxing, true);
        } catch (IOException | RuntimeException e) {
            dst.delete();
            throw e;
        } finally {
            try { codec.stop(); } catch (RuntimeException ignored) { }
            codec.release();
            try { if (muxing[0]) muxer.stop(); } catch (RuntimeException ignored) { }
            muxer.release();
        }
    }

    private static short pcm(float x) {
        int v = (int) Math.rint(x * 32768.0);
        return (short) (v > 32767 ? 32767 : (v < -32768 ? -32768 : v));
    }

    private static void drain(MediaCodec codec, MediaMuxer muxer, MediaCodec.BufferInfo info,
                              int[] muxTrack, boolean[] muxing, boolean toEnd) {
        while (true) {
            int oi = codec.dequeueOutputBuffer(info, toEnd ? TIMEOUT * 10 : 0);
            if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                muxTrack[0] = muxer.addTrack(codec.getOutputFormat());
                muxer.start();
                muxing[0] = true;
                continue;
            }
            if (oi < 0) {
                if (toEnd && oi == MediaCodec.INFO_TRY_AGAIN_LATER) continue;
                return;
            }
            ByteBuffer b = codec.getOutputBuffer(oi);
            boolean config = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
            if (b != null && info.size > 0 && !config && muxing[0]) muxer.writeSampleData(muxTrack[0], b, info);
            boolean end = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
            codec.releaseOutputBuffer(oi, false);
            if (end) return;
        }
    }

    /** Reads an audio file of any kind the phone supports into tape files. */
    public static long importAudio(InputStream wavTry, java.io.FileDescriptor fd, File[] dst, Ops.Progress pg) throws IOException {
        if (wavTry != null) {
            try {
                return Ops.wavToTape(wavTry, dst, pg);
            } catch (IOException notWav) {
                // Not a WAV: fall through to the phone's decoders.
            } finally {
                try { wavTry.close(); } catch (IOException ignored) { }
            }
        }
        MediaExtractor ex = new MediaExtractor();
        try {
            ex.setDataSource(fd);
            return decodeToTape(ex, dst, pg);
        } finally {
            ex.release();
        }
    }
}
