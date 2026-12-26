package com.jernclient.gui;

/** Official JernClient palette — Jern Electric (glass bubble) and Jern Cleen (matte obsidian). */
public final class Theme {
    public enum Preset {
        ELECTRIC("Jern Electric"),
        CLEEN("Jern Cleen");

        public final String label;

        Preset(String label) {
            this.label = label;
        }

        public static Preset fromLabel(String label) {
            if (label == null) return ELECTRIC;
            String s = label.trim();
            if (s.equalsIgnoreCase(CLEEN.label)
                    || s.equalsIgnoreCase("Jern Clean")
                    || s.equalsIgnoreCase("Cleen")
                    || s.equalsIgnoreCase("Clean")) {
                return CLEEN;
            }
            return ELECTRIC;
        }
    }

    public enum TextWeight {
        THIN("Thin"),
        THICK("Thick"),
        BOLD("Bold");

        public final String label;

        TextWeight(String label) {
            this.label = label;
        }

        public static TextWeight fromLabel(String label) {
            if (label == null) return THICK;
            String s = label.trim();
            if (s.equalsIgnoreCase(BOLD.label)) return BOLD;
            if (s.equalsIgnoreCase(THIN.label)) return THIN;
            return THICK;
        }
    }

    private record Palette(
            int bgMain, int bgSecond, int panel, int elevated,
            int primary, int electric, int bright,
            int white, int silver, int muted, int border,
            int sheen, int shadow, boolean glow
    ) {}

    // Classic Jern Electric — lifted dark-blue bases with bright electric accents
    private static final Palette ELECTRIC_PALETTE = new Palette(
            0xFF0A101D, 0xFF10192D, 0xFF15233B, 0xFF1E3254,
            0xFF1A8CFF, 0xFF2CD4FF, 0xFF63BAFF,
            0xFFF7FAFF, 0xFFC7D4E8, 0xFF8EA1BD, 0xFF2D466B,
            0xFFFFFFFF, 0xFF02060D, true
    );

    // Jern Cleen — solid matte obsidian bases, light-gray selected fills, crisp white-gray outlines
    private static final Palette CLEEN_PALETTE = new Palette(
            0xFF09090C, 0xFF0B0B0F, 0xFF111115, 0xFF42424C,
            0xFF70707C, 0xFFFFFFFF, 0xFFE8E8F0,
            0xFFFFFFFF, 0xFFDCDCE6, 0xFFA0A0AC, 0xFFCFCFD9,
            0x00FFFFFF, 0x7A000000, false
    );

    private static final Object ANIM_LOCK = new Object();

    // Active palette fields (interpolated live during transitions)
    public static int BG_MAIN   = ELECTRIC_PALETTE.bgMain;
    public static int BG_SECOND = ELECTRIC_PALETTE.bgSecond;
    public static int PANEL     = ELECTRIC_PALETTE.panel;
    public static int ELEVATED  = ELECTRIC_PALETTE.elevated;

    public static int PRIMARY   = ELECTRIC_PALETTE.primary;
    public static int ELECTRIC  = ELECTRIC_PALETTE.electric;
    public static int BRIGHT    = ELECTRIC_PALETTE.bright;

    public static int WHITE     = ELECTRIC_PALETTE.white;
    public static int SILVER    = ELECTRIC_PALETTE.silver;
    public static int MUTED     = ELECTRIC_PALETTE.muted;
    public static int BORDER    = ELECTRIC_PALETTE.border;

    public static int SHEEN     = ELECTRIC_PALETTE.sheen;
    public static int SHADOW    = ELECTRIC_PALETTE.shadow;
    public static boolean GLOW  = ELECTRIC_PALETTE.glow;

    // Theme & transition state
    private static volatile Preset current = Preset.ELECTRIC;
    private static volatile TextWeight textWeight = TextWeight.THICK;
    private static volatile boolean animating = false;
    private static volatile float themeBlend = 0f; // 0 = Electric, 1 = Cleen
    private static volatile float glassOpacity = 1.0f;

    // Animation endpoints
    private static long animStartNs;
    private static long animDurationNs;
    private static float fromBlend, toBlend;
    private static int fromBgMain, fromBgSecond, fromPanel, fromElevated;
    private static int fromPrimary, fromElectric, fromBright;
    private static int fromWhite, fromSilver, fromMuted, fromBorder;
    private static int fromSheen, fromShadow;
    private static int toBgMain, toBgSecond, toPanel, toElevated;
    private static int toPrimary, toElectric, toBright;
    private static int toWhite, toSilver, toMuted, toBorder;
    private static int toSheen, toShadow;
    private static boolean toGlow;

