package com.jernclient.gui;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.util.Identifier;

/**
 * Thin drawing layer with anti-aliased lines and rounded rectangles.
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
     * Smooth anti-aliased line (Xiaolin Wu algorithm) with screen clipping.
     * Replaces stair-stepped fill runs so ESP boxes, tracers, and crosshairs look crisp.
     */
    public static void line(DrawContext c, double x0, double y0, double x1, double y1, int color, int t, int w, int h) {
        double dx = x1 - x0, dy = y1 - y0;
        double t0 = 0, t1 = 1;
        double[] p = {-dx, dx, -dy, dy};
        double[] q = {x0, w - x0, y0, h - y0};
        for (int i = 0; i < 4; i++) {
            if (p[i] == 0) {
                if (q[i] < 0) return;
            } else {
                double r = q[i] / p[i];
                if (p[i] < 0) {
                    if (r > t1) return;
                    if (r > t0) t0 = r;
                } else {
                    if (r < t0) return;
                    if (r < t1) t1 = r;
                }
            }
        }
        double ax = x0 + t0 * dx, ay = y0 + t0 * dy;
        double bx = x0 + t1 * dx, by = y0 + t1 * dy;
        int th = Math.max(1, t);

        boolean steep = Math.abs(by - ay) > Math.abs(bx - ax);
        if (steep) {
            double tmp;
            tmp = ax; ax = ay; ay = tmp;
            tmp = bx; bx = by; by = tmp;
        }
        if (ax > bx) {
            double tmp;
            tmp = ax; ax = bx; bx = tmp;
            tmp = ay; ay = by; by = tmp;
        }

        double ldx = bx - ax;
        double ldy = by - ay;
        double gradient = ldx < 1e-6 ? 1.0 : ldy / ldx;

        // Fast path for perfectly horizontal/vertical lines
        if (Math.abs(ldy) < 1e-6) {
            int start = (int) Math.floor(ax);
            int end = (int) Math.ceil(bx);
            int pos = (int) Math.floor(ay);
            if (steep) c.fill(pos, start, pos + th, end, color);
            else c.fill(start, pos, end, pos + th, color);
            return;
        }

        double y = ay;
        int xStart = (int) Math.floor(ax);
        int xEnd = (int) Math.floor(bx);

        for (int x = xStart; x <= xEnd; x++) {
            int iy = (int) Math.floor(y);
            double f = y - iy;
            int c1 = withAlpha(color, 1.0 - f);
            int c2 = withAlpha(color, f);

            if (steep) {
                if ((c1 >>> 24) > 2) c.fill(iy, x, iy + th, x + 1, c1);
                if ((c2 >>> 24) > 2) c.fill(iy + 1, x, iy + 1 + th, x + 1, c2);
            } else {
                if ((c1 >>> 24) > 2) c.fill(x, iy, x + 1, iy + th, c1);
                if ((c2 >>> 24) > 2) c.fill(x, iy + 1, x + 1, iy + 1 + th, c2);
            }
            y += gradient;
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
        roundRect(c, x, y, w, h, 3, Theme.alpha(Theme.BG_SECOND, 0.78f));
        border(c, x, y, w, h, Theme.alpha(Theme.BORDER, 0.9f));
        rect(c, x + 1, y, w - 2, 1, Theme.alpha(Theme.ELECTRIC, 0.7f));
    }
}
