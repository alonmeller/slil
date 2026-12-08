package com.alonmeller.slil.core.engine;

import com.alonmeller.slil.core.Const;
import com.alonmeller.slil.core.dsp.Click;
import com.alonmeller.slil.core.io.TapeIo;
import com.alonmeller.slil.core.model.Laws;
import com.alonmeller.slil.core.model.Session;
import com.alonmeller.slil.core.model.SessionState;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.locks.LockSupport;

/**
 * The tape machine. The audio loop calls {@link #process} with the latest
 * input and gets the next piece of output back; the buttons on screen call the
 * transport methods. Recorded input is placed on the tape at the position the
 * player was actually hearing when they played it.
 */
public final class Engine implements RecWriter.Events {
    public static final int STOPPED = 0, PREROLL = 1, PLAYING = 2, RECORDING = 3;

    /** Callbacks arrive on a helper thread, never on the audio thread. */
    public interface Listener {
        /** The transport stopped (by button, at the end of the song, or after an error). */
        void onStopped();
        /** A take has been written to the tape. */
        void onTake(boolean recorded);
        /** Something went wrong: "full", "disk", "overrun", "noinput", "arm", "internal". */
        void onError(String code);
        /** The alignment test finished; {@code frames} is the correction to add. */
        void onCalibrated(boolean ok, int frames, float confidence);
    }

    private static final int HN = 1024;                  // history entries kept
    private static final double SPEED_SLEW = 9.0;        // speed change per second while rolling

