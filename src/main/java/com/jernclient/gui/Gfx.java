package com.jernclient.gui;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.util.Identifier;

/**
 * Thin drawing layer. Every Minecraft-version-specific rendering call lives here,
 * so a future Minecraft update only needs fixes in this one file.
 */
public final class Gfx {
    private static final Identifier LOGO_256 = Identifier.of("jernclient", "textures/gui/logo_256.png");
    private static final Identifier LOGO_64 = Identifier.of("jernclient", "textures/gui/logo_64.png");
    private static final Identifier LOGO_32 = Identifier.of("jernclient", "textures/gui/logo_32.png");
    private static final Identifier LOGO_16 = Identifier.of("jernclient", "textures/gui/logo_16.png");

    private Gfx() {}

    public static boolean in(int mx, int my, int x, int y, int w, int h) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    public static void rect(DrawContext c, int x, int y, int w, int h, int color) {
        c.fill(x, y, x + w, y + h, color);
    }

    public static void gradient(DrawContext c, int x, int y, int w, int h, int top, int bottom) {
        c.fillGradient(x, y, x + w, y + h, top, bottom);
    }

    public static void border(DrawContext c, int x, int y, int w, int h, int color) {
        rect(c, x, y, w, 1, color);
        rect(c, x, y + h - 1, w, 1, color);
        rect(c, x, y + 1, 1, h - 2, color);
        rect(c, x + w - 1, y + 1, 1, h - 2, color);
    }

    /** Controlled two-step outer glow. */
    public static void glow(DrawContext c, int x, int y, int w, int h, int color) {
        border(c, x - 2, y - 2, w + 4, h + 4, Theme.alpha(color, 0.07f));
        border(c, x - 1, y - 1, w + 2, h + 2, Theme.alpha(color, 0.16f));
    }

    public static int width(String s) {
        return MinecraftClient.getInstance().textRenderer.getWidth(s);
    }

    public static void text(DrawContext c, String s, int x, int y, int color) {
        c.drawText(MinecraftClient.getInstance().textRenderer, s, x, y, color, false);
    }

    public static void textRight(DrawContext c, String s, int right, int y, int color) {
        text(c, s, right - width(s), y, color);
    }

    public static void textCentered(DrawContext c, String s, int cx, int y, int color) {
        text(c, s, cx - width(s) / 2, y, color);
    }


    /** Filled rounded rectangle (corner radius in GUI pixels). */
    public static void roundRect(DrawContext c, int x, int y, int w, int h, int r, int color) {
        r = Math.max(0, Math.min(r, Math.min(w, h) / 2));
        if (r == 0) { rect(c, x, y, w, h, color); return; }
        rect(c, x, y + r, w, h - 2 * r, color);
        for (int i = 0; i < r; i++) {
            double dy = r - i - 0.5;
            int inset = r - (int) Math.round(Math.sqrt(r * r - dy * dy));
            rect(c, x + inset, y + i, w - 2 * inset, 1, color);
            rect(c, x + inset, y + h - 1 - i, w - 2 * inset, 1, color);
        }
    }

    /** Thin V-shaped chevron used for collapse arrows. */
    public static void chevron(DrawContext c, int cx, int cy, boolean down, int color) {
        for (int i = 0; i < 4; i++) {
            int row = down ? cy - 2 + i : cy + 1 - i;
            rect(c, cx - 3 + i, row, 2, 1, color);
            rect(c, cx + 2 - i, row, 2, 1, color);
        }
    }

    /** Small solid triangle used for collapse arrows. */
    public static void triangle(DrawContext c, int cx, int cy, boolean down, int color) {
        for (int i = 0; i < 4; i++) {
            int row = down ? cy - 2 + i : cy + 1 - i;
            rect(c, cx - 3 + i, row, 7 - 2 * i, 1, color);
        }
    }

    /** Draws the official logo. Uses pre-scaled textures for crisp small sizes. */
    public static void logo(DrawContext c, int x, int y, int size) {
        Identifier tex;
        int texSize;
        if (size <= 16) { tex = LOGO_16; texSize = 16; }
        else if (size <= 32) { tex = LOGO_32; texSize = 32; }
        else if (size <= 64) { tex = LOGO_64; texSize = 64; }
        else { tex = LOGO_256; texSize = 256; }
        c.drawTexture(RenderPipelines.GUI_TEXTURED, tex, x, y, 0f, 0f, size, size, texSize, texSize, texSize, texSize);
    }

    /** Standard translucent HUD box. */
    public static void hudBox(DrawContext c, int x, int y, int w, int h) {
        rect(c, x, y, w, h, Theme.alpha(Theme.BG_SECOND, 0.78f));
        border(c, x, y, w, h, Theme.alpha(Theme.BORDER, 0.9f));
        rect(c, x + 1, y, w - 2, 1, Theme.alpha(Theme.ELECTRIC, 0.7f));
    }
}
