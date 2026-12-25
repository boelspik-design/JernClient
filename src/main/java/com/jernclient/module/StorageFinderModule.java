package com.jernclient.module;

import com.jernclient.basefinder.BaseFinder;
import com.jernclient.basefinder.StorageScanner;
import com.jernclient.core.Category;
import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import com.jernclient.hud.HudModule;
import com.jernclient.render.Gate;
import com.jernclient.render.HudOverlay;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.ColorSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.Camera;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Zero-lag Storage ESP: camera-locked projection, clean distance-faded tracers, and chunk-gated scanning. */
public final class StorageFinderModule extends HudModule implements HudOverlay {
    private static final double NEAR = 0.15;

    private final BoolSetting showHud = add(new BoolSetting("Show in HUD", true));
    private final NumberSetting radius = add(new NumberSetting("Radius (chunks)", 6, 1, 12, 1));
    private final NumberSetting maxDistance = add(new NumberSetting("Render distance", 192, 16, 256, 8));
    private final NumberSetting maxDrawn = add(new NumberSetting("Max drawn", 150, 20, 400, 10));
    private final NumberSetting maxEntries = add(new NumberSetting("HUD entries", 5, 0, 10, 1));
    private final BoolSetting tracers = add(new BoolSetting("Tracers", true));
    private final NumberSetting tracerWidth = add(new NumberSetting("Tracer width", 1, 1, 3, 1));
    private final BoolSetting showLabels = add(new BoolSetting("Show labels", false));
    private final NumberSetting labelDist = add(new NumberSetting("Label distance", 16, 8, 64, 4));
    private final NumberSetting markerSize = add(new NumberSetting("Marker size", 3, 1, 6, 1));

    private final TypeCfg chests   = new TypeCfg("Chests",              true,  0xFFAA00);
    private final TypeCfg barrels  = new TypeCfg("Trapped / Barrels",   true,  0xAA6E3C);
    private final TypeCfg ender    = new TypeCfg("Ender Chests",        true,  0x28DCBE);
    private final TypeCfg shulkers = new TypeCfg("Shulker Boxes",       true,  0xC850FF);
    private final TypeCfg utility  = new TypeCfg("Furnaces / Hoppers",  false, 0xA0A0A0);
    private final TypeCfg other    = new TypeCfg("Other storage",       true,  0x8A7E66);

    private final class TypeCfg {
        final BoolSetting enabled;
        final ColorSetting color;

        TypeCfg(String label, boolean defaultOn, int defaultRgb) {
            this.enabled = add(new BoolSetting(label, defaultOn));
            this.color = add(new ColorSetting(label + " Color", 0xFF000000 | defaultRgb));
        }
    }

    private record CachedSpot(StorageScanner.Spot spot, double cx, double cy, double cz, double dist, String shortLabel, String dir, String coords, int argb) {}
    private record HudCount(String label, int count, int rgb) {}

    private volatile CachedSpot[] renderArr = new CachedSpot[0];
    private volatile List<HudCount> countCache = List.of();
    private volatile List<CachedSpot> hudEntryCache = List.of();
    private volatile int cachedHudW = 110;
    private volatile int cachedHudH = 24;
    private volatile boolean gateOk = false;

    private int lastChunkX = Integer.MIN_VALUE;
    private int lastChunkZ = Integer.MIN_VALUE;
    private double lastSortX = Double.NaN, lastSortY = Double.NaN, lastSortZ = Double.NaN;
    private int tickCounter;

