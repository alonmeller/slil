package com.alonmeller.slil.core.engine;

import com.alonmeller.slil.core.dsp.Sinc;
import com.alonmeller.slil.core.io.TapeFile;
import com.alonmeller.slil.core.io.TapeIo;

/** Plays a tape at any speed: what passes the head over the next few frames. */
final class TapeRead {
    private TapeRead() {}

    /**
     * Fills {@code dst[0..k)} with the tape from position {@code pos}, moving
     * {@code speed} tape frames per output frame.
     *
     * @param scratch at least {@code 2 * k + 80} samples
     * @return false when the result is silence (dst is then left untouched)
     */
    static boolean read(TapeIo io, TapeFile tape, double pos, double speed, int k, float[] dst, float[] scratch) {
        return read(io, tape, null, pos, speed, k, dst, scratch);
    }

    /** The same, shaped by the track's fades. */
    static boolean read(TapeIo io, TapeFile tape, long[] fades, double pos, double speed, int k, float[] dst, float[] scratch) {
        if (!readRaw(io, tape, pos, speed, k, dst, scratch)) return false;
        com.alonmeller.slil.core.model.Fades.apply(fades, dst, k, pos, speed);
        return true;
    }

    private static boolean readRaw(TapeIo io, TapeFile tape, double pos, double speed, int k, float[] dst, float[] scratch) {
        if (tape == null) return false;
        long len = tape.frames();
        if (len == 0) return false;
        if (speed == 1.0 && pos == Math.rint(pos)) {
            long f = (long) pos;
            if (f >= len || f + k <= 0) return false;
            io.read(tape, f, dst, 0, k);
            return true;
        }
        int reach = Sinc.reach(speed);
        long first = (long) Math.floor(pos) - reach;
        long last = (long) Math.floor(pos + (k - 1) * speed) + reach + 1;
        if (first >= len || last < 0) return false;
        int cnt = (int) (last - first + 1);
        io.read(tape, first, scratch, 0, cnt);
        for (int i = 0; i < k; i++) dst[i] = Sinc.interp(scratch, pos + i * speed - first, speed);
        return true;
    }
}
