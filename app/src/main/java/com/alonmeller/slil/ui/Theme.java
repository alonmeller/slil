package com.alonmeller.slil.ui;

/** The colours of the panel, in a light and a dark version. */
public final class Theme {
    public int panel, line, ink, inkSoft, inkFaint;
    public int face, faceDown, slot;
    public int screen, screenInk, screenSoft, screenFaint, screenGrid;
    public int rec, amber, green, blue;
    public final int[] track = new int[4];
    public boolean dark;

    public static Theme light() {
        Theme t = new Theme();
        t.panel = 0xFFEDEAE4; t.line = 0xFFD3CFC6; t.ink = 0xFF1F1E1C; t.inkSoft = 0xFF6B6860; t.inkFaint = 0xFFA9A59B;
        t.face = 0xFFFAF8F4; t.faceDown = 0xFFDFDBD2; t.slot = 0xFFCFCBC2;
        t.screen = 0xFF1B1B1A; t.screenInk = 0xFFF2EFE8; t.screenSoft = 0xFF9C988E; t.screenFaint = 0xFF5A574F; t.screenGrid = 0xFF2E2D2A;
        t.rec = 0xFFE8472B; t.amber = 0xFFF0A92B; t.green = 0xFF2FA866; t.blue = 0xFF3F7BE0;
        t.track[0] = 0xFFF2913D; t.track[1] = 0xFF2FB3A6; t.track[2] = 0xFF5B8DEF; t.track[3] = 0xFFC46FD6;
        return t;
    }

    public static Theme dark() {
        Theme t = light();
        t.dark = true;
        t.panel = 0xFF161615; t.line = 0xFF2C2B28; t.ink = 0xFFECE8E0; t.inkSoft = 0xFF9E9A90; t.inkFaint = 0xFF5E5B54;
        t.face = 0xFF262523; t.faceDown = 0xFF3A3835; t.slot = 0xFF34322F;
        t.screen = 0xFF0C0C0B; t.screenGrid = 0xFF222120;
        return t;
    }

    /** The same colour with another opacity (0..255). */
    public static int alpha(int color, int a) { return (color & 0x00FFFFFF) | (a << 24); }

    /** A mix of two colours; {@code t} = 0 gives {@code a}, 1 gives {@code b}. */
    public static int mix(int a, int b, float t) {
        int ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255, aa = (a >>> 24);
        int br = (b >> 16) & 255, bg = (b >> 8) & 255, bb = b & 255, ba = (b >>> 24);
        return ((int) (aa + (ba - aa) * t) << 24) | ((int) (ar + (br - ar) * t) << 16)
                | ((int) (ag + (bg - ag) * t) << 8) | (int) (ab + (bb - ab) * t);
    }
}