    private Theme() {}

    public static Preset current() {
        return current;
    }

    public static boolean isCleen() {
        return current == Preset.CLEEN;
    }

    public static TextWeight textWeight() {
        return textWeight;
    }

    public static boolean cleenThickText() {
        return textWeight != TextWeight.THIN;
    }

    public static boolean isBoldText() {
        return textWeight == TextWeight.BOLD;
    }

    public static void setTextWeight(String label) {
        textWeight = TextWeight.fromLabel(label);
    }

    public static void setTextWeight(TextWeight weight) {
        textWeight = (weight == null) ? TextWeight.THICK : weight;
    }

    /** Continuous 0..1 blend between Jern Electric (0) and Jern Cleen (1). */
    public static float blend() {
        if (animating) stepAnimation();
        return themeBlend;
    }

    public static float glassOpacity() {
        return glassOpacity;
    }

    /** Instant preset switch (preserves existing API). */
    public static void apply(String label) {
        apply(Preset.fromLabel(label));
    }

    /** Instant preset switch (preserves existing API). */
    public static void apply(Preset preset) {
        transitionTo(preset, false, 0);
    }

    /** Switches themes immediately or with a smooth ease-out color fade. */
    public static void transitionTo(String label, boolean smooth, int durationMs) {
        transitionTo(Preset.fromLabel(label), smooth, durationMs);
    }

    public static void transitionTo(Preset preset, boolean smooth, int durationMs) {
        Preset next = (preset == null) ? Preset.ELECTRIC : preset;
        Palette p = paletteOf(next);

        synchronized (ANIM_LOCK) {
            current = next;
            toBgMain   = scaleSurfaceAlpha(p.bgMain, glassOpacity);
            toBgSecond = scaleSurfaceAlpha(p.bgSecond, glassOpacity);
            toPanel    = scaleSurfaceAlpha(p.panel, glassOpacity);
            toElevated = scaleSurfaceAlpha(p.elevated, glassOpacity);

            toPrimary  = p.primary;
            toElectric = p.electric;
            toBright   = p.bright;
            toWhite    = p.white;
            toSilver   = p.silver;
            toMuted    = p.muted;
            toBorder   = p.border;
            toSheen    = p.sheen;
            toShadow   = p.shadow;
            toGlow     = p.glow;
            toBlend    = (next == Preset.CLEEN) ? 1f : 0f;

            if (!smooth || durationMs <= 0) {
                writeTarget();
                animating = false;
                return;
            }

            fromBgMain   = BG_MAIN;
            fromBgSecond = BG_SECOND;
            fromPanel    = PANEL;
            fromElevated = ELEVATED;
            fromPrimary  = PRIMARY;
            fromElectric = ELECTRIC;
            fromBright   = BRIGHT;
            fromWhite    = WHITE;
            fromSilver   = SILVER;
            fromMuted    = MUTED;
            fromBorder   = BORDER;
            fromSheen    = SHEEN;
            fromShadow   = SHADOW;
            fromBlend    = themeBlend;

            animStartNs = System.nanoTime();
            animDurationNs = Math.max(1L, durationMs * 1_000_000L);
            animating = true;
        }
    }

    /** Multiplies surface layer alpha without fading text, borders, or accents. */
    public static void setGlassOpacity(float opacity) {
        float clamped = Math.max(0.35f, Math.min(1.0f, opacity));
        synchronized (ANIM_LOCK) {
            if (Math.abs(clamped - glassOpacity) < 0.0005f) return;
            glassOpacity = clamped;
            Palette p = paletteOf(current);
            toBgMain   = scaleSurfaceAlpha(p.bgMain, clamped);
            toBgSecond = scaleSurfaceAlpha(p.bgSecond, clamped);
            toPanel    = scaleSurfaceAlpha(p.panel, clamped);
            toElevated = scaleSurfaceAlpha(p.elevated, clamped);

            if (!animating) {
                BG_MAIN   = toBgMain;
                BG_SECOND = toBgSecond;
                PANEL     = toPanel;
                ELEVATED  = toElevated;
            }
        }
    }

    /** Advances any running theme fade (safe to call from onTick). */
    public static void stepIfAnimating() {
        if (animating) stepAnimation();
    }

