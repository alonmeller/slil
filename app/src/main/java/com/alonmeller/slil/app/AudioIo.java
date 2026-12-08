package com.alonmeller.slil.app;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTimestamp;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Process;

import com.alonmeller.slil.core.Const;
import com.alonmeller.slil.core.engine.Engine;

/**
 * The audio loop: reads the microphone (or interface), hands the frames to the
 * engine together with how far behind the sound is, and plays the result.
 *
 * Timing is what matters here. Each round it works out two numbers:
 * how many frames have been written but not heard yet, and how many frames
 * ago the sound was playing that the incoming frames were recorded against.
 * It uses the phone's own audio timestamps when they are available, and falls
 * back to buffer counting when they are not.
 */
public final class AudioIo {
    /** What the loop reports back to the app. */
    public interface Events {
        /** The loop started; {@code inputChannels} is 0 when there is no input. */
        void onStarted(int inputChannels, String routeName, boolean monitorSafe);
        /** The loop stopped on its own because the device went away. */
        void onLost();
    }

    private static final int SR = Const.SR;
    private static final int BLOCK = 256;

    private final Context ctx;
    private final Engine engine;
    private final Prefs prefs;
    private final Events events;

    private volatile Thread thread;
    private volatile boolean stopping;
    private AudioTrack track;
    private AudioRecord rec;
    private volatile int inChannels;
    private volatile String routeName = "";
    private volatile boolean monitorSafe;
    private volatile boolean running;

    public AudioIo(Context ctx, Engine engine, Prefs prefs, Events events) {
        this.ctx = ctx.getApplicationContext();
        this.engine = engine;
        this.prefs = prefs;
        this.events = events;
    }

    public boolean isRunning() { return running; }
    public int inputChannels() { return inChannels; }
    public String routeName() { return routeName; }

    /** Starts the loop. {@code withInput} is false when the app has no microphone permission. */
    public synchronized void start(boolean withInput) {
        if (thread != null) return;
        stopping = false;
        final boolean wantInput = withInput;
        Thread t = new Thread(() -> run(wantInput), "slil-audio");
        t.setPriority(Thread.MAX_PRIORITY);
        thread = t;
        t.start();
    }

    public synchronized void stop() {
        Thread t = thread;
        if (t == null) return;
        stopping = true;
        thread = null;
        try { t.join(1500); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    }

    /** Restarts the loop, for when the input choice or the headphones changed. */
    public synchronized void restart(boolean withInput) {
        stop();
        start(withInput);
    }

    // ------------------------------------------------------------------ loop

    private void run(boolean wantInput) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        try {
            openOutput();
            if (wantInput) openInput();
            inChannels = rec != null ? channelCount(rec.getChannelConfiguration(), rec.getChannelCount()) : 0;
            describeRoute();
            running = true;
            engine.setInput(rec != null, monitorSafe);
            events.onStarted(inChannels, routeName, monitorSafe);
            loop();
        } catch (RuntimeException e) {
            // A device that disappears mid-call throws; treat it as a lost route.
        } finally {
            running = false;
            engine.setInput(false, false);
            engine.ioStopped();
            closeAll();
            if (!stopping) events.onLost();
        }
    }

    private void loop() {
        final int inCh = Math.max(1, inChannels);
        final float[] in = new float[BLOCK * inCh];
        final float[] out = new float[BLOCK * 2];
        final AudioTimestamp outTs = new AudioTimestamp(), inTs = new AudioTimestamp();
        long written = 0;
        long recFrames = 0;
        int silentReads = 0;
        // Pre-roll, so the output never starves while the first blocks are computed.
        int prime = Math.max(2, outBufferFrames / BLOCK / 2);
        for (int i = 0; i < prime; i++) {
            java.util.Arrays.fill(out, 0f);
            if (track.write(out, 0, out.length, AudioTrack.WRITE_BLOCKING) < 0) return;
            written += BLOCK;
        }
        while (!stopping) {
            int n = BLOCK;
            if (rec != null) {
                int got = rec.read(in, 0, BLOCK * inCh, AudioRecord.READ_BLOCKING);
                if (got < 0) return;
                n = got / inCh;
                if (n <= 0) {
                    if (++silentReads > 200) return;
                    continue;
                }
                silentReads = 0;
                recFrames += n;
            } else {
                java.util.Arrays.fill(in, 0f);
            }

            int outLat = outLatency(outTs, written);
            int lag = lagFrames(outTs, inTs, written, recFrames, n, outLat);
            engine.process(rec != null ? in : null, inCh, out, n, lag, outLat);
            int w = track.write(out, 0, n * 2, AudioTrack.WRITE_BLOCKING);
            if (w < 0) return;
            written += n;
        }
    }

