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
import com.jernclient.setting.ModeSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.Camera;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** High-FPS, clustered Storage ESP with zoom-hookable projection, de-overlapped pills, and clean tracers. */
public final class StorageFinderModule extends HudModule implements HudOverlay {
    private static final double NEAR = 0.15;
    private static final long LIVE_FOV_TTL_NS = 250_000_000L;
    private static final double FOCUS_RADIUS_SQ = 42.0 * 42.0;

    // Optional live FOV fed by a GameRenderer.getFov mixin (zoom mods, spyglass, sprint/speed FOV)
    private static volatile double liveFovDeg = -1.0;
    private static volatile long liveFovNanos = 0L;

    public static void setWorldFov(double fovDeg) {
        if (fovDeg > 0.5 && fovDeg < 175.0 && Double.isFinite(fovDeg)) {
            liveFovDeg = fovDeg;
            liveFovNanos = System.nanoTime();
        }
    }

    private final BoolSetting showHud = add(new BoolSetting("Show in HUD", true));
    private final NumberSetting radius = add(new NumberSetting("Radius (chunks)", 6, 1, 12, 1));
    private final NumberSetting maxDistance = add(new NumberSetting("Render distance", 192, 16, 256, 8));
    private final NumberSetting maxDrawn = add(new NumberSetting("Max drawn", 48, 8, 250, 8));
    private final BoolSetting clusterNearby = add(new BoolSetting("Cluster nearby", true));
    private final NumberSetting clusterReach = add(new NumberSetting("Cluster reach", 3, 1, 6, 1));
    private final BoolSetting prioritizeValuable = add(new BoolSetting("Prioritize valuable", true));

    private final BoolSetting tracers = add(new BoolSetting("Tracers", true));
    private final ModeSetting tracerOrigin = add(new ModeSetting("Tracer origin", "Bottom", "Bottom", "Crosshair", "Top"));
    private final BoolSetting hideBehind = add(new BoolSetting("Hide behind", true));
    private final NumberSetting maxTracers = add(new NumberSetting("Max tracers", 4, 0, 24, 1));
    private final NumberSetting tracerWidth = add(new NumberSetting("Tracer width", 1, 1, 3, 1));

    private final BoolSetting showLabels = add(new BoolSetting("Show labels", true));
    private final NumberSetting maxLabels = add(new NumberSetting("Max labels", 6, 0, 16, 1));
    private final NumberSetting labelDist = add(new NumberSetting("Label distance", 32, 8, 64, 4));
    private final NumberSetting markerSize = add(new NumberSetting("Marker size", 6, 3, 10, 1));
    private final NumberSetting maxEntries = add(new NumberSetting("HUD entries", 5, 0, 10, 1));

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

    private record FilteredSpot(StorageScanner.Spot spot, double distSq) {}
    private record CachedSpot(double cx, double cy, double cz, double dist, int count, int priority,
                              String displayName, String dir, String coords, int argb) {}
    private record HudCount(String label, int count, int rgb) {}

    private volatile CachedSpot[] renderArr = new CachedSpot[0];
    private volatile List<HudCount> countCache = List.of();
    private volatile List<CachedSpot> hudEntryCache = List.of();
    private volatile int cachedHudW = 130;
    private volatile int cachedHudH = 30;
    private volatile boolean gateOk = false;

    private World lastWorld = null;
    private int lastChunkX = Integer.MIN_VALUE;
    private int lastChunkZ = Integer.MIN_VALUE;
    private int lastRadius = -1;
    private int lastSettingsSig = 0;
    private double lastSortX = Double.NaN, lastSortY = Double.NaN, lastSortZ = Double.NaN;
    private int tickCounter = 0;

    // Reusable per-frame render scratch arrays (zero GC pressure in renderOverlay)
    private int[] scrX = new int[64];
    private int[] scrY = new int[64];
    private int[] scrR = new int[64];
    private float[] scrFade = new float[64];
    private double[] scrDist = new double[64];
    private boolean[] scrVis = new boolean[64];
    private boolean[] scrBehind = new boolean[64];

    private int[] lblIdx = new int[16];
    private int[] lblX = new int[16];
    private int[] lblY = new int[16];
    private int[] lblW = new int[16];
    private int[] lblH = new int[16];
    private boolean[] lblPinned = new boolean[16];
    private String[] lblLine1 = new String[16];
    private String[] lblLine2 = new String[16];