    public StorageFinderModule() {
        super("Storage ESP", "Camera-locked storage ESP with clean projection and smooth distance-faded tracers.",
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

    private static double sq(double v) { return v * v; }

    @Override
    public void onTick(MinecraftClient mc) {
        gateOk = Gate.ok(mc);
        if (!gateOk || mc.player == null) {
            renderArr = new CachedSpot[0];
            countCache = List.of();
            hudEntryCache = List.of();
            return;
        }

        int cx = mc.player.getChunkPos().x;
        int cz = mc.player.getChunkPos().z;
        boolean scanned = false;

        if (cx != lastChunkX || cz != lastChunkZ || (tickCounter++ % 40 == 0)) {
            lastChunkX = cx;
            lastChunkZ = cz;
            StorageScanner.update(mc, radius.intValue());
            scanned = true;
        }

        double px = mc.player.getX(), py = mc.player.getY(), pz = mc.player.getZ();
        double movedSq = Double.isNaN(lastSortX) ? 999.0 : sq(px - lastSortX) + sq(py - lastSortY) + sq(pz - lastSortZ);
        if (scanned || movedSq > 25.0) {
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

        List<StorageScanner.Spot> filtered = new ArrayList<>(raw.size());
        for (int i = 0; i < raw.size(); i++) {
            StorageScanner.Spot s = raw.get(i);
            if (!cfgFor(s.kind()).enabled.get()) continue;
            if (sq(s.x() + 0.5 - px) + sq(s.y() + 0.5 - py) + sq(s.z() + 0.5 - pz) <= maxDSq) {
                filtered.add(s);
            }
        }

        filtered.sort(Comparator.comparingDouble(s -> sq(s.x() + 0.5 - px) + sq(s.y() + 0.5 - py) + sq(s.z() + 0.5 - pz)));

        int maxRender = Math.max(1, maxDrawn.intValue());
        int maxHud = Math.max(0, maxEntries.intValue());
        int limit = Math.min(Math.max(maxRender, maxHud), filtered.size());

        CachedSpot[] nextRender = new CachedSpot[Math.min(maxRender, limit)];
        List<CachedSpot> nextHud = new ArrayList<>(Math.min(maxHud, limit));

        for (int i = 0; i < limit; i++) {
            StorageScanner.Spot s = filtered.get(i);
            TypeCfg cfg = cfgFor(s.kind());
            double sx = s.x() + 0.5;
            double sy = s.y() + 0.5;
            double sz = s.z() + 0.5;
            double dx = sx - px, dy = sy - py, dz = sz - pz;
            double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
            int argb = 0xFF000000 | (cfg.color.rgb() & 0xFFFFFF);
            String shortLabel = s.kind().label.split(" ")[0];
            String dir = BaseFinder.compass(dx, dz) + " " + BaseFinder.fmtDist(Math.sqrt(dx * dx + dz * dz));
            String coords = s.x() + ", " + s.y() + ", " + s.z();
            CachedSpot cs = new CachedSpot(s, sx, sy, sz, d, shortLabel, dir, coords, argb);
            if (i < maxRender) nextRender[i] = cs;
            if (i < maxHud) nextHud.add(cs);
        }

        List<HudCount> nextCounts = new ArrayList<>();
        for (StorageScanner.Kind k : StorageScanner.Kind.values()) {
            TypeCfg cfg = cfgFor(k);
            if (!cfg.enabled.get()) continue;
            int c = StorageScanner.count(k);
            if (c > 0) {
                nextCounts.add(new HudCount(k.label, c, cfg.color.rgb() & 0xFFFFFF));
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

        renderArr = nextRender;
        countCache = nextCounts;
        hudEntryCache = nextHud;
        cachedHudW = w;
        cachedHudH = 19 + rows * 11 + (nextHud.isEmpty() || nextCounts.isEmpty() ? 4 : 10);
    }

    @Override
    public void renderOverlay(DrawContext ctx, MinecraftClient mc, float tickDelta) {
        if (!gateOk) return;
        CachedSpot[] arr = renderArr;
        if (arr.length == 0) return;

        // Use the actual rendering Camera so third-person never drifts
        Camera camera = mc.gameRenderer.getCamera();
        Vec3d pos = camera.getCameraPos();
        double cx = pos.x, cy = pos.y, cz = pos.z;

        double yaw = Math.toRadians(camera.getYaw());
        double pitch = Math.toRadians(camera.getPitch());
        double sinY = Math.sin(yaw), cosY = Math.cos(yaw);
        double sinP = Math.sin(pitch), cosP = Math.cos(pitch);

        // Correct orthonormal camera basis (Forward, Right, Up)
        double fx = -sinY * cosP;
        double fy = -sinP;
        double fz = cosY * cosP;

        // Right = normalize(forward x (0, 1, 0)) = (-fz, 0, fx) normalized
        double rx = -cosY;
        double ry = 0.0;
        double rz = -sinY;

        // Up = right x forward
        double ux = ry * fz - rz * fy;
        double uy = rz * fx - rx * fz;
        double uz = rx * fy - ry * fx;

        int w = mc.getWindow().getScaledWidth();
        int h = mc.getWindow().getScaledHeight();
        double halfW = w * 0.5;
        double halfH = h * 0.5;
        double maxD = maxDistance.get();
        double tanHalf = Math.tan(Math.toRadians(mc.options.getFov().getValue()) * 0.5);
        double invTanHalf = 1.0 / tanHalf;
        double invTanHalfAspect = 1.0 / (tanHalf * (w / (double) h));

        boolean doTracers = tracers.get();
        float tWidth = tracerWidth.get().floatValue();
        boolean labels = showLabels.get();
        double lblD = labelDist.get();
        int ms = markerSize.intValue();
        int ms2 = ms * 2;

        for (int i = 0; i < arr.length; i++) {
            CachedSpot cs = arr[i];
            double dx = cs.cx - cx;
            double dy = cs.cy - cy;
            double dz = cs.cz - cz;

            double pz = dx * fx + dy * fy + dz * fz;
            if (pz <= NEAR) continue; // skip anything behind or on the camera plane

            double px = dx * rx + dy * ry + dz * rz;
            double py = dx * ux + dy * uy + dz * uz;

            int sx = (int) Math.round((px / pz * invTanHalfAspect * 0.5 + 0.5) * w);
            int sy = (int) Math.round((0.5 - py / pz * invTanHalf * 0.5) * h);
            if (sx < -ms2 - 4 || sx > w + ms2 + 4 || sy < -ms2 - 4 || sy > h + ms2 + 4) continue;

            // Smooth distance fade so far storage looks cleaner
            double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
            float fade = (float) Math.max(0.22, Math.min(1.0, 1.0 - (dist / (maxD * 1.15))));
            int col = Theme.alpha(cs.argb, fade);

            if (doTracers) {
                Gfx.smoothLine(ctx, halfW, halfH, sx, sy, Theme.alpha(cs.argb, fade * 0.65f), tWidth);
            }

            // Crisp square marker around target center
            Gfx.rect(ctx, sx - ms, sy - ms, ms2, 1, col);
            Gfx.rect(ctx, sx - ms, sy + ms - 1, ms2, 1, col);
            Gfx.rect(ctx, sx - ms, sy - ms + 1, 1, ms2 - 2, col);
            Gfx.rect(ctx, sx + ms - 1, sy - ms + 1, 1, ms2 - 2, col);

            if (labels && dist <= lblD) {
                Gfx.text(ctx, cs.shortLabel, sx + ms + 3, sy - 4, col);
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
                int dotCol = cs.argb;
                Gfx.roundRect(ctx, x + 8, ly + 2, 3, 3, 1, dotCol);
                Gfx.text(ctx, cs.shortLabel + "  " + cs.dir, x + 14, ly, Theme.alpha(0xFFFFFFFF, 0.92f));
                Gfx.textRight(ctx, cs.coords, x + w - 8, ly, Theme.alpha(0xFFB8C7D9, 0.65f));
                ly += 11;
            }
        }
    }
}
