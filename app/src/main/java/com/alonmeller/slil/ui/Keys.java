package com.alonmeller.slil.ui;

/**
 * The keys the panel understands. The app maps the phone's own key codes onto
 * these, so the panel itself stays free of Android.
 */
public final class Keys {
    private Keys() {}

    public static final int NONE = 0;
    public static final int SPACE = 1, ENTER = 2, DEL = 3, ESC = 4, TAB = 5;
    public static final int LEFT = 10, RIGHT = 11, UP = 12, DOWN = 13, HOME = 14, END = 15;
    public static final int A = 20, B = 21, C = 22, D = 23, E = 24, F = 25, G = 26, I = 27, J = 28,
            L = 29, M = 30, N = 31, O = 32, P = 33, R = 34, S = 35, T = 36, V = 37, X = 38, Y = 39, Z = 40;
    public static final int N0 = 50, N1 = 51, N2 = 52, N3 = 53, N4 = 54;
    public static final int PLUS = 60, MINUS = 61, BRACKET_L = 62, BRACKET_R = 63, SLASH = 64, COMMA = 65, PERIOD = 66;

    /** Held-down keys, as a set of flags. */
    public static final int CTRL = 1, SHIFT = 2, ALT = 4;

    public static boolean ctrl(int mods) { return (mods & CTRL) != 0; }
    public static boolean shift(int mods) { return (mods & SHIFT) != 0; }
    public static boolean alt(int mods) { return (mods & ALT) != 0; }

    /** How a shortcut is written out, e.g. "Ctrl+Shift+Z". */
    public static String name(int key, int mods) {
        StringBuilder b = new StringBuilder();
        if (ctrl(mods)) b.append("Ctrl+");
        if (shift(mods)) b.append("Shift+");
        if (alt(mods)) b.append("Alt+");
        b.append(keyName(key));
        return b.toString();
    }

    private static String keyName(int key) {
        switch (key) {
            case SPACE: return "Space";
            case ENTER: return "Enter";
            case DEL: return "Delete";
            case ESC: return "Esc";
            case TAB: return "Tab";
            case LEFT: return "←";
            case RIGHT: return "→";
            case UP: return "↑";
            case DOWN: return "↓";
            case HOME: return "Home";
            case END: return "End";
            case PLUS: return "+";
            case MINUS: return "−";
            case BRACKET_L: return "[";
            case BRACKET_R: return "]";
            case SLASH: return "/";
            case COMMA: return ",";
            case PERIOD: return ".";
            default:
                if (key >= N0 && key <= N4) return String.valueOf(key - N0);
                int at = LETTERS.indexOf(key);
                if (at >= 0) return String.valueOf(LETTER_CHARS.charAt(at));
                return "?";
        }
    }

    private static final java.util.List<Integer> LETTERS = java.util.Arrays.asList(
            A, B, C, D, E, F, G, I, J, L, M, N, O, P, R, S, T, V, X, Y, Z);
    private static final String LETTER_CHARS = "ABCDEFGIJLMNOPRSTVXYZ";

    static {
        // The two lists must line up for a key to be named correctly.
        if (LETTERS.size() != LETTER_CHARS.length()) throw new IllegalStateException();
    }
}
