package com.alonmeller.slil.core.model;

import com.alonmeller.slil.core.io.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The channel strip settings of one track. */
public final class TrackState {
    public volatile String name = "";
    /** Fader position 0..1. */
    public volatile float level = Laws.UNITY;
    /** -1 (left) .. 1 (right). */
    public volatile float pan;
    /** Tone knobs, -1..1. */
    public volatile float hi, lo;
    /** Compressor and echo-send knobs, 0..1. */
    public volatile float comp, echo;
    public volatile boolean mute, solo, arm;
    /** Which input channel this track records (0 = first). */
    public volatile int input;
    /** Where the track is cut into regions, in frames. */
    public volatile long[] splits = new long[0];
    /** The fades on this track, as threes of start, length and direction. */
    public volatile long[] fades = new long[0];

    /** Back to a neutral strip; the name, the arm switch and the input stay. */
    public void resetStrip() {
        level = Laws.UNITY; pan = 0; hi = 0; lo = 0; comp = 0; echo = 0; mute = false; solo = false;
    }

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name); m.put("level", level); m.put("pan", pan); m.put("hi", hi); m.put("lo", lo);
        m.put("comp", comp); m.put("echo", echo); m.put("mute", mute); m.put("solo", solo);
        m.put("arm", arm); m.put("input", input);
        List<Object> sp = new ArrayList<>();
        for (long v : splits) sp.add((double) v);
        m.put("splits", sp);
        List<Object> fd = new ArrayList<>();
        for (long v : fades) fd.add((double) v);
        m.put("fades", fd);
        return m;
    }

    public void fromMap(Map<String, Object> m) {
        name = Json.str(m, "name", "");
        level = clamp((float) Json.num(m, "level", Laws.UNITY), 0, 1);
        pan = clamp((float) Json.num(m, "pan", 0), -1, 1);
        hi = clamp((float) Json.num(m, "hi", 0), -1, 1);
        lo = clamp((float) Json.num(m, "lo", 0), -1, 1);
        comp = clamp((float) Json.num(m, "comp", 0), 0, 1);
        echo = clamp((float) Json.num(m, "echo", 0), 0, 1);
        mute = Json.bool(m, "mute", false);
        solo = Json.bool(m, "solo", false);
        arm = Json.bool(m, "arm", false);
        input = (int) Math.max(0, Math.min(31, Json.num(m, "input", 0)));
        Object sp = m.get("splits");
        if (sp instanceof List) {
            List<?> l = (List<?>) sp;
            List<Long> out = new ArrayList<>();
            for (Object o : l) if (o instanceof Number) out.add((long) ((Number) o).doubleValue());
            long[] a = new long[out.size()];
            for (int i = 0; i < a.length; i++) a[i] = out.get(i);
            java.util.Arrays.sort(a);
            splits = a;
        } else {
            splits = new long[0];
        }
        fades = longs(m.get("fades"));
    }

    private static long[] longs(Object o) {
        if (!(o instanceof List)) return new long[0];
        List<?> l = (List<?>) o;
        long[] a = new long[l.size()];
        int n = 0;
        for (Object v : l) if (v instanceof Number) a[n++] = (long) ((Number) v).doubleValue();
        return java.util.Arrays.copyOf(a, n - n % 3);
    }

    static float clamp(float v, float lo, float hi) { return v != v ? lo : Math.max(lo, Math.min(hi, v)); }
}
