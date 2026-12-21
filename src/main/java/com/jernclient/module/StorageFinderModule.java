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
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** High-FPS Storage ESP: cached nearest-first sorting, distance-faded outlines/tracers, and a clean HUD card. */
public final class StorageFinderModule extends HudModule implements HudOverlay {
    private static final int[] KIND_COLORS = {
            0xFFC24D, // Chest
            0xD9954A, // Trapped / Barrel
            0xB27CFF, // Ender Chest
            0xFF6AC1, // Shulker
            0xFF7A59, // Furnace / Hopper
            0x9AA7B8  // Other
    };

    private final BoolSetting showHud = add(new BoolSetting("Show in HUD", true));
    private final NumberSetting radius = add(new NumberSetting("Radius (chunks)", 6, 1, 12, 1));
    private final NumberSetting maxEntries = add(new NumberSetting("HUD entries", 5, 0, 10, 1));
    private final BoolSetting byType = add(new BoolSetting("Color by type", true));
    private final BoolSetting distFade = add(new BoolSetting("Distance fade", true));
    private final BoolSetting pulseNearest = add(new BoolSetting("Pulse nearest", true));
    private final EspStyle style = new EspStyle(this, Theme.ELECTRIC & 0xFFFFFF);

    // Cached state so renderOverlay() and drawHud() NEVER copy or sort lists every frame
    private record CachedSpot(StorageScanner.Spot spot, double distSq, double dist, String shortLabel, String dir, String coords, int rgb) {}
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
        super("Storage ESP", "Outlines and tracers for chests, barrels, shulkers and other storage in loaded chunks.",
              Category.BASE_FINDING, false, "Top Right", 4, 180);
    }

    @Override
    public void onTick(MinecraftClient mc) {
        gateOk = Gate.ok(mc);
        if (!gateOk || mc.player == null) {
            renderCache = List.of();
            countCache = List.of();
            hudEntryCache = List.of();
            return;
        }

        // 1. Scan chunks only every 10 ticks (0.5s)
        boolean scanned = false;
        if (tickCounter++ % 10 == 0) {
            StorageScanner.update(mc, radius.intValue());
            scanned = true;
        }

        // 2. Re-sort & rebuild HUD cache only when we scanned OR moved > 1.5 blocks
        double px = mc.player.getX(), py = mc.player.getY(), pz = mc.player.getZ();
        double movedSq = Double.isNaN(lastSortX) ? 999.0 : sq(px - lastSortX) + sq(py - lastSortY) + sq(pz - lastSortZ);
        if (scanned || movedSq > 2.25) {
            lastSortX = px;
            lastSortY = py;
            lastSortZ = pz;
            rebuildCaches(mc, px, py, pz);
        }
    }

    private void rebuildCaches(MinecraftClient mc, double px, double py, double pz) {
        List<StorageScanner.Spot> raw = StorageScanner.spots();
        int maxRender = Math.max(1, style.maxTargets.intValue());
        int maxHud = Math.max(0, maxEntries.intValue());
        int needed = Math.max(maxRender, maxHud);

        // Sort once per rebuild instead of 4x per frame
        List<StorageScanner.Spot> sorted = new ArrayList<>(raw);
        sorted.sort(Comparator.comparingDouble(s -> sq(s.x() + 0.5 - px) + sq(s.y() + 0.5 - py) + sq(s.z() + 0.5 - pz)));

        int limit = Math.min(needed, sorted.size());
        List<CachedSpot> nextRender = new ArrayList<>(Math.min(maxRender, limit));
        List<CachedSpot> nextHud = new ArrayList<>(Math.min(maxHud, limit));

        for (int i = 0; i < limit; i++) {
            StorageScanner.Spot s = sorted.get(i);
            double dx = s.x() + 0.5 - px;
            double dy = s.y() + 0.5 - py;
            double dz = s.z() + 0.5 - pz;
            double dSq = dx * dx + dy * dy + dz * dz;
            double d = Math.sqrt(dSq);
            int rgb = byType.get() ? colorFor(s.kind()) : style.color.rgb();
            String shortLabel = s.kind().label.split(" ")[0];
            String dir = BaseFinder.compass(dx, dz) + " " + BaseFinder.fmtDist(Math.sqrt(dx * dx + dz * dz));
            String coords = s.x() + ", " + s.y() + ", " + s.z();
            CachedSpot cs = new CachedSpot(s, dSq, d, shortLabel, dir, coords, rgb);
            if (i < maxRender) nextRender.add(cs);
            if (i < maxHud) nextHud.add(cs);
        }

        // Precompute counts per type
        List<HudCount> nextCounts = new ArrayList<>();
        for (StorageScanner.Kind k : StorageScanner.Kind.values()) {
            int c = StorageScanner.count(k);
            if (c > 0) {
                int rgb = byType.get() ? colorFor(k) : style.color.rgb();
                nextCounts.add(new HudCount(k.label, c, rgb));
            }
        }

        // Precompute HUD dimensions once so hudWidth/hudHeight are O(1)
        int w = Gfx.width("STORAGE ESP") + 28;
        int rows = 0;
        if (nextCounts.isEmpty()) {
            w = Math.max(w, Gfx.width("No storage nearby") + 16);
            rows = 1;
        } else {
            for (HudCount hc : nextCounts) {
                int rowW = 10 + Gfx.width(hc.label) + 14 + Gfx.width(String.valueOf(hc.count)) + 14;
                w = Math.max(w, rowW);
                rows++;
            }
            if (!nextHud.isEmpty()) {
                for (CachedSpot cs : nextHud) {
                    String line = cs.shortLabel + "  " + cs.dir + "  " + cs.coords;
                    w = Math.max(w, 10 + Gfx.width(line) + 14);
                    rows++;
                }
            }
        }
        int h = 19 + rows * 11 + (nextHud.isEmpty() || nextCounts.isEmpty() ? 4 : 10);

        renderCache = nextRender;
        countCache = nextCounts;
        hudEntryCache = nextHud;
        cachedHudW = w;
        cachedHudH = h;
    }

    private static int colorFor(StorageScanner.Kind kind) {
        int ord = kind.ordinal();
        return ord >= 0 && ord < KIND_COLORS.length ? KIND_COLORS[ord] : (Theme.ELECTRIC & 0xFFFFFF);
    }

    private static double sq(double v) { return v * v; }

    @Override
    public void renderOverlay(DrawContext ctx, MinecraftClient mc, float tickDelta) {
        if (!gateOk || (!style.outline.get() && !style.tracer.get())) return;
        List<CachedSpot> list = renderCache;
        if (list.isEmpty()) return;

        Overlay3D o = Overlay3D.begin(ctx, mc, tickDelta);
        if (o == null) return;

        boolean drawBox = style.outline.get();
        boolean drawTracer = style.tracer.get();
        String origin = style.origin.get();
        int lineW = style.width.intValue();
        double maxDist = radius.intValue() * 16.0;
        boolean fade = distFade.get();
        boolean pulse = pulseNearest.get();
        float pulseWave = pulse ? (float) (0.78 + 0.22 * Math.sin(System.nanoTime() / 220_000_000.0)) : 1.0f;

        for (int i = 0; i < list.size(); i++) {
            CachedSpot cs = list.get(i);
            StorageScanner.Spot s = cs.spot;

            // Smooth distance alpha fade (closest stays 100%, far edge fades softly to 28%)
            float alpha = 1.0f;
            if (fade && maxDist > 1.0) {
                float t = (float) Math.min(1.0, cs.dist / maxDist);
                alpha = 1.0f - (t * 0.72f);
            }
            if (i == 0 && pulse) alpha = Math.min(1.0f, alpha * pulseWave);

            int boxCol = Theme.alpha(0xFF000000 | cs.rgb, alpha);
            int tracerCol = Theme.alpha(0xFF000000 | cs.rgb, alpha * 0.68f);

            if (drawBox) {
                o.blockBox(s.x(), s.y(), s.z(), boxCol, lineW);
            }
            if (drawTracer) {
                o.tracer(origin, s.x() + 0.5, s.y() + 0.5, s.z() + 0.5, tracerCol, lineW);
            }
        }
    }

    @Override
    protected int hudWidth(MinecraftClient mc) {
        if (!showHud.get()) return 0;
        if (!gateOk) return Gfx.width(Gate.MESSAGE) + 16;
        return cachedHudW;
    }

    @Override
    protected int hudHeight(MinecraftClient mc) {
        if (!showHud.get()) return 0;
        if (!gateOk) return 32;
        return cachedHudH;
    }

    @Override
    protected void drawHud(DrawContext ctx, MinecraftClient mc, int x, int y) {
        int w = hudWidth(mc);
        int h = hudHeight(mc);
        if (w <= 0 || h <= 0) return;

        // Clean borderless rounded card matching the polished JernClient style
        Gfx.roundRect(ctx, x, y, w, h, 6, Theme.alpha(Theme.BG_SECOND, 0.86f));
        Gfx.border(ctx, x, y, w, h, Theme.alpha(Theme.BORDER, 0.75f));
        Gfx.rect(ctx, x + 6, y, w - 12, 1, Theme.alpha(Theme.ELECTRIC, 0.8f));

        // Header with total count badge on the right
        Gfx.text(ctx, "STORAGE ESP", x + 8, y + 6, Theme.ELECTRIC);
        List<HudCount> counts = countCache;
        int total = 0;
        for (HudCount hc : counts) total += hc.count;
        if (gateOk && total > 0) {
            Gfx.textRight(ctx, String.valueOf(total), x + w - 8, y + 6, Theme.alpha(0xFFB8C7D9, 0.85f));
        }

        int ly = y + 19;
        if (!gateOk) {
            Gfx.text(ctx, Gate.MESSAGE, x + 8, ly, Theme.alpha(0xFFB8C7D9, 0.85f));
            return;
        }

        if (counts.isEmpty()) {
            Gfx.text(ctx, "No storage nearby", x + 8, ly, Theme.alpha(0xFFB8C7D9, 0.65f));
            return;
        }

        // Color-coded type counts
        for (HudCount hc : counts) {
            int dotCol = 0xFF000000 | hc.rgb;
            Gfx.roundRect(ctx, x + 8, ly + 2, 4, 4, 2, dotCol);
            Gfx.text(ctx, hc.label, x + 16, ly, Theme.WHITE);
            Gfx.textRight(ctx, String.valueOf(hc.count), x + w - 8, ly, dotCol);
            ly += 11;
        }

        // Nearest entries with subtle divider
        List<CachedSpot> entries = hudEntryCache;
        if (!entries.isEmpty()) {
            Gfx.rect(ctx, x + 8, ly + 2, w - 16, 1, Theme.alpha(Theme.BORDER, 0.65f));
            ly += 7;
            for (CachedSpot cs : entries) {
                int dotCol = 0xFF000000 | cs.rgb;
                Gfx.roundRect(ctx, x + 8, ly + 2, 3, 3, 1, dotCol);
                Gfx.text(ctx, cs.shortLabel + "  " + cs.dir, x + 14, ly, Theme.alpha(0xFFFFFFFF, 0.92f));
                Gfx.textRight(ctx, cs.coords, x + w - 8, ly, Theme.alpha(0xFFB8C7D9, 0.65f));
                ly += 11;
            }
        }
    }
}
