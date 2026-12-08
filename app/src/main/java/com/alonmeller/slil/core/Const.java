package com.alonmeller.slil.core;

/** Fixed properties of the tape machine. */
public final class Const {
    /** Every tape runs at 48 kHz. */
    public static final int SR = 48000;
    public static final int TRACKS = 4;
    /** Largest number of frames the engine renders in one piece. */
    public static final int MAX_BLOCK = 1024;
    /** A tape is at most one hour long. */
    public static final long MAX_TAPE_FRAMES = 60L * 60L * SR;

    private Const() {}
}
