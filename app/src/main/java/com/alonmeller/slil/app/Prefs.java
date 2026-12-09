package com.alonmeller.slil.app;

import android.content.Context;
import android.content.SharedPreferences;

/** The handful of settings that are not part of a session. */
public final class Prefs {
    public static final int THEME_AUTO = 0, THEME_LIGHT = 1, THEME_DARK = 2;
    public static final int LANG_AUTO = 0, LANG_EN = 1, LANG_HE = 2;
    /** Input choice: let the phone decide, or a kind of device. */
    public static final int IN_AUTO = 0, IN_BUILTIN = 1, IN_WIRED = 2, IN_USB = 3, IN_BT = 4;

    private final SharedPreferences sp;

    public Prefs(Context c) { sp = c.getSharedPreferences("slil", Context.MODE_PRIVATE); }

    public int theme() { return sp.getInt("theme", THEME_AUTO); }
    public void setTheme(int v) { sp.edit().putInt("theme", v).apply(); }

    public int language() { return sp.getInt("lang", LANG_AUTO); }
    public void setLanguage(int v) { sp.edit().putInt("lang", v).apply(); }

    public boolean keepAwake() { return sp.getBoolean("awake", true); }
    public void setKeepAwake(boolean v) { sp.edit().putBoolean("awake", v).apply(); }

    public boolean haptics() { return sp.getBoolean("haptics", true); }
    public void setHaptics(boolean v) { sp.edit().putBoolean("haptics", v).apply(); }

    public int inputChoice() { return sp.getInt("input", IN_AUTO); }
    public void setInputChoice(int v) { sp.edit().putInt("input", v).apply(); }

    /** Record the microphone without the phone's own processing, when the device allows it. */
    public boolean rawMic() { return sp.getBoolean("rawmic", true); }
    public void setRawMic(boolean v) { sp.edit().putBoolean("rawmic", v).apply(); }

    /** Extra frames to shift recordings by, found by the alignment test. */
    public int latencyOffset() { return sp.getInt("latency", 0); }
    public void setLatencyOffset(int v) { sp.edit().putInt("latency", Math.max(-48000, Math.min(48000, v))).apply(); }

    public String lastSession() { return sp.getString("session", null); }
    public void setLastSession(String id) { sp.edit().putString("session", id).apply(); }

    public boolean seenHelp() { return sp.getBoolean("seenHelp", false); }
    public void setSeenHelp(boolean v) { sp.edit().putBoolean("seenHelp", v).apply(); }

    /** Desk features: 0 decides for itself, 1 always on, 2 always off. */
    public int deskMode() { return sp.getInt("desk", 0); }
    public void setDeskMode(int v) { sp.edit().putInt("desk", v).apply(); }

    public boolean seenDeskHint() { return sp.getBoolean("seenDesk", false); }
    public void setSeenDeskHint(boolean v) { sp.edit().putBoolean("seenDesk", v).apply(); }

    public boolean seenPhonesHint() { return sp.getBoolean("seenPhones", false); }
    public void setSeenPhonesHint(boolean v) { sp.edit().putBoolean("seenPhones", v).apply(); }
}
