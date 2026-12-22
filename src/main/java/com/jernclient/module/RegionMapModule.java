package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import com.jernclient.hud.HudModule;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

import java.util.Locale;

/** Exact DonutSMP Goliath region map with directional indicator, coordinates, and legend. */
public final class RegionMapModule extends HudModule {
    private final NumberSetting cellPx = add(new NumberSetting("Cell Size", 4, 2, 7, 1));

    private static final int GRID = 36;
    private static final double CELL_SIZE = 12500.0;
    private static final double MAP_OFFSET = 225000.0;

    private static final String[] REGIONS = {
            "NA West", "NA East", "Oceania", "Asia", "EU West", "EU Central", "Europe"
    };

    private static final int[] REGION_COLORS = {
            0xFF1D62B5, // NA West (dark blue)
            0xFF42A5E5, // NA East (light blue)
            0xFFF08A1D, // Oceania (orange)
            0xFFF3C649, // Asia (yellow)
            0xFF009B5A, // EU West (dark green)
            0xFF9AC95B, // EU Central (light green)
            0xFFC68CE8  // Europe (purple)
    };

    // Legend display order matching the screenshot
    private static final int[] LEGEND_ORDER = { 5, 4, 6, 1, 0, 3, 2 };

    // Exact DonutSMP goliath rectangles: { col, row, width, height }
    private static final int[][][] GOLIATHS = {
            { // 0: NA West
                    {4, 0, 2, 4}, {6, 0, 2, 4}, {8, 0, 2, 4}, {10, 0, 2, 4}, {12, 0, 2, 4}, {14, 0, 2, 4},
                    {4, 4, 2, 4}, {6, 4, 2, 4}, {8, 4, 2, 4}, {10, 4, 2, 4}, {12, 4, 2, 4}, {14, 4, 2, 4},
                    {4, 8, 2, 4}, {6, 8, 2, 4}, {8, 8, 2, 4}, {10, 8, 2, 4}, {12, 8, 2, 4}, {14, 8, 2, 4},
                    {12, 12, 2, 4}, {14, 12, 2, 4}
            },
            { // 1: NA East
                    {16, 0, 2, 4}, {18, 0, 2, 4}, {20, 0, 2, 4}, {22, 0, 2, 4}, {24, 0, 4, 4},
                    {28, 0, 2, 4}, {30, 0, 2, 4}, {32, 0, 2, 4}, {34, 0, 2, 4},
                    {16, 4, 2, 2}, {18, 4, 2, 2}, {20, 4, 2, 2}, {22, 4, 2, 2}, {24, 4, 2, 2},
                    {26, 4, 2, 4}, {28, 4, 2, 2}, {30, 4, 2, 2}, {32, 4, 2, 4}, {34, 4, 2, 4},
                    {16, 6, 2, 2}, {18, 6, 2, 2}, {20, 6, 2, 2}, {22, 6, 2, 2}, {24, 6, 2, 2},
                    {28, 6, 2, 2}, {30, 6, 2, 2},
                    {16, 8, 2, 4}, {18, 8, 2, 4}, {20, 8, 4, 4}, {24, 8, 2, 4}, {26, 8, 2, 4},
                    {28, 8, 2, 4}, {30, 8, 2, 4}, {32, 8, 2, 4}, {34, 8, 2, 4},
                    {16, 12, 2, 4}, {18, 12, 2, 4}, {20, 12, 4, 4}, {24, 12, 2, 4}, {26, 12, 2, 4},
                    {28, 12, 2, 4}, {30, 12, 2, 4}, {32, 12, 2, 4}, {34, 12, 2, 4},
                    {16, 16, 4, 4}, {20, 16, 2, 4}, {22, 16, 2, 2}, {24, 16, 4, 4}, {28, 16, 2, 4},
                    {30, 16, 2, 4}, {32, 16, 2, 4}, {34, 16, 2, 4}, {22, 18, 2, 2},
                    {32, 20, 2, 4}, {34, 20, 2, 4}, {32, 24, 2, 4}, {34, 24, 2, 4}
            },
            { // 2: Oceania
                    {0, 0, 2, 2}, {2, 0, 2, 4}, {0, 2, 2, 2}, {0, 4, 2, 2}, {2, 4, 2, 4},
                    {0, 6, 2, 2}, {0, 8, 2, 2}, {2, 8, 2, 4}, {0, 10, 2, 2}, {0, 12, 2, 2},
                    {2, 12, 2, 4}, {4, 12, 2, 4}, {6, 12, 2, 4}, {8, 12, 2, 4}, {10, 12, 2, 4},
                    {0, 14, 2, 2}
            },
            { // 3: Asia
                    {0, 16, 2, 4}, {2, 16, 2, 4}, {4, 16, 2, 4}, {6, 16, 2, 4},
                    {8, 16, 2, 2}, {10, 16, 2, 2}, {12, 16, 2, 2}, {14, 16, 2, 2},
                    {8, 18, 2, 2}, {10, 18, 2, 2}, {12, 18, 2, 2}, {14, 18, 2, 2},
                    {0, 20, 2, 4}, {2, 20, 2, 4}, {0, 24, 2, 4}, {2, 24, 2, 4}
            },
            { // 4: EU West
                    {4, 20, 2, 4}, {6, 20, 2, 4}, {8, 20, 2, 4}, {10, 20, 2, 4},
                    {4, 24, 2, 4}, {6, 24, 2, 4}, {8, 24, 2, 4}, {10, 24, 2, 4},
                    {4, 28, 2, 4}, {6, 28, 2, 4}, {4, 32, 2, 4}, {6, 32, 2, 2},
                    {8, 32, 2, 2}, {10, 32, 2, 2}, {12, 32, 2, 2}, {14, 32, 2, 4},
                    {16, 32, 2, 4}, {18, 32, 2, 2}, {20, 32, 2, 4}, {22, 32, 2, 4},
                    {24, 32, 2, 4}, {26, 32, 2, 4}, {6, 34, 2, 2}, {8, 34, 2, 2},
                    {10, 34, 2, 2}, {12, 34, 2, 2}, {18, 34, 2, 2}
            },
            { // 5: EU Central
                    {12, 20, 2, 4}, {14, 20, 2, 4}, {16, 20, 2, 4}, {18, 20, 2, 4}, {20, 20, 2, 4},
                    {22, 20, 2, 2}, {26, 20, 2, 4}, {28, 20, 2, 4}, {30, 20, 2, 2}, {22, 22, 2, 2},
                    {24, 22, 1, 2}, {25, 22, 1, 2}, {12, 24, 2, 4}, {14, 24, 2, 4}, {16, 24, 2, 4},
                    {18, 24, 2, 4}, {20, 24, 2, 4}, {22, 24, 2, 4}, {24, 24, 2, 4}, {26, 24, 2, 2},
                    {28, 24, 2, 2}, {30, 24, 2, 4}, {26, 26, 2, 2}, {0, 28, 4, 1}, {8, 28, 2, 2},
                    {10, 28, 2, 4}, {12, 28, 2, 2}, {14, 28, 2, 2}, {16, 28, 2, 2}, {18, 28, 2, 2},
                    {20, 28, 2, 2}, {22, 28, 2, 2}, {24, 28, 2, 2}, {26, 28, 2, 4}, {28, 28, 2, 2},
                    {30, 28, 2, 2}, {32, 28, 2, 2}, {0, 29, 4, 1}, {0, 30, 2, 2}, {2, 30, 2, 2},
                    {16, 30, 2, 2}, {18, 30, 2, 2}, {22, 30, 2, 2}, {24, 30, 2, 2}, {32, 30, 2, 2},
                    {34, 30, 2, 2}, {0, 32, 2, 2}, {28, 32, 2, 4}, {32, 32, 2, 4}, {0, 34, 4, 2},
                    {30, 34, 2, 2}, {34, 34, 2, 2}
            },
            { // 6: Europe
                    {24, 20, 2, 2}, {30, 22, 2, 2}, {28, 26, 2, 2}, {34, 28, 2, 2},
                    {8, 30, 2, 2}, {12, 30, 2, 2}, {14, 30, 2, 2}, {20, 30, 2, 2},
                    {28, 30, 2, 2}, {30, 30, 2, 2}, {2, 32, 2, 2}, {30, 32, 2, 2},
                    {34, 32, 2, 2}
            }
    };

