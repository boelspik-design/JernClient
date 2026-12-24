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

/** Low-lag Storage ESP combining Crimson's fast 2D markers/200-cap with optional Anubis 3D glow boxes. */
public final class StorageFinderModule extends HudModule implements HudOverlay {
    // Performance & general settings
    private final BoolSetting showHud = add(new BoolSetting("Show in HUD", true));
    private final BoolSetting fast2d = add(new BoolSetting("Fast 2D markers", true));
    private final NumberSetting radius = add(new NumberSetting("Radius (chunks)", 6, 1, 12, 1));
    private final NumberSetting maxDistance = add(new NumberSetting("Render distance", 256, 16, 256, 8));
    private final NumberSetting maxDrawn = add(new NumberSetting("Max drawn", 200, 20, 500, 10));
    private final NumberSetting scanTicks = add(new NumberSetting("Scan delay (ticks)", 20, 5, 60, 5));
    private final NumberSetting maxEntries = add(new NumberSetting("HUD entries", 5, 0, 10, 1));

    // Visual settings (used when Fast 2D markers is OFF or for labels/fading)
    private final BoolSetting boxFill = add(new BoolSetting("Box ESP fill", false));
    private final BoolSetting glow = add(new BoolSetting("Glow halo", false));
    private final BoolSetting revealAnim = add(new BoolSetting("Reveal animation", false));
    private final NumberSetting fillAlpha = add(new NumberSetting("Fill alpha", 0.2, 0.0, 1.0, 0.05));
    private final NumberSetting boxSize = add(new NumberSetting("Box size", 1.0, 0.1, 1.5, 0.1));
    private final BoolSetting showLabels = add(new BoolSetting("Show type labels", true));
    private final NumberSetting labelDist = add(new NumberSetting("Label distance", 24, 8, 96, 4));
    private final BoolSetting byType = add(new BoolSetting("Color by type", true));
    private final BoolSetting distFade = add(new BoolSetting("Distance fade", true));
    private final BoolSetting pulseNearest = add(new BoolSetting("Pulse nearest", false));

    // Per-type toggles, colors (Crimson/Anubis palette), and per-type tracers
    private final TypeCfg chests   = new TypeCfg("Chests",              true,  0xFFAA00);
    private final TypeCfg barrels  = new TypeCfg("Trapped / Barrels",   true,  0xAA6E3C);
    private final TypeCfg ender    = new TypeCfg("Ender Chests",        true,  0x28DCBE);
    private final TypeCfg shulkers = new TypeCfg("Shulker Boxes",       true,  0xC850FF);
    private final TypeCfg utility  = new TypeCfg("Furnaces / Hoppers",  false, 0xA0A0A0);
    private final TypeCfg other    = new TypeCfg("Other storage",       true,  0x8A7E66);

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
            this.tracers = add(new BoolSetting(label + " Tracers", false));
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
        super("Storage ESP", "Zero-lag storage ESP with fast 2D markers and optional 3D glow boxes.",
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
            firstSeen.clear();
            return;
        }

        int delay = Math.max(5, scanTicks.intValue());
        boolean scanned = false;
        if (tickCounter++ % delay == 0) {
            StorageScanner.update(mc, radius.intValue());
            scanned = true;
        }

