package com.jernclient.gui;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;

/**
 * Thin drawing layer with fast anti-aliased lines, smooth SDF rounded rectangles,
 * and theme-aware card/pill helpers (bubbly glass in Jern Electric, matte obsidian in Jern Cleen).
 */
public final class Gfx {
    private static final Identifier LOGO_256 = Identifier.of("jernclient", "textures/gui/logo_256.png");
    private static final Identifier LOGO_64 = Identifier.of("jernclient", "textures/gui/logo_64.png");
    private static final Identifier LOGO_32 = Identifier.of("jernclient", "textures/gui/logo_32.png");
    private static final Identifier LOGO_16 = Identifier.of("jernclient", "textures/gui/logo_16.png");

    // Crisp white-gray rims for matte-obsidian cards and active pills in Jern Cleen
    private static final int CLEEN_RIM = 0xA8FFFFFF;
    private static final int CLEEN_PILL_RIM = 0xD9FFFFFF;
    private static final Style BOLD_STYLE = Style.EMPTY.withBold(true);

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

    /** Controlled two-step outer glow (fades out cleanly in Jern Cleen). */
    public static void glow(DrawContext c, int x, int y, int w, int h, int color) {
        float elec = 1f - Theme.blend();
        if (elec <= 0.02f) return;
        border(c, x - 2, y - 2, w + 4, h + 4, Theme.alpha(color, 0.07f * elec));
        border(c, x - 1, y - 1, w + 2, h + 2, Theme.alpha(color, 0.16f * elec));
    }

    /** Soft two-step rounded outer glow (fades out cleanly in Jern Cleen). */
    public static void roundGlow(DrawContext c, int x, int y, int w, int h, int r, int color) {
        float elec = 1f - Theme.blend();
        if (elec <= 0.02f) return;
        roundRect(c, x - 2, y - 2, w + 4, h + 4, r + 2, Theme.alpha(color, 0.09f * elec));
        roundRect(c, x - 1, y - 1, w + 2, h + 2, r + 1, Theme.alpha(color, 0.18f * elec));
    }

    private static boolean useRealBold() {
        return Theme.isBoldText() && Theme.blend() >= 0.5f;
    }

    public static int width(String s) {
        if (s == null || s.isEmpty()) return 0;
        TextRenderer tr = MinecraftClient.getInstance().textRenderer;
        if (useRealBold()) {
            return tr.getWidth(Text.literal(s).setStyle(BOLD_STYLE));
        }
        return tr.getWidth(s);
    }

