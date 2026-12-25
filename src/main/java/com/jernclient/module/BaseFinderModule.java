package com.jernclient.module;

import com.jernclient.basefinder.BaseFinder;
import com.jernclient.basefinder.Finding;
import com.jernclient.core.Category;
import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import com.jernclient.hud.HudModule;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.ModeSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

import java.util.List;

/** Advanced Base Finder controller with scan presets, granular filters, alert cooldown, and live HUD card. */
public final class BaseFinderModule extends HudModule {
    // Core & performance
    private final ModeSetting preset = add(new ModeSetting("Preset", "Balanced", "Balanced", "Deep Scan", "Low-Lag"));
    private final NumberSetting budget = add(new NumberSetting("Scan budget (ms)", 2.0, 0.5, 10.0, 0.5));
    private final NumberSetting minScore = add(new NumberSetting("Min base score", 15, 4, 120, 1));
    private final NumberSetting minY = add(new NumberSetting("Min Y", -64, -64, 64, 4));
    private final NumberSetting maxY = add(new NumberSetting("Max Y", 120, 0, 320, 8));

    // Detection filters
    private final BoolSetting natural = add(new BoolSetting("Ignore natural", true));
    private final BoolSetting storage = add(new BoolSetting("Detect storage", true));
    private final BoolSetting redstone = add(new BoolSetting("Detect redstone", true));
    private final BoolSetting tunnels = add(new BoolSetting("Detect tunnels", true));
    private final NumberSetting tunnelLen = add(new NumberSetting("Tunnel min length", 20, 8, 80, 2));
    private final BoolSetting entities = add(new BoolSetting("Detect entities", true));

    // Alerts, saving & HUD
    private final BoolSetting alerts = add(new BoolSetting("Alerts", true));
    private final BoolSetting chat = add(new BoolSetting("Chat alerts", true));
    private final NumberSetting alertCooldown = add(new NumberSetting("Alert cooldown (s)", 8, 1, 60, 1));
    private final BoolSetting save = add(new BoolSetting("Save found bases", true));
    private final ModeSetting sort = add(new ModeSetting("Sort", "Score", "Score", "Distance"));
    private final BoolSetting showHud = add(new BoolSetting("Show in HUD", true));

    public BaseFinderModule() {
        super("Base Finder",
              "Advanced chunk analyzer for player bases with presets, Y-bounds, alert cooldowns, and live HUD.",
              Category.BASE_FINDING, false, "Top Left", 8, 100);
    }

    // --- Backwards-compatible getters for BaseFinder engine ---
    public double budgetMs() {
        if (preset.is("Deep Scan")) return Math.max(budget.get(), 4.5);
        if (preset.is("Low-Lag")) return Math.min(budget.get(), 1.0);
        return budget.get();
    }

    public float minScore() {
        if (preset.is("Deep Scan")) return Math.max(4f, minScore.floatValue() - 4f);
        if (preset.is("Low-Lag")) return minScore.floatValue() + 5f;
        return minScore.floatValue();
    }

    public boolean naturalFilter() { return natural.get(); }
    public boolean tunnels() { return tunnels.get(); }
    public int tunnelMinLength() { return tunnelLen.intValue(); }
    public boolean entities() { return entities.get(); }
    public boolean alerts() { return alerts.get(); }
    public boolean chatAlerts() { return chat.get(); }
    public boolean saveBases() { return save.get(); }
    public boolean sortByDistance() { return sort.is("Distance"); }

    // --- New advanced getters (ready to wire into BaseFinder.java) ---
    public int minY() { return minY.intValue(); }
    public int maxY() { return Math.max(minY() + 8, maxY.intValue()); }
    public boolean detectStorage() { return storage.get(); }
    public boolean detectRedstone() { return redstone.get(); }
    public long alertCooldownMs() { return alertCooldown.intValue() * 1000L; }
    public String activePreset() { return preset.get(); }

    @Override protected void onEnable() { BaseFinder.onModuleEnabled(); }
    @Override protected void onDisable() { BaseFinder.onModuleDisabled(); }

    // --- Bubbly live HUD card ---
    @Override protected int hudWidth(MinecraftClient mc) { return showHud.get() ? 156 : 0; }
    @Override protected int hudHeight(MinecraftClient mc) { return showHud.get() ? 66 : 0; }

    @Override
    protected void drawHud(DrawContext ctx, MinecraftClient mc, int x, int y) {
        if (!showHud.get()) return;
        int w = hudWidth(mc);
        int h = hudHeight(mc);

        Gfx.bubbleCard(ctx, x, y, w, h, 10, Theme.alpha(Theme.BG_SECOND, 0.86f), Theme.ELECTRIC);
        Gfx.text(ctx, "BASE FINDER", x + 10, y + 7, Theme.ELECTRIC);

        boolean running = BaseFinder.running();
        String badge = running ? preset.get() : "OFF";
        int badgeCol = running ? Theme.alpha(0xFFB8C7D9, 0.85f) : Theme.alpha(0xFFFF6B6B, 0.85f);
        Gfx.textRight(ctx, badge, x + w - 10, y + 7, badgeCol);

        int ly = y + 22;
        Gfx.text(ctx, "Scanned", x + 10, ly, Theme.alpha(0xFFB8C7D9, 0.80f));
        Gfx.textRight(ctx, BaseFinder.scannedChunks() + " ch", x + w - 10, ly, Theme.WHITE);
        ly += 12;

        String nearestTxt = "None";
        int nearestCol = Theme.MUTED;
        int totalFindings = 0;

        if (mc.player != null) {
            double px = mc.player.getX(), pz = mc.player.getZ();
            List<Finding> list = BaseFinder.findings(px, pz);
            totalFindings = list.size();

            Finding nearest = null;
            double bestDist = Double.MAX_VALUE;
            for (Finding f : list) {
                double d = Math.hypot(f.cx - px, f.cz - pz);
                if (d < bestDist) {
                    bestDist = d;
                    nearest = f;
                }
            }
            if (nearest != null) {
                String dir = BaseFinder.compass(nearest.cx - px, nearest.cz - pz);
                nearestTxt = dir + " " + BaseFinder.fmtDist(bestDist);
                nearestCol = 0xFFFFEE55;
            }
        }

        Gfx.text(ctx, "Findings", x + 10, ly, Theme.alpha(0xFFB8C7D9, 0.80f));
        Gfx.textRight(ctx, String.valueOf(totalFindings), x + w - 10, ly, totalFindings > 0 ? Theme.ELECTRIC : Theme.MUTED);
        ly += 12;

        Gfx.text(ctx, "Nearest", x + 10, ly, Theme.alpha(0xFFB8C7D9, 0.80f));
        Gfx.textRight(ctx, nearestTxt, x + w - 10, ly, nearestCol);
    }
}
