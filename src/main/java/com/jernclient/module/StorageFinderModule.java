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

/** High-FPS, polished Storage ESP with depth-scaled corner brackets, crosshair focus, and sleek HUD card. */
public final class StorageFinderModule extends HudModule implements HudOverlay {
    private static final double NEAR = 0.15;

    private final BoolSetting showHud = add(new BoolSetting("Show in HUD", true));
    private final NumberSetting radius = add(new NumberSetting("Radius (chunks)", 6, 1, 12, 1));
    private final NumberSetting maxDistance = add(new NumberSetting("Render distance", 192, 16, 256, 8));
    private final NumberSetting maxDrawn = add(new NumberSetting("Max drawn", 64, 10, 250, 8));
    private final NumberSetting maxTracers = add(new NumberSetting("Max tracers", 20, 0, 80, 2));
    private final NumberSetting maxEntries = add(new NumberSetting("HUD entries", 5, 0, 10, 1));
    private final BoolSetting tracers = add(new BoolSetting("Tracers", true));
    private final NumberSetting tracerWidth = add(new NumberSetting("Tracer width", 1, 1, 3, 1));
    private final BoolSetting showLabels = add(new BoolSetting("Show labels", true));
    private final NumberSetting labelDist = add(new NumberSetting("Label distance", 28, 8, 64, 4));
    private final NumberSetting markerSize = add(new NumberSetting("Marker size", 6, 3, 10, 1));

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

    private record CachedSpot(double cx, double cy, double cz, double dist, String shortLabel, String dir, String coords, int argb) {}
    private record HudCount(String label, int count, int rgb) {}

    private volatile CachedSpot[] renderArr = new CachedSpot[0];
    private volatile List<HudCount> countCache = List.of();
    private volatile List<CachedSpot> hudEntryCache = List.of();
    private volatile int cachedHudW = 130;
    private volatile int cachedHudH = 30;
    private volatile boolean gateOk = false;

    private int lastChunkX = Integer.MIN_VALUE;
    private int lastChunkZ = Integer.MIN_VALUE;
    private double lastSortX = Double.NaN, lastSortY = Double.NaN, lastSortZ = Double.NaN;
    private int tickCounter;