    /** Frames written to the output that the listener has not heard yet. */
    private int outLatency(AudioTimestamp ts, long written) {
        long audible;
        if (track.getTimestamp(ts) && ts.framePosition > 0) {
            double ahead = (System.nanoTime() - ts.nanoTime) / 1e9 * SR;
            audible = ts.framePosition + (long) ahead;
        } else {
            audible = track.getPlaybackHeadPosition() & 0xFFFFFFFFL;
        }
        long lat = written - audible;
        if (lat < 0) lat = 0;
        if (lat > SR) lat = SR;                 // a nonsense reading must not throw the tape off
        return (int) lat;
    }

    /**
     * How many output frames ago the sound was audible that the frames just
     * read were recorded against.
     */
    private int lagFrames(AudioTimestamp outTs, AudioTimestamp inTs, long written, long recFrames, int n, int outLat) {
        int lag;
        long captureNanos = 0;
        boolean haveIn = false;
        if (rec != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N
                && rec.getTimestamp(inTs, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS && inTs.framePosition > 0) {
            // When the first frame of this block was captured.
            long first = recFrames - n;
            captureNanos = inTs.nanoTime + (long) ((first - inTs.framePosition) / (double) SR * 1e9);
            haveIn = true;
        }
        if (haveIn && outTs.framePosition > 0) {
            // Which written frame was audible at that moment.
            double audibleThen = outTs.framePosition + (captureNanos - outTs.nanoTime) / 1e9 * SR;
            lag = (int) Math.round(written - audibleThen);
        } else {
            // No timestamps: the output buffer plus the input buffer is the best estimate.
            lag = outLat + inBufferFrames;
        }
        if (lag < 0) lag = 0;
        if (lag > 2 * SR) lag = 2 * SR;
        return lag + prefs.latencyOffset();
    }

    // -------------------------------------------------------------- devices

    private int outBufferFrames = 4 * BLOCK, inBufferFrames = 2 * BLOCK;

    private void openOutput() {
        int min = AudioTrack.getMinBufferSize(SR, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT);
        if (min <= 0) min = 4 * BLOCK * 2 * 4;
        int bytes = Math.max(min, BLOCK * 2 * 4 * 4);
        outBufferFrames = bytes / 8;
        AudioTrack.Builder b = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build())
                .setAudioFormat(new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setSampleRate(SR)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build())
                .setBufferSizeInBytes(bytes)
                .setTransferMode(AudioTrack.MODE_STREAM);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) b.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY);
        track = b.build();
        if (track.getState() != AudioTrack.STATE_INITIALIZED) throw new IllegalStateException("output");
        track.play();
    }

    private void openInput() {
        AudioDeviceInfo dev = pickInputDevice();
        int[] masks = {AudioFormat.CHANNEL_IN_STEREO, AudioFormat.CHANNEL_IN_MONO};
        for (int mask : masks) {
            int min = AudioRecord.getMinBufferSize(SR, mask, AudioFormat.ENCODING_PCM_FLOAT);
            if (min <= 0) continue;
            int ch = mask == AudioFormat.CHANNEL_IN_STEREO ? 2 : 1;
            int bytes = Math.max(min, BLOCK * ch * 4 * 4);
            try {
                AudioRecord r = new AudioRecord.Builder()
                        .setAudioSource(source())
                        .setAudioFormat(new AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                                .setSampleRate(SR)
                                .setChannelMask(mask)
                                .build())
                        .setBufferSizeInBytes(bytes)
                        .build();
                if (r.getState() != AudioRecord.STATE_INITIALIZED) { r.release(); continue; }
                if (dev != null) r.setPreferredDevice(dev);
                r.startRecording();
                if (r.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) { r.release(); continue; }
                rec = r;
                inBufferFrames = bytes / (4 * ch);
                return;
            } catch (RuntimeException ignored) {
                // Try the next channel count.
            }
        }
    }

    private int source() {
        // The raw source skips the phone's noise suppression, which would chew up music.
        if (prefs.rawMic() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) return MediaRecorder.AudioSource.UNPROCESSED;
        return MediaRecorder.AudioSource.MIC;
    }

    private AudioManager am() { return (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE); }

    private AudioDeviceInfo pickInputDevice() {
        int choice = prefs.inputChoice();
        AudioDeviceInfo[] all = am().getDevices(AudioManager.GET_DEVICES_INPUTS);
        if (all == null) return null;
        AudioDeviceInfo best = null;
        for (AudioDeviceInfo d : all) {
            int kind = kindOf(d.getType());
            if (choice != Prefs.IN_AUTO) {
                if (kind == choice) return d;
                continue;
            }
            // Automatic: anything plugged in beats the built-in microphone.
            int rank = rank(kind);
            if (best == null || rank > rank(kindOf(best.getType()))) best = d;
        }
        return choice == Prefs.IN_AUTO ? best : null;
    }

    private static int kindOf(int type) {
        switch (type) {
            case AudioDeviceInfo.TYPE_BUILTIN_MIC: return Prefs.IN_BUILTIN;
            case AudioDeviceInfo.TYPE_WIRED_HEADSET: return Prefs.IN_WIRED;
            case AudioDeviceInfo.TYPE_USB_DEVICE:
            case AudioDeviceInfo.TYPE_USB_ACCESSORY:
            case AudioDeviceInfo.TYPE_USB_HEADSET: return Prefs.IN_USB;
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO: return Prefs.IN_BT;
            default: return -1;
        }
    }

    private static int rank(int kind) {
        switch (kind) {
            case Prefs.IN_USB: return 3;
            case Prefs.IN_WIRED: return 2;
            case Prefs.IN_BUILTIN: return 1;
            default: return 0;
        }
    }

    private static int channelCount(int config, int fallback) {
        if (config == AudioFormat.CHANNEL_IN_STEREO) return 2;
        if (config == AudioFormat.CHANNEL_IN_MONO) return 1;
        return Math.max(1, fallback);
    }

    /** Works out what the sound is going out through, and whether monitoring would howl. */
    private void describeRoute() {
        boolean phones = false, usb = false;
        AudioDeviceInfo[] outs = am().getDevices(AudioManager.GET_DEVICES_OUTPUTS);
        if (outs != null) {
            for (AudioDeviceInfo d : outs) {
                switch (d.getType()) {
                    case AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
                    case AudioDeviceInfo.TYPE_WIRED_HEADSET:
                        phones = true;
                        break;
                    case AudioDeviceInfo.TYPE_USB_DEVICE:
                    case AudioDeviceInfo.TYPE_USB_HEADSET:
                        usb = true;
                        break;
                    default:
                        break;
                }
            }
        }
        monitorSafe = phones || usb;
        int inKind = rec == null ? -1 : kindOf(preferredKind());
        String key;
        if (usb || inKind == Prefs.IN_USB) key = "input_usb";
        else if (inKind == Prefs.IN_WIRED || phones) key = "input_wired";
        else if (inKind == Prefs.IN_BT) key = "input_bt";
        else if (rec == null) key = "input_builtin";
        else key = "input_builtin";
        routeName = com.alonmeller.slil.ui.Strings.get(key) + (inChannels == 2 ? " · 2" : "");
    }

    private int preferredKind() {
        if (rec == null) return -1;
        AudioDeviceInfo d = null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) d = rec.getRoutedDevice();
        return d == null ? AudioDeviceInfo.TYPE_BUILTIN_MIC : d.getType();
    }

    private void closeAll() {
        AudioRecord r = rec;
        rec = null;
        if (r != null) {
            try { r.stop(); } catch (RuntimeException ignored) { }
            r.release();
        }
        AudioTrack t = track;
        track = null;
        if (t != null) {
            try { t.pause(); t.flush(); t.stop(); } catch (RuntimeException ignored) { }
            t.release();
        }
    }
}
