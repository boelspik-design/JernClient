package com.jernclient.gui;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.util.Identifier;

/**
 * Thin drawing layer with fast anti-aliased lines and rounded rectangles.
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

    /** Helper to multiply a color's existing alpha by a 0..1 coverage value. */
    private static int withAlpha(int color, double coverage) {
        int a = (color >>> 24) & 0xFF;
        int na = (int) Math.round(a * Math.max(0.0, Math.min(1.0, coverage)));
        return (na << 24) | (color & 0x00FFFFFF);
    }

    /** Filled rounded rectangle with anti-aliased corners. */
    public static void roundRect(DrawContext c, int x, int y, int w, int h, int r, int color) {
        r = Math.max(0, Math.min(r, Math.min(w, h) / 2));
        if (r == 0) { rect(c, x, y, w, h, color); return; }
        rect(c, x, y + r, w, h - 2 * r, color);
        for (int i = 0; i < r; i++) {
            double dy = r - i - 0.5;
            double dx = Math.sqrt(Math.max(0.0, r * r - dy * dy));
            double exactInset = r - dx;
            int innerInset = (int) Math.ceil(exactInset);
            double edgeAlpha = innerInset - exactInset;

            // Solid inner span
            int innerW = w - 2 * innerInset;
            if (innerW > 0) {
                rect(c, x + innerInset, y + i, innerW, 1, color);
                rect(c, x + innerInset, y + h - 1 - i, innerW, 1, color);
            }
            // Anti-aliased edge pixels
            if (edgeAlpha > 0.02 && innerInset > 0) {
                int ec = withAlpha(color, edgeAlpha);
                int left = x + innerInset - 1;
                int right = x + w - innerInset;
                c.fill(left, y + i, left + 1, y + i + 1, ec);
                c.fill(right, y + i, right + 1, y + i + 1, ec);
                c.fill(left, y + h - 1 - i, left + 1, y + h - i, ec);
                c.fill(right, y + h - 1 - i, right + 1, y + h - i, ec);
            }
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

    /** Thin chevron pointing right (collapsed) or left (back button). */
    public static void chevronSide(DrawContext c, int cx, int cy, boolean right, int color) {
        for (int i = 0; i < 4; i++) {
            int col = right ? cx - 2 + i : cx + 1 - i;
            rect(c, col, cy - 3 + i, 1, 2, color);
            rect(c, col, cy + 2 - i, 1, 2, color);
        }
    }

    /**
     * Fast line renderer with light anti-aliasing.
     * Draws horizontal/vertical runs instead of per-pixel fills to prevent FPS drops.
     */
    public static void line(DrawContext c, double x0, double y0, double x1, double y1, int color, int t, int w, int h) {
        double dx = x1 - x0, dy = y1 - y0;
        double t0 = 0, t1 = 1;
        double[] p = {-dx, dx, -dy, dy};
        double[] q = {x0,