    public RegionMapModule() {
        super("Region Map", "DonutSMP goliath map with directional indicator.",
              Category.BASE_FINDING, false, "Bottom Left", 4, 200);
    }

    private int mapSize() {
        return GRID * cellPx.intValue();
    }

    @Override
    protected int hudWidth(MinecraftClient mc) {
        return mapSize() + 8;
    }

    @Override
    protected int hudHeight(MinecraftClient mc) {
        return mapSize() + 8 + 26 + (LEGEND_ORDER.length * 10) + 6;
    }

    @Override
    protected void drawHud(DrawContext ctx, MinecraftClient mc, int x, int y) {
        int w = hudWidth(mc);
        int h = hudHeight(mc);
        int cs = cellPx.intValue();
        int ms = mapSize();
        int mx0 = x + 4;
        int my0 = y + 4;

        // Card background
        Gfx.rect(ctx, x, y, w, h, 0xE614181E);
        Gfx.border(ctx, x, y, w, h, Theme.BORDER);

        double px = mc.player != null ? mc.player.getX() : 0;
        double pz = mc.player != null ? mc.player.getZ() : 0;
        float yaw = mc.player != null ? mc.player.getYaw() : 0f;

        int pCol = (int) Math.floor((px + MAP_OFFSET) / CELL_SIZE);
        int pRow = (int) Math.floor((pz + MAP_OFFSET) / CELL_SIZE);

        String activeRegionLabel = "Unknown";

        // Draw every exact goliath rectangle
        for (int region = 0; region < GOLIATHS.length; region++) {
            int color = REGION_COLORS[region];
            int num = 1;
            for (int[] rect : GOLIATHS[region]) {
                int rx = mx0 + rect[0] * cs;
                int ry = my0 + rect[1] * cs;
                int rw = rect[2] * cs;
                int rh = rect[3] * cs;

                Gfx.rect(ctx, rx, ry, rw, rh, color);
                Gfx.border(ctx, rx, ry, rw, rh, 0x38000000);

                boolean inside = pCol >= rect[0] && pCol < rect[0] + rect[2]
                              && pRow >= rect[1] && pRow < rect[1] + rect[3];
                if (inside) {
                    Gfx.border(ctx, rx, ry, rw, rh, 0xFFFFFFFF);
                    activeRegionLabel = num + " \u00B7 " + REGIONS[region];
                }
                num++;
            }
        }

        // Red directional indicator arrow
        if (mc.player != null) {
            double fx = (px + MAP_OFFSET) / (GRID * CELL_SIZE);
            double fz = (pz + MAP_OFFSET) / (GRID * CELL_SIZE);
            int ppx = mx0 + (int) Math.round(Math.max(0.0, Math.min(1.0, fx)) * (ms - 1));
            int ppy = my0 + (int) Math.round(Math.max(0.0, Math.min(1.0, fz)) * (ms - 1));
            drawDirectionalArrow(ctx, ppx, ppy, yaw);
        }

        Gfx.border(ctx, mx0, my0, ms, ms, Theme.BORDER);

        // Coordinate & Region readout
        int textY = my0 + ms + 6;
        Gfx.text(ctx, "Coordinate", x + 6, textY, Theme.MUTED);
        Gfx.textRight(ctx, String.format(Locale.ROOT, "%d, %d", (int) Math.floor(px), (int) Math.floor(pz)),
                x + w - 6, textY, Theme.WHITE);

        textY += 11;
        Gfx.text(ctx, "Region", x + 6, textY, Theme.MUTED);
        Gfx.textRight(ctx, activeRegionLabel, x + w - 6, textY, Theme.WHITE);

        // Legend
        textY += 14;
        for (int region : LEGEND_ORDER) {
            Gfx.rect(ctx, x + 6, textY + 1, 6, 6, REGION_COLORS[region]);
            Gfx.text(ctx, REGIONS[region], x + 16, textY, Theme.WHITE);
            textY += 10;
        }
    }

    private void drawDirectionalArrow(DrawContext ctx, int cx, int cy, float yaw) {
        double angle = Math.toRadians(yaw + 90f);
        double dx = Math.cos(angle);
        double dz = Math.sin(angle);

        int tipX = cx + (int) Math.round(dx * 4.5);
        int tipY = cy + (int) Math.round(dz * 4.5);
        int leftX = cx + (int) Math.round(-dz * 2.5 - dx * 2.5);
        int leftY = cy + (int) Math.round(dx * 2.5 - dz * 2.5);
        int rightX = cx + (int) Math.round(dz * 2.5 - dx * 2.5);
        int rightY = cy + (int) Math.round(-dx * 2.5 - dz * 2.5);

        Gfx.rect(ctx, cx - 2, cy - 2, 5, 5, 0xFF1A0000);
        Gfx.rect(ctx, cx - 1, cy - 1, 3, 3, 0xFFE53935);
        Gfx.rect(ctx, leftX - 1, leftY - 1, 2, 2, 0xFFE53935);
        Gfx.rect(ctx, rightX - 1, rightY - 1, 2, 2, 0xFFE53935);
        Gfx.rect(ctx, tipX - 1, tipY - 1, 3, 3, 0xFFFF1744);
    }
}
