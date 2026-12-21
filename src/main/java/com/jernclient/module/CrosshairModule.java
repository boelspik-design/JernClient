package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.gui.Gfx;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.ColorSetting;
import com.jernclient.setting.ModeSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

/** Custom Crosshair: replaces the vanilla crosshair. */
public final class CrosshairModule extends Module {
    private final ModeSetting style = add(new ModeSetting("Style", "Cross", "Cross", "Dot", "Circle", "T-Shape", "Square", "Star"));
    private final NumberSetting size = add(new NumberSetting("Size", 6, 1, 20, 1));
    private final NumberSetting thickness = add(new NumberSetting("Thickness", 1, 1, 4, 1));
    private final NumberSetting gap = add(new NumberSetting("Gap", 3, 0, 12, 1));
    private final ColorSetting color = add(new ColorSetting("Color", 0x00BFFF));
    private final NumberSetting opacity = add(new NumberSetting("Opacity", 100, 20, 100, 5));
    private final BoolSetting outline = add(new BoolSetting("Outline", true));
    private final BoolSetting centerDot = add(new BoolSetting("Center dot", false));

    public CrosshairModule() {
        super("Custom Crosshair", "Replaces the crosshair with a style, size and color you choose.", Category.VISUALS, false);
    }

    private void bar(DrawContext c, int x, int y, int w, int h, int col, int outCol) {
        if (outline.get()) c.fill(x - 1, y - 1, x + w + 1, y + h + 1, outCol);
        c.fill(x, y, x + w, y + h, col);
    }

    /** White six-pointed star made from two rotating equilateral triangle outlines. */
    private void drawSpinningStar(DrawContext c, int cx, int cy, int radius, int thickness) {
        double time = System.nanoTime() / 1_000_000_000.0;
        double rotation = time * 0.9; // smooth, steady rotation
        int white = 0xFFFFFFFF;
        int glow = 0x55FFFFFF;
        for (int layer = 0; layer < 2; layer++) {
            double offset = rotation + layer * Math.PI;
            double[][] points = new double[3][2];
            for (int i = 0; i < 3; i++) {
                double angle = offset - Math.PI / 2.0 + i * (Math.PI * 2.0 / 3.0);
                points[i][0] = cx + Math.cos(angle) * radius;
                points[i][1] = cy + Math.sin(angle) * radius;
            }
            for (int i = 0; i < 3; i++) {
                int next = (i + 1) % 3;
                Gfx.line(c, points[i][0], points[i][1], points[next][0], points[next][1], glow, thickness + 2,
                        mcWidth(c), mcHeight(c));
                Gfx.line(c, points[i][0], points[i][1], points[next][0], points[next][1], white, thickness,
                        mcWidth(c), mcHeight(c));
            }
        }
    }

    private int mcWidth(DrawContext c) { return MinecraftClient.getInstance().getWindow().getScaledWidth(); }
    private int mcHeight(DrawContext c) { return MinecraftClient.getInstance().getWindow().getScaledHeight(); }

    public void draw(DrawContext c, MinecraftClient mc) {
        int cx = mc.getWindow().getScaledWidth() / 2, cy = mc.getWindow().getScaledHeight() / 2;
        int a = Math.round(opacity.intValue() * 2.55f);
        int col = color.argb(a);
        int outCol = (a * 3 / 4) << 24;
        int t = thickness.intValue(), s = size.intValue(), g = gap.intValue();
        int ht = t / 2;

        if (style.is("Star")) {
            drawSpinningStar(c, cx, cy, s + g + 5, t);
            return;
        }

        switch (style.get()) {
            case "Dot" -> {
                int d = Math.max(t, 2);
                bar(c, cx - d / 2, cy - d / 2, d, d, col, outCol);
            }
            case "Circle" -> {
                int r = s + g;
                int pts = Math.max(16, r * 6);
                for (int i = 0; i < pts; i++) {
                    double ang = 2 * Math.PI * i / pts;
                    int px = cx + (int) Math.round(Math.cos(ang) * r), py = cy + (int) Math.round(Math.sin(ang) * r);
                    if (outline.get()) c.fill(px - 1, py - 1, px + t + 1, py + t + 1, outCol);
                }
                for (int i = 0; i < pts; i++) {
                    double ang = 2 * Math.PI * i / pts;
                    int px = cx + (int) Math.round(Math.cos(ang) * r), py = cy + (int) Math.round(Math.sin(ang) * r);
                    c.fill(px, py, px + t, py + t, col);
                }
            }
            case "Square" -> {
                int r = s + g;
                if (outline.get()) {
                    Gfx.border(c, cx - r - 1, cy - r - 1, r * 2 + 3, r * 2 + 3, outCol);
                    Gfx.border(c, cx - r + t, cy - r + t, r * 2 + 1 - 2 * t + 1, r * 2 + 1 - 2 * t + 1, outCol);
                }
                for (int i = 0; i < t; i++) Gfx.border(c, cx - r + i, cy - r + i, r * 2 + 1 - 2 * i, r * 2 + 1 - 2 * i, col);
            }
            case "T-Shape" -> {
                bar(c, cx - s - g, cy - ht, s, t, col, outCol);          // left
                bar(c, cx + g + 1, cy - ht, s, t, col, outCol);          // right
                bar(c, cx - ht, cy + g + 1, t, s, col, outCol);          // down
            }
            default -> {
                bar(c, cx - s - g, cy - ht, s, t, col, outCol);          // left
                bar(c, cx + g + 1, cy - ht, s, t, col, outCol);          // right
                bar(c, cx - ht, cy - s - g, t, s, col, outCol);          // up
                bar(c, cx - ht, cy + g + 1, t, s, col, outCol);          // down
            }
        }
        if (centerDot.get() && !style.is("Dot")) bar(c, cx - ht, cy - ht, Math.max(t, 1), Math.max(t, 1), col, outCol);
    }
}
