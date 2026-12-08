package com.alonmeller.slil.core.engine;

import com.alonmeller.slil.core.Const;

/** A piece of recorded input on its way from the audio thread to the disk. */
final class RecBlock {
    static final int DATA = 0, BEGIN = 1, END = 2;
    static final int CAP = Const.MAX_BLOCK;

    int type;
    int take;
    /** Bit t set: track t is being recorded. */
    int mask;
    /** Sound-on-sound: add to what is on the tape instead of replacing it. */
    boolean layer;
    int n;
    /** Tape position of the first frame, and tape frames per input frame. */
    double tapeStart, speed;
    final float[][] data = new float[Const.TRACKS][CAP];
}