    private final Object lock = new Object();
    private final Mixer mixer = new Mixer();
    private final Click click = new Click(Const.SR);
    private final TapeIo io = new TapeIo(4096);
    private final RecQueue queue = new RecQueue(256);
    private final UndoStack undo;
    private final RecWriter writer;
    private final ExecutorService notifier = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "slil-events");
        t.setDaemon(true);
        return t;
    });
    private volatile Listener listener;
    private volatile Thread writerThread;
    private volatile boolean shutdown;

    private Session session;
    private SessionState st;

    // Transport (guarded by lock)
    private volatile int state = STOPPED;
    private double tapePos;
    private double speedNow = 1.0;
    private double prerollEnd;
    private boolean prerollSilent, prerollRecord;
    private long outPos;
    private int lastOutLat;
    private boolean busy;
    private volatile double shownPos;
    private volatile boolean inputRunning;
    private volatile boolean monitorAllowed;

    // The take being recorded (guarded by lock)
    private boolean recOpen, draining, pendingEnd, overrun;
    private long recStartOut, recEndOut;
    private int recMask, takeId;
    private boolean recLayer;

    // Which tape position each rendered output frame played (guarded by lock)
    private final long[] hOut = new long[HN];
    private final int[] hN = new int[HN];
    private final double[] hTape = new double[HN], hSpeed = new double[HN];
    private final boolean[] hRoll = new boolean[HN];
    private long hCount, hScan;

    // Input frames arrive one after another, so their place on the output
    // timeline is a straight line: frame i was played against output frame
    // i + inMap. The reported lag only sets that line; it is not used again
    // frame by frame, because it wobbles by a few frames every block and
    // following it would chop the take into pieces.
    private long inCount, inMap;
    private boolean haveMap;
    private int creep;

    private Calibrator calib;

    // Work buffers for the audio thread
    private final float[][] tb = new float[Const.TRACKS][Const.MAX_BLOCK], lb = new float[Const.TRACKS][Const.MAX_BLOCK];
    private final float[][] tapeIn = new float[Const.TRACKS][], liveIn = new float[Const.TRACKS][];
    private final float[] mixL = new float[Const.MAX_BLOCK], mixR = new float[Const.MAX_BLOCK];
    private final float[] src = new float[4096];

    // Meters, read by the screen
    private final float[] trackMeter = new float[Const.TRACKS], inMeter = new float[Const.TRACKS];
    private volatile float masterL, masterR;
    private volatile boolean inputClip;

    public Engine(File undoDir) {
        undo = new UndoStack(undoDir);
        writer = new RecWriter(queue, undo, this);
    }

    public void setListener(Listener l) { listener = l; }

    public UndoStack undoStack() { return undo; }

    public Session session() { return session; }

    // ---------------------------------------------------------------- set-up

    /** Loads a session into the machine. The transport must be stopped. */
    public void attach(Session s) {
        synchronized (lock) {
            if (state != STOPPED) stopLocked(false);
            if (recOpen) finishTake();
        }
        awaitIdle(3000);
        synchronized (lock) {
            session = s;
            st = s == null ? null : s.state;
            writer.setSession(s);
            tapePos = s == null ? 0 : s.state.position;
            shownPos = tapePos;
            mixer.reset();
            click.reset();
        }
        undo.clear();
    }

    /** Starts the thread that writes recordings to storage. */
    public void start() {
        if (writerThread != null) return;
        shutdown = false;
        Thread t = new Thread(() -> {
            while (!shutdown) {
                if (!writer.drain()) LockSupport.parkNanos(4_000_000L);
            }
        }, "slil-writer");
        t.setDaemon(true);
        writerThread = t;
        t.start();
    }

    public void shutdown() {
        shutdown = true;
        Thread t = writerThread;
        if (t != null) LockSupport.unpark(t);
        writerThread = null;
        notifier.shutdown();
    }

    /** Writes waiting recordings now, on the calling thread. For use without {@link #start}. */
    public boolean pumpWriter() { return writer.drain(); }

    private void wakeWriter() {
        Thread t = writerThread;
        if (t != null) LockSupport.unpark(t);
    }

    /** Waits until no take is open and everything recorded is on the tape. */
    public boolean awaitIdle(long millis) {
        long end = System.nanoTime() + millis * 1_000_000L;
        while (true) {
            boolean open;
            synchronized (lock) { open = recOpen; }
            if (!open && !writer.isBusy()) return true;
            if (writerThread == null) { if (!writer.drain() && open) return false; continue; }
            if (System.nanoTime() > end) return false;
            LockSupport.parkNanos(2_000_000L);
        }
    }

    /** The audio loop reports whether a live input is running, and whether hearing it is safe (headphones). */
    public void setInput(boolean running, boolean monitorOk) {
        synchronized (lock) {
            inputRunning = running;
            monitorAllowed = monitorOk;
            // A new input stream starts a new timeline.
            haveMap = false;
            inCount = 0;
        }
    }

    public boolean inputRunning() { return inputRunning; }
    public boolean monitorAllowed() { return monitorAllowed; }

    /** The audio loop is about to stop calling {@link #process}: close whatever is open. */
    public void ioStopped() {
        boolean stopped = false;
        synchronized (lock) {
            if (state != STOPPED) { stopLocked(false); stopped = true; }
            if (recOpen) finishTake();
            calib = null;
        }
        if (stopped) post(() -> { Listener l = listener; if (l != null) l.onStopped(); });
    }

    // ------------------------------------------------------------- transport

    public int state() { return state; }
    public boolean isRolling() { return state != STOPPED; }
    public boolean isRecording() { return state == RECORDING; }

    /** Tape position under the playback head as the listener hears it, in frames. Negative during a count-in. */
    public double position() { return shownPos; }

    /** Current tape speed (1 = normal). */
    public double speed() { return speedNow; }

    public void play() {
        synchronized (lock) {
            if (st == null || busy || calib != null) return;
            if (state == RECORDING) { punchOut(); return; }
            if (state != STOPPED) return;
            startLocked(false);
        }
    }

    /** From stop: starts recording (after the count-in). While playing: punches in. While recording: punches out. */
    public void record() {
        String err = null;
        synchronized (lock) {
            if (st == null || busy || calib != null) return;
            if (state == RECORDING) { punchOut(); return; }
            if (state == PREROLL) return;
            if (armedMask() == 0) err = "arm";
            else if (!inputRunning) err = "noinput";
            else if (state == STOPPED) startLocked(true);
            else {
                state = RECORDING;
                if (!openRec(heardFrame())) { state = PLAYING; err = "overrun"; }
            }
        }
        if (err != null) error(err);
    }

    public void stop() {
        boolean was;
        synchronized (lock) {
            was = state != STOPPED;
            if (was) stopLocked(true);
        }
        if (was) post(() -> { Listener l = listener; if (l != null) l.onStopped(); });
    }

    /** Moves the tape to {@code frame}. */
    public void locate(long frame) {
        boolean cancelled = false;
        synchronized (lock) {
            if (st == null) return;
            if (frame < 0) frame = 0;
            if (frame > Const.MAX_TAPE_FRAMES) frame = Const.MAX_TAPE_FRAMES;
            if (state == PREROLL) { state = STOPPED; cancelled = true; }     // moving the tape cancels a count-in
            tapePos = frame;
            shownPos = frame;
            if (state == STOPPED) st.position = frame;
        }
        if (cancelled) post(() -> { Listener l = listener; if (l != null) l.onStopped(); });
    }

    /** Back to the start of the loop when looping, otherwise to the start of the tape. */
    public void rewindToStart() {
        long to = 0;
        synchronized (lock) {
            if (st == null) return;
            if (st.loop && st.marksValid() && shownPos > st.markA + Const.SR / 10) to = st.markA;
        }
        locate(to);
    }

    /** Arms or disarms a track for recording. Not possible in the middle of a take. */
    public boolean setArm(int t, boolean on) {
        synchronized (lock) {
            if (st == null || state == RECORDING || recOpen) return false;
            st.tracks[t].arm = on;
            return true;
        }
    }

    private int armedMask() {
        int m = 0;
        for (int t = 0; t < Const.TRACKS; t++) if (st.tracks[t].arm) m |= 1 << t;
        return m;
    }

    private boolean loopOk() { return st.loop && st.marksValid(); }
    private boolean punchOk() { return st.punch && st.marksValid(); }

    /** The output frame the listener is hearing right now, in history terms. */
    private long heardFrame() { return outPos - lastOutLat - Mixer.LATENCY; }

    private void startLocked(boolean record) {
        startRolling(record);
        shownPos = tapePos;
    }

    private void startRolling(boolean record) {
        long p0 = (long) Math.rint(Math.max(0, tapePos));
        if (loopOk() && (p0 < st.markA || p0 >= st.markB)) p0 = st.markA;
        speedNow = Laws.speedRatio(st.speed);
        click.reset();
        if (!record) {
            tapePos = p0;
            state = PLAYING;
            return;
        }
        double runUp = st.click ? 2 * st.barFrames() : 3.0 * Const.SR;
        if (punchOk()) {
            // Auto punch: roll in from before the first mark; recording happens only between the marks.
            double start = p0 < st.markA ? p0 : Math.max(0, st.markA - runUp);
            tapePos = Math.floor(start);
            state = RECORDING;
            if (!openRec(outPos)) { state = STOPPED; post(() -> error("overrun")); }
        } else if (st.countIn == SessionState.COUNT_1 || st.countIn == SessionState.COUNT_2) {
            // Count-in: silent bars before the start, on the beat grid of the song.
            double beat = st.beatFrames();
            double start = Math.floor((p0 - st.countIn * st.barFrames()) / beat + 1e-9) * beat;
            tapePos = Math.floor(start);
            prerollEnd = p0; prerollSilent = true; prerollRecord = true;
            state = PREROLL;
        } else if (st.countIn == SessionState.COUNT_RUNUP && p0 > 0) {
            // Run-up: play the song for a moment, then drop into record at the starting point.
            tapePos = Math.floor(Math.max(0, p0 - runUp));
            prerollEnd = p0; prerollSilent = false; prerollRecord = true;
            state = PREROLL;
        } else {
            tapePos = p0;
            state = RECORDING;
            if (!openRec(outPos)) { state = STOPPED; post(() -> error("overrun")); }
        }
    }

    private void punchOut() {
        closeRec(heardFrame());
        state = PLAYING;
    }

    private void stopLocked(boolean keepHeard) {
        if (state == RECORDING) closeRec(keepHeard ? heardFrame() : outPos);
        if (state == PREROLL) tapePos = prerollEnd;        // a cancelled count-in leaves the tape at the start point
        state = STOPPED;
        tapePos = Math.rint(Math.max(0, tapePos));
        shownPos = tapePos;
        if (st != null) st.position = (long) tapePos;
    }

    private boolean openRec(long startOut) {
        if (recOpen) finishTake();
        RecBlock b = queue.claim();
        if (b == null) return false;
        takeId++;
        recMask = armedMask();
        recLayer = st.layer;
        b.type = RecBlock.BEGIN; b.take = takeId; b.mask = recMask; b.layer = recLayer; b.n = 0;
        queue.publish();
        recOpen = true; draining = false; pendingEnd = false; overrun = false;
        recStartOut = startOut; recEndOut = Long.MAX_VALUE;
        wakeWriter();
        return true;
    }

    private void closeRec(long endOut) {
        if (!recOpen || draining) return;
        recEndOut = Math.max(endOut, recStartOut);
        draining = true;
    }

    private void finishTake() {
        RecBlock b = queue.claim();
        if (b == null) { pendingEnd = true; return; }
        b.type = RecBlock.END; b.take = takeId; b.mask = recMask; b.layer = recLayer; b.n = 0;
        queue.publish();
        recOpen = false; draining = false; pendingEnd = false;
        wakeWriter();
    }

    // ---------------------------------------------------- exclusive operations

    /**
     * Claims the machine for an operation that rewrites audio (undo, merge, import ...).
     * Fails while the tape is moving. Must be paired with {@link #endExclusive}.
     */
    public boolean beginExclusive() {
        synchronized (lock) {
            if (st == null || busy || state != STOPPED || calib != null) return false;
            busy = true;
        }
        awaitIdle(5000);
        return true;
    }

    public void endExclusive() {
        synchronized (lock) {
            busy = false;
            if (st != null) {
                tapePos = st.position;
                shownPos = tapePos;
            }
            mixer.reset();
        }
    }

    public boolean isBusy() { synchronized (lock) { return busy; } }

    public boolean undo() throws IOException {
        if (!beginExclusive()) return false;
        try { return undo.undo(session, new TapeIo(8192)); } finally { endExclusive(); }
    }

    public boolean redo() throws IOException {
        if (!beginExclusive()) return false;
        try { return undo.redo(session, new TapeIo(8192)); } finally { endExclusive(); }
    }

    // ------------------------------------------------------------ calibration

    /** Plays the alignment test signal and listens for it. Needs a running input. */
    public boolean startCalibration() {
        synchronized (lock) {
            if (st == null || busy || state != STOPPED || recOpen || !inputRunning || calib != null) return false;
            calib = new Calibrator(outPos + Const.SR / 5);
            return true;
        }
    }

    public boolean isCalibrating() { synchronized (lock) { return calib != null; } }

    // ------------------------------------------------------------------ meters

    public float takeTrackMeter(int t) { float v = trackMeter[t]; trackMeter[t] = 0; return v; }
    public float takeInputMeter(int t) { float v = inMeter[t]; inMeter[t] = 0; return v; }
    public float takeMasterL() { float v = masterL; masterL = 0; return v; }
    public float takeMasterR() { float v = masterR; masterR = 0; return v; }
    public boolean takeInputClip() { boolean c = inputClip; inputClip = false; return c; }

    // ---------------------------------------------------------- audio thread

    /**
     * Renders the next {@code n} output frames and takes in {@code n} input frames.
     *
     * @param in         interleaved input, or null when no input is running
     * @param out        interleaved stereo output, {@code 2 * n} samples
     * @param lagFrames  how many output frames ago the sound was audible that input frame 0 was played to
     * @param outLatency output frames written but not heard yet
     */
    public void process(float[] in, int inCh, float[] out, int n, int lagFrames, int outLatency) {
        synchronized (lock) {
            lastOutLat = Math.max(0, outLatency);
            if (st == null) {
                for (int i = 0; i < n * 2; i++) out[i] = 0;
                outPos += n;
                return;
            }
            if (calib != null) {
                calib.render(outPos, out, 0, n);
                if (in != null) calib.feed(outPos - Math.max(0, lagFrames), in, inCh, n);
                outPos += n;
                if (calib.finished(outPos - Math.max(0, lagFrames)) || in == null) {
                    final Calibrator c = calib;
                    calib = null;
                    post(() -> {
                        boolean ok = c.compute();
                        Listener l = listener;
                        if (l != null) l.onCalibrated(ok, c.offsetFrames, c.confidence);
                    });
                }
                return;
            }
            if (pendingEnd) finishTake();
            int done = 0;
            while (done < n) {
                int m = Math.min(n - done, Const.MAX_BLOCK);
                renderPart(in, inCh, done, out, m);
                done += m;
            }
            if (in != null && inCh > 0) {
                feedInput(in, inCh, n, Math.max(0, lagFrames));
            } else if (recOpen && draining) {
                finishTake();
            }
            outPos += n;
            for (int t = 0; t < Const.TRACKS; t++) {
                float p = mixer.takeTrackPeak(t);
                if (p > trackMeter[t]) trackMeter[t] = p;
            }
            float l = mixer.takePeakL(), r = mixer.takePeakR();
            if (l > masterL) masterL = l;
            if (r > masterR) masterR = r;
            if (state == STOPPED) shownPos = tapePos;
            else shownPos = tapePos - (lastOutLat + Mixer.LATENCY) * speedNow;
        }
    }

    /** Renders {@code m} frames, cutting them where something happens on the tape. */
    private void renderPart(float[] in, int inCh, int off, float[] out, int m) {
        int o = off, left = m;
        while (left > 0) {
            int k = left;
            boolean rolling = state != STOPPED;
            double target = Laws.speedRatio(st.speed);
            if (!rolling) {
                speedNow = target;
            } else {
                double step = SPEED_SLEW * left / Const.SR;
                if (Math.abs(target - speedNow) <= step) speedNow = target;
                else speedNow += target > speedNow ? step : -step;
                if (speedNow == 1.0 && state != RECORDING && tapePos != Math.rint(tapePos)) tapePos = Math.rint(tapePos);
                double ev = nextEvent();
                if (ev < Double.MAX_VALUE) {
                    double d = (ev - tapePos) / speedNow;
                    int until = d <= 1 ? 1 : (d > left ? left : (int) Math.ceil(d - 1e-9));
                    if (until < k) k = until;
                }
            }
            renderSub(in, inCh, o, out, k, rolling);
            if (rolling) {
                double before = tapePos;
                tapePos += k * speedNow;
                afterAdvance(before, o + k);
            }
            o += k; left -= k;
        }
    }

    /** The next tape position at which rendering must be cut. */
    private double nextEvent() {
        double ev = Const.MAX_TAPE_FRAMES;
        if (state == PREROLL) ev = Math.min(ev, prerollEnd);
        if (st.marksValid()) {
            if (st.loop && tapePos < st.markB) ev = Math.min(ev, st.markB);
            if (st.punch && state == RECORDING) {
                if (tapePos < st.markA) ev = Math.min(ev, st.markA);
                else if (tapePos < st.markB) ev = Math.min(ev, st.markB);
            }
        }
        if (state == PLAYING) {
            long song = session.songFrames();
            if (song > 0 && !(st.loop && st.marksValid() && tapePos < st.markB)) {
                double end = song + 2.0 * Const.SR;
                ev = Math.min(ev, tapePos < end ? end : tapePos + 1);
            }
        }
        return ev;
    }

    private void afterAdvance(double before, int nextOff) {
        if (state == PREROLL && tapePos >= prerollEnd - 1e-9) {
            if (speedNow == 1.0) tapePos = prerollEnd;
            if (prerollRecord) {
                state = RECORDING;
                if (!openRec(outPos + nextOff)) { state = PLAYING; post(() -> error("overrun")); }
            } else {
                state = PLAYING;
            }
        }
        if (st.loop && st.marksValid() && before < st.markB && tapePos >= st.markB - 1e-9) {
            tapePos = st.markA + (tapePos - st.markB);
            if (speedNow == 1.0) tapePos = Math.rint(tapePos);
        }
        boolean end = tapePos >= Const.MAX_TAPE_FRAMES;
        if (state == PLAYING && !end) {
            long song = session.songFrames();
            boolean looping = st.loop && st.marksValid() && tapePos < st.markB;
            if (song > 0 && !looping && tapePos >= song + 2.0 * Const.SR) end = true;
        }
        if (end && state != STOPPED) {
            stopLocked(false);
            post(() -> { Listener l = listener; if (l != null) l.onStopped(); });
        }
    }

    /** Renders {@code k} frames during which nothing changes. */
    private void renderSub(float[] in, int inCh, int off, float[] out, int k, boolean rolling) {
        int slot = (int) (hCount & (HN - 1));
        hOut[slot] = outPos + off; hN[slot] = k; hTape[slot] = tapePos; hSpeed[slot] = speedNow; hRoll[slot] = rolling;
        hCount++;

        boolean silent = state == PREROLL && prerollSilent;
        boolean inPunch = !st.punch || !st.marksValid() || (tapePos >= st.markA && tapePos < st.markB);
        for (int t = 0; t < Const.TRACKS; t++) {
            tapeIn[t] = null;
            if (rolling && !silent) {
                boolean replacing = state == RECORDING && (recMask & (1 << t)) != 0 && !recLayer && inPunch;
                if (!replacing && readTape(t, k, tb[t])) tapeIn[t] = tb[t];
            }
            liveIn[t] = null;
            if (in != null && st.monitor && monitorAllowed && st.tracks[t].arm) {
                int ch = Math.min(st.tracks[t].input, inCh - 1);
                float g = Laws.inputGain(st.inputGain);
                float[] d = lb[t];
                for (int i = 0, p = off * inCh + ch; i < k; i++, p += inCh) d[i] = in[p] * g;
                liveIn[t] = d;
            }
        }
        mixer.render(st, tapeIn, liveIn, k, mixL, mixR);

        if (rolling && (st.click || silent)) {
            double beat = st.beatFrames();
            double kb = Math.ceil(tapePos / beat - 1e-9);
            double bp = kb * beat;
            if (bp < tapePos + k * speedNow) {
                int at = (int) ((bp - tapePos) / speedNow);
                if (at < 0) at = 0;
                if (at >= k) at = k - 1;
                click.trigger(at, Math.floorMod((long) kb, (long) Math.max(1, st.beats)) == 0);
            }
        }
        click.render(mixL, mixR, k, Laws.clickGain(st.clickLevel));
        mixer.finish(mixL, mixR, k);
        for (int i = 0, p = off * 2; i < k; i++) { out[p++] = mixL[i]; out[p++] = mixR[i]; }
    }

    /** Reads what track {@code t} plays over the next {@code k} frames. False when that is silence. */
    private boolean readTape(int t, int k, float[] dst) {
        return TapeRead.read(io, session.tracks[t].tape, st.tracks[t].fades, tapePos, speedNow, k, dst, src);
    }

    /** Sends the input frames that belong to the open take to the writer, each with its tape position. */
    private void feedInput(float[] in, int inCh, int n, int lag) {
        float g = Laws.inputGain(st.inputGain);
        for (int t = 0; t < Const.TRACKS; t++) {
            if (!st.tracks[t].arm) continue;
            int ch = Math.min(st.tracks[t].input, inCh - 1);
            float pk = 0;
            for (int i = 0, p = ch; i < n; i++, p += inCh) {
                float a = in[p] < 0 ? -in[p] : in[p];
                if (a > pk) pk = a;
            }
            if (pk >= 0.999f) inputClip = true;
            pk *= g;
            if (pk > inMeter[t]) inMeter[t] = pk;
        }
        // Where this block of input belongs on the output timeline. A lag that
        // placed input ahead of what has been rendered would lose it, so the
        // reported value is held to what the history can answer for.
        if (lag < 0) lag = 0;
        long want = (outPos - lag - Mixer.LATENCY) - inCount;
        if (!haveMap) {
            inMap = want;
            haveMap = true;
        } else if (!recOpen) {
            // Between takes: a real change in the phone's latency is followed at
            // once, a few frames of wobble are ignored, and the slow creep covers
            // the drift between the two clocks.
            if (Math.abs(want - inMap) > Const.SR / 200) inMap = want;
            else if (want != inMap && ++creep >= 8) { creep = 0; inMap += want > inMap ? 1 : -1; }
        }
        long h0 = inCount + inMap, hEnd = h0 + n;
        inCount += n;
        if (!recOpen) return;

        long o = Math.max(h0, recStartOut), to = Math.min(hEnd, recEndOut);
        boolean punch = punchOk();
        boolean published = false;
        while (o < to) {
            int e = findEntry(o);
            if (e < 0) {
                long lo = Math.max(0, hCount - HN);
                long oldest = hOut[(int) (lo & (HN - 1))];
                if (hCount > lo && o < oldest) { o = Math.min(to, oldest); continue; }
                break;
            }
            long b = Math.min(to, hOut[e] + hN[e]);
            if (hRoll[e]) {
                long a2 = o, b2 = b;
                double sp = hSpeed[e], ts = hTape[e];
                if (punch) {
                    long aP = hOut[e] + (long) Math.ceil((st.markA - ts) / sp - 1e-9);
                    long bP = hOut[e] + (long) Math.ceil((st.markB - ts) / sp - 1e-9);
                    if (aP > a2) a2 = aP;
                    if (bP < b2) b2 = bP;
                }
                while (a2 < b2) {
                    int c = (int) Math.min(b2 - a2, RecBlock.CAP);
                    RecBlock blk = queue.claim();
                    if (blk == null) {
                        if (!overrun) { overrun = true; post(() -> error("overrun")); }
                        break;
                    }
                    blk.type = RecBlock.DATA; blk.take = takeId; blk.mask = recMask; blk.layer = recLayer; blk.n = c;
                    blk.tapeStart = ts + (a2 - hOut[e]) * sp;
                    blk.speed = sp;
                    int i0 = (int) (a2 - h0);
                    for (int t = 0; t < Const.TRACKS; t++) {
                        if ((recMask & (1 << t)) == 0) continue;
                        int ch = Math.min(st.tracks[t].input, inCh - 1);
                        float[] d = blk.data[t];
                        for (int i = 0, p = i0 * inCh + ch; i < c; i++, p += inCh) d[i] = in[p] * g;
                    }
                    queue.publish();
                    published = true;
                    a2 += c;
                }
            }
            o = b;
        }
        if (published) wakeWriter();
        if (draining && hEnd >= recEndOut) finishTake();
    }

    /** The history slot that holds rendered frame {@code o}, or -1. */
    private int findEntry(long o) {
        long lo = Math.max(0, hCount - HN);
        if (hCount == lo) return -1;
        if (hScan < lo) hScan = lo;
        if (hScan >= hCount) hScan = hCount - 1;
        while (true) {
            int s = (int) (hScan & (HN - 1));
            if (o < hOut[s]) {
                if (hScan == lo) return -1;
                hScan--;
            } else if (o >= hOut[s] + hN[s]) {
                if (hScan == hCount - 1) return -1;
                hScan++;
            } else {
                return s;
            }
        }
    }

    // ----------------------------------------------------------------- events

    private void post(Runnable r) {
        try { notifier.execute(r); } catch (RuntimeException ignored) { }
    }

    private void error(String code) {
        Listener l = listener;
        if (l != null) post(() -> l.onError(code));
    }

    @Override public void takeFinished(boolean recorded) {
        Listener l = listener;
        if (l != null) post(() -> l.onTake(recorded));
    }

    @Override public void failed(String code) {
        // The writer cannot go on (storage full or broken): stop the tape and say why.
        post(() -> {
            stop();
            Listener l = listener;
            if (l != null) l.onError(code);
        });
    }
}
