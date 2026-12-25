package com.jernclient.module;

import com.jernclient.basefinder.BaseFinder;
import com.jernclient.basefinder.ChunkResult;
import com.jernclient.basefinder.Finding;
import com.jernclient.basefinder.TunnelTracker;
import com.jernclient.core.Category;
import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import com.jernclient.hud.HudModule;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

import java.util.List;

/** Sleek, bubbly Base Radar with range rings, compass markers, heat-score blips, and nearest-target readout. */
public final class BaseRadarModule extends HudModule {
    private final NumberSetting size = add(new NumberSetting("Size", 120, 72, 200, 4));
    private final NumberSetting range = add(new NumberSetting("Range (chunks)", 14, 4, 32, 1));
    private final BoolSetting showTunnels = add(new BoolSetting("Show tunnels", true));
    private final BoolSetting showSweep = add(new BoolSetting("Sweep line", true));

    public BaseRadarModule() {
        super("Base Radar", "Sleek minimap of scanned chunks, tunnels, and base findings with live nearest-target directions.",
              Category.BASE_FINDING, false, "Bottom Left", 8, 60);
    }

    private int cell() { return Math.max(1, size.intValue() / (range.intValue() * 2 + 1)); }
    private int mapSize() { return cell() * (range.intValue() * 2 + 1); }

    @Override protected int hudWidth(MinecraftClient mc) { return Math.max(124, mapSize() + 14); }
    @Override protected int hudHeight(MinecraftClient mc) { return mapSize() + 44; }

    /** Heat-scale color from quiet (dim blue) to high base score (glowing yellow/white). */
    private static int tier(ChunkResult r) {
        float s = r.score;
        int c;
        if (s >= 60) c = 0xFFFFEE55;                     // High-value hotspot (bright gold)
        else if (s >= 30) c = Theme.ELECTRIC;            // Strong hit (electric cyan)
        else if (s >= 14) c = Theme.BRIGHT;              // Medium hit (soft blue)
        else if (s >= 6) c = Theme.alpha(Theme.PRIMARY, 0.65f);
        else if (s >= 2) c = Theme.alpha(Theme.PRIMARY, 0.25f);
        else return 0;                                   // Skip empty/quiet chunks so the radar stays clean
        return r.discount > 0.5f ? Theme.lerp(c, Theme.MUTED, 0.65f) : c;
    }

    @Override protected void drawHud(DrawContext ctx, MinecraftClient mc, int x, int y) {
        int cardW = hudWidth(mc);
        int cardH = hudHeight(mc);
        int ms = mapSize();
        int mx0 = x + (cardW - ms) / 2;
        int my0 = y + 21;
        int cx = mx0 + ms / 2;
        int cy = my0 + ms / 2;
        int half = ms / 2;

        // Outer bubbly card matching the rest of JernClient
        Gfx.bubbleCard(ctx, x, y, cardW, cardH, 10, Theme.alpha(Theme.BG_SECOND, 0.86f), Theme.ELECTRIC);

        // Header row
        Gfx.text(ctx, "BASE RADAR", x + 8, y + 7, Theme.ELECTRIC);
        boolean running = BaseFinder.running();
        String statusTxt = running ? BaseFinder.scannedChunks() + " ch" : "IDLE";
        int statusCol = running ? Theme.alpha(0xFFB8C7D9, 0.85f) : Theme.alpha(0xFFFF6B6B, 0.85f);
        Gfx.textRight(ctx, statusTxt, x + cardW - 8, y + 7, statusCol);

        // Rounded radar well
        Gfx.roundRect(ctx, mx0 - 1, my0 - 1, ms + 2, ms + 2, 7, Theme.alpha(Theme.BORDER, 0.55f));
        Gfx.roundRect(ctx, mx0, my0, ms, ms, 6, Theme.alpha(0xFF070B12, 0.92f));

        // Subtle inner range rings + crosshair axes
        int rInner = ms / 4;
        Gfx.roundRect(ctx, cx - rInner, cy - rInner, rInner * 2, rInner * 2, rInner, Theme.alpha(Theme.ELECTRIC, 0.06f));
        Gfx.rect(ctx, mx0 + 6, cy, ms - 12, 1, Theme.alpha(0xFFFFFFFF, 0.06f));
        Gfx.rect(ctx, cx, my0 + 6, 1, ms - 12, Theme.alpha(0xFFFFFFFF, 0.06f));

        // Tiny compass ticks on edges
        Gfx.textCentered(ctx, "N", cx, my0 + 2, Theme.alpha(0xFFFFFFFF, 0.45f));
        Gfx.textCentered(ctx, "S", cx, my0 + ms - 9, Theme.alpha(0xFFFFFFFF, 0.30f));
        Gfx.text(ctx, "W", mx0 + 3, cy - 4, Theme.alpha(0xFFFFFFFF, 0.30f));
        Gfx.textRight(ctx, "E", mx0 + ms - 2, cy - 4, Theme.alpha(0xFFFFFFFF, 0.30f));

        if (mc.player == null) return;

        int cell = cell(), r = range.intValue();
        double px = mc.player.getX(), pz = mc.player.getZ();
        int pcx = (int) Math.floor(px / 16.0), pcz = (int) Math.floor(pz / 16.0);
        double pxPerBlock = cell / 16.0;

        String footerText = "Enable Base Finder";
        int footerCol = Theme.alpha(0xFFB8C7D9, 0.55f);

        if (running) {
            // Smooth rotating radar sweep line
            if (showSweep.get()) {
                double ang = (System.nanoTime() / 1_200_000_000.0) % (Math.PI * 2.0);
                double sx = cx + Math.cos(ang) * (half - 4);
                double sy = cy + Math.sin(ang) * (half - 4);
                Gfx.smoothLine(ctx, cx, cy, sx, sy, Theme.alpha(Theme.ELECTRIC, 0.28f), 1.5f);
            }

            // Chunk heat-score cells (only draw interesting chunks so it stays clean)
            int bestChunkScore = 0;
            double bestChunkX = 0, bestChunkZ = 0;
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    ChunkResult cr = BaseFinder.result(pcx + dx, pcz + dz);
                    if (cr == null) continue;
                    int col = tier(cr);
                    if (col == 0) continue;

                    int bx = mx0 + (dx + r) * cell;
                    int by = my0 + (dz + r) * cell;
                    Gfx.roundRect(ctx, bx, by, cell, cell, Math.min(2, cell / 3), col);

                    if (cr.score > bestChunkScore) {
                        bestChunkScore = (int) Math.round(cr.score);
                        bestChunkX = (pcx + dx) * 16.0 + 8.0;
                        bestChunkZ = (pcz + dz) * 16.0 + 8.0;
                    }
                }
            }

