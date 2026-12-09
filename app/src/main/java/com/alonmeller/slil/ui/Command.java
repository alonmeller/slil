package com.alonmeller.slil.ui;

/** One thing the app can be asked to do, from a key, a button or the action list. */
public final class Command {
    /** Looked up in {@link Strings} for the name shown to the person. */
    public final String id;
    public final int key, mods;
    public final Runnable run;
    /** Answers whether the command can be used right now; null means always. */
    public final Btn.Bool enabled;
    /** Answers whether what it switches is currently on; null means it is not a switch. */
    public final Btn.Bool lit;
    /**
     * A {@link Strings} key explaining why the command is out of reach, shown
     * when its key is pressed anyway. Null keeps quiet.
     */
    public String note;

    public Command(String id, int key, int mods, Runnable run, Btn.Bool enabled, Btn.Bool lit) {
        this.id = id; this.key = key; this.mods = mods; this.run = run; this.enabled = enabled; this.lit = lit;
    }

    public Command note(String key) { note = key; return this; }

    public boolean matches(int k, int m) { return key != Keys.NONE && key == k && mods == m; }

    public String shortcut() { return key == Keys.NONE ? "" : Keys.name(key, mods); }

    public boolean usable() { return enabled == null || enabled.get(); }
}
