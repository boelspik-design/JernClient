package com.jernclient.gui;

/** Official JernClient palette. */
public final class Theme {
    public static final int BG_MAIN   = 0xFF070A10;
    public static final int BG_SECOND = 0xFF0C1220;
    public static final int PANEL     = 0xFF111C2E;
    public static final int ELEVATED  = 0xFF172640;
    public static final int PRIMARY   = 0xFF087FFF;
    public static final int ELECTRIC  = 0xFF00BFFF;
    public static final int BRIGHT    = 0xFF38A7FF;
    public static final int WHITE     = 0xFFF5F8FF;
    public static final int SILVER    = 0xFFBFC9D8;
    public static final int MUTED     = 0xFF8998AD;
    public static final int BORDER    = 0xFF263A55;

    private Theme() {}

    /** Multiplies the alpha channel of a colour. */
    public static int alpha(int c, float a) {
        int al = Math.round(((c >>> 24) & 0xFF) * Math.max(0f, Math.min(1f, a)));
        return (al << 24) | (c & 0xFFFFFF);
    }

    public static int lerp(int a, int b, float t) {
        t = Math.max(0f, Math.min(1f, t));
        int out = 0;
        for (int shift = 24; shift >= 0; shift -= 8) {
            int ca = (a >>> shift) & 0xFF;
            int cb = (b >>> shift) & 0xFF;
            out |= (Math.round(ca + (cb - ca) * t) & 0xFF) << shift;
        }
        return out;
    }
}