    public static void text(DrawContext c, String s, int x, int y, int color) {
        if (s == null || s.isEmpty()) return;
        TextRenderer tr = MinecraftClient.getInstance().textRenderer;
        float b = Theme.blend();
        if (b <= 0.02f || !Theme.cleenThickText()) {
            c.drawText(tr, s, x, y, color, false);
            return;
        }

        if (useRealBold()) {
            c.drawText(tr, Text.literal(s).setStyle(BOLD_STYLE), x, y, color, true);
            return;
        }

        // Thick mode: drop shadow + half-pixel horizontal pass (thicker strokes without breaking card widths)
        c.drawText(tr, s, x, y, color, true);
        int a = (color >>> 24) & 0xFF;
        if (a >= 16) {
            var matrices = c.getMatrices();
            matrices.pushMatrix();
            matrices.translate(0.5f, 0f);
            c.drawText(tr, s, x, y, Theme.alpha(color, 0.90f * b), false);
            matrices.popMatrix();
        }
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

    /** Crisp 1px anti-aliased rounded hairline border (falls back to border() when r == 0). */
    public static void roundBorder(DrawContext c, int x, int y, int w, int h, int r, int color) {
        if (w <= 0 || h <= 0 || ((color >>> 24) & 0xFF) == 0) return;
        r = Math.max(0, Math.min(r, Math.min(w, h) / 2));
        if (r == 0) { border(c, x, y, w, h, color); return; }

        int spanW = w - 2 * r;
        if (spanW > 0) {
            rect(c, x + r, y, spanW, 1, color);
            rect(c, x + r, y + h - 1, spanW, 1, color);
        }
        int spanH = h - 2 * r;
        if (spanH > 0) {
            rect(c, x, y + r, 1, spanH, color);
            rect(c, x + w - 1, y + r, 1, spanH, color);
        }

        for (int py = 0; py < r; py++) {
            double dy = r - (py + 0.5);
            for (int px = 0; px < r; px++) {
                double dx = r - (px + 0.5);
                double dist = Math.hypot(dx, dy) - r;
                double cov = 1.0 - Math.abs(dist + 0.5);
                if (cov > 0.04) {
                    int ec = withAlpha(color, cov);
                    int lx = x + px;
                    int rx = x + w - 1 - px;
                    int ty = y + py;
                    int by = y + h - 1 - py;
                    c.fill(lx, ty, lx + 1, ty + 1, ec);
                    c.fill(rx, ty, rx + 1, ty + 1, ec);
                    c.fill(lx, by, lx + 1, by + 1, ec);
                    c.fill(rx, by, rx + 1, by + 1, ec);
                }
            }
        }
    }

    /** Glossy pill in Jern Electric; flat matte rounded button with a crisp white rim in Jern Cleen. */
    public static void bubblePill(DrawContext c, int x, int y, int w, int h, int color, float glowAlpha) {
        float b = Theme.blend();
        float elec = 1f - b;
        int r = Math.round(Theme.cornerRadius(h / 2f, Math.min(h / 2f, 5f)));

        if (glowAlpha > 0.01f && elec > 0.02f) {
            roundRect(c, x - 3, y - 2, w + 6, h + 4, r + 2, Theme.alpha(color, glowAlpha * 0.45f * elec));
            roundRect(c, x - 1, y - 1, w + 2, h + 2, r + 1, Theme.alpha(color, glowAlpha * elec));
        }
        roundRect(c, x, y, w, h, r, color);

        if (b > 0.02f) {
            roundBorder(c, x, y, w, h, r, Theme.alpha(CLEEN_PILL_RIM, b));
        }

        if (elec > 0.02f) {
            int glossH = Math.max(2, h / 2);
            roundRect(c, x + 2, y + 1, Math.max(0, w - 4), glossH, r, Theme.alpha(0xFFFFFFFF, 0.14f * elec));
            roundRect(c, x + 5, y + 1, Math.max(0, w - 10), Math.max(1, glossH / 2), r, Theme.alpha(0xFFFFFFFF, 0.12f * elec));
        }
    }

    /** Cushioned glossy card in Jern Electric; opaque matte obsidian card with a crisp white-gray rim in Jern Cleen. */
    public static void bubbleCard(DrawContext c, int x, int y, int w, int h, int r, int bgColor, int accentColor) {
        float b = Theme.blend();
        float elec = 1f - b;
        int effR = Math.round(Theme.cornerRadius(r, Math.min(r, 6)));

        // Shadow: soft two-step bubble shadow in Electric, light tight drop in Cleen
        if (elec > 0.02f) {
            roundRect(c, x + 1, y + 5, w, h, effR + 1, Theme.alpha(0x26000000, elec));
        }
        roundRect(c, x + 1, y + Math.round(2f + elec), w, h, effR, Theme.alpha(0x38000000, 1f - b * 0.4f));

        // Colored outer halo in Electric (fades completely out in Cleen)
        if (elec > 0.02f) {
            roundRect(c, x - 1, y - 1, w + 2, h + 2, effR + 1, Theme.alpha(accentColor, 0.22f * elec));
        }

        // Enforce ~96% opacity floor (scaled by Glass opacity) on Cleen cards so backgrounds stay dark
        int fillColor = bgColor;
        if (b > 0.02f) {
            int inA = (bgColor >>> 24) & 0xFF;
            if (inA >= 64) {
                int minA = Math.round(255f * 0.96f * Theme.glassOpacity());
                int targetA = Math.max(inA, minA);
                int blendedA = Math.round(inA + (targetA - inA) * b);
                fillColor = Theme.withAlpha(bgColor, blendedA);
            }
        }
        roundRect(c, x, y, w, h, effR, fillColor);

        // Crisp white-gray hairline border in Cleen
        if (b > 0.02f) {
            roundBorder(c, x, y, w, h, effR, Theme.alpha(CLEEN_RIM, b));
        }

        // Soft curved inner sheen at the top in Electric (fades completely out in Cleen)
        if (elec > 0.02f) {
            int sheenH = Math.max(4, Math.min(10, h / 4));
            roundRect(c, x + 4, y + 1, Math.max(0, w - 8), sheenH, Math.min(effR, sheenH), Theme.alpha(0xFFFFFFFF, 0.06f * elec));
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

    /** Standard theme-aware translucent HUD box (solid matte obsidian in Jern Cleen). */
    public static void hudBox(DrawContext c, int x, int y, int w, int h) {
        float bgAlpha = 0.84f + 0.12f * Theme.blend();
        bubbleCard(c, x, y, w, h, 10, Theme.cardBg(bgAlpha), Theme.ELECTRIC);
    }
}
