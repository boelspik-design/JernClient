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

public final class BaseRadarModule extends HudModule {
    private final NumberSetting size = add(new NumberSetting("Size", 110, 64, 200, 2));
    private final NumberSetting range = add(new NumberSetting("Range (chunks)", 14, 4, 32, 1));
    private final BoolSetting showTunnels = add(new BoolSetting("Show tunnels", true));

    public BaseRadarModule() {
        super("Base Radar", "Minimap of scanned chunks coloured by base score, with bases and tunnels marked.",
              Category.BASE_FINDING, false, "Bottom Left", 4, 60);
    }

    private int cell() { return Math.max(1, size.intValue() / (range.intValue() * 2 + 1)); }
    private int mapSize() { return cell() * (range.intValue() * 2 + 1); }

    @Override protected int hudWidth(MinecraftClient mc) { return mapSize() + 6; }
    @Override protected int hudHeight(MinecraftClient mc) { return mapSize() + 17; }

    /** Blue scale from the client palette: quiet to loud. */
    private static int tier(ChunkResult r) {
        float s = r.score;
        int c;
        if (s >= 60) c = Theme.WHITE;
        else if (s >= 30) c = Theme.ELECTRIC;
        else if (s >= 14) c = Theme.BRIGHT;
        else if (s >= 6) c = Theme.PRIMARY;
        else if (s >= 2) c = Theme.alpha(Theme.PRIMARY, 0.45f);
        else c = Theme.PANEL;
        return r.discount > 0.5f ? Theme.lerp(c, Theme.MUTED, 0.6f) : c;
    }

    @Override protected void drawHud(DrawContext ctx, MinecraftClient mc, int x, int y) {
        Gfx.hudBox(ctx, x, y, hudWidth(mc), hudHeight(mc));
        Gfx.text(ctx, "BASE RADAR", x + 4, y + 4, Theme.ELECTRIC);
        String info = BaseFinder.running() ? BaseFinder.scannedChunks() + " ch" : "off";
        Gfx.textRight(ctx, info, x + hudWidth(mc) - 4, y + 4, Theme.MUTED);
        if (mc.player == null) return;

        int cell = cell(), r = range.intValue(), ms = mapSize();
        int mx0 = x + 3, my0 = y + 15;
        Gfx.rect(ctx, mx0, my0, ms, ms, Theme.alpha(Theme.BG_MAIN, 0.9f));

        double px = mc.player.getX(), pz = mc.player.getZ();
        int pcx = (int) Math.floor(px / 16.0), pcz = (int) Math.floor(pz / 16.0);

        if (BaseFinder.running()) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    ChunkResult cr = BaseFinder.result(pcx + dx, pcz + dz);
                    if (cr == null) continue;
                    Gfx.rect(ctx, mx0 + (dx + r) * cell, my0 + (dz + r) * cell, cell, cell, tier(cr));
                }
            }
            double half = ms / 2.0;
            double pxPerBlock = cell / 16.0;

            if (showTunnels.get()) {
                for (TunnelTracker.Seg s : BaseFinder.tunnelSegs()) {
                    if (s.axis() == 2) continue;
                    int a = (int) Math.round(half + ((s.axis() == 0 ? s.a() : s.fixedB()) - px) * pxPerBlock);
                    int b = (int) Math.round(half + ((s.axis() == 0 ? s.b() : s.fixedB()) - px) * pxPerBlock);
                    int c = (int) Math.round(half + ((s.axis() == 0 ? s.fixedB() : s.a()) - pz) * pxPerBlock);
                    int d = (int) Math.round(half + ((s.axis() == 0 ? s.fixedB() : s.b()) - pz) * pxPerBlock);
                    int x1 = Math.max(0, Math.min(a, b)), x2 = Math.min(ms - 1, Math.max(a, b));
                    int y1 = Math.max(0, Math.min(c, d)), y2 = Math.min(ms - 1, Math.max(c, d));
                    if (x2 < x1 || y2 < y1) continue;
                    Gfx.rect(ctx, mx0 + x1, my0 + y1, x2 - x1 + 1, y2 - y1 + 1, Theme.alpha(Theme.SILVER, 0.8f));
                }
            }
            for (Finding f : BaseFinder.findings(px, pz)) {
                int fx = (int) Math.round(half + (f.cx - px) * pxPerBlock);
                int fy = (int) Math.round(half + (f.cz - pz) * pxPerBlock);
                if (fx < 2 || fy < 2 || fx > ms - 3 || fy > ms - 3) continue;
                int col = f.saved ? Theme.SILVER : Theme.WHITE;
                Gfx.rect(ctx, mx0 + fx - 2, my0 + fy, 5, 1, col);
                Gfx.rect(ctx, mx0 + fx, my0 + fy - 2, 1, 5, col);
            }
        }

        // player and facing
        int cx = mx0 + ms / 2, cy = my0 + ms / 2;
        Gfx.rect(ctx, cx - 1, cy - 1, 3, 3, Theme.WHITE);
        double yaw = Math.toRadians(mc.player.getYaw());
        int fx = (int) Math.round(-Math.sin(yaw) * 4), fz = (int) Math.round(Math.cos(yaw) * 4);
        Gfx.rect(ctx, cx + fx, cy + fz, 1, 1, Theme.ELECTRIC);
        Gfx.border(ctx, mx0, my0, ms, ms, Theme.BORDER);
    }
}