    public StorageFinderModule() {
        super("Storage ESP",
                "High-FPS clustered storage ESP with depth-scaled brackets, de-overlapped pills, and zoom-hookable projection.",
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

    private static String shortKindName(StorageScanner.Kind k) {
        return switch (k.ordinal()) {
            case 0 -> "Chest";
            case 1 -> "Barrel/Trap";
            case 2 -> "Ender";
            case 3 -> "Shulker";
            case 4 -> "Util";
            default -> "Storage";
        };
    }

    private static int kindPriority(StorageScanner.Kind k) {
        return switch (k.ordinal()) {
            case 3 -> 3; // Shulker Boxes
            case 2 -> 2; // Ender Chests
            case 0, 1 -> 1; // Chests, Trapped / Barrels
            default -> 0;
        };
    }

    private int settingsSig() {
        int h = 17;
        h = 31 * h + radius.intValue();
        h = 31 * h + maxDistance.intValue();
        h = 31 * h + maxDrawn.intValue();
        h = 31 * h + (clusterNearby.get() ? 1 : 0);
        h = 31 * h + clusterReach.intValue();
        h = 31 * h + (prioritizeValuable.get() ? 1 : 0);
        h = 31 * h + maxEntries.intValue();
        h = 31 * h + (chests.enabled.get() ? 1 : 0);
        h = 31 * h + chests.color.rgb();
        h = 31 * h + (barrels.enabled.get() ? 1 : 0);
        h = 31 * h + barrels.color.rgb();
        h = 31 * h + (ender.enabled.get() ? 1 : 0);
        h = 31 * h + ender.color.rgb();
        h = 31 * h + (shulkers.enabled.get() ? 1 : 0);
        h = 31 * h + shulkers.color.rgb();
        h = 31 * h + (utility.enabled.get() ? 1 : 0);
        h = 31 * h + utility.color.rgb();
        h = 31 * h + (other.enabled.get() ? 1 : 0);
        h = 31 * h + other.color.rgb();
        return h;
    }

    private void ensureScratch(int n) {
        if (scrX.length < n) {
            int cap = Math.max(n, scrX.length * 2);
            scrX = new int[cap];
            scrY = new int[cap];
            scrR = new int[cap];
            scrFade = new float[cap];
            scrDist = new double[cap];
            scrVis = new boolean[cap];
            scrBehind = new boolean[cap];
        }
    }

    private void ensureLabelScratch(int n) {
        if (lblIdx.length < n) {
            lblIdx = new int[n];
            lblX = new int[n];
            lblY = new int[n];
            lblW = new int[n];
            lblH = new int[n];
            lblPinned = new boolean[n];
            lblLine1 = new String[n];
            lblLine2 = new String[n];
        }
    }

    private static double sq(double v) { return v * v; }

    private static boolean finite(double v) { return !Double.isNaN(v) && !Double.isInfinite(v); }

    private static int clamp(int v, int lo, int hi) { return v < lo ? lo : (v > hi ? hi : v); }

    @Override
    public void onTick(MinecraftClient mc) {
        gateOk = Gate.ok(mc);
        if (!gateOk || mc.player == null || mc.world == null) {
            renderArr = new CachedSpot[0];
            countCache = List.of();
            hudEntryCache = List.of();
            lastWorld = null;
            lastChunkX = Integer.MIN_VALUE;
            lastChunkZ = Integer.MIN_VALUE;
            lastRadius = -1;
            lastSortX = Double.NaN;
            return;
        }

        if (mc.world != lastWorld) {
            lastWorld = mc.world;
            lastChunkX = Integer.MIN_VALUE;
            lastChunkZ = Integer.MIN_VALUE;
            lastSortX = Double.NaN;
            tickCounter = 0;
        }

        int cx = mc.player.getChunkPos().x;
        int cz = mc.player.getChunkPos().z;
        int curRadius = radius.intValue();
        int sig = settingsSig();
        boolean sigChanged = (sig != lastSettingsSig);
        boolean scanned = false;

        tickCounter++;
        if (cx != lastChunkX || cz != lastChunkZ || curRadius != lastRadius || (tickCounter % 40 == 0)) {
            lastChunkX = cx;
            lastChunkZ = cz;
            lastRadius = curRadius;
            StorageScanner.update(mc, curRadius);
            scanned = true;
        }

        double px = mc.player.getX(), py = mc.player.getY(), pz = mc.player.getZ();
        double movedSq = Double.isNaN(lastSortX) ? 999.0 : sq(px - lastSortX) + sq(py - lastSortY) + sq(pz - lastSortZ);
        if (scanned || sigChanged || movedSq > 36.0) {
            lastSettingsSig = sig;
            lastSortX = px;
            lastSortY = py;
            lastSortZ = pz;
            rebuildCaches(px, py, pz);
        }
    }

    private void rebuildCaches(double px, double py, double pz) {
        List<StorageScanner.Spot> raw = StorageScanner.spots();
        if (raw == null) raw = List.of();

        double maxDSq = sq(maxDistance.get());
        boolean doCluster = clusterNearby.get();
        int reach = Math.max(1, clusterReach.intValue());
        boolean prioVal = prioritizeValuable.get();

        // Bucket filtered spots by Kind once with precomputed distance^2
        StorageScanner.Kind[] kinds = StorageScanner.Kind.values();
        @SuppressWarnings("unchecked")
        List<FilteredSpot>[] byKind = new List[kinds.length];

        for (int i = 0, n = raw.size(); i < n; i++) {
            StorageScanner.Spot s = raw.get(i);
            StorageScanner.Kind k = s.kind();
            if (!cfgFor(k).enabled.get()) continue;
            double dSq = sq(s.x() + 0.5 - px) + sq(s.y() + 0.5 - py) + sq(s.z() + 0.5 - pz);
            if (dSq > maxDSq) continue;
            int ord = k.ordinal();
            if (ord < 0 || ord >= kinds.length) continue;
            if (byKind[ord] == null) byKind[ord] = new ArrayList<>();
            byKind[ord].add(new FilteredSpot(s, dSq));
        }

        List<CachedSpot> built = new ArrayList<>();
        for (int ord = 0; ord < kinds.length; ord++) {
            List<FilteredSpot> list = byKind[ord];
            if (list == null || list.isEmpty()) continue;

            StorageScanner.Kind k = kinds[ord];
            int argb = 0xFF000000 | (cfgFor(k).color.rgb() & 0xFFFFFF);
            int prio = kindPriority(k);
            String shortName = shortKindName(k);

            if (!doCluster || list.size() == 1) {
                for (FilteredSpot fs : list) {
                    StorageScanner.Spot s = fs.spot;
                    double sx = s.x() + 0.5, sy = s.y() + 0.5, sz = s.z() + 0.5;
                    double dx = sx - px, dz = sz - pz;
                    String dir = BaseFinder.compass(dx, dz) + " " + BaseFinder.fmtDist(Math.hypot(dx, dz));
                    String coords = s.x() + ", " + s.y() + ", " + s.z();
                    built.add(new CachedSpot(sx, sy, sz, Math.sqrt(fs.distSq), 1, prio, shortName, dir, coords, argb));
                }
            } else {
                clusterKind(list, reach, px, py, pz, prio, shortName, argb, built);
            }
        }

        if (prioVal) {
            built.sort(Comparator.comparingInt(CachedSpot::priority).reversed()
                    .thenComparingDouble(CachedSpot::dist));
        } else {
            built.sort(Comparator.comparingDouble(CachedSpot::dist));
        }

        int maxRender = Math.max(1, maxDrawn.intValue());
        int maxHud = Math.max(0, maxEntries.intValue());
        CachedSpot[] nextRender = new CachedSpot[Math.min(maxRender, built.size())];
        for (int i = 0; i < nextRender.length; i++) nextRender[i] = built.get(i);

        List<CachedSpot> nextHud = new ArrayList<>(Math.min(maxHud, built.size()));
        for (int i = 0; i < maxHud && i < built.size(); i++) nextHud.add(built.get(i));

        List<HudCount> nextCounts = new ArrayList<>();
        for (StorageScanner.Kind k : kinds) {
            TypeCfg cfg = cfgFor(k);
            if (!cfg.enabled.get()) continue;
            int c = StorageScanner.count(k);
            if (c > 0) {
                nextCounts.add(new HudCount(k.label, c, cfg.color.rgb() & 0xFFFFFF));
            }
        }

        int w = Gfx.width("STORAGE ESP") + 40;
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
                w = Math.max(w, 16 + Gfx.width(cs.displayName + "  " + cs.dir + "  " + cs.coords) + 16);
                rows++;
            }
        }

        renderArr = nextRender;
        countCache = nextCounts;
        hudEntryCache = nextHud;
        cachedHudW = w;
        cachedHudH = 26 + rows * 12 + (nextHud.isEmpty() || nextCounts.isEmpty() ? 4 : 11);
    }

