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
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.AudioEffect;
import android.media.audiofx.AutomaticGainControl;
import android.media.audiofx.NoiseSuppressor;
import android.os.Build;
import android.os.Process;

import java.util.ArrayList;
import java.util.List;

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
    /** Largest block handed to the engine at once. */
    private static final int MAX_BLOCK = 512;

    private final Context ctx;
    private final Engine engine;
    private final Prefs prefs;
    private final Events events;

    private volatile Thread thread;
    private volatile boolean stopping;
    private AudioTrack track;
    private AudioRecord rec;
    private final List<AudioEffect> effects = new ArrayList<>();
    private volatile int inChannels;
    private volatile String routeName = "";
    private volatile boolean monitorSafe;
    private volatile boolean running;
    private volatile String sourceName = "";
    private int block = 256;

    public AudioIo(Context ctx, Engine engine, Prefs prefs, Events events) {
        this.ctx = ctx.getApplicationContext();
        this.engine = engine;
        this.prefs = prefs;
        this.events = events;
    }

    public boolean isRunning() { return running; }
    public int inputChannels() { return inChannels; }
    public String routeName() { return routeName; }
    /** Which microphone path is in use, for the input menu. */
    public String sourceName() { return sourceName; }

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
            block = nativeBurst();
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
        final float[] in = new float[MAX_BLOCK * inCh];
        final float[] out = new float[MAX_BLOCK * 2];
        long written = 0;
        long recFrames = 0;
        int silentReads = 0;
        int underruns = underrunCount();
        // Fill the output before reading any input, so it never runs dry while
        // the first blocks are being worked out.
        java.util.Arrays.fill(out, 0f);
        for (long filled = 0; filled < bufferFrames; filled += block) {
            if (track.write(out, 0, block * 2, AudioTrack.WRITE_BLOCKING) < 0) return;
            written += block;
        }
        while (!stopping) {
            int n = block;
            if (rec != null) {
                int got = rec.read(in, 0, block * inCh, AudioRecord.READ_BLOCKING);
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

            sampleClocks(written, recFrames, n);
            int outLat = outLatency(written);
            engine.process(rec != null ? in : null, inCh, out, n, reportedLag(outLat), outLat);
            int w = track.write(out, 0, n * 2, AudioTrack.WRITE_BLOCKING);
            if (w < 0) return;
            written += n;

            // If the output ever ran dry, give it more room. A tape machine reads
            // four tracks off storage for every block, so a fixed small buffer
            // cannot hold up on every phone. Not in the middle of a take: the
            // extra cushion shifts the timing, and a take should not move.
            int u = underrunCount();
            if (u != underruns) {
                underruns = u;
                if (!engine.isRecording()) written += growBuffer(out);
            }
        }
    }

    private int underrunCount() {
        try { return track.getUnderrunCount(); } catch (RuntimeException e) { return 0; }
    }

    /**
     * Widens the output cushion and fills the new room, so the next hold-up has
     * something to eat into. Returns the frames added.
     */
    private int growBuffer(float[] scratch) {
        if (bufferFrames >= maxBufferFrames) return 0;
        int before = bufferFrames;
        int want = Math.min(maxBufferFrames, bufferFrames + block * 2);
        int got = track.setBufferSizeInFrames(want);
        if (got <= before) return 0;
        bufferFrames = got;
        int add = Math.min(got - before, MAX_BLOCK);
        java.util.Arrays.fill(scratch, 0, add * 2, 0f);
        return track.write(scratch, 0, add * 2, AudioTrack.WRITE_BLOCKING) > 0 ? add : 0;
    }

    // The phone's audio clocks, read every so often and read forward in between.
    // Reading them every block costs time in the audio thread and the answers
    // wobble by a few frames, which is noise, not information.
    private static final int POLL_BLOCKS = 16;
    private final AudioTimestamp outTs = new AudioTimestamp(), inTs = new AudioTimestamp();
    private int pollIn;
    private boolean haveOutTs, haveInTs;
    private double lagEstimate = -1;

    private void sampleClocks(long written, long recFrames, int n) {
        if (--pollIn > 0) return;
        pollIn = POLL_BLOCKS;
        haveOutTs = track.getTimestamp(outTs) && outTs.framePosition > 0;
        haveInTs = false;
        if (rec != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                haveInTs = rec.getTimestamp(inTs, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS
                        && inTs.framePosition > 0;
            } catch (RuntimeException e) {
                haveInTs = false;
            }
        }
        long first = recFrames - n;
        double raw;
        if (haveOutTs && haveInTs) {
            // When the first frame of this block was captured, and which written
            // frame the listener was hearing at that moment.
            double captureNanos = inTs.nanoTime + (first - inTs.framePosition) / (double) SR * 1e9;
            double audibleThen = outTs.framePosition + (captureNanos - outTs.nanoTime) / 1e9 * SR;
            raw = written - audibleThen;
        } else {
            // No clocks: what is sitting in the two buffers is the best estimate.
            raw = rawOutLatency(written) + inBufferFrames;
        }
        if (raw < 0) raw = 0;
        if (raw > 2 * SR) raw = 2 * SR;
        // The engine only needs this to line a take up once, so a steady value
        // beats a fresh one.
        if (lagEstimate < 0) lagEstimate = raw;
        else lagEstimate += 0.25 * (raw - lagEstimate);
    }

    private int reportedLag(int outLat) {
        double base = lagEstimate >= 0 ? lagEstimate : outLat + inBufferFrames;
        return Math.max(0, (int) Math.round(base) + prefs.latencyOffset());
    }

    private double rawOutLatency(long written) {
        long audible;
        if (haveOutTs) {
            double ahead = (System.nanoTime() - outTs.nanoTime) / 1e9 * SR;
            audible = outTs.framePosition + (long) ahead;
        } else {
            audible = track.getPlaybackHeadPosition() & 0xFFFFFFFFL;
        }
        double lat = written - audible;
        if (lat < 0) lat = 0;
        if (lat > SR) lat = SR;
        return lat;
    }

    /** Frames written to the output that the listener has not heard yet. */
    private int outLatency(long written) { return (int) Math.round(rawOutLatency(written)); }

    // -------------------------------------------------------------- devices

    private int bufferFrames, maxBufferFrames, inBufferFrames = 1024;

    /** The size of one piece of audio the phone likes to work in. */
    private int nativeBurst() {
        int n = 0;
        try {
            String p = am().getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER);
            if (p != null) n = Integer.parseInt(p);
        } catch (RuntimeException ignored) { }
        if (n < 64 || n > MAX_BLOCK) n = 256;
        return n;
    }

    private void openOutput() {
        int min = AudioTrack.getMinBufferSize(SR, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT);
        int minFrames = min > 0 ? min / 8 : 4 * block;
        // Ask for room to grow: the effective size starts small and only goes up
        // if the output actually runs dry.
        maxBufferFrames = Math.max(minFrames, block * 24);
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
                .setBufferSizeInBytes(maxBufferFrames * 8)
                .setTransferMode(AudioTrack.MODE_STREAM);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) b.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY);
        track = b.build();
        if (track.getState() != AudioTrack.STATE_INITIALIZED) throw new IllegalStateException("output");
        int want = Math.max(minFrames, block * 4);
        int got = track.setBufferSizeInFrames(want);
        bufferFrames = got > 0 ? got : want;
        maxBufferFrames = Math.max(maxBufferFrames, bufferFrames);
        track.play();
    }

    private void openInput() {
        AudioDeviceInfo dev = pickInputDevice();
        // Two inputs at once is what an interface is for; a phone's own microphone
        // records best as the single channel it really is.
        boolean stereoFirst = dev != null && (kindOf(dev.getType()) == Prefs.IN_USB || maxChannels(dev) >= 2);
        int[] masks = stereoFirst
                ? new int[] {AudioFormat.CHANNEL_IN_STEREO, AudioFormat.CHANNEL_IN_MONO}
                : new int[] {AudioFormat.CHANNEL_IN_MONO, AudioFormat.CHANNEL_IN_STEREO};
        for (int src : sources()) {
            for (int mask : masks) {
                int min = AudioRecord.getMinBufferSize(SR, mask, AudioFormat.ENCODING_PCM_FLOAT);
                if (min <= 0) continue;
                int ch = mask == AudioFormat.CHANNEL_IN_STEREO ? 2 : 1;
                int bytes = Math.max(min, block * ch * 4 * 4);
                try {
                    AudioRecord r = new AudioRecord.Builder()
                            .setAudioSource(src)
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
                    sourceName = sourceLabel(src);
                    silenceProcessing(r.getAudioSessionId());
                    return;
                } catch (RuntimeException ignored) {
                    // Try the next shape, then the next source.
                }
            }
        }
    }

    private static int maxChannels(AudioDeviceInfo d) {
        int m = 0;
        int[] counts = d.getChannelCounts();
        if (counts != null) for (int c : counts) m = Math.max(m, c);
        return m;
    }

    /**
     * Microphone paths to try, best first. The phone's voice processing —
     * automatic gain, noise gating, echo cancelling — is built for speech and
     * ruins music, so the untouched path comes first where the phone has one.
     */
    private int[] sources() {
        if (!prefs.rawMic()) return new int[] {MediaRecorder.AudioSource.MIC};
        boolean unprocessed = false;
        try {
            unprocessed = "true".equals(am().getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED));
        } catch (RuntimeException ignored) { }
        if (unprocessed) {
            return new int[] {MediaRecorder.AudioSource.UNPROCESSED, MediaRecorder.AudioSource.CAMCORDER,
                    MediaRecorder.AudioSource.MIC};
        }
        // CAMCORDER is the path phones tune for loud sound rather than for speech.
        return new int[] {MediaRecorder.AudioSource.CAMCORDER, MediaRecorder.AudioSource.MIC};
    }

    private static String sourceLabel(int src) {
        if (src == MediaRecorder.AudioSource.UNPROCESSED) return "RAW";
        if (src == MediaRecorder.AudioSource.CAMCORDER) return "CAM";
        return "MIC";
    }

    /** Turns off any gain, gate or echo processing the phone attached to this recording. */
    private void silenceProcessing(int sessionId) {
        if (!prefs.rawMic()) return;
        try {
            if (AutomaticGainControl.isAvailable()) {
                AutomaticGainControl a = AutomaticGainControl.create(sessionId);
                if (a != null) { a.setEnabled(false); effects.add(a); }
            }
            if (NoiseSuppressor.isAvailable()) {
                NoiseSuppressor ns = NoiseSuppressor.create(sessionId);
                if (ns != null) { ns.setEnabled(false); effects.add(ns); }
            }
            if (AcousticEchoCanceler.isAvailable()) {
                AcousticEchoCanceler ae = AcousticEchoCanceler.create(sessionId);
                if (ae != null) { ae.setEnabled(false); effects.add(ae); }
            }
        } catch (RuntimeException ignored) {
            // Nothing to turn off on this phone.
        }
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
        for (AudioEffect fx : effects) {
            try { fx.release(); } catch (RuntimeException ignored) { }
        }
        effects.clear();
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
