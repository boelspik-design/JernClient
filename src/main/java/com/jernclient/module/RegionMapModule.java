package com.jernclient.module;

import com.jernclient.basefinder.BaseFinder;
import com.jernclient.basefinder.Finding;
import com.jernclient.core.Category;
import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import com.jernclient.hud.HudModule;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

import java.util.List;
import java.util.Locale;

/** Overview of 512x512-block regions: how much of each you have scanned, and where bases are. */
public final class RegionMapModule extends HudModule {
    private final NumberSetting size = add(new NumberSetting("Size", 105, 63, 189, 7));
    private final NumberSetting range = add(new NumberSetting("Range (regions)", 3, 1, 6, 1));

    public RegionMapModule() {
        super("Region Map", "Map of 512x512 regions showing scan coverage and base locations. Needs Base Finder.",
              Category.BASE_FINDING, false, "Bottom Left", 4, 200);
    }

    private int cell() { return Math.max(4, size.intValue() / (range.intValue() * 2 + 1)); }
    private int mapSize() { return cell() * (range.intValue() * 2 + 1); }

    @Override protected int hudWidth(MinecraftClient mc) { return mapSize() + 6; }
    @Override protected int hudHeight(MinecraftClient mc) { return mapSize() + 27; }

    @Override protected void drawHud(DrawContext ctx, MinecraftClient mc, int x, int y) {
        int w = hudWidth(mc);
        Gfx.hudBox(ctx, x, y, w, hudHeight(mc));
        Gfx.text(ctx, "REGION MAP", x + 4, y + 4, Theme.ELECTRIC);
        if (mc.player == null) return;

        double px = mc.player.getX(), pz = mc.player.getZ();
        int prx = Math.floorDiv((int) Math.floor(px), 512), prz = Math.floorDiv((int) Math.floor(pz), 512);
        int r = range.intValue(), cell = cell(), ms = mapSize();
        int mx0 = x + 3, my0 = y + 15;

        boolean running = BaseFinder.running();
        int here = running ? BaseFinder.regionChunks(prx, prz) : 0;
        Gfx.textRight(ctx, String.format(Locale.ROOT, "r.%d.%d  %d%%", prx, prz, Math.round(here / 10.24f)),
                x + w - 4, y + 4, Theme.MUTED);

        Gfx.rect(ctx, mx0, my0, ms, ms, Theme.alpha(Theme.BG_MAIN, 0.9f));
        List<Finding> findings = running ? BaseFinder.findings(px, pz) : List.of();

        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                int rx = prx + dx, rz = prz + dz;
                int cx0 = mx0 + (dx + r) * cell, cy0 = my0 + (dz + r) * cell;
                float cov = running ? Math.min(1f, BaseFinder.regionChunks(rx, rz) / 1024f) : 0f;
                int col = cov <= 0f ? Theme.alpha(Theme.PANEL, 0.6f)
                        : cov >= 0.9f ? Theme.BRIGHT
                        : Theme.lerp(Theme.ELEVATED, Theme.PRIMARY, Math.max(0.15f, cov));
                Gfx.rect(ctx, cx0 + 1, cy0 + 1, cell - 1, cell - 1, col);

                int count = 0;
                for (Finding f : findings) {
                    if (Math.floorDiv(f.cx, 512) == rx && Math.floorDiv(f.cz, 512) == rz) count++;
                }
                for (int i = 0; i < Math.min(count, 3); i++) {
                    Gfx.rect(ctx, cx0 + 3 + i * 3, cy0 + 3, 2, 2, Theme.WHITE);
                }
                if (dx == 0 && dz == 0) Gfx.border(ctx, cx0, cy0, cell + 1, cell + 1, Theme.ELECTRIC);
            }
        }

        // you, at your position inside the middle region
        double fx = (px - prx * 512.0) / 512.0, fz = (pz - prz * 512.0) / 512.0;
        int ppx = mx0 + r * cell + (int) Math.round(fx * cell);
        int ppy = my0 + r * cell + (int) Math.round(fz * cell);
        Gfx.rect(ctx, ppx - 1, ppy - 1, 3, 3, Theme.WHITE);
        Gfx.border(ctx, mx0, my0, ms, ms, Theme.BORDER);

        String foot = running ? "scanned area, white = bases" : "Enable Base Finder";
        Gfx.text(ctx, foot, x + 4, my0 + ms + 4, Theme.MUTED);
    }
}
