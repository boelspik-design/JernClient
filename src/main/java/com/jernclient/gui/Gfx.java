package com.jernclient.gui;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.util.Identifier;

/**
 * Thin drawing layer with fast anti-aliased lines, smooth SDF rounded rectangles,
 * and bubbly glossy card/pill helpers.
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

    /** Soft two-step rounded outer glow for bubbly cards and pills. */
    public static void roundGlow(DrawContext c, int x, int y, int w, int h, int r, int color) {
        roundRect(c, x - 2, y - 2, w + 4, h + 4, r + 2, Theme.alpha(color, 0.09f));
        roundRect(c, x - 1, y - 1, w + 2, h + 2, r + 1, Theme.alpha(color, 0.18f));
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

    /**
     * Smooth, anti-aliased rounded rectangle using signed-distance coverage.
     * Eliminates the stair-stepped pixel-art edges on corners and circles.
     */
    public static void roundRect(DrawContext c, int x, int y, int w, int h, int r, int color) {
        if (w <= 0 || h <= 0) return;
        r = Math.max(0, Math.min(r, Math.min(w, h) / 2));
        if (r == 0) { rect(c, x, y, w, h, color); return; }

        // Solid middle body
        if (h - 2 * r > 0) {
            rect(c, x, y + r, w, h - 2 * r, color);
        }

        // Anti-aliased top & bottom corner bands (2px feather)
        for (int i = 0; i < r; i++) {
            double dy = r - i - 0.5;
            double dx = Math.sqrt(Math.max(0.0, r * r - dy * dy));
            double exactInset = r - dx;
            int innerInset = (int) Math.ceil(exactInset);

            // Solid inner span
            int innerW = w - 2 * innerInset;
            if (innerW > 0) {
                rect(c, x + innerInset, y + i, innerW, 1, color);
                rect(c, x + innerInset, y + h - 1 - i, innerW, 1, color);
            }

            // 2-pixel smooth SDF feather on left & right edges
            for (int px = Math.max(0, innerInset - 2); px < innerInset; px++) {
                double pdist = Math.hypot((r - (px + 0.5)), dy) - r;
                // Smooth linear coverage over ~1.4px transition zone
                double cov = 1.0 - (pdist + 0.5) / 1.4;
                if (cov > 0.02) {
                    int ec = withAlpha(color, cov);
                    int right = x + w - 1 - px;
                    c.fill(x + px, y + i, x + px + 1, y + i + 1, ec);
                    c.fill(right, y + i, right + 1, y + i + 1, ec);
                    c.fill(x + px, y + h - 1 - i, x + px + 1, y + h - i, ec);
                    c.fill(right, y + h - 1 - i, right + 1, y + h - i, ec);
                }
            }
        }
    }

    /** Soft vertical gradient rounded pill with a cushioned top sheen. */
    public static void bubblePill(DrawContext c, int x, int y, int w, int h, int color, float glowAlpha) {
        int r = h / 2;
        if (glowAlpha > 0.01f) {
            roundRect(c, x - 3, y - 2, w + 6, h + 4, r + 2, Theme.alpha(color, glowAlpha * 0.45f));
            roundRect(c, x - 1, y - 1, w + 2, h + 2, r + 1, Theme.alpha(color, glowAlpha));
        }
        roundRect(c, x, y, w, h, r, color);

        // Soft two-step gradient gloss instead of a hard flat strip
        int glossH = Math.max(2, h / 2);
        roundRect(c, x + 2, y + 1, Math.max(0, w - 4), glossH, r, Theme.alpha(0xFFFFFFFF, 0.14f));
        roundRect(c, x + 5, y + 1, Math.max(0, w - 10), Math.max(1, glossH / 2), r, Theme.alpha(0xFFFFFFFF, 0.12f));
    }

    /** Cushioned bubbly card with a soft 2-step shadow, smooth halo, and gentle top gloss. */
    public static void bubbleCard(DrawContext c, int x, int y, int w, int h, int r, int bgColor, int accentColor) {
        // Two-step soft drop shadow
        roundRect(c, x + 1, y + 5, w, h, r + 1, 0x26000000);
        roundRect(c, x + 1, y + 3, w, h, r, 0x38000000);
        // Smooth glowing outer halo
        roundRect(c, x - 1, y - 1, w + 2, h + 2, r + 1, Theme.alpha(accentColor, 0.22f));
        // Main card fill
        roundRect(c, x, y, w, h, r, bgColor);
        // Soft curved inner sheen at the top
        int sheenH = Math.max(4, Math.min(10, h / 4));
        roundRect(c, x + 4, y + 1, Math.max(0, w - 8), sheenH, Math.min(r, sheenH), Theme.alpha(0xFFFFFFFF, 0.06f));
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
        double adx = Math.abs(bx - ax), ady = Math.abs(by - ay);
        int th = Math.max(1, t);
        int edgeColor = withAlpha(color, 0.35);

        if (adx >= ady) {
            int ys = (int) Math.floor(Math.min(ay, by));
            int ye = (int) Math.floor(Math.max(ay, by));
            for (int y = ys; y <= ye; y++) {
                double xa, xb;
                if (ady < 1e-6) {
                    xa = Math.min(ax, bx);
                    xb = Math.max(ax, bx);
                } else {
                    double ta = Math.max(0, Math.min(1, (y - ay) / (by - ay)));
                    double tb = Math.max(0, Math.min(1, (y + 1 - ay) / (by - ay)));
                    xa = ax + ta * (bx - ax);
                    xb = ax + tb * (bx - ax);
                    if (xa > xb) { double tmp = xa; xa = xb; xb = tmp; }
                }
                int x1i = (int) Math.floor(xa);
                int x2i = Math.max(x1i + 1, (int) Math.ceil(xb));
                c.fill(x1i, y, x2i, y + th, color);
                // Soften just the outer edges of the run
                c.fill(x1i, y - 1, x2i, y, edgeColor);
                c.fill(x1i, y + th, x2i, y + th + 1, edgeColor);
            }
        } else {
            int xs = (int) Math.floor(Math.min(ax, bx));
            int xe = (int) Math.floor(Math.max(ax, bx));
            for (int x = xs; x <= xe; x++) {
                double ya, yb;
                double ta = Math.max(0, Math.min(1, (x - ax) / (bx - ax)));
                double tb = Math.max(0, Math.min(1, (x + 1 - ax) / (bx - ax)));
                ya = ay + ta * (by - ay);
                yb = ay + tb * (by - ay);
                if (ya > yb) { double tmp = ya; ya = yb; yb = tmp; }
                int y1i = (int) Math.floor(ya);
                int y2i = Math.max(y1i + 1, (int) Math.ceil(yb));
                c.fill(x, y1i, x + th, y2i, color);
                // Soften just the outer edges of the run
                c.fill(x - 1, y1i, x, y2i, edgeColor);
                c.fill(x + th, y1i, x + th + 1, y2i, edgeColor);
            }
        }
    }

    /** Draws a smooth, rotated hardware-accelerated line (no pixel-art staircasing). */
    public static void smoothLine(DrawContext ctx, double x0, double y0, double x1, double y1, int color, float thickness) {
        float dx = (float) (x1 - x0);
        float dy = (float) (y1 - y0);
        float len = (float) Math.hypot(dx, dy);
        if (len < 0.5f) return;

        var matrices = ctx.getMatrices();
        matrices.pushMatrix();
        matrices.translate((float) x0, (float) y0);
        matrices.rotate((float) Math.atan2(dy, dx));
        int half = Math.max(0, (int) (thickness * 0.5f));
        ctx.fill(0, -half, (int) Math.min(len, 4000f), Math.max(1, (int) thickness) - half, color);
        matrices.popMatrix();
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

    /** Standard bubbly translucent HUD box. */
    public static void hudBox(DrawContext c, int x, int y, int w, int h) {
        bubbleCard(c, x, y, w, h, 10, Theme.alpha(Theme.BG_SECOND, 0.84f), Theme.ELECTRIC);
    }
}