    public StorageFinderModule() {
        super("Storage ESP", "High-FPS, sleek storage ESP with depth-scaled brackets, focus highlight, and clean tracers.",
                Category.BASE_FINDING, false, "Top Right", 8, 180);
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
        if (scanned || movedSq > 36.0) {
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

        List<StorageScanner.Spot> filtered = new ArrayList<>(Math.min(raw.size(), 512));
        for (int i = 0, n = raw.size(); i < n; i++) {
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
            CachedSpot cs = new CachedSpot(sx, sy, sz, d, shortLabel, dir, coords, argb);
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

        int w = Gfx.width("STORAGE ESP") + 38;
        int rows = 0;
        if (nextCounts.isEmpty()) {
            w = Math.max(w, Gfx.width("No storage nearby") + 24);
            rows = 1;
        } else {
            for (HudCount hc : nextCounts) {
                w = Math.max(w, 16 + Gfx.width(hc.label) + 16 + Gfx.width(String.valueOf(hc.count)) + 16);
                rows++;
            }
            for (CachedSpot cs : nextHud) {
                w = Math.max(w, 16 + Gfx.width(cs.shortLabel + "  " + cs.dir + "  " + cs.coords) + 16);
                rows++;
            }
        }

        renderArr = nextRender;
        countCache = nextCounts;
        hudEntryCache = nextHud;
        cachedHudW = w;
        cachedHudH = 26 + rows * 12 + (nextHud.isEmpty() || nextCounts.isEmpty() ? 4 : 11);
    }

    /** Crisp two-tone L-shaped corner brackets with subtle dark drop-shadow and center reticle dot. */
    private static void drawSharpBracket(DrawContext ctx, int sx, int sy, int r, int col, float alpha, boolean focused) {
        int len = Math.max(2, (r >> 1) + 1);
        int x1 = sx - r, y1 = sy - r, x2 = sx + r, y2 = sy + r;
        int stroke = Theme.alpha(focused ? 0xFFFFFFFF : col, alpha);
        int outer = Theme.alpha(col, (focused ? 0.95f : 0.40f) * alpha);
        int shadow = Theme.alpha(0xFF000000, 0.55f * alpha);

        // Focused target gets a soft translucent accent frame behind it
        if (focused) {
            Gfx.rect(ctx, x1, y1, r * 2, r * 2, Theme.alpha(col, 0.16f * alpha));
            Gfx.border(ctx, x1 - 1, y1 - 1, r * 2 + 2, r * 2 + 2, outer);
        }

        // Top-Left (shadow + crisp stroke)
        Gfx.rect(ctx, x1 - 1, y1 - 1, len + 2, 1, shadow);
        Gfx.rect(ctx, x1 - 1, y1 - 1, 1, len + 2, shadow);
        Gfx.rect(ctx, x1, y1, len, 1, stroke);
        Gfx.rect(ctx, x1, y1, 1, len, stroke);

        // Top-Right
        Gfx.rect(ctx, x2 - len - 1, y1 - 1, len + 2, 1, shadow);
        Gfx.rect(ctx, x2, y1 - 1, 1, len + 2, shadow);
        Gfx.rect(ctx, x2 - len, y1, len, 1, stroke);
        Gfx.rect(ctx, x2 - 1, y1, 1, len, stroke);

        // Bottom-Left
        Gfx.rect(ctx, x1 - 1, y2, len + 2, 1, shadow);
        Gfx.rect(ctx, x1 - 1, y2 - len - 1, 1, len + 2, shadow);
        Gfx.rect(ctx, x1, y2 - 1, len, 1, stroke);
        Gfx.rect(ctx, x1, y2 - len, 1, len, stroke);

        // Bottom-Right
        Gfx.rect(ctx, x2 - len - 1, y2, len + 2, 1, shadow);
        Gfx.rect(ctx, x2, y2 - len - 1, 1, len + 2, shadow);
        Gfx.rect(ctx, x2 - len, y2 - 1, len, 1, stroke);
        Gfx.rect(ctx, x2 - 1, y2 - len, 1, len, stroke);

        // Tiny crisp center dot
        Gfx.rect(ctx, sx, sy, 1, 1, Theme.alpha(0xFFFFFFFF, (focused ? 1.0f : 0.72f) * alpha));
    }

    private static void drawPillLabel(DrawContext ctx, int sx, int sy, int r, String txt, int col, float alpha, boolean focused) {
        int tw = Gfx.width(txt);
        int pw = tw + 8;
        int ph = 11;
        int px = sx - pw / 2;
        int py = sy - r - ph - 3;

        if (focused) {
            Gfx.roundRect(ctx, px - 1, py - 1, pw + 2, ph + 2, 4, Theme.alpha(col, 0.45f * alpha));
        }
        Gfx.roundRect(ctx, px, py, pw, ph, 3, Theme.alpha(0xFF0A0E17, 0.80f * alpha));
        Gfx.rect(ctx, px + 2, py + ph - 1, pw - 4, 1, Theme.alpha(col, 0.65f * alpha));
        Gfx.text(ctx, txt, px + 4, py + 2, Theme.alpha(focused ? 0xFFFFFFFF : col, alpha));
    }

    @Override
    public void renderOverlay(DrawContext ctx, MinecraftClient mc, float tickDelta) {
        if (!gateOk) return;
        CachedSpot[] arr = renderArr;
        if (arr.length == 0) return;

        Camera camera = mc.gameRenderer.getCamera();
        Vec3d pos = camera.getCameraPos();
        double cx = pos.x, cy = pos.y, cz = pos.z;

        double yaw = Math.toRadians(camera.getYaw());
        double pitch = Math.toRadians(camera.getPitch());
        double sinY = Math.sin(yaw), cosY = Math.cos(yaw);
        double sinP = Math.sin(pitch), cosP = Math.cos(pitch);

        double fx = -sinY * cosP;
        double fy = -sinP;
        double fz = cosY * cosP;

        double rx = -cosY;
        double rz = -sinY;

        double ux = -rz * fy;
        double uy = rz * fx - rx * fz;
        double uz = rx * fy;

        int w = mc.getWindow().getScaledWidth();
        int h = mc.getWindow().getScaledHeight();
        double halfW = w * 0.5;
        double halfH = h * 0.5;
        double maxD = maxDistance.get();
        double invFadeDist = 1.0 / (maxD * 1.1);
        double tanHalf = Math.tan(Math.toRadians(mc.options.getFov().getValue()) * 0.5);
        double invTanHalf = 1.0 / tanHalf;
        double invTanHalfAspect = 1.0 / (tanHalf * (w / (double) h));

        boolean doTracers = tracers.get();
        int tracerCap = maxTracers.intValue();
        float tWidth = tracerWidth.get().floatValue();
        boolean labels = showLabels.get();
        double lblDSq = sq(labelDist.get());
        int baseMs = markerSize.intValue();
        int edgePad = 14;

        // Track whichever on-screen chest is closest to the crosshair for focus highlighting
        int focusedIdx = -1;
        int focusedSx = 0, focusedSy = 0, focusedR = baseMs;
        double focusedDistSq = 2500.0; // within ~50px of crosshair

        int labelsDrawn = 0;

        for (int i = 0; i < arr.length; i++) {
            CachedSpot cs = arr[i];
            double dx = cs.cx - cx;
            double dy = cs.cy - cy;
            double dz = cs.cz - cz;

            double pz = dx * fx + dy * fy + dz * fz;
            double px = dx * rx + dz * rz;
            double py = dx * ux + dy * uy + dz * uz;

            boolean behind = pz <= NEAR;
            double distSq = dx * dx + dy * dy + dz * dz;
            float fade = (float) Math.max(0.30, Math.min(1.0, 1.0 - (cs.dist * invFadeDist)));

            double ndcX, ndcY;
            if (behind) {
                if (!doTracers || i >= tracerCap || i >= 8) continue;
                double len = Math.hypot(px, py);
                if (len < 1e-4) {
                    ndcX = 0.0;
                    ndcY = -1.0;
                } else {
                    ndcX = (px / len) * 2.0;
                    ndcY = -(py / len) * 2.0;
                }
            } else {
                ndcX = (px / pz) * invTanHalfAspect;
                ndcY = -(py / pz) * invTanHalf;
            }

            int sx = (int) Math.round((ndcX * 0.5 + 0.5) * w);
            int sy = (int) Math.round((ndcY * 0.5 + 0.5) * h);

            boolean offscreen = behind || sx < edgePad || sx > w - edgePad || sy < edgePad || sy > h - edgePad;

            if (offscreen) {
                if (doTracers && i < tracerCap && i < 8) {
                    double dirX = sx - halfW;
                    double dirY = sy - halfH;
                    double scaleX = dirX == 0 ? 1e9 : (halfW - edgePad) / Math.abs(dirX);
                    double scaleY = dirY == 0 ? 1e9 : (halfH - edgePad) / Math.abs(dirY);
                    double scale = Math.min(scaleX, scaleY);
                    int ex = (int) Math.round(halfW + dirX * scale);
                    int ey = (int) Math.round(halfH + dirY * scale);

                    Gfx.smoothLine(ctx, halfW, halfH, ex, ey, Theme.alpha(cs.argb, fade * 0.36f), tWidth);
                    Gfx.rect(ctx, ex - 2, ey - 2, 4, 4, Theme.alpha(0xFF000000, fade * 0.55f));
                    Gfx.rect(ctx, ex - 1, ey - 1, 2, 2, Theme.alpha(cs.argb, fade * 0.95f));
                }
                continue;
            }

            // Depth-scaled bracket size so close chests pop and distant ones stay clean
            double distFactor = Math.max(0.55, Math.min(1.25, 1.25 - (cs.dist / (maxD * 0.85))));
            int r = Math.max(3, (int) Math.round(baseMs * distFactor));

            double screenDistSq = sq(sx - halfW) + sq(sy - halfH);
            if (screenDistSq < focusedDistSq) {
                focusedDistSq = screenDistSq;
                focusedIdx = i;
                focusedSx = sx;
                focusedSy = sy;
                focusedR = r + 1;
            }

            if (doTracers && i < tracerCap) {
                float centerFade = (float) Math.max(0.22, Math.min(1.0, screenDistSq / 4200.0));
                Gfx.smoothLine(ctx, halfW, halfH, sx, sy, Theme.alpha(cs.argb, fade * 0.48f * centerFade), tWidth);
            }

            drawSharpBracket(ctx, sx, sy, r, cs.argb, fade, false);

            if (labels && distSq <= lblDSq && labelsDrawn < 5) {
                String txt = cs.shortLabel + " " + Math.round(cs.dist) + "m";
                drawPillLabel(ctx, sx, sy, r, txt, cs.argb, fade, false);
                labelsDrawn++;
            }
        }

        // Draw the crosshair-focused target on top with a bright highlight and label
        if (focusedIdx >= 0) {
            CachedSpot cs = arr[focusedIdx];
            drawSharpBracket(ctx, focusedSx, focusedSy, focusedR, cs.argb, 1.0f, true);
            if (labels) {
                String txt = cs.shortLabel + " \u00B7 " + Math.round(cs.dist) + "m";
                drawPillLabel(ctx, focusedSx, focusedSy, focusedR, txt, cs.argb, 1.0f, true);
            }
        }
    }

    @Override protected int hudWidth(MinecraftClient mc) {
        if (!showHud.get()) return 0;
        return !gateOk ? Gfx.width(Gate.MESSAGE) + 20 : cachedHudW;
    }

    @Override protected int hudHeight(MinecraftClient mc) {
        if (!showHud.get()) return 0;
        return !gateOk ? 34 : cachedHudH;
    }

    @Override protected void drawHud(DrawContext ctx, MinecraftClient mc, int x, int y) {
        int w = hudWidth(mc);
        int h = hudHeight(mc);
        if (w <= 0 || h <= 0) return;

        Gfx.bubbleCard(ctx, x, y, w, h, 10, Theme.alpha(Theme.BG_SECOND, 0.88f), Theme.ELECTRIC);
        Gfx.text(ctx, "STORAGE ESP", x + 10, y + 7, Theme.ELECTRIC);

        List<HudCount> counts = countCache;
        int total = 0;
        for (HudCount hc : counts) total += hc.count;
        if (gateOk && total > 0) {
            String totalTxt = String.valueOf(total);
            int tw = Gfx.width(totalTxt);
            Gfx.roundRect(ctx, x + w - tw - 16, y + 6, tw + 8, 9, 4, Theme.alpha(Theme.ELECTRIC, 0.18f));
            Gfx.text(ctx, totalTxt, x + w - tw - 12, y + 7, Theme.WHITE);
        }

        // Subtle header divider
        Gfx.rect(ctx, x + 10, y + 18, w - 20, 1, Theme.alpha(Theme.BORDER, 0.45f));

        int ly = y + 23;
        if (!gateOk) { Gfx.text(ctx, Gate.MESSAGE, x + 10, ly, Theme.alpha(0xFFB8C7D9, 0.85f)); return; }
        if (counts.isEmpty()) { Gfx.text(ctx, "No storage nearby", x + 10, ly, Theme.alpha(0xFFB8C7D9, 0.65f)); return; }

        for (HudCount hc : counts) {
            int dotCol = 0xFF000000 | hc.rgb;
            Gfx.roundRect(ctx, x + 10, ly + 2, 5, 5, 2, dotCol);
            Gfx.text(ctx, hc.label, x + 19, ly, Theme.alpha(0xFFFFFFFF, 0.94f));
            Gfx.textRight(ctx, String.valueOf(hc.count), x + w - 10, ly, dotCol);
            ly += 12;
        }

        List<CachedSpot> entries = hudEntryCache;
        if (!entries.isEmpty()) {
            Gfx.rect(ctx, x + 10, ly + 2, w - 20, 1, Theme.alpha(Theme.BORDER, 0.45f));
            ly += 7;
            for (CachedSpot cs : entries) {
                Gfx.roundRect(ctx, x + 10, ly + 2, 3, 5, 1, cs.argb);
                Gfx.text(ctx, cs.shortLabel + "  " + cs.dir, x + 17, ly, Theme.alpha(0xFFFFFFFF, 0.90f));
                Gfx.textRight(ctx, cs.coords, x + w - 10, ly, Theme.alpha(0xFFB8C7D9, 0.62f));
                ly += 12;
            }
        }
    }
}