    private static void stepAnimation() {
        synchronized (ANIM_LOCK) {
            if (!animating) return;
            float raw = (System.nanoTime() - animStartNs) / (float) animDurationNs;
            if (raw >= 1f) {
                writeTarget();
                animating = false;
                return;
            }

            float t = easeOutCubic(Math.max(0f, raw));
            BG_MAIN    = lerp(fromBgMain, toBgMain, t);
            BG_SECOND  = lerp(fromBgSecond, toBgSecond, t);
            PANEL      = lerp(fromPanel, toPanel, t);
            ELEVATED   = lerp(fromElevated, toElevated, t);

            PRIMARY    = lerp(fromPrimary, toPrimary, t);
            ELECTRIC   = lerp(fromElectric, toElectric, t);
            BRIGHT     = lerp(fromBright, toBright, t);

            WHITE      = lerp(fromWhite, toWhite, t);
            SILVER     = lerp(fromSilver, toSilver, t);
            MUTED      = lerp(fromMuted, toMuted, t);
            BORDER     = lerp(fromBorder, toBorder, t);

            SHEEN      = lerp(fromSheen, toSheen, t);
            SHADOW     = lerp(fromShadow, toShadow, t);
            themeBlend = fromBlend + (toBlend - fromBlend) * t;
            if (t >= 0.5f) GLOW = toGlow;
        }
    }

    private static void writeTarget() {
        BG_MAIN    = toBgMain;
        BG_SECOND  = toBgSecond;
        PANEL      = toPanel;
        ELEVATED   = toElevated;

        PRIMARY    = toPrimary;
        ELECTRIC   = toElectric;
        BRIGHT     = toBright;

        WHITE      = toWhite;
        SILVER     = toSilver;
        MUTED      = toMuted;
        BORDER     = toBorder;

        SHEEN      = toSheen;
        SHADOW     = toShadow;
        GLOW       = toGlow;
        themeBlend = toBlend;
    }

    private static Palette paletteOf(Preset preset) {
        return (preset == Preset.CLEEN) ? CLEEN_PALETTE : ELECTRIC_PALETTE;
    }

    private static int scaleSurfaceAlpha(int c, float opacity) {
        int baseA = (c >>> 24) & 0xFF;
        int outA = clampByte(Math.round(baseA * clamp01(opacity)));
        return (outA << 24) | (c & 0xFFFFFF);
    }

    // ---- Styling helpers for HUD cards & Gfx renderers ----

    /** Background fill for HUD cards, honoring both the active theme and Glass opacity. */
    public static int cardBg(float opacityScale) {
        if (animating) stepAnimation();
        return alpha(BG_SECOND, opacityScale);
    }

    /** Crisp white-gray border in Jern Cleen, glowing electric accent border in Jern Electric. */
    public static int cardBorder() {
        if (animating) stepAnimation();
        return lerp(alpha(ELECTRIC, 0.72f), alpha(BORDER, 0.90f), themeBlend);
    }

    /** Vertical side indicator bar color (bright cyan in Electric, crisp white in Cleen). */
    public static int accentBar() {
        if (animating) stepAnimation();
        return ELECTRIC;
    }

    /** Smoothly blended corner radius for Gfx cards when morphing styles. */
    public static float cornerRadius(float electricRadius, float cleenRadius) {
        if (animating) stepAnimation();
        return electricRadius + (cleenRadius - electricRadius) * themeBlend;
    }

    // ---- Color math ----

    /** Multiplies the alpha channel of a colour (and ticks any active transition at frame rate). */
    public static int alpha(int c, float a) {
        if (animating) stepAnimation();
        int al = Math.round(((c >>> 24) & 0xFF) * clamp01(a));
        return (al << 24) | (c & 0xFFFFFF);
    }

    /** Replaces the alpha channel of a colour with an explicit 0..255 byte. */
    public static int withAlpha(int c, int alphaByte) {
        return (clampByte(alphaByte) << 24) | (c & 0xFFFFFF);
    }

    /** Linearly interpolates between two ARGB colours. */
    public static int lerp(int a, int b, float t) {
        t = clamp01(t);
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

    /** Darkens RGB channels toward black by the given amount (0..1) while preserving alpha. */
    public static int darken(int c, float amount) {
        int rgb = lerp(c | 0xFF000000, 0xFF000000, amount) & 0xFFFFFF;
        return (c & 0xFF000000) | rgb;
    }

    private static float easeOutCubic(float t) {
        float u = 1f - t;
        return 1f - u * u * u;
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }

    private static int clampByte(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }
}
