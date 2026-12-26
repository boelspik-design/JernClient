package com.jernclient.gui;

/** Official JernClient palette — supports Jern Electric and Jern Cleen themes. */
public final class Theme {
    public enum Preset {
        ELECTRIC("Jern Electric"),
        CLEEN("Jern Cleen");

        public final String label;

        Preset(String label) {
            this.label = label;
        }
    }

    private static Preset current = Preset.ELECTRIC;

    // Softer, lifted dark-blue bases for a cushioned glass-bubble look
    public static int BG_MAIN   = 0xFF0A101D;
    public static int BG_SECOND = 0xFF10192D;
    public static int PANEL     = 0xFF15233B;
    public static int ELEVATED  = 0xFF1E3254;

    // Brighter, juicier accent blues
    public static int PRIMARY   = 0xFF1A8CFF;
    public static int ELECTRIC  = 0xFF2CD4FF;
    public static int BRIGHT    = 0xFF63BAFF;

    // Crisp, friendly text & soft borders
    public static int WHITE     = 0xFFF7FAFF;
    public static int SILVER    = 0xFFC7D4E8;
    public static int MUTED     = 0xFF8EA1BD;
    public static int BORDER    = 0xFF2D466B;

    // Extra helpers for glossy highlights and soft bubble shadows
    public static int SHEEN     = 0xFFFFFFFF;
    public static int SHADOW    = 0xFF02060D;

    // Optional toggle for Gfx/ClickGUI glow effects
    public static boolean GLOW  = true;

    private Theme() {}

    public static Preset current() {
        return current;
    }

    public static boolean isCleen() {
        return current == Preset.CLEEN;
    }

    public static void apply(String label) {
        if (label != null && label.equalsIgnoreCase(Preset.CLEEN.label)) {
            apply(Preset.CLEEN);
        } else {
            apply(Preset.ELECTRIC);
        }
    }

    public static void apply(Preset preset) {
        current = (preset == null) ? Preset.ELECTRIC : preset;
        switch (current) {
            case ELECTRIC -> {
                BG_MAIN   = 0xFF0A101D;
                BG_SECOND = 0xFF10192D;
                PANEL     = 0xFF15233B;
                ELEVATED  = 0xFF1E3254;

                PRIMARY   = 0xFF1A8CFF;
                ELECTRIC  = 0xFF2CD4FF;
                BRIGHT    = 0xFF63BAFF;

                WHITE     = 0xFFF7FAFF;
                SILVER    = 0xFFC7D4E8;
                MUTED     = 0xFF8EA1BD;
                BORDER    = 0xFF2D466B;

                SHEEN     = 0xFFFFFFFF;
                SHADOW    = 0xFF02060D;
                GLOW      = true;
            }
            case CLEEN -> {
                // Flat, minimal dark-graphite bases
                BG_MAIN   = 0xFF0F1115;
                BG_SECOND = 0xFF15181E;
                PANEL     = 0xFF1B1F27;
                ELEVATED  = 0xFF252A34;

                // Restrained slate button fill + crisp silver-white accents
                PRIMARY   = 0xFF4A5568;
                ELECTRIC  = 0xFFE4E9F2;
                BRIGHT    = 0xFF9BA6B8;

                // Neutral text hierarchy & subtle hairline border
                WHITE     = 0xFFF4F6FA;
                SILVER    = 0xFFC2CAD6;
                MUTED     = 0xFF7E8899;
                BORDER    = 0xFF2F3542;

                // Lower alpha automatically softens glossy highlights and bubble shadows
                SHEEN     = 0x38FFFFFF;
                SHADOW    = 0x80000000;
                GLOW      = false;
            }
        }
    }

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
