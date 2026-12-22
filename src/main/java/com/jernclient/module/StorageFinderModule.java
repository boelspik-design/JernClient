package com.jernclient.module;

import com.jernclient.basefinder.BaseFinder;
import com.jernclient.basefinder.StorageScanner;
import com.jernclient.core.Category;
import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import com.jernclient.hud.HudModule;
import com.jernclient.render.EspStyle;
import com.jernclient.render.Gate;
import com.jernclient.render.HudOverlay;
import com.jernclient.render.Overlay3D;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.ColorSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Advanced Storage ESP with per-type toggles, custom colors, per-type tracers, glow halo, reveal animation, and caching. */
public final class StorageFinderModule extends HudModule implements HudOverlay {
    // General & performance settings
    private final BoolSetting showHud = add(new BoolSetting("Show in HUD", true));
    private final NumberSetting radius = add(new NumberSetting("Radius (chunks)", 6, 1, 12, 1));
    private final NumberSetting maxDistance = add(new NumberSetting("Render distance", 256, 16, 256, 8));
    private final NumberSetting maxEntries = add(new NumberSetting("HUD entries", 5, 0, 10, 1));

    // ESP Style settings
    private final BoolSetting boxFill = add(new BoolSetting("Box ESP fill", true));
    private final BoolSetting showLabels = add(new BoolSetting("Show type labels", true));
    private final NumberSetting labelDist = add(new NumberSetting("Label distance", 32, 8, 96, 4));
    private final BoolSetting byType = add(new BoolSetting("Color by type", true));
    private final BoolSetting distFade = add(new BoolSetting("Distance fade", true));
    private final BoolSetting pulseNearest = add(new BoolSetting("Pulse nearest", true));

    // Anubis-style visual settings
    private final BoolSetting glow = add(new BoolSetting("Glow halo", true));
    private final BoolSetting revealAnim = add(new BoolSetting("Reveal animation", true));
    private final NumberSetting fillAlpha = add(new NumberSetting("Fill alpha", 0.25, 0.0, 1.0, 0.05));
    private final NumberSetting boxSize = add(new NumberSetting("Box size", 1.0, 0.1, 1.5, 0.1));

    // Individual storage type toggles, colors (from Anubis StorageEspModule), and per-type tracers
    private final TypeCfg chests   = new TypeCfg("Chests",              true,  0x9C5B00); // Chest
    private final TypeCfg barrels  = new TypeCfg("Trapped / Barrels",   true,  0x644AB2); // Barrel
    private final TypeCfg ender    = new TypeCfg("Ender Chests",        true,  0x7501FF); // Ender Chest
    private final TypeCfg shulkers = new TypeCfg("Shulker Boxes",       true,  0x86009E); // Shulker Box
    private final TypeCfg utility  = new TypeCfg("Furnaces / Hoppers",  false, 0x646464); // Furnace / Hopper
    private final TypeCfg other    = new TypeCfg("Other storage",       true,  0x8A7E66); // Spawner / Other

    private final EspStyle style = new EspStyle(this, Theme.ELECTRIC & 0xFFFFFF);

    private static final double REVEAL_NANOS = 380_000_000.0;
    private final Map<Long, Long> firstSeen = new HashMap<>();

    private final class TypeCfg {
        final BoolSetting enabled;
        final ColorSetting color;
        final BoolSetting tracers;

        TypeCfg(String label, boolean defaultOn, int defaultRgb) {
            this.enabled = add(new BoolSetting(label, defaultOn));
            this.color = add(new ColorSetting(label + " Color", 0xFF000000 | defaultRgb));
            this.tracers = add(new BoolSetting(label + " Tracers", true));
        }
    }

    private record CachedSpot(StorageScanner.Spot spot, double dist, String shortLabel, String dir, String coords, int rgb, boolean tracerOn) {}
    private record HudCount(String label, int count, int rgb) {}

    private volatile List<CachedSpot> renderCache = List.of();
    private volatile List<HudCount> countCache = List.of();
    private volatile List<CachedSpot> hudEntryCache = List.of();
    private volatile int cachedHudW = 110;
    private volatile int cachedHudH = 24;
    private volatile boolean gateOk = false;

    private int tickCounter;
    private double lastSortX = Double.NaN, lastSortY = Double.NaN, lastSortZ = Double.NaN;

    public StorageFinderModule() {
        super("Storage ESP", "Highlights storage blocks with per-type colors, tracers, and labels.",
                Category.BASE_FINDING, false, "Top Right", 4, 180);
    }

    private TypeCfg cfgFor(StorageScanner.Kind k) {
        return switch (k.ordinal()) {
            case 0 -> chests;
            case 1 -> barrels;
            case 2 -> ender;
            case 3 -> shulkers;
            case 4 -> utility;
            default -> other;
        };
    }

    private boolean isKindEnabled(StorageScanner.Kind k) {
        return cfgFor(k).enabled.get();
    }

    private int colorFor(StorageScanner.Kind kind) {
        return cfgFor(kind).color.rgb() & 0xFFFFFF;
    }

    private static double sq(double v) { return v * v; }

    @Override
    public void onTick(MinecraftClient mc) {
        gateOk = Gate.ok(mc);
        if (!gateOk || mc.player == null) {
            renderCache = List.of();
            countCache = List.of();
            hudEntryCache = List.of();
            return;
        }

        boolean scanned = false;
        if (tickCounter++ % 10 == 0) {
            StorageScanner.update(mc, radius.intValue());
            scanned = true;
        }

        double px = mc.player.getX(), py = mc.player.getY(), pz = mc.player.getZ();
        double movedSq = Double.isNaN(lastSortX) ? 999.0 : sq(px - lastSortX) + sq(py - lastSortY) + sq(pz - lastSortZ);
        if (scanned || movedSq > 2.25) {
            lastSortX = px;
            lastSortY = py;
            lastSortZ = pz;
            rebuildCaches(px, py, pz);
        }
    }

    private void rebuildCaches(double px, double py, double pz) {
        List<StorageScanner.Spot> raw = StorageScanner.spots();
        double maxD = maxDistance.get();
        double maxDSq = maxD * maxD;

        List<StorageScanner.Spot> filtered = new ArrayList<>();
        for (StorageScanner.Spot s : raw) {
            if (!isKindEnabled(s.kind())) continue;
            if (sq(s.x() + 0.5 - px) + sq(s.y() + 0.5 - py) + sq(s.z() + 0.5 - pz) <= maxDSq) {
                filtered.add(s);
            }
        }

        filtered.sort(Comparator.comparingDouble(s -> sq(s.x() + 0.5 - px) + sq(s.y() + 0.5 - py) + sq(s.z() + 0.5 - pz)));

        int maxRender = Math.max(1
