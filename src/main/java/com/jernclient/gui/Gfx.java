package com.jernclient.gui;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;

import java.util.Arrays;

/**
 * Thin drawing layer with float-accurate rotated lines, LUT-cached SDF rounded rectangles,
 * glass gradients/bloom helpers, and theme-aware card/pill helpers (bubbly glass in Jern Electric,
 * matte obsidian in Jern Cleen).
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

    // Precomputed corner SDF tables so roundRect/roundBorder do zero sqrt/hypot per frame
    private static final int LUT_MAX_R = 32;
    private static final CornerFill[] FILL_LUT = new CornerFill[LUT_MAX_R + 1];
    private static final CornerBorder[] BORDER_LUT = new CornerBorder[LUT_MAX_R + 1];

    private static final class CornerFill {
        final int[] innerInset;
        final int[] featherRow;
        final int[] featherPx;
        final float[] featherCov;

        CornerFill(int[] innerInset, int[] featherRow, int[] featherPx, float[] featherCov) {
            this.innerInset = innerInset;
            this.featherRow = featherRow;
            this.featherPx = featherPx;
            this.featherCov = featherCov;
        }
    }

    private static final class CornerBorder {
        final int[] px;
        final int[] py;
        final float[] cov;

        CornerBorder(int[] px, int[] py, float[] cov) {
            this.px = px;
            this.py = py;
            this.cov = cov;
        }
    }

    static {
        for (int r = 1; r <= LUT_MAX_R; r++) {
            int[] insets = new int[r];
            int fCap = r * 2;
            int[] fRow = new int[fCap];
            int[] fPx = new int[fCap];
            float[] fCov = new float[fCap];
            int fCount = 0;

            for (int i = 0; i < r; i++) {
                double dy = r - i - 0.5;
                double dx = Math.sqrt(Math.max(0.0, r * r - dy * dy));
                int innerInset = (int) Math.ceil(r - dx);
                int startPx = Math.max(0, innerInset - 2);
                for (int px = innerInset - 1; px >= startPx; px--) {
                    double fx = r - (px + 0.5);
                    double pdist = Math.sqrt(fx * fx + dy * dy) - r;
                    double cov = 1.0 - (pdist + 0.5) / 1.4;
                    if (cov >= 0.98 && px == innerInset - 1) {
                        innerInset = px; // fold nearly opaque edge pixel into solid row span
                    } else if (cov > 0.02) {
                        fRow[fCount] = i;
                        fPx[fCount] = px;
                        fCov[fCount] = (float) Math.min(1.0, cov);
                        fCount++;
                    }
                }
                insets[i] = innerInset;
            }
            FILL_LUT[r] = new CornerFill(
                    insets,
                    Arrays.copyOf(fRow, fCount),
                    Arrays.copyOf(fPx, fCount),
                    Arrays.copyOf(fCov, fCount)
            );

            int bCap = r * 4;
            int[] bPx = new int[bCap];
            int[] bPy = new int[bCap];
            float[] bCov = new float[bCap];
            int bCount = 0;
            for (int py = 0; py < r; py++) {
                double dy = r - (py + 0.5);
                for (int px = 0; px < r; px++) {
                    double dx = r - (px + 0.5);
                    double dist = Math.sqrt(dx * dx + dy * dy) - r;
                    double cov = 1.0 - Math.abs(dist + 0.5);
                    if (cov > 0.04) {
                        if (bCount == bPx.length) {
                            int nc = bPx.length * 2;
                            bPx = Arrays.copyOf(bPx, nc);
                            bPy = Arrays.copyOf(bPy, nc);
                            bCov = Arrays.copyOf(bCov, nc);
                        }
                        bPx[bCount] = px;
                        bPy[bCount] = py;
                        bCov[bCount] = (float) Math.min(1.0, cov);
                        bCount++;
                    }
                }
            }
            BORDER_LUT[r] = new CornerBorder(
                    Arrays.copyOf(bPx, bCount),
                    Arrays.copyOf(bPy, bCount),
                    Arrays.copyOf(bCov, bCount)
            );
        }
    }

    private Gfx() {}

    public static boolean in(int mx, int my, int x, int y, int w, int h) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    public static void rect(DrawContext c, int x, int y, int w, int h, int color) {
        if (w <= 0 || h <= 0 || ((color >>> 24) & 0xFF) == 0) return;
        c.fill(x, y, x + w, y + h, color);
    }

    public static void gradient(DrawContext c, int x, int y, int w, int h, int top, int bottom) {
        if (w <= 0 || h <= 0) return;
        if ((((top | bottom) >>> 24) & 0xFF) == 0) return;
        c.fillGradient(x, y, x + w, y + h, top, bottom);
    }

    public static void border(DrawContext c, int x, int y, int w, int h, int color) {
        if (w <= 0 || h <= 0 || ((color >>> 24) & 0xFF) == 0) return;
        c.fill(x, y, x + w, y + 1, color);
        if (h > 1) {
            c.fill(x, y + h - 1, x + w, y + h, color);
        }
        if (h > 2) {
            c.fill(x, y + 1, x + 1, y + h - 1, color);
            if (w > 1) {
                c.fill(x + w - 1, y + 1, x + w, y + h - 1, color);
            }
        }
    }

    /** Controlled two-step outer glow (fades out cleanly in Jern Cleen). */
    public static void glow(DrawContext c, int x, int y, int w, int h, int color) {
        float elec = 1f - Theme.blend();
        if (elec <= 0.02f || w <= 0 || h <= 0) return;
        border(c, x - 2, y - 2, w + 4, h + 4, Theme.alpha(color, 0.07f * elec));
        border(c, x - 1, y - 1, w + 2, h + 2, Theme.alpha(color, 0.16f * elec));
    }

    /** Soft two-step rounded outer glow (fades out cleanly in Jern Cleen). */
    public static void roundGlow(DrawContext c, int x, int y, int w, int h, int r, int color) {
        float elec = 1f - Theme.blend();
        if (elec <= 0.02f || w <= 0 || h <= 0) return;
        roundRect(c, x - 2, y - 2, w + 4, h + 4, r + 2, Theme.alpha(color, 0.09f * elec));
        roundRect(c, x - 1, y - 1, w + 2, h + 2, r + 1, Theme.alpha(color, 0.18f * elec));
    }

    /** Theme-independent smooth concentric rounded bloom (no center pile-up behind glass slots). */
    public static void softRoundGlow(DrawContext c, int x, int y, int w, int h, int r, int spread, int rgb, float maxAlpha) {
        if (w <= 0 || h <= 0 || spread <= 0 || maxAlpha <= 0.005f) return;
        int base = rgb & 0x00FFFFFF;
        for (int d = spread; d >= 1; d--) {
            float t = 1f - (d - 1) / (float) spread;
            int ia = Math.max(0, Math.min(255, Math.round(maxAlpha * t * t * 255f)));
            if (ia <= 0) continue;
            roundBorder(c, x - d, y - d, w + d * 2, h + d * 2, r + d, (ia << 24) | base);
        }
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
        int a = (color >>> 24) & 0xFF;
        if (a == 0) return;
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

    /** Multiplies a color's existing alpha by a 0..1 coverage value, returning 0 if invisible. */
    private static int withAlpha(int color, double coverage) {
        int a = (color >>> 24) & 0xFF;
        if (a == 0 || coverage <= 0.0) return 0;
        int na = (int) Math.round(a * (coverage >= 1.0 ? 1.0 : coverage));
        return na <= 0 ? 0 : (na << 24) | (color & 0x00FFFFFF);
    }

    /** Linearly interpolates two ARGB colors across t in [0..1]. */
    private static int lerpArgb(int a, int b, float t) {
        if (t <= 0f) return a;
        if (t >= 1f) return b;
        int aa = (a >>> 24) & 0xFF, ar = (a >>> 16) & 0xFF, ag = (a >>> 8) & 0xFF, ab = a & 0xFF;
        int ba = (b >>> 24) & 0xFF, br = (b >>> 16) & 0xFF, bg = (b >>> 8) & 0xFF, bb = b & 0xFF;
        int na = Math.round(aa + (ba - aa) * t);
        int nr = Math.round(ar + (br - ar) * t);
        int ng = Math.round(ag + (bg - ag) * t);
        int nb = Math.round(ab + (bb - ab) * t);
        return (na << 24) | (nr << 16) | (ng << 8) | nb;
    }

    /**
     * Smooth, anti-aliased rounded rectangle using precomputed signed-distance coverage.
     * Eliminates stair-stepped edges on corners and circles without per-frame sqrt/hypot calls.
     */
    public static void roundRect(DrawContext c, int x, int y, int w, int h, int r, int color) {
        if (w <= 0 || h <= 0 || ((color >>> 24) & 0xFF) == 0) return;
        r = Math.max(0, Math.min(r, Math.min(w, h) / 2));
        if (r == 0) { c.fill(x, y, x + w, y + h, color); return; }

        int midH = h - 2 * r;
        if (midH > 0) {
            c.fill(x, y + r, x + w, y + r + midH, color);
        }

        if (r <= LUT_MAX_R) {
            CornerFill lut = FILL_LUT[r];
            for (int i = 0; i < r; i++) {
                int inset = lut.innerInset[i];
                int innerW = w - 2 * inset;
                if (innerW > 0) {
                    int x1 = x + inset, x2 = x1 + innerW;
                    c.fill(x1, y + i, x2, y + i + 1, color);
                    int by = y + h - 1 - i;
                    c.fill(x1, by, x2, by + 1, color);
                }
            }
            int lastCovQ = -1;
            int ec = 0;
            for (int k = 0, n = lut.featherRow.length; k < n; k++) {
                int covQ = Math.round(lut.featherCov[k] * 255f);
                if (covQ != lastCovQ) {
                    lastCovQ = covQ;
                    ec = withAlpha(color, lut.featherCov[k]);
                }
                if (ec == 0) continue;
                int i = lut.featherRow[k];
                int px = lut.featherPx[k];
                int lx = x + px;
                int rx = x + w - 1 - px;
                int ty = y + i;
                int by = y + h - 1 - i;
                c.fill(lx, ty, lx + 1, ty + 1, ec);
                c.fill(rx, ty, rx + 1, ty + 1, ec);
                c.fill(lx, by, lx + 1, by + 1, ec);
                c.fill(rx, by, rx + 1, by + 1, ec);
            }
            return;
        }

        // Fallback for large radii > 32
        for (int i = 0; i < r; i++) {
            double dy = r - i - 0.5;
            double dx = Math.sqrt(Math.max(0.0, r * r - dy * dy));
            int innerInset = (int) Math.ceil(r - dx);
            int innerW = w - 2 * innerInset;
            if (innerW > 0) {
                int x1 = x + innerInset, x2 = x1 + innerW;
                c.fill(x1, y + i, x2, y + i + 1, color);
                int by = y + h - 1 - i;
                c.fill(x1, by, x2, by + 1, color);
            }
            for (int px = Math.max(0, innerInset - 2); px < innerInset; px++) {
                double fx = r - (px + 0.5);
                double pdist = Math.sqrt(fx * fx + dy * dy) - r;
                double cov = 1.0 - (pdist + 0.5) / 1.4;
                if (cov > 0.02) {
                    int ec = withAlpha(color, cov);
                    if (ec == 0) continue;
                    int lx = x + px, rx = x + w - 1 - px;
                    int ty = y + i, by = y + h - 1 - i;
                    c.fill(lx, ty, lx + 1, ty + 1, ec);
                    c.fill(rx, ty, rx + 1, ty + 1, ec);
                    c.fill(lx, by, lx + 1, by + 1, ec);
                    c.fill(rx, by, rx + 1, by + 1, ec);
                }
            }
        }
    }

    /** Anti-aliased rounded rectangle with a smooth vertical ARGB gradient (ideal for frosted glass). */
    public static void roundGradient(DrawContext c, int x, int y, int w, int h, int r, int topColor, int bottomColor) {
        if (w <= 0 || h <= 0) return;
        if ((((topColor | bottomColor) >>> 24) & 0xFF) == 0) return;
        r = Math.max(0, Math.min(r, Math.min(w, h) / 2));
        if (r == 0) { gradient(c, x, y, w, h, topColor, bottomColor); return; }

        int denom = Math.max(1, h - 1);
        int midH = h - 2 * r;
        if (midH > 0) {
            int midTop = lerpArgb(topColor, bottomColor, r / (float) denom);
            int midBot = lerpArgb(topColor, bottomColor, (h - r) / (float) denom);
            gradient(c, x, y + r, w, midH, midTop, midBot);
        }

        if (r <= LUT_MAX_R) {
            CornerFill lut = FILL_LUT[r];
            for (int i = 0; i < r; i++) {
                int inset = lut.innerInset[i];
                int innerW = w - 2 * inset;
                if (innerW > 0) {
                    int x1 = x + inset, x2 = x1 + innerW;
                    int tc = lerpArgb(topColor, bottomColor, (i + 0.5f) / denom);
                    int bc = lerpArgb(topColor, bottomColor, (h - 1 - i + 0.5f) / denom);
                    if (((tc >>> 24) & 0xFF) > 0) c.fill(x1, y + i, x2, y + i + 1, tc);
                    if (((bc >>> 24) & 0xFF) > 0) {
                        int by = y + h - 1 - i;
                        c.fill(x1, by, x2, by + 1, bc);
                    }
                }
            }
            for (int k = 0, n = lut.featherRow.length; k < n; k++) {
                int i = lut.featherRow[k];
                int px = lut.featherPx[k];
                float cov = lut.featherCov[k];
                int lx = x + px, rx = x + w - 1 - px;
                int tc = withAlpha(lerpArgb(topColor, bottomColor, (i + 0.5f) / denom), cov);
                int bc = withAlpha(lerpArgb(topColor, bottomColor, (h - 1 - i + 0.5f) / denom), cov);
                if (tc != 0) {
                    int ty = y + i;
                    c.fill(lx, ty, lx + 1, ty + 1, tc);
                    c.fill(rx, ty, rx + 1, ty + 1, tc);
                }
                if (bc != 0) {
                    int by = y + h - 1 - i;
                    c.fill(lx, by, lx + 1, by + 1, bc);
                    c.fill(rx, by, rx + 1, by + 1, bc);
                }
            }
            return;
        }

        for (int i = 0; i < r; i++) {
            double dy = r - i - 0.5;
            double dx = Math.sqrt(Math.max(0.0, r * r - dy * dy));
            int innerInset = (int) Math.ceil(r - dx);
            int innerW = w - 2 * innerInset;
            int topBase = lerpArgb(topColor, bottomColor, (i + 0.5f) / denom);
            int botBase = lerpArgb(topColor, bottomColor, (h - 1 - i + 0.5f) / denom);
            if (innerW > 0) {
                int x1 = x + innerInset, x2 = x1 + innerW;
                if (((topBase >>> 24) & 0xFF) > 0) c.fill(x1, y + i, x2, y + i + 1, topBase);
                if (((botBase >>> 24) & 0xFF) > 0) {
                    int by = y + h - 1 - i;
                    c.fill(x1, by, x2, by + 1, botBase);
                }
            }
            for (int px = Math.max(0, innerInset - 2); px < innerInset; px++) {
                double fx = r - (px + 0.5);
                double pdist = Math.sqrt(fx * fx + dy * dy) - r;
                double cov = 1.0 - (pdist + 0.5) / 1.4;
                if (cov > 0.02) {
                    int lx = x + px, rx = x + w - 1 - px;
                    int tc = withAlpha(topBase, cov);
                    int bc = withAlpha(botBase, cov);
                    if (tc != 0) {
                        int ty = y + i;
                        c.fill(lx, ty, lx + 1, ty + 1, tc);
                        c.fill(rx, ty, rx + 1, ty + 1, tc);
                    }
                    if (bc != 0) {
                        int by = y + h - 1 - i;
                        c.fill(lx, by, lx + 1, by + 1, bc);
                        c.fill(rx, by, rx + 1, by + 1, bc);
                    }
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
            c.fill(x + r, y, x + r + spanW, y + 1, color);
            c.fill(x + r, y + h - 1, x + r + spanW, y + h, color);
        }
        int spanH = h - 2 * r;
        if (spanH > 0) {
            c.fill(x, y + r, x + 1, y + r + spanH, color);
            c.fill(x + w - 1, y + r, x + w, y + r + spanH, color);
        }

        if (r <= LUT_MAX_R) {
            CornerBorder lut = BORDER_LUT[r];
            for (int k = 0, n = lut.px.length; k < n; k++) {
                int ec = withAlpha(color, lut.cov[k]);
                if (ec == 0) continue;
                int px = lut.px[k], py = lut.py[k];
                int lx = x + px, rx = x + w - 1 - px;
                int ty = y + py, by = y + h - 1 - py;
                c.fill(lx, ty, lx + 1, ty + 1, ec);
                c.fill(rx, ty, rx + 1, ty + 1, ec);
                c.fill(lx, by, lx + 1, by + 1, ec);
                c.fill(rx, by, rx + 1, by + 1, ec);
            }
            return;
        }

        for (int py = 0; py < r; py++) {
            double dy = r - (py + 0.5);
            for (int px = 0; px < r; px++) {
                double dx = r - (px + 0.5);
                double dist = Math.sqrt(dx * dx + dy * dy) - r;
                double cov = 1.0 - Math.abs(dist + 0.5);
                if (cov > 0.04) {
                    int ec = withAlpha(color, cov);
                    if (ec == 0) continue;
                    int lx = x + px, rx = x + w - 1 - px;
                    int ty = y + py, by = y + h - 1 - py;
                    c.fill(lx, ty, lx + 1, ty + 1, ec);
                    c.fill(rx, ty, rx + 1, ty + 1, ec);
                    c.fill(lx, by, lx + 1, by + 1, ec);
                    c.fill(rx, by, rx + 1, by + 1, ec);
                }
            }
        }
    }

    /** Crisp 1px anti-aliased rounded border with a vertical gradient (specular liquid-glass rim). */
    public static void roundBorderGradient(DrawContext c, int x, int y, int w, int h, int r, int topColor, int bottomColor) {
        if (w <= 0 || h <= 0) return;
        if ((((topColor | bottomColor) >>> 24) & 0xFF) == 0) return;
        r = Math.max(0, Math.min(r, Math.min(w, h) / 2));
        if (r == 0) {
            if (((topColor >>> 24) & 0xFF) > 0) c.fill(x, y, x + w, y + 1, topColor);
            if (h > 1 && ((bottomColor >>> 24) & 0xFF) > 0) c.fill(x, y + h - 1, x + w, y + h, bottomColor);
            if (h > 2) {
                gradient(c, x, y + 1, 1, h - 2, topColor, bottomColor);
                if (w > 1) gradient(c, x + w - 1, y + 1, 1, h - 2, topColor, bottomColor);
            }
            return;
        }

        int denom = Math.max(1, h - 1);
        int spanW = w - 2 * r;
        if (spanW > 0) {
            if (((topColor >>> 24) & 0xFF) > 0) c.fill(x + r, y, x + r + spanW, y + 1, topColor);
            if (((bottomColor >>> 24) & 0xFF) > 0) c.fill(x + r, y + h - 1, x + r + spanW, y + h, bottomColor);
        }
        int spanH = h - 2 * r;
        if (spanH > 0) {
            int sideTop = lerpArgb(topColor, bottomColor, r / (float) denom);
            int sideBot = lerpArgb(topColor, bottomColor, (h - r) / (float) denom);
            gradient(c, x, y + r, 1, spanH, sideTop, sideBot);
            gradient(c, x + w - 1, y + r, 1, spanH, sideTop, sideBot);
        }

        if (r <= LUT_MAX_R) {
            CornerBorder lut = BORDER_LUT[r];
            for (int k = 0, n = lut.px.length; k < n; k++) {
                float cov = lut.cov[k];
                int px = lut.px[k], py = lut.py[k];
                int lx = x + px, rx = x + w - 1 - px;
                int tc = withAlpha(lerpArgb(topColor, bottomColor, (py + 0.5f) / denom), cov);
                int bc = withAlpha(lerpArgb(topColor, bottomColor, (h - 1 - py + 0.5f) / denom), cov);
                if (tc != 0) {
                    int ty = y + py;
                    c.fill(lx, ty, lx + 1, ty + 1, tc);
                    c.fill(rx, ty, rx + 1, ty + 1, tc);
                }
                if (bc != 0) {
                    int by = y + h - 1 - py;
                    c.fill(lx, by, lx + 1, by + 1, bc);
                    c.fill(rx, by, rx + 1, by + 1, bc);
                }
            }
            return;
        }

        for (int py = 0; py < r; py++) {
            double dy = r - (py + 0.5);
            int topBase = lerpArgb(topColor, bottomColor, (py + 0.5f) / denom);
            int botBase = lerpArgb(topColor, bottomColor, (h - 1 - py + 0.5f) / denom);
            for (int px = 0; px < r; px++) {
                double dx = r - (px + 0.5);
                double dist = Math.sqrt(dx * dx + dy * dy) - r;
                double cov = 1.0 - Math.abs(dist + 0.5);
                if (cov > 0.04) {
                    int lx = x + px, rx = x + w - 1 - px;
                    int tc = withAlpha(topBase, cov);
                    int bc = withAlpha(botBase, cov);
                    if (tc != 0) {
                        int ty = y + py;
                        c.fill(lx, ty, lx + 1, ty + 1, tc);
                        c.fill(rx, ty, rx + 1, ty + 1, tc);
                    }
                    if (bc != 0) {
                        int by = y + h - 1 - py;
                        c.fill(lx, by, lx + 1, by + 1, bc);
                        c.fill(rx, by, rx + 1, by + 1, bc);
                    }
                }
            }
        }
    }

    /** Glossy pill in Jern Electric; flat matte rounded button with a crisp white rim in Jern Cleen. */
    public static void bubblePill(DrawContext c, int x, int y, int w, int h, int color, float glowAlpha) {
        if (w <= 0 || h <= 0) return;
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
        if (w <= 0 || h <= 0) return;
        float b = Theme.blend();
        float elec = 1f - b;
        int effR = Math.round(Theme.cornerRadius(r, Math.min(r, 6)));

        if (elec > 0.02f) {
            roundRect(c, x + 1, y + 5, w, h, effR + 1, Theme.alpha(0x26000000, elec));
        }
        roundRect(c, x + 1, y + Math.round(2f + elec), w, h, effR, Theme.alpha(0x38000000, 1f - b * 0.4f));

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

        if (b > 0.02f) {
            roundBorder(c, x, y, w, h, effR, Theme.alpha(CLEEN_RIM, b));
        }

        if (elec > 0.02f) {
            int sheenH = Math.max(4, Math.min(10, h / 4));
            roundRect(c, x + 4, y + 1, Math.max(0, w - 8), sheenH, Math.min(effR, sheenH), Theme.alpha(0xFFFFFFFF, 0.06f * elec));
        }
    }

    /** Thin V-shaped chevron used for collapse arrows. */
    public static void chevron(DrawContext c, int cx, int cy, boolean down, int color) {
        if (((color >>> 24) & 0xFF) == 0) return;
        for (int i = 0; i < 4; i++) {
            int row = down ? cy - 2 + i : cy + 1 - i;
            c.fill(cx - 3 + i, row, cx - 1 + i, row + 1, color);
            c.fill(cx + 2 - i, row, cx + 4 - i, row + 1, color);
        }
    }

    /** Thin chevron pointing right (collapsed) or left (back button). */
    public static void chevronSide(DrawContext c, int cx, int cy, boolean right, int color) {
        if (((color >>> 24) & 0xFF) == 0) return;
        for (int i = 0; i < 4; i++) {
            int col = right ? cx - 2 + i : cx + 1 - i;
            c.fill(col, cy - 3 + i, col + 1, cy - 1 + i, color);
            c.fill(col, cy + 2 - i, col + 1, cy + 4 - i, color);
        }
    }

    /**
     * Allocation-free clipped scanline line renderer with light anti-aliasing.
     * Prefer smoothLine() for ESP/tracers (1 GPU quad vs. per-row fills).
     */
    public static void line(DrawContext c, double x0, double y0, double x1, double y1, int color, int t, int w, int h) {
        if (((color >>> 24) & 0xFF) == 0) return;
        double dx = x1 - x0, dy = y1 - y0;
        double t0 = 0.0, t1 = 1.0;

        if (dx == 0.0) {
            if (x0 < 0.0 || x0 > w) return;
        } else {
            double r0 = -x0 / dx, r1 = (w - x0) / dx;
            if (dx > 0.0) { if (r0 > t0) t0 = r0; if (r1 < t1) t1 = r1; }
            else { if (r1 > t0) t0 = r1; if (r0 < t1) t1 = r0; }
            if (t0 > t1) return;
        }
        if (dy == 0.0) {
            if (y0 < 0.0 || y0 > h) return;
        } else {
            double r0 = -y0 / dy, r1 = (h - y0) / dy;
            if (dy > 0.0) { if (r0 > t0) t0 = r0; if (r1 < t1) t1 = r1; }
            else { if (r1 > t0) t0 = r1; if (r0 < t1) t1 = r0; }
            if (t0 > t1) return;
        }

        double ax = x0 + t0 * dx, ay = y0 + t0 * dy;
        double bx = x0 + t1 * dx, by = y0 + t1 * dy;
        double adx = Math.abs(bx - ax), ady = Math.abs(by - ay);
        int th = Math.max(1, t);
        int edgeColor = withAlpha(color, 0.35);
        boolean drawEdge = edgeColor != 0;

        if (adx >= ady) {
            int ys = (int) Math.floor(Math.min(ay, by));
            int ye = (int) Math.floor(Math.max(ay, by));
            for (int y = ys; y <= ye; y++) {
                double xa, xb;
                if (ady < 1e-6) {
                    xa = Math.min(ax, bx);
                    xb = Math.max(ax, bx);
                } else {
                    double ta = Math.max(0.0, Math.min(1.0, (y - ay) / (by - ay)));
                    double tb = Math.max(0.0, Math.min(1.0, (y + 1 - ay) / (by - ay)));
                    xa = ax + ta * (bx - ax);
                    xb = ax + tb * (bx - ax);
                    if (xa > xb) { double tmp = xa; xa = xb; xb = tmp; }
                }
                int x1i = (int) Math.floor(xa);
                int x2i = Math.max(x1i + 1, (int) Math.ceil(xb));
                c.fill(x1i, y, x2i, y + th, color);
                if (drawEdge) {
                    c.fill(x1i, y - 1, x2i, y, edgeColor);
                    c.fill(x1i, y + th, x2i, y + th + 1, edgeColor);
                }
            }
        } else {
            int xs = (int) Math.floor(Math.min(ax, bx));
            int xe = (int) Math.floor(Math.max(ax, bx));
            for (int x = xs; x <= xe; x++) {
                double ta = Math.max(0.0, Math.min(1.0, (x - ax) / (bx - ax)));
                double tb = Math.max(0.0, Math.min(1.0, (x + 1 - ax) / (bx - ax)));
                double ya = ay + ta * (by - ay);
                double yb = ay + tb * (by - ay);
                if (ya > yb) { double tmp = ya; ya = yb; yb = tmp; }
                int y1i = (int) Math.floor(ya);
                int y2i = Math.max(y1i + 1, (int) Math.ceil(yb));
                c.fill(x, y1i, x + th, y2i, color);
                if (drawEdge) {
                    c.fill(x - 1, y1i, x, y2i, edgeColor);
                    c.fill(x + th, y1i, x + th + 1, y2i, edgeColor);
                }
            }
        }
    }

    /** Draws a centered, float-precision rotated hardware quad (no truncation gaps or 0.5px drift). */
    public static void smoothLine(DrawContext ctx, double x0, double y0, double x1, double y1, int color, float thickness) {
        int a = (color >>> 24) & 0xFF;
        if (a == 0) return;

        float dx = (float) (x1 - x0);
        float dy = (float) (y1 - y0);
        float lenSq = dx * dx + dy * dy;
        if (!Float.isFinite(lenSq) || lenSq < 0.25f) return;

        float len = Math.min((float) Math.sqrt(lenSq), 4000f);

        // Keep sub-pixel strokes at 1.0px physical thickness with scaled alpha so they never vanish into dashes
        float t = Math.max(0.1f, thickness);
        int drawColor = color;
        if (t < 1.0f) {
            int na = Math.round(a * t);
            if (na <= 0) return;
            drawColor = (na << 24) | (color & 0x00FFFFFF);
            t = 1.0f;
        }

        var matrices = ctx.getMatrices();
        matrices.pushMatrix();
        matrices.translate((float) x0, (float) y0);

        if (Math.abs(dy) < 1e-4f) {
            if (dx < 0f) matrices.translate(-len, 0f);
        } else if (Math.abs(dx) < 1e-4f) {
            matrices.translate(-t * 0.5f, dy < 0f ? -len : 0f);
            matrices.scale(t, len);
            ctx.fill(0, 0, 1, 1, drawColor);
            matrices.popMatrix();
            return;
        } else {
            matrices.rotate((float) Math.atan2(dy, dx));
        }

        matrices.translate(0f, -t * 0.5f);
        matrices.scale(len, t);
        ctx.fill(0, 0, 1, 1, drawColor);
        matrices.popMatrix();
    }

    /** Small solid triangle used for collapse arrows. */
    public static void triangle(DrawContext c, int cx, int cy, boolean down, int color) {
        if (((color >>> 24) & 0xFF) == 0) return;
        for (int i = 0; i < 4; i++) {
            int row = down ? cy - 2 + i : cy + 1 - i;
            int w = 7 - 2 * i;
            c.fill(cx - 3 + i, row, cx - 3 + i + w, row + 1, color);
        }
    }

    /** Draws the official logo. Uses pre-scaled textures for crisp small sizes. */
    public static void logo(DrawContext c, int x, int y, int size) {
        if (size <= 0) return;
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