    /** O(N) spatial-hash clustering capped per wing so giant storage halls stay legible. */
    private static void clusterKind(List<FilteredSpot> list, int reach, double px, double py, double pz,
                                    int prio, String shortName, int argb, List<CachedSpot> out) {
        int n = list.size();
        int cell = Math.max(1, reach);
        int reachSq = reach * reach;
        int span = Math.max(reach + 1, 5);
        int spanSq = span * span;

        Map<Long, List<Integer>> buckets = new HashMap<>(n);
        for (int i = 0; i < n; i++) {
            StorageScanner.Spot s = list.get(i).spot;
            long ck = BlockPos.asLong(Math.floorDiv(s.x(), cell), Math.floorDiv(s.y(), cell), Math.floorDiv(s.z(), cell));
            buckets.computeIfAbsent(ck, k -> new ArrayList<>(4)).add(i);
        }

        boolean[] visited = new boolean[n];
        Deque<Integer> q = new ArrayDeque<>();

        for (int seedIdx = 0; seedIdx < n; seedIdx++) {
            if (visited[seedIdx]) continue;
            visited[seedIdx] = true;
            q.clear();
            q.add(seedIdx);

            StorageScanner.Spot seed = list.get(seedIdx).spot;
            int sx0 = seed.x(), sy0 = seed.y(), sz0 = seed.z();
            double sumX = 0, sumY = 0, sumZ = 0;
            int count = 0;
            FilteredSpot anchor = list.get(seedIdx);

            while (!q.isEmpty()) {
                int curIdx = q.poll();
                FilteredSpot curFs = list.get(curIdx);
                StorageScanner.Spot cur = curFs.spot;
                count++;
                sumX += cur.x() + 0.5;
                sumY += cur.y() + 0.5;
                sumZ += cur.z() + 0.5;
                if (curFs.distSq < anchor.distSq) anchor = curFs;

                int bx = Math.floorDiv(cur.x(), cell);
                int by = Math.floorDiv(cur.y(), cell);
                int bz = Math.floorDiv(cur.z(), cell);

                for (int ox = -1; ox <= 1; ox++) {
                    for (int oy = -1; oy <= 1; oy++) {
                        for (int oz = -1; oz <= 1; oz++) {
                            List<Integer> bList = buckets.get(BlockPos.asLong(bx + ox, by + oy, bz + oz));
                            if (bList == null) continue;
                            for (int j = 0; j < bList.size(); j++) {
                                int nbIdx = bList.get(j);
                                if (visited[nbIdx]) continue;
                                StorageScanner.Spot nb = list.get(nbIdx).spot;
                                int dx = nb.x() - cur.x();
                                int dy = nb.y() - cur.y();
                                int dz = nb.z() - cur.z();
                                if (dx * dx + dy * dy + dz * dz > reachSq) continue;
                                int rx = nb.x() - sx0;
                                int ry = nb.y() - sy0;
                                int rz = nb.z() - sz0;
                                if (rx * rx + ry * ry + rz * rz > spanSq) continue;
                                visited[nbIdx] = true;
                                q.add(nbIdx);
                            }
                        }
                    }
                }
            }

            double cx = sumX / count, cy = sumY / count, cz = sumZ / count;
            double dx = cx - px, dy = cy - py, dz = cz - pz;
            double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
            String label = count > 1 ? (shortName + " \u00D7" + count) : shortName;
            String dir = BaseFinder.compass(dx, dz) + " " + BaseFinder.fmtDist(Math.hypot(dx, dz));
            StorageScanner.Spot a = anchor.spot;
            String coords = a.x() + ", " + a.y() + ", " + a.z();
            out.add(new CachedSpot(cx, cy, cz, dist, count, prio, label, dir, coords, argb));
        }
    }