        double px = mc.player.getX(), py = mc.player.getY(), pz = mc.player.getZ();
        double movedSq = Double.isNaN(lastSortX) ? 999.0 : sq(px - lastSortX) + sq(py - lastSortY) + sq(pz - lastSortZ);
        if (scanned || movedSq > 9.0) { // Only re-sort after moving 3+ blocks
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

        int maxRender = Math.max(1, maxDrawn.intValue());
        int maxHud = Math.max(0, maxEntries.intValue());
        int limit = Math.min(Math.max(maxRender, maxHud), filtered.size());

        List<CachedSpot> nextRender = new ArrayList<>(Math.min(maxRender, limit));
        List<CachedSpot> nextHud = new ArrayList<>(Math.min(maxHud, limit));

        for (int i = 0; i < limit; i++) {
            StorageScanner.Spot s = filtered.get(i);
            TypeCfg cfg = cfgFor(s.kind());
            double dx = s.x() + 0.5 - px;
            double dy = s.y() + 0.5 - py;
            double dz = s.z() + 0.5 - pz;
            double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
            int rgb = byType.get() ? (cfg.color.rgb() & 0xFFFFFF) : style.color.rgb();
            String shortLabel = s.kind().label.split(" ")[0];
            String dir = BaseFinder.compass(dx, dz) + " " + BaseFinder.fmtDist(Math.sqrt(dx * dx + dz * dz));
            String coords = s.x() + ", " + s.y() + ", " + s.z();
            CachedSpot cs = new CachedSpot(s, d, shortLabel, dir, coords, rgb, cfg.tracers.get());
            if (i < maxRender) nextRender.add(cs);
            if (i < maxHud) nextHud.add(cs);
        }

        List<HudCount> nextCounts = new ArrayList<>();
        for (StorageScanner.Kind k : StorageScanner.Kind.values()) {
            if (!isKindEnabled(k)) continue;
            int c = StorageScanner.count(k);
            if (c > 0) {
                nextCounts.add(new HudCount(k.label, c, byType.get() ? colorFor(k) : style.color.rgb()));
            }
        }

        int w = Gfx.width("STORAGE ESP") + 28;
        int rows = 0;
        if (nextCounts.isEmpty()) {
            w = Math.max(w, Gfx.width("No storage nearby") + 16);
            rows = 1;
        } else {
            for (HudCount hc : nextCounts) {
                w = Math.max(w, 10 + Gfx.width(hc.label) + 14 + Gfx.width(String.valueOf(hc.count)) + 14);
                rows++;
            }
            for (CachedSpot cs : nextHud) {
                w = Math.max(w, 10 + Gfx.width(cs.shortLabel + "  " + cs.dir + "  " + cs.coords) + 14);
                rows++;
            }
        }

        renderCache = nextRender;
        countCache = nextCounts;
        hudEntryCache = nextHud;
        cachedHudW = w;
        cachedHudH = 19 + rows * 11 + (nextHud.isEmpty() || nextCounts.isEmpty() ? 4 : 10);
    }

    @Override
    public void renderOverlay(DrawContext ctx, MinecraftClient mc, float tickDelta) {
        if (!gateOk) return;
        boolean doFast = fast2d.get();
        boolean doFill = boxFill.get();
        boolean doOutline = style.outline.get();
        boolean doTracer = style.tracer.get();
        boolean doLabels = showLabels.get();
        if (!doFast && !doFill && !doOutline && !doTracer && !doLabels) return;

        List<CachedSpot> list = renderCache;
        if (list.isEmpty()) return;

        Overlay3D o = Overlay3D.begin(ctx, mc, tickDelta);
        if (o == null) return;

        String origin = style.origin.get();
        int lineW = style.width.intValue();
        double lblD = labelDist.get();
        boolean fade = distFade.get();
        boolean pulse = pulseNearest.get();
        boolean doGlow = glow.get();
        boolean doReveal = revealAnim.get();
        float fAlpha = fillAlpha.get().floatValue();
        float bSize = boxSize.get().floatValue();
        long now = (doReveal || pulse) ? System.nanoTime() : 0L;
        float pulseWave = pulse ? (float) (0.78 + 0.22 * Math.sin(now / 220_000_000.0)) : 1.0f;

        int cap = Math.min(list.size(), maxDrawn.intValue());
        for (int i = 0; i < cap; i++) {
            CachedSpot cs = list.get(i);
            StorageScanner.Spot s = cs.spot;

            float alpha = 1.0f;
            if (fade && cs.dist > 64.0) {
                float tDist = (float) Math.min(1.0, (cs.dist - 64.0) / 192.0);
                alpha = 1.0f - 0.55f * tDist * tDist;
            }
            if (i == 0 && pulse) alpha = Math.min(1.0f, alpha * pulseWave);
            if (alpha < 0.02f) continue;

            int base = 0xFF000000 | cs.rgb;
            int outlineCol = Theme.alpha(base, alpha);

            if (doFast) {
                double[] p = o.project(s.x() + 0.5, s.y() + 0.5, s.z() + 0.5);
                if (p[2] > 0.08 && p[0] >= -8 && p[0] <= o.w + 8 && p[1] >= -8 && p[1] <= o.h + 8) {
                    int px = (int) Math.round(p[0]);
                    int py = (int) Math.round(p[1]);
                    Gfx.rect(ctx, px - 3, py - 3, 6, 1, outlineCol);
                    Gfx.rect(ctx, px - 3, py + 2, 6, 1, outlineCol);
                    Gfx.rect(ctx, px - 3, py - 2, 1, 4, outlineCol);
                    Gfx.rect(ctx, px + 2, py - 2, 1, 4, outlineCol);
                    if (doLabels && cs.dist <= lblD) {
                        o.label(cs.shortLabel + " " + (int) cs.dist + "m", s.x() + 0.5, s.y() + 0.9, s.z() + 0.5, base, alpha);
                    }
                }
                if (doTracer && cs.tracerOn) {
                    o.tracer(origin, s.x() + 0.5, s.y() + 0.5, s.z() + 0.5, Theme.alpha(base, alpha * 0.65f), lineW);
                }
                continue;
            }

            float scale = bSize;
            if (doReveal) {
                long key = (((long) s.x() & 0x3FFFFFFL) << 38) | (((long) s.z() & 0x3FFFFFFL) << 12) | ((long) s.y() & 0xFFFL);
                long born = firstSeen.computeIfAbsent(key, k -> now);
                float t = Math.min(1.0f, (float) (now - born) / (float) REVEAL_NANOS);
                float inv = 1.0f - t;
                alpha *= 1.0f - inv * inv * inv;
                if (t < 1.0f) {
                    float u = t - 1.0f;
                    float back = 1.0f + 2.70158f * u * u * u + 1.70158f * u * u;
                    scale *= 0.55f + 0.45f * back;
                }
                outlineCol = Theme.alpha(base, alpha);
            }

            int fillCol = fAlpha > 0.0f ? Theme.alpha(base, alpha * fAlpha) : 0;
            if (doFill || doOutline) {
                o.blockEsp(s.x(), s.y(), s.z(), doFill && fAlpha > 0.0f, doOutline, doGlow, scale, fillCol, outlineCol, lineW);
            }
            if (doTracer && cs.tracerOn) {
                o.tracer(origin, s.x() + 0.5, s.y() + 0.5, s.z() + 0.5, Theme.alpha(base, alpha * 0.65f), lineW);
            }
            if (doLabels && cs.dist <= lblD) {
                o.label(cs.shortLabel, s.x() + 0.5, s.y() + 1.25, s.z() + 0.5, base, alpha);
            }
        }
    }

