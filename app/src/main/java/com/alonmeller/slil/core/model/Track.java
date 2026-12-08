package com.alonmeller.slil.core.model;

import com.alonmeller.slil.core.io.PeakData;
import com.alonmeller.slil.core.io.TapeFile;

/** The audio of one track: its tape file and the outline used to draw it. */
public final class Track {
    public volatile TapeFile tape;
    public final PeakData peaks = new PeakData();

    public long frames() {
        TapeFile t = tape;
        return t == null ? 0 : t.frames();
    }
}