    /** Fast depth-aware brackets: compact hollow dot when tiny, shadow backing only when large or focused. */
    private static void drawBracket(DrawContext ctx, int sx, int sy, int r, int col, float alpha, boolean focused) {
        if (!focused && r <= 3) {
            int size = Math.max(4, r * 2);
            Gfx.border(ctx, sx - size / 2, sy - size / 2, size, size, Theme.alpha(col, alpha * 0.90f));
            Gfx.rect(ctx, sx, sy, 1, 1, Theme.alpha(0xFFFFFFFF, alpha * 0.65f));
            return;
        }

        int len = Math.max(2, (r >> 1) + 1);
        int x1 = sx - r, y1 = sy - r, x2 = sx + r, y2 = sy + r;
        int stroke = Theme.alpha(focused ? 0xFFFFFFFF : col, alpha);

        if (focused) {
            Gfx.rect(ctx, x1, y1, r * 2, r * 2, Theme.alpha(col, 0.16f * alpha));
            Gfx.border(ctx, x1 - 1, y1 - 1, r * 2 + 2, r * 2 + 2, Theme.alpha(col, 0.92f * alpha));
        }

        if (focused || r >= 6) {
            int shadow = Theme.alpha(0xFF000000, 0.50f * alpha);
            Gfx.rect(ctx, x1 - 1, y1 - 1, len + 2, 1, shadow);
            Gfx.rect(ctx, x1 - 1, y1 - 1, 1, len + 2, shadow);
            Gfx.rect(ctx, x2 - len - 1, y1 - 1, len + 2, 1, shadow);
            Gfx.rect(ctx, x2, y1 - 1, 1, len + 2, shadow);
            Gfx.rect(ctx, x1 - 1, y2, len + 2, 1, shadow);
            Gfx.rect(ctx, x1 - 1, y2 - len - 1, 1, len + 2, shadow);
            Gfx.rect(ctx, x2 - len - 1, y2, len + 2, 1, shadow);
            Gfx.rect(ctx, x2, y2 - len - 1, 1, len + 2, shadow);
        }

        Gfx.rect(ctx, x1, y1, len, 1, stroke);
        Gfx.rect(ctx, x1, y1, 1, len, stroke);
        Gfx.rect(ctx, x2 - len, y1, len, 1, stroke);
        Gfx.rect(ctx, x2 - 1, y1, 1, len, stroke);
        Gfx.rect(ctx, x1, y2 - 1, len, 1, stroke);
        Gfx.rect(ctx, x1, y2 - len, 1, len, stroke);
        Gfx.rect(ctx, x2 - len, y2 - 1, len, 1, stroke);
        Gfx.rect(ctx, x2 - 1, y2 - len, 1, len, stroke);

        Gfx.rect(ctx, sx, sy, 1, 1, Theme.alpha(0xFFFFFFFF, (focused ? 1.0f : 0.72f) * alpha));
    }

