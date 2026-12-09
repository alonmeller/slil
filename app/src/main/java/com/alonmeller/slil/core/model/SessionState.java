package com.alonmeller.slil.core.model;

import com.alonmeller.slil.core.Const;
import com.alonmeller.slil.core.io.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Everything about a session except the audio itself. Saved as session.json. */
public final class SessionState {
    /** Count-in choices. */
    public static final int COUNT_OFF = 0, COUNT_1 = 1, COUNT_2 = 2, COUNT_RUNUP = 3;

    public volatile String name = "";
    public final TrackState[] tracks = new TrackState[Const.TRACKS];

    // Metronome
    public volatile double bpm = 120;
    public volatile int beats = 4, unit = 4;
    public volatile boolean click;
    public volatile float clickLevel = 0.7f;
    public volatile int countIn = COUNT_1;

    // Master section (knob positions 0..1)
    public volatile float master = Laws.UNITY;
    public volatile float speed = 0.5f;
    public volatile float tape;
    public volatile float echoTime = 0.6f, echoRepeat = 0.35f, echoReverb = 0.3f, echoReturn = Laws.UNITY;
    public volatile boolean echoSync;
    public volatile float inputGain = 1f / 3f;
    public volatile boolean monitor;

    // Transport
    public volatile long markA = -1, markB = -1;
    public volatile boolean loop, punch, layer;
    public volatile long position;
    public volatile boolean barsCounter;
    /** Edits and drags land on the grid. */
    public volatile boolean snap = true;
    /** Which grid: an index into {@link #GRID}. */
    public volatile int grid = 2;
    /** Taking audio out or putting it in moves everything after it along. */
    public volatile boolean ripple;
    public volatile double zoom = 480;      // frames per reference pixel

    public volatile long created, modified;

    public SessionState() {
        for (int i = 0; i < tracks.length; i++) tracks[i] = new TrackState();
    }

    /** Frames per beat at the current tempo and time signature. */
    public double beatFrames() {
        double b = Math.max(20, Math.min(400, bpm));
        return 60.0 / b * (4.0 / Math.max(1, unit)) * Const.SR;
    }

    public double barFrames() { return beatFrames() * Math.max(1, beats); }

    /** The grid divisions, in beats, and what they are called. */
    public static final double[] GRID = {4, 2, 1, 0.5, 0.25, 1.0 / 3};
    public static final String[] GRID_NAME = {"1/1", "1/2", "1/4", "1/8", "1/16", "1/4T"};

    /** Frames between two lines of the grid. */
    public double gridFrames() {
        int i = Math.max(0, Math.min(GRID.length - 1, grid));
        return Math.max(1, GRID[i] * beatFrames());
    }

    public String gridName() { return GRID_NAME[Math.max(0, Math.min(GRID.length - 1, grid))]; }

    public boolean marksValid() { return markA >= 0 && markB - markA >= Const.SR / 5; }

    /** Seconds between echo repeats, from the knob or the tempo. */
    public double echoSeconds() {
        if (!echoSync) return Laws.echoSeconds(echoTime);
        double quarter = 60.0 / Math.max(20, Math.min(400, bpm));
        return Math.max(0.03, Math.min(2.5, Laws.ECHO_DIV[Laws.echoDivIndex(echoTime)] * quarter));
    }

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("format", 1);
        m.put("name", name);
        m.put("created", created); m.put("modified", modified);
        m.put("bpm", bpm); m.put("beats", beats); m.put("unit", unit);
        m.put("click", click); m.put("clickLevel", clickLevel); m.put("countIn", countIn);
        m.put("master", master); m.put("speed", speed); m.put("tape", tape);
        m.put("echoTime", echoTime); m.put("echoRepeat", echoRepeat); m.put("echoReverb", echoReverb);
        m.put("echoReturn", echoReturn); m.put("echoSync", echoSync);
        m.put("inputGain", inputGain); m.put("monitor", monitor);
        m.put("markA", markA); m.put("markB", markB);
        m.put("loop", loop); m.put("punch", punch); m.put("layer", layer);
        m.put("position", position); m.put("barsCounter", barsCounter); m.put("zoom", zoom);
        m.put("snap", snap); m.put("grid", grid); m.put("ripple", ripple);
        List<Object> ts = new ArrayList<>();
        for (TrackState t : tracks) ts.add(t.toMap());
        m.put("tracks", ts);
        return m;
    }

    @SuppressWarnings("unchecked")
    public void fromMap(Map<String, Object> m) {
        name = Json.str(m, "name", "");
        created = (long) Json.num(m, "created", 0); modified = (long) Json.num(m, "modified", 0);
        bpm = Math.max(20, Math.min(400, Json.num(m, "bpm", 120)));
        beats = (int) Math.max(1, Math.min(16, Json.num(m, "beats", 4)));
        int u = (int) Json.num(m, "unit", 4);
        unit = (u == 2 || u == 4 || u == 8 || u == 16) ? u : 4;
        click = Json.bool(m, "click", false);
        clickLevel = TrackState.clamp((float) Json.num(m, "clickLevel", 0.7), 0, 1);
        countIn = (int) Math.max(0, Math.min(3, Json.num(m, "countIn", COUNT_1)));
        master = TrackState.clamp((float) Json.num(m, "master", Laws.UNITY), 0, 1);
        speed = TrackState.clamp((float) Json.num(m, "speed", 0.5), 0, 1);
        tape = TrackState.clamp((float) Json.num(m, "tape", 0), 0, 1);
        echoTime = TrackState.clamp((float) Json.num(m, "echoTime", 0.6), 0, 1);
        echoRepeat = TrackState.clamp((float) Json.num(m, "echoRepeat", 0.35), 0, 1);
        echoReverb = TrackState.clamp((float) Json.num(m, "echoReverb", 0.3), 0, 1);
        echoReturn = TrackState.clamp((float) Json.num(m, "echoReturn", Laws.UNITY), 0, 1);
        echoSync = Json.bool(m, "echoSync", false);
        inputGain = TrackState.clamp((float) Json.num(m, "inputGain", 1.0 / 3), 0, 1);
        monitor = Json.bool(m, "monitor", false);
        markA = (long) Json.num(m, "markA", -1); markB = (long) Json.num(m, "markB", -1);
        loop = Json.bool(m, "loop", false); punch = Json.bool(m, "punch", false); layer = Json.bool(m, "layer", false);
        position = (long) Math.max(0, Json.num(m, "position", 0));
        barsCounter = Json.bool(m, "barsCounter", false);
        snap = Json.bool(m, "snap", true);
        grid = (int) Math.max(0, Math.min(GRID.length - 1, Json.num(m, "grid", 2)));
        ripple = Json.bool(m, "ripple", false);
        zoom = Math.max(16, Math.min(200000, Json.num(m, "zoom", 480)));
        Object ts = m.get("tracks");
        if (ts instanceof List) {
            List<Object> l = (List<Object>) ts;
            for (int i = 0; i < tracks.length && i < l.size(); i++) {
                if (l.get(i) instanceof Map) tracks[i].fromMap((Map<String, Object>) l.get(i));
            }
        }
    }

    public String toJson() { return Json.write(toMap()); }

    public void fromJson(String json) { fromMap(Json.parseObject(json)); }
}