    @Override protected int hudWidth(MinecraftClient mc) {
        if (!showHud.get()) return 0;
        return !gateOk ? Gfx.width(Gate.MESSAGE) + 16 : cachedHudW;
    }

    @Override protected int hudHeight(MinecraftClient mc) {
        if (!showHud.get()) return 0;
        return !gateOk ? 32 : cachedHudH;
    }

    @Override protected void drawHud(DrawContext ctx, MinecraftClient mc, int x, int y) {
        int w = hudWidth(mc);
        int h = hudHeight(mc);
        if (w <= 0 || h <= 0) return;

        Gfx.roundRect(ctx, x, y, w, h, 6, Theme.alpha(Theme.BG_SECOND, 0.86f));
        Gfx.border(ctx, x, y, w, h, Theme.alpha(Theme.BORDER, 0.75f));
        Gfx.rect(ctx, x + 6, y, w - 12, 1, Theme.alpha(Theme.ELECTRIC, 0.8f));

        Gfx.text(ctx, "STORAGE ESP", x + 8, y + 6, Theme.ELECTRIC);
        List<HudCount> counts = countCache;
        int total = 0;
        for (HudCount hc : counts) total += hc.count;
        if (gateOk && total > 0) Gfx.textRight(ctx, String.valueOf(total), x + w - 8, y + 6, Theme.alpha(0xFFB8C7D9, 0.85f));

        int ly = y + 19;
        if (!gateOk) { Gfx.text(ctx, Gate.MESSAGE, x + 8, ly, Theme.alpha(0xFFB8C7D9, 0.85f)); return; }
        if (counts.isEmpty()) { Gfx.text(ctx, "No storage nearby", x + 8, ly, Theme.alpha(0xFFB8C7D9, 0.65f)); return; }

        for (HudCount hc : counts) {
            int dotCol = 0xFF000000 | hc.rgb;
            Gfx.roundRect(ctx, x + 8, ly + 2, 4, 4, 2, dotCol);
            Gfx.text(ctx, hc.label, x + 16, ly, Theme.WHITE);
            Gfx.textRight(ctx, String.valueOf(hc.count), x + w - 8, ly, dotCol);
            ly += 11;
        }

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
