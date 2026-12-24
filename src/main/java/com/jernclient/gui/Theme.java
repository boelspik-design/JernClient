package com.jernclient.gui;

/** Official JernClient palette — Bubbly Edition. */
public final class Theme {
    // Softer, lifted dark-blue bases for a cushioned glass-bubble look
    public static final int BG_MAIN   = 0xFF0A101D;
    public static final int BG_SECOND = 0xFF10192D;
    public static final int PANEL     = 0xFF15233B;
    public static final int ELEVATED  = 0xFF1E3254;

    // Brighter, juicier accent blues
    public static final int PRIMARY   = 0xFF1A8CFF;
    public static final int ELECTRIC  = 0xFF2CD4FF;
    public static final int BRIGHT    = 0xFF63BAFF;

    // Crisp, friendly text & soft borders
    public static final int WHITE     = 0xFFF7FAFF;
    public static final int SILVER    = 0xFFC7D4E8;
    public static final int MUTED     = 0xFF8EA1BD;
    public static final int BORDER    = 0xFF2D466B;

    // Extra helpers for glossy highlights and soft bubble shadows
    public static final int SHEEN     = 0xFFFFFFFF;
    public static final int SHADOW    = 0xFF02060D;

    private Theme() {}

    /** Multiplies the alpha channel of a colour. */
    public static int alpha(int c, float a) {
        int al = Math.round(((c >>> 24) & 0xFF) * Math.max(0f, Math.min(1f, a)));
        return (al << 24) | (c & 0xFFFFFF);
    }

    /** Linearly interpolates between two ARGB colours. */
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

    /** Lightens a colour toward white by the given amount (0..1). */
    public static int brighten(int c, float amount) {
        return lerp(c, 0xFFFFFFFF, amount);
    }
}