            // Tunnel lines
            if (showTunnels.get()) {
                for (TunnelTracker.Seg s : BaseFinder.tunnelSegs()) {
                    if (s.axis() == 2) continue;
                    int a = (int) Math.round(half + ((s.axis() == 0 ? s.a() : s.fixedB()) - px) * pxPerBlock);
                    int b = (int) Math.round(half + ((s.axis() == 0 ? s.b() : s.fixedB()) - px) * pxPerBlock);
                    int c = (int) Math.round(half + ((s.axis() == 0 ? s.fixedB() : s.a()) - pz) * pxPerBlock);
                    int d = (int) Math.round(half + ((s.axis() == 0 ? s.fixedB() : s.b()) - pz) * pxPerBlock);
                    int x1 = Math.max(2, Math.min(a, b)), x2 = Math.min(ms - 3, Math.max(a, b));
                    int y1 = Math.max(2, Math.min(c, d)), y2 = Math.min(ms - 3, Math.max(c, d));
                    if (x2 < x1 || y2 < y1) continue;
                    Gfx.rect(ctx, mx0 + x1, my0 + y1, x2 - x1 + 1, y2 - y1 + 1, Theme.alpha(Theme.SILVER, 0.70f));
                }
            }

            // Base findings (blips + closest target pointer)
            List<Finding> findings = BaseFinder.findings(px, pz);
            Finding nearest = null;
            double nearestDist = Double.MAX_VALUE;

            for (Finding f : findings) {
                double ddx = f.cx - px;
                double ddz = f.cz - pz;
                double dist = Math.hypot(ddx, ddz);
                if (dist < nearestDist) {
                    nearestDist = dist;
                    nearest = f;
                }

                int fx = (int) Math.round(half + ddx * pxPerBlock);
                int fy = (int) Math.round(half + ddz * pxPerBlock);
                if (fx < 3 || fy < 3 || fx > ms - 4 || fy > ms - 4) continue;

                int col = f.saved ? 0xFFFFEE55 : 0xFFFFFFFF;
                Gfx.roundRect(ctx, mx0 + fx - 3, my0 + fy - 3, 6, 6, 3, Theme.alpha(col, 0.25f));
                Gfx.roundRect(ctx, mx0 + fx - 1, my0 + fy - 1, 3, 3, 1, col);
            }

            // Actionable footer readout + pointer line to nearest hit
            if (nearest != null) {
                double ddx = nearest.cx - px, ddz = nearest.cz - pz;
                String dir = BaseFinder.compass(ddx, ddz);
                footerText = "Nearest: " + dir + " " + BaseFinder.fmtDist(nearestDist);
                footerCol = 0xFFFFEE55;

                int tx = mx0 + Math.max(4, Math.min(ms - 5, (int) Math.round(half + ddx * pxPerBlock)));
                int ty = my0 + Math.max(4, Math.min(ms - 5, (int) Math.round(half + ddz * pxPerBlock)));
                Gfx.smoothLine(ctx, cx, cy, tx, ty, Theme.alpha(0xFFFFEE55, 0.45f), 1.0f);
            } else if (bestChunkScore >= 14) {
                double ddx = bestChunkX - px, ddz = bestChunkZ - pz;
                String dir = BaseFinder.compass(ddx, ddz);
                footerText = "Hotspot: " + dir + " " + BaseFinder.fmtDist(Math.hypot(ddx, ddz)) + " (" + bestChunkScore + ")";
                footerCol = Theme.ELECTRIC;
            } else {
                footerText = "Scanning area...";
                footerCol = Theme.alpha(0xFFB8C7D9, 0.70f);
            }
        }

        // Player arrow / dot + facing indicator
        double yaw = Math.toRadians(mc.player.getYaw());
        double lookX = -Math.sin(yaw);
        double lookZ = Math.cos(yaw);
        Gfx.smoothLine(ctx, cx, cy, cx + lookX * 7, cy + lookZ * 7, Theme.ELECTRIC, 1.5f);
        Gfx.roundRect(ctx, cx - 2, cy - 2, 4, 4, 2, Theme.WHITE);

        // Footer bar showing exactly where to go
        Gfx.textCentered(ctx, footerText, x + cardW / 2, my0 + ms + 6, footerCol);
    }
}