    private static void drawPill(DrawContext ctx, int px, int py, int pw, int ph,
                                 String line1, String line2, int col, float alpha, boolean focused) {
        if (focused) {
            Gfx.roundRect(ctx, px - 1, py - 1, pw + 2, ph + 2, 4, Theme.alpha(col, 0.42f * alpha));
        }
        Gfx.roundRect(ctx, px, py, pw, ph, 3, Theme.alpha(0xFF0A0E17, (focused ? 0.90f : 0.78f) * alpha));
        Gfx.rect(ctx, px + 2, py + ph - 1, pw - 4, 1, Theme.alpha(col, (focused ? 0.85f : 0.58f) * alpha));
        Gfx.text(ctx, line1, px + 4, py + 2, Theme.alpha(focused ? 0xFFFFFFFF : col, alpha));
        if (focused && !line2.isEmpty()) {
            Gfx.text(ctx, line2, px + 4, py + 12, Theme.alpha(0xFFB8C7D9, alpha * 0.92f));
        }
    }

    @Override
    public void renderOverlay(DrawContext ctx, MinecraftClient mc, float tickDelta) {
        if (!gateOk) return;
        CachedSpot[] arr = renderArr;
        if (arr.length == 0) return;

        Camera camera = mc.gameRenderer.getCamera();
        if (camera == null || !camera.isReady()) return;
        Vec3d pos = camera.getCameraPos();
        if (!finite(pos.x) || !finite(pos.y) || !finite(pos.z)) return;

        int w = mc.getWindow().getScaledWidth();
        int h = mc.getWindow().getScaledHeight();
        if (w <= 0 || h <= 0) return;

        double cx = pos.x, cy = pos.y, cz = pos.z;
        double yaw = Math.toRadians(camera.getYaw());
        double pitch = Math.toRadians(camera.getPitch());
        double sinY = Math.sin(yaw), cosY = Math.cos(yaw);
        double sinP = Math.sin(pitch), cosP = Math.cos(pitch);

        double fx = -sinY * cosP, fy = -sinP, fz = cosY * cosP;
        double rx = -cosY, rz = -sinY;
        double ux = -rz * fy, uy = rz * fx - rx * fz, uz = rx * fy;

        long fovAge = System.nanoTime() - liveFovNanos;
        double fovDeg = (liveFovDeg > 0.5 && fovAge >= 0L && fovAge < LIVE_FOV_TTL_NS)
                ? liveFovDeg
                : mc.options.getFov().getValue();
        fovDeg = Math.max(1.0, Math.min(170.0, fovDeg));
        double tanHalf = Math.tan(Math.toRadians(fovDeg) * 0.5);
        if (tanHalf < 1e-4) return;
        double invTanHalf = 1.0 / tanHalf;
        double invTanHalfAspect = 1.0 / (tanHalf * (w / (double) h));

        double halfW = w * 0.5, halfH = h * 0.5;
        String origin = tracerOrigin.get();
        double ox = halfW;
        double oy = "Bottom".equals(origin) ? (h - 2) : ("Top".equals(origin) ? 2 : halfH);
        boolean doTracers = tracers.get();
        boolean skipBehind = hideBehind.get();
        int tracerCap = maxTracers.intValue();
        float tWidth = tracerWidth.get().floatValue();

        double maxD = maxDistance.get();
        double invFadeDist = 1.0 / Math.max(1.0, maxD * 1.1);
        int baseMs = markerSize.intValue();
        int edgePad = 14;

        ensureScratch(arr.length);
        int focusedIdx = -1;
        double bestFocusSq = FOCUS_RADIUS_SQ;

        // Pass 1: project all spots and find crosshair focus without drawing anything twice
        for (int i = 0; i < arr.length; i++) {
            CachedSpot cs = arr[i];
            double dx = cs.cx - cx, dy = cs.cy - cy, dz = cs.cz - cz;
            double pz = dx * fx + dy * fy + dz * fz;
            double px = dx * rx + dz * rz;
            double py = dx * ux + dy * uy + dz * uz;
            double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
            float fade = (float) Math.max(0.32, Math.min(1.0, 1.0 - dist * invFadeDist));

            scrDist[i] = dist;
            scrFade[i] = fade;
            scrBehind[i] = pz <= NEAR;

            if (pz <= NEAR) {
                scrVis[i] = false;
                double len = Math.hypot(px, py);
                if (len < 1e-4) {
                    scrX[i] = (int) halfW;
                    scrY[i] = h + 100;
                } else {
                    scrX[i] = (int) Math.round(halfW + (px / len) * (w + h));
                    scrY[i] = (int) Math.round(halfH - (py / len) * (w + h));
                }
                continue;
            }

            double ndcX = (px / pz) * invTanHalfAspect;
            double ndcY = -(py / pz) * invTanHalf;
            if (!finite(ndcX) || !finite(ndcY)) {
                scrVis[i] = false;
                continue;
            }

            int sx = (int) Math.round((ndcX * 0.5 + 0.5) * w);
            int sy = (int) Math.round((ndcY * 0.5 + 0.5) * h);
            scrX[i] = sx;
            scrY[i] = sy;

            boolean onScreen = sx >= edgePad && sx <= w - edgePad && sy >= edgePad && sy <= h - edgePad;
            scrVis[i] = onScreen;
            if (!onScreen) continue;

            double distFactor = Math.max(0.55, Math.min(1.25, 1.25 - (dist / (maxD * 0.85))));
            int r = Math.max(3, (int) Math.round(baseMs * distFactor));
            if (cs.count > 1) r = Math.min(12, r + 1);
            scrR[i] = r;

            double focusSq = sq(sx - halfW) + sq(sy - halfH);
            if (focusSq < bestFocusSq) {
                bestFocusSq = focusSq;
                focusedIdx = i;
            }
        }

        // Pass 2: tracers behind brackets (onscreen targets take priority over offscreen edges)
        if (doTracers && tracerCap > 0) {
            int drawn = 0;
            for (int i = 0; i < arr.length && drawn < tracerCap; i++) {
                if (!scrVis[i]) continue;
                CachedSpot cs = arr[i];
                double odSq = sq(scrX[i] - ox) + sq(scrY[i] - oy);
                if (odSq < 64.0) continue;
                float origFade = (float) Math.max(0.20, Math.min(1.0, odSq / 3600.0));
                float alpha = scrFade[i] * (i == focusedIdx ? 0.65f : 0.40f) * origFade;
                Gfx.smoothLine(ctx, ox, oy, scrX[i], scrY[i], Theme.alpha(cs.argb, alpha), tWidth);
                drawn++;
            }

            int edgeCap = Math.min(tracerCap - drawn, 3);
            int edgeDrawn = 0;
            for (int i = 0; i < arr.length && edgeDrawn < edgeCap; i++) {
                if (scrVis[i]) continue;
                if (skipBehind && scrBehind[i]) continue;
                CachedSpot cs = arr[i];
                double dirX = scrX[i] - halfW;
                double dirY = scrY[i] - halfH;
                double scaleX = Math.abs(dirX) < 1e-4 ? 1e9 : (halfW - edgePad) / Math.abs(dirX);
                double scaleY = Math.abs(dirY) < 1e-4 ? 1e9 : (halfH - edgePad) / Math.abs(dirY);
                double scale = Math.min(scaleX, scaleY);
                int ex = clamp((int) Math.round(halfW + dirX * scale), edgePad, w - edgePad);
                int ey = clamp((int) Math.round(halfH + dirY * scale), edgePad, h - edgePad);

                Gfx.smoothLine(ctx, ox, oy, ex, ey, Theme.alpha(cs.argb, scrFade[i] * 0.28f), tWidth);
                Gfx.rect(ctx, ex - 2, ey - 2, 4, 4, Theme.alpha(0xFF000000, scrFade[i] * 0.55f));
                Gfx.rect(ctx, ex - 1, ey - 1, 2, 2, Theme.alpha(cs.argb, scrFade[i] * 0.92f));
                edgeDrawn++;
            }
        }

        // Pass 3: back-to-front brackets (skip focused target so it draws exactly once on top)
        for (int i = arr.length - 1; i >= 0; i--) {
            if (!scrVis[i] || i == focusedIdx) continue;
            drawBracket(ctx, scrX[i], scrY[i], scrR[i], arr[i].argb, scrFade[i], false);
        }
        if (focusedIdx >= 0) {
            drawBracket(ctx, scrX[focusedIdx], scrY[focusedIdx], scrR[focusedIdx] + 1,
                    arr[focusedIdx].argb, 1.0f, true);
        }

        // Pass 4: de-overlapped pill labels (focused target pinned on top with XYZ readout)
        int maxLbl = maxLabels.intValue();
        if (!showLabels.get() || maxLbl <= 0) return;

        ensureLabelScratch(maxLbl);
        int lblCount = 0;
        double maxLblD = labelDist.get();

        if (focusedIdx >= 0) {
            CachedSpot cs = arr[focusedIdx];
            String l1 = cs.displayName + " \u00B7 " + Math.round(scrDist[focusedIdx]) + "m";
            String l2 = "XYZ " + cs.coords;
            int pw = Math.max(Gfx.width(l1), Gfx.width(l2)) + 8;
            int ph = 21;
            lblIdx[lblCount] = focusedIdx;
            lblX[lblCount] = clamp(scrX[focusedIdx] - pw / 2, 4, Math.max(4, w - pw - 4));
            lblY[lblCount] = clamp(scrY[focusedIdx] - (scrR[focusedIdx] + 1) - ph - 4, 4, Math.max(4, h - ph - 4));
            lblW[lblCount] = pw;
            lblH[lblCount] = ph;
            lblPinned[lblCount] = true;
            lblLine1[lblCount] = l1;
            lblLine2[lblCount] = l2;
            lblCount++;
        }

        for (int i = 0; i < arr.length && lblCount < maxLbl; i++) {
            if (!scrVis[i] || i == focusedIdx || scrDist[i] > maxLblD) continue;
            CachedSpot cs = arr[i];
            String l1 = cs.displayName + " " + Math.round(scrDist[i]) + "m";
            int pw = Gfx.width(l1) + 8;
            int ph = 11;
            lblIdx[lblCount] = i;
            lblX[lblCount] = clamp(scrX[i] - pw / 2, 4, Math.max(4, w - pw - 4));
            lblY[lblCount] = clamp(scrY[i] - scrR[i] - ph - 3, 4, Math.max(4, h - ph - 4));
            lblW[lblCount] = pw;
            lblH[lblCount] = ph;
            lblPinned[lblCount] = false;
            lblLine1[lblCount] = l1;
            lblLine2[lblCount] = "";
            lblCount++;
        }

        for (int iter = 0; iter < 4; iter++) {
            for (int i = 0; i < lblCount; i++) {
                for (int j = i + 1; j < lblCount; j++) {
                    int ox2 = Math.min(lblX[i] + lblW[i] + 3, lblX[j] + lblW[j] + 3) - Math.max(lblX[i], lblX[j]);
                    int oy2 = Math.min(lblY[i] + lblH[i] + 2, lblY[j] + lblH[j] + 2) - Math.max(lblY[i], lblY[j]);
                    if (ox2 <= 0 || oy2 <= 0) continue;

                    if (lblPinned[i] && !lblPinned[j]) {
                        int dir = lblY[j] >= lblY[i] ? 1 : -1;
                        lblY[j] = clamp(lblY[j] + dir * oy2, 4, Math.max(4, h - lblH[j] - 4));
                    } else if (lblPinned[j] && !lblPinned[i]) {
                        int dir = lblY[i] >= lblY[j] ? 1 : -1;
                        lblY[i] = clamp(lblY[i] + dir * oy2, 4, Math.max(4, h - lblH[i] - 4));
                    } else {
                        int push = (oy2 + 1) / 2;
                        if (lblY[j] >= lblY[i]) {
                            lblY[j] = clamp(lblY[j] + push, 4, Math.max(4, h - lblH[j] - 4));
                            lblY[i] = clamp(lblY[i] - (oy2 - push), 4, Math.max(4, h - lblH[i] - 4));
                        } else {
                            lblY[i] = clamp(lblY[i] + push, 4, Math.max(4, h - lblH[i] - 4));
                            lblY[j] = clamp(lblY[j] - (oy2 - push), 4, Math.max(4, h - lblH[j] - 4));
                        }
                    }
                }
            }
        }

        for (int k = lblCount - 1; k >= 0; k--) {
            int idx = lblIdx[k];
            CachedSpot cs = arr[idx];
            boolean pin = lblPinned[k];
            float alpha = pin ? 1.0f : scrFade[idx];
            double pcx = lblX[k] + lblW[k] * 0.5;
            double pcy = lblY[k] + lblH[k] * 0.5;
            if (!pin && Math.hypot(pcx - scrX[idx], pcy - scrY[idx]) > 14.0) {
                Gfx.smoothLine(ctx, scrX[idx], scrY[idx], pcx, pcy, Theme.alpha(cs.argb, 0.28f * alpha), 0.85f);
            }
            drawPill(ctx, lblX[k], lblY[k], lblW[k], lblH[k], lblLine1[k], lblLine2[k], cs.argb, alpha, pin);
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
                Gfx.text(ctx, cs.displayName + "  " + cs.dir, x + 17, ly, Theme.alpha(0xFFFFFFFF, 0.90f));
                Gfx.textRight(ctx, cs.coords, x + w - 10, ly, Theme.alpha(0xFFB8C7D9, 0.62f));
                ly += 12;
            }
        }
    }
}
