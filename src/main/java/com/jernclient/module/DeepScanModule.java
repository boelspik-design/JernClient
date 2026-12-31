package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.deepscan.DeepScanBrain;
import com.jernclient.deepscan.DeepScanBrain.BaseType;
import com.jernclient.deepscan.DeepScanBrain.Candidate;
import com.jernclient.deepscan.DeepScanBrain.EvalOutcome;
import com.jernclient.deepscan.DeepScanBrain.FindStatus;
import com.jernclient.deepscan.DeepScanBrain.StoredFind;
import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import com.jernclient.render.Gate;
import com.jernclient.render.HudOverlay;
import com.jernclient.render.WorldProjection;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.ChestBlock;
import net.minecraft.block.ShelfBlock;
import net.minecraft.block.ShulkerBoxBlock;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.entity.Entity;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.WorldChunk;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * DeepScan: detects large underground STASH, FARM, and GAMBLE layouts,
 * ignores single chests/small builds, and learns from previous finds.
 */
public final class DeepScanModule extends Module implements HudOverlay {
    public static volatile DeepScanModule instance;

    /** Optional hook to route alerts into NotificationManager once wired. */
    @FunctionalInterface
    public interface AlertHook {
        void onAlert(String title, String body, BaseType type);
    }

    public static volatile AlertHook alertHook;

    private static final int MAX_RANGE = 12;
    private static final int MAX_SAMPLES_PER_CHUNK = 180;
    private static final int MAX_COMBINED_SAMPLES = 720;
    private static final int MAX_PENDING_TASKS = 3;
    private static final float NEAR_W = 0.05f;
    private static final int[][] SCAN_ORDER;

    static {
        int side = MAX_RANGE * 2 + 1;
        SCAN_ORDER = new int[side * side][2];
        int i = 0;
        for (int dx = -MAX_RANGE; dx <= MAX_RANGE; dx++) {
            for (int dz = -MAX_RANGE; dz <= MAX_RANGE; dz++) {
                SCAN_ORDER[i][0] = dx;
                SCAN_ORDER[i][1] = dz;
                i++;
            }
        }
        Arrays.sort(SCAN_ORDER, Comparator.comparingInt(o -> o[0] * o[0] + o[1] * o[1]));
    }

    private record ChunkSnap(
            int cx, int cz, String dim, long hash, long beHash,
            int chests, int copperChests, int barrels, int shulkers, int shelves,
            int hoppers, int decoratedPots,
            int farmland, int crops, int waterBlocks, int caneBamboo,
            int melonPumpkin, int stems, int composters,
            int dispensers, int droppers, int controls,
            int redstoneDust, int repeaters, int comparators, int observers,
            int pistons, int stickyPistons, int crafters, int redstoneMisc,
            int rails, int cobwebs, int fences,
            boolean hasSpawner, boolean hasTrialMarker,
            long[] chestPts, long[] containerPts, long[] farmPts,
            long[] stationPts, long[] controlPts, long[] redstonePts
    ) {
        int totalContainers() {
            return chests + copperChests + barrels + shulkers + shelves;
        }

        int totalRedstoneLogic() {
            return redstoneDust + repeaters + comparators + observers
                    + pistons + stickyPistons + crafters + redstoneMisc;
        }

        boolean dungeonLike() {
            return hasSpawner && totalContainers() <= 4 && shulkers == 0 && hoppers == 0;
        }

        boolean mineshaftLike() {
            return rails >= 3 && (cobwebs >= 1 || fences >= 4) && shulkers == 0 && hoppers <= 1;
        }

        boolean trialLike() {
            return hasTrialMarker && shulkers == 0 && hoppers <= 2;
        }
    }

    private record PendingAlert(BaseType type, double confidence, double matchPct,
                                int x, int y, int z, String summary, boolean learned) {}

    private record Bounds(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, double avgY) {}

    // --- Scope & categories ---
    private final BoolSetting singleplayerOnly = add(new BoolSetting("Singleplayer Only", true));
    private final BoolSetting detectStash = add(new BoolSetting("Detect Stashes", true));
    private final BoolSetting detectFarm = add(new BoolSetting("Detect Farms", true));
    private final BoolSetting detectGamble = add(new BoolSetting("Detect Gamble", true));
    private final NumberSetting maxUndergroundY = add(new NumberSetting("Max Base Y", 52.0, -32.0, 320.0, 4.0));

    // --- Hard large-base gates ---
    private final NumberSetting minContainers = add(new NumberSetting("Min Stash Containers", 12.0, 6.0, 64.0, 1.0));
    private final NumberSetting minFarmBlocks = add(new NumberSetting("Min Farm Blocks", 36.0, 16.0, 200.0, 4.0));
    private final NumberSetting minAlertConf = add(new NumberSetting("Min Alert Conf %", 65.0, 35.0, 95.0, 1.0));

    // --- Adaptive learning ---
    private final BoolSetting useLearning = add(new BoolSetting("Use Learned Model", true));
    private final BoolSetting autoLearn = add(new BoolSetting("Auto Learn Finds", true));
    private final NumberSetting autoLearnMinConf = add(new NumberSetting("Auto Learn Conf %", 82.0, 65.0, 98.0, 1.0));

    // --- Scanning & alerts ---
    private final NumberSetting rangeChunks = add(new NumberSetting("Range (chunks)", 8.0, 2.0, 12.0, 1.0));
    private final NumberSetting chunksPerTick = add(new NumberSetting("Chunks / Tick", 4.0, 1.0, 12.0, 1.0));
    private final NumberSetting scanBudgetMs = add(new NumberSetting("Budget (ms)", 2.0, 0.5, 6.0, 0.5));
    private final NumberSetting rescanCooldownSec = add(new NumberSetting("Rescan Cooldown (s)", 25.0, 5.0, 120.0, 5.0));
    private final BoolSetting sendAlerts = add(new BoolSetting("Alerts", true));
    private final NumberSetting alertCooldownSec = add(new NumberSetting("Alert Cooldown (s)", 30.0, 5.0, 300.0, 5.0));

    // --- World-space markers ---
    private final BoolSetting showMarkers = add(new BoolSetting("World Markers", true));
    private final NumberSetting markerRange = add(new NumberSetting("Marker Range", 256.0, 32.0, 1024.0, 16.0));
    private final NumberSetting markerOpacity = add(new NumberSetting("Marker Opacity", 0.80, 0.15, 1.0, 0.05));
    private final BoolSetting showTracers = add(new BoolSetting("Tracers", false));

    private final DeepScanBrain brain = new DeepScanBrain();
    private final Map<Long, ChunkSnap> cache = new ConcurrentHashMap<>();
    private final Map<Long, Long> lastExtractMs = new ConcurrentHashMap<>();
    private final Map<Long, Long> lastAnalyzedHash = new ConcurrentHashMap<>();
    private final Map<String, Long> lastAlertedMs = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<PendingAlert> alertQueue = new ConcurrentLinkedQueue<>();
    private final AtomicInteger pendingTasks = new AtomicInteger();

    private volatile List<StoredFind> renderFinds = List.of();
    private ExecutorService worker;
    private String lastDim = "";
    private long lastSaveMs = 0L;
    private long lastGlobalAlertMs = 0L;

    private final float[] seg = new float[4];
    private final Vector4f proj = new Vector4f();

    public DeepScanModule() {
        super("DeepScan", "Flags large underground stash, farm, and gamble bases and learns from finds.", Category.MISC, false);
        instance = this;
        renderFinds = brain.allFinds();
    }

    @Override
    protected void onEnable() {
        ensureWorker();
        renderFinds = brain.allFinds();
    }

    @Override
    protected void onDisable() {
        shutdownWorker();
        brain.saveIfDirty();
        cache.clear();
        lastExtractMs.clear();
        lastAnalyzedHash.clear();
        alertQueue.clear();
    }

    public static void shutdownAndSave() {
        DeepScanModule mod = instance;
        if (mod == null) return;
        mod.shutdownWorker();
        mod.brain.save();
    }

    public StoredFind confirmNearest(MinecraftClient mc, double maxDist) {
        if (mc == null || mc.world == null || mc.player == null) return null;
        String dim = mc.world.getRegistryKey().getValue().toString();
        StoredFind out = brain.confirmNearest(dim, mc.player.getX(), mc.player.getY(), mc.player.getZ(), maxDist, System.currentTimeMillis());
        if (out != null) renderFinds = brain.allFinds();
        return out;
    }

    public StoredFind rejectNearest(MinecraftClient mc, double maxDist) {
        if (mc == null || mc.world == null || mc.player == null) return null;
        String dim = mc.world.getRegistryKey().getValue().toString();
        StoredFind out = brain.rejectNearest(dim, mc.player.getX(), mc.player.getY(), mc.player.getZ(), maxDist, System.currentTimeMillis());
        if (out != null) renderFinds = brain.allFinds();
        return out;
    }

    public void resetLearnedData() {
        brain.resetBrain();
        renderFinds = List.of();
    }

    public DeepScanBrain brain() {
        return brain;
    }

    @Override
    public void onTick(MinecraftClient mc) {
        if (!enabled() || mc == null || mc.world == null || mc.player == null) return;
        if (singleplayerOnly.get() && !Gate.ok(mc)) return;

        ensureWorker();
        drainAlerts(mc);

        String dim = mc.world.getRegistryKey().getValue().toString();
        if (!dim.equals(lastDim)) {
            lastDim = dim;
            cache.clear();
            lastExtractMs.clear();
            lastAnalyzedHash.clear();
        }

        long nowMs = System.currentTimeMillis();
        int rad = rangeChunks.get().intValue();
        int keepRad = rad + 2;
        int playerCx = (int) Math.floor(mc.player.getX()) >> 4;
        int playerCz = (int) Math.floor(mc.player.getZ()) >> 4;

        cache.keySet().removeIf(k -> outside(k, playerCx, playerCz, keepRad));
        lastExtractMs.keySet().removeIf(k -> outside(k, playerCx, playerCz, keepRad));
        lastAnalyzedHash.keySet().removeIf(k -> outside(k, playerCx, playerCz, keepRad));

        long cooldownMs = (long) (rescanCooldownSec.get() * 1000.0);
        int maxChunks = chunksPerTick.get().intValue();
        long budgetNs = (long) (scanBudgetMs.get() * 1_000_000.0);
        long startNs = System.nanoTime();
        int scanned = 0;

        List<ChunkSnap> dirty = new ArrayList<>();
        for (int[] off : SCAN_ORDER) {
            int dx = off[0], dz = off[1];
            if (Math.abs(dx) > rad || Math.abs(dz) > rad) continue;
            if (scanned >= maxChunks) break;

            int cx = playerCx + dx;
            int cz = playerCz + dz;
            if (!mc.world.getChunkManager().isChunkLoaded(cx, cz)) continue;

            long key = chunkKey(cx, cz);
            WorldChunk chunk = mc.world.getWorldChunk(new BlockPos(cx * 16, 0, cz * 16));
            long beHash = computeBeHash(chunk);
            ChunkSnap prev = cache.get(key);
            Long prevTime = lastExtractMs.get(key);

            boolean beChanged = prev != null && prev.beHash() != beHash;
            boolean stale = prevTime == null || (nowMs - prevTime) >= cooldownMs;
            if (!beChanged && !stale) continue;

            ChunkSnap fresh = extractSnap(chunk, dim, beHash);
            cache.put(key, fresh);
            lastExtractMs.put(key, nowMs);

            Long oldHash = lastAnalyzedHash.get(key);
            if (oldHash == null || oldHash != fresh.hash()) {
                lastAnalyzedHash.put(key, fresh.hash());
                dirty.add(fresh);
            }

            scanned++;
            if (scanned >= 1 && (System.nanoTime() - startNs) >= budgetNs) break;
        }

        if (!dirty.isEmpty() && pendingTasks.get() < MAX_PENDING_TASKS) {
            Map<Long, ChunkSnap> copy = new HashMap<>(cache);
            boolean doStash = detectStash.get();
            boolean doFarm = detectFarm.get();
            boolean doGamble = detectGamble.get();
            double maxY = maxUndergroundY.get();
            int minCont = minContainers.get().intValue();
            int minFarm = minFarmBlocks.get().intValue();
            double alertConf = minAlertConf.get();
            boolean learning = useLearning.get();
            boolean auto = autoLearn.get();
            double autoConf = autoLearnMinConf.get();
            boolean alertsOn = sendAlerts.get();
            long alertCdMs = (long) (alertCooldownSec.get() * 1000.0);

            pendingTasks.incrementAndGet();
            worker.execute(() -> {
                try {
                    analyzeBatch(dim, dirty, copy, doStash, doFarm, doGamble, maxY, minCont, minFarm,
                            alertConf, learning, auto, autoConf, alertsOn, alertCdMs);
                } finally {
                    pendingTasks.decrementAndGet();
                }
            });
        }

        if ((nowMs - lastSaveMs) >= 30_000L) {
            lastSaveMs = nowMs;
            brain.saveIfDirty();
        }
    }

    private void analyzeBatch(
            String dim,
            List<ChunkSnap> dirty,
            Map<Long, ChunkSnap> copy,
            boolean doStash,
            boolean doFarm,
            boolean doGamble,
            double maxY,
            int minCont,
            int minFarm,
            double alertConf,
            boolean learning,
            boolean auto,
            double autoConf,
            boolean alertsOn,
            long alertCdMs
    ) {
        long nowMs = System.currentTimeMillis();
        boolean updated = false;

        for (ChunkSnap center : dirty) {
            List<ChunkSnap> hood = new ArrayList<>(9);
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    ChunkSnap s = copy.get(chunkKey(center.cx() + dx, center.cz() + dz));
                    if (s != null) hood.add(s);
                }
            }
            Agg agg = Agg.from(hood);

            List<Candidate> cands = new ArrayList<>(3);
            if (doStash) addIfNotNull(cands, checkStash(dim, agg, maxY, minCont));
            if (doFarm) addIfNotNull(cands, checkFarm(dim, agg, maxY, minFarm));
            if (doGamble) addIfNotNull(cands, checkGamble(dim, agg, maxY));

            for (Candidate cand : cands) {
                EvalOutcome out = brain.evaluateAndStore(cand, alertConf, learning, auto, autoConf, nowMs);
                if (out.find() != null) updated = true;

                if (alertsOn && out.shouldAlert() && out.find() != null) {
                    StoredFind sf = out.find();
                    Long lastMs = lastAlertedMs.get(sf.id());
                    if (lastMs == null || (nowMs - lastMs) >= alertCdMs) {
                        lastAlertedMs.put(sf.id(), nowMs);
                        alertQueue.add(new PendingAlert(
                                sf.type(), out.finalConfidence(), out.matchPct(),
                                (int) Math.round(sf.centerX()),
                                (int) Math.round(sf.centerY()),
                                (int) Math.round(sf.centerZ()),
                                sf.summary(),
                                out.autoLearned()
                        ));
                    }
                }
            }
        }

        if (updated) {
            renderFinds = brain.allFinds();
        }
    }

    private static Candidate checkStash(String dim, Agg agg, double maxY, int minContainers) {
        int totalCont = agg.totalContainers();
        if (totalCont < minContainers && !(agg.shulkers >= 3 && totalCont >= 6)) {
            return null;
        }
        Bounds b = boundsOf(agg.containerPts);
        if (b == null || b.avgY > maxY) return null;

        int doublePairs = countDoubleChests(agg.chestPts);
        double align = alignmentRatio(agg.containerPts, 6, true);

        double score = 0.0;
        score += Math.min(34.0, (agg.chests + agg.copperChests * 1.1 + agg.barrels * 1.05 + agg.shelves * 0.9) * 1.15);
        score += Math.min(26.0, agg.shulkers * 7.5);
        score += Math.min(18.0, agg.hoppers * 2.0);
        score += Math.min(12.0, doublePairs * 0.9);
        if (align >= 0.40) score += Math.min(18.0, align * 20.0);
        if (b.avgY < 52.0) score += 8.0;

        if (agg.dungeonLike) score -= 28.0;
        else if (agg.mineshaftLike) score -= 24.0;
        else if (agg.trialLike) score -= 20.0;

        double[] feat = buildFeatures(agg, doublePairs, align, 0.0, b.avgY);
        String summary = (agg.chests + agg.copperChests) + " chests, "
                + agg.barrels + " barrels, " + agg.shulkers + " shulkers, " + agg.hoppers + " hoppers";
        return new Candidate(dim, BaseType.STASH, clamp(score, 0.0, 100.0),
                b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ, summary, feat);
    }

    private static Candidate checkFarm(String dim, Agg agg, double maxY, int minFarmBlocks) {
        int coreFarm = agg.farmland + agg.crops;
        int melonTotal = agg.melonPumpkin + agg.stems;
        if (coreFarm < minFarmBlocks && agg.caneBamboo < 28 && melonTotal < 16) {
            return null;
        }
        Bounds b = boundsOf(agg.farmPts);
        if (b == null || b.avgY > maxY) return null;

        double align = alignmentRatio(agg.farmPts, 4, true);
        if (align < 0.35 && agg.hoppers < 2 && agg.waterBlocks < 4) {
            return null;
        }

        double score = 0.0;
        score += Math.min(36.0, agg.farmland * 0.35 + agg.crops * 0.32 + agg.caneBamboo * 0.72 + melonTotal * 1.45);
        score += Math.min(18.0, agg.waterBlocks * 0.8 + agg.hoppers * 2.2 + agg.composters * 2.0);
        if (align >= 0.45) score += Math.min(20.0, align * 20.0);
        if (b.avgY < 52.0) score += 8.0;

        double[] feat = buildFeatures(agg, 0, 0.0, align, b.avgY);
        String summary = agg.farmland + " farm, " + agg.crops + " crops, "
                + agg.caneBamboo + " cane/bam, " + agg.hoppers + " hoppers";
        return new Candidate(dim, BaseType.FARM, clamp(score, 0.0, 100.0),
                b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ, summary, feat);
    }

    private static Candidate checkGamble(String dim, Agg agg, double maxY) {
        int devices = agg.dispensers + agg.droppers;
        int logic = agg.totalRedstoneLogic();
        if (devices < 3 || agg.controls < 3 || logic < 6) {
            return null;
        }

        List<int[]> stations = clusterStations(agg.stationPts, 3);
        int paired = 0;
        for (int[] st : stations) {
            if (hasNearby(agg.controlPts, st[0], st[1], st[2], 4)
                    || hasNearby(agg.redstonePts, st[0], st[1], st[2], 4)) {
                paired++;
            }
        }
        if (paired < 2) return null;

        Bounds b = boundsOf(agg.stationPts);
        if (b == null || b.avgY > maxY) return null;

        double yUniform = levelConsistency(stations);
        double score = 0.0;
        score += Math.min(28.0, paired * 8.5);
        score += Math.min(18.0, devices * 2.1);
        score += Math.min(20.0, logic * 1.1);
        score += Math.min(12.0, agg.controls * 1.6);
        if (yUniform >= 0.65) score += 10.0;
        if (b.avgY < 52.0) score += 6.0;

        double cap = (paired >= 4 && logic >= 12) ? 88.0 : 76.0;
        double[] feat = buildFeatures(agg, 0, 0.0, 0.0, b.avgY);
        String summary = paired + " bays, " + devices + " disp/drop, "
                + agg.controls + " controls, " + logic + " logic (possible)";
        return new Candidate(dim, BaseType.GAMBLE, clamp(score, 0.0, cap),
                b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ, summary, feat);
    }

    private static double[] buildFeatures(Agg agg, int doublePairs, double storAlign, double farmAlign, double avgY) {
        double[] f = new double[DeepScanBrain.FEATURE_COUNT];
        f[DeepScanBrain.F_DOUBLE_CHEST] = clamp(doublePairs / 16.0, 0.0, 1.0);
        f[DeepScanBrain.F_SHULKER] = clamp(agg.shulkers / 12.0, 0.0, 1.0);
        f[DeepScanBrain.F_BARREL_SHELF] = clamp((agg.barrels + agg.copperChests + agg.shelves) / 28.0, 0.0, 1.0);
        f[DeepScanBrain.F_HOPPER] = clamp(agg.hoppers / 20.0, 0.0, 1.0);
        f[DeepScanBrain.F_STORAGE_ALIGN] = clamp(storAlign, 0.0, 1.0);
        f[DeepScanBrain.F_FARM_SCALE] = clamp((agg.farmland + agg.crops + agg.caneBamboo + agg.melonPumpkin * 2.0) / 140.0, 0.0, 1.0);
        f[DeepScanBrain.F_FARM_INFRA] = clamp((agg.waterBlocks * 0.5 + agg.composters * 2.0 + agg.hoppers * 1.5) / 30.0, 0.0, 1.0);
        f[DeepScanBrain.F_FARM_ALIGN] = clamp(farmAlign, 0.0, 1.0);
        f[DeepScanBrain.F_DISP_DROP] = clamp((agg.dispensers + agg.droppers) / 14.0, 0.0, 1.0);
        f[DeepScanBrain.F_CONTROLS] = clamp(agg.controls / 18.0, 0.0, 1.0);
        f[DeepScanBrain.F_REDSTONE] = clamp(agg.totalRedstoneLogic() / 45.0, 0.0, 1.0);
        f[DeepScanBrain.F_DEPTH] = clamp((62.0 - avgY) / 120.0, 0.0, 1.0);
        return f;
    }

    private void drainAlerts(MinecraftClient mc) {
        long nowMs = System.currentTimeMillis();
        if (nowMs - lastGlobalAlertMs < 2000L) return;

        PendingAlert a = alertQueue.poll();
        if (a == null) return;
        lastGlobalAlertMs = nowMs;

        int dist = (int) Math.round(Math.hypot(a.x() - mc.player.getX(), a.z() - mc.player.getZ()));
        String learnTag = a.learned() ? " [LEARNED]" : "";
        String title = "DeepScan | " + a.type().label() + " " + Math.round(a.confidence())
                + "% (Match " + Math.round(a.matchPct()) + "%)" + learnTag;
        String body = a.x() + ", " + a.y() + ", " + a.z() + " (" + dist + "m) | " + a.summary();

        AlertHook hook = alertHook;
        if (hook != null) {
            hook.onAlert(title, body, a.type());
        } else {
            mc.player.sendMessage(Text.literal("[" + title + "] " + body), false);
        }
    }

    @Override
    public void renderOverlay(DrawContext ctx, MinecraftClient mc, float tickDelta) {
        if (!enabled() || !showMarkers.get() || !WorldProjection.isValid()) return;
        if (mc == null || mc.world == null || mc.player == null) return;
        if (singleplayerOnly.get() && !Gate.ok(mc)) return;

        List<StoredFind> list = renderFinds;
        if (list.isEmpty()) return;

        int sw = mc.getWindow().getScaledWidth();
        int sh = mc.getWindow().getScaledHeight();
        if (sw <= 0 || sh <= 0) return;

        String dim = mc.world.getRegistryKey().getValue().toString();
        Entity cam = mc.getCameraEntity() != null ? mc.getCameraEntity() : mc.player;
        double maxDist = markerRange.get();
        float alpha = markerOpacity.get().floatValue();
        boolean tracers = showTracers.get();

        for (StoredFind f : list) {
            if (!f.dimension().equals(dim) || f.status() == FindStatus.REJECTED) continue;

            double cx = f.centerX(), cy = f.centerY(), cz = f.centerZ();
            double dist = Math.sqrt(Math.pow(cx - cam.getX(), 2)
                    + Math.pow(cy - cam.getY(), 2) + Math.pow(cz - cam.getZ(), 2));
            if (dist > maxDist) continue;

            int baseCol = 0xFF000000 | f.type().rgb();
            int coreCol = Theme.alpha(baseCol, alpha);
            int glowCol = Theme.alpha(baseCol, alpha * 0.28f);

            drawBox(ctx, sw, sh, f.minX(), f.minY(), f.minZ(), f.maxX() + 1.0, f.maxY() + 1.0, f.maxZ() + 1.0,
                    glowCol, coreCol, 1.8f);

            if (tracers) {
                WorldProjection.toClip(cx, cy, cz, proj);
                if (proj.w >= NEAR_W) {
                    float tx = (proj.x / proj.w * 0.5f + 0.5f) * sw;
                    float ty = (0.5f - proj.y / proj.w * 0.5f) * sh;
                    if (Float.isFinite(tx) && Float.isFinite(ty)) {
                        Gfx.smoothLine(ctx, sw * 0.5f, sh * 0.90f, tx, ty, Theme.alpha(baseCol, alpha * 0.45f), 1.2f);
                    }
                }
            }

            if (mc.textRenderer != null) {
                WorldProjection.toClip(cx, f.maxY() + 1.5, cz, proj);
                if (proj.w >= NEAR_W) {
                    float sx = (proj.x / proj.w * 0.5f + 0.5f) * sw;
                    float sy = (0.5f - proj.y / proj.w * 0.5f) * sh;
                    if (Float.isFinite(sx) && Float.isFinite(sy) && sx >= 0 && sx <= sw && sy >= 0 && sy <= sh) {
                        String prefix = f.status() == FindStatus.CONFIRMED ? "[OK] " : "";
                        String line1 = prefix + f.type().label() + " " + Math.round(f.confidence())
                                + "%  M:" + Math.round(f.matchPct()) + "%";
                        String line2 = (int) Math.round(cx) + ", " + (int) Math.round(cy) + ", "
                                + (int) Math.round(cz) + " (" + Math.round(dist) + "m)";
                        int w = Math.max(mc.textRenderer.getWidth(line1), mc.textRenderer.getWidth(line2)) + 8;
                        int x0 = clampInt(Math.round(sx - w * 0.5f), 2, Math.max(2, sw - w - 2));
                        int y0 = clampInt(Math.round(sy - 22), 2, Math.max(2, sh - 22));

                        ctx.fill(x0, y0, x0 + w, y0 + 20, Theme.alpha(0xFF0D1117, Math.min(0.85f, alpha)));
                        ctx.fill(x0, y0, x0 + 2, y0 + 20, coreCol);
                        ctx.drawTextWithShadow(mc.textRenderer, line1, x0 + 5, y0 + 2, coreCol);
                        ctx.drawTextWithShadow(mc.textRenderer, line2, x0 + 5, y0 + 11, Theme.alpha(0xFFE6EDF3, alpha));
                    }
                }
            }
        }
    }

    private ChunkSnap extractSnap(WorldChunk chunk, String dim, long beHash) {
        ChunkPos cp = chunk.getPos();
        int startX = cp.getStartX();
        int startZ = cp.getStartZ();

        int chests = 0, copperChests = 0, barrels = 0, shulkers = 0, shelves = 0;
        int hoppers = 0, decoratedPots = 0;
        int farmland = 0, crops = 0, waterBlocks = 0, caneBamboo = 0;
        int melonPumpkin = 0, stems = 0, composters = 0;
        int dispensers = 0, droppers = 0, controls = 0;
        int redstoneDust = 0, repeaters = 0, comparators = 0, observers = 0;
        int pistons = 0, stickyPistons = 0, crafters = 0, redstoneMisc = 0;
        int rails = 0, cobwebs = 0, fences = 0;
        boolean hasSpawner = false, hasTrialMarker = false;

        LongBuf chestBuf = new LongBuf(MAX_SAMPLES_PER_CHUNK);
        LongBuf contBuf = new LongBuf(MAX_SAMPLES_PER_CHUNK);
        LongBuf farmBuf = new LongBuf(MAX_SAMPLES_PER_CHUNK);
        LongBuf statBuf = new LongBuf(MAX_SAMPLES_PER_CHUNK);
        LongBuf ctrlBuf = new LongBuf(MAX_SAMPLES_PER_CHUNK);
        LongBuf redBuf = new LongBuf(MAX_SAMPLES_PER_CHUNK);

        for (BlockEntity be : chunk.getBlockEntities().values()) {
            Block b = be.getCachedState().getBlock();
            BlockPos bp = be.getPos();
            long packed = packPos(bp.getX(), bp.getY(), bp.getZ());

            if (b instanceof ShulkerBoxBlock) {
                shulkers++;
                contBuf.add(packed);
            } else if (b instanceof ChestBlock) {
                if (b == Blocks.CHEST || b == Blocks.TRAPPED_CHEST) chests++;
                else copperChests++;
                chestBuf.add(packed);
                contBuf.add(packed);
            } else if (b == Blocks.BARREL) {
                barrels++;
                contBuf.add(packed);
            } else if (b instanceof ShelfBlock) {
                shelves++;
                contBuf.add(packed);
            } else if (b == Blocks.HOPPER) {
                hoppers++;
                redBuf.add(packed);
            } else if (b == Blocks.DECORATED_POT) {
                decoratedPots++;
            } else if (b == Blocks.DISPENSER) {
                dispensers++;
                statBuf.add(packed);
                redBuf.add(packed);
            } else if (b == Blocks.DROPPER) {
                droppers++;
                statBuf.add(packed);
                redBuf.add(packed);
            } else if (b == Blocks.CRAFTER) {
                crafters++;
                redBuf.add(packed);
            } else if (b == Blocks.SPAWNER) {
                hasSpawner = true;
            } else if (b == Blocks.TRIAL_SPAWNER || b == Blocks.VAULT) {
                hasTrialMarker = true;
            }
        }

        ChunkSection[] sections = chunk.getSectionArray();
        int bottomY = chunk.getBottomY();
        for (int i = 0; i < sections.length; i++) {
            ChunkSection sec = sections[i];
            if (sec == null || sec.isEmpty() || !sec.hasAny(DeepScanModule::isRelevantBlock)) {
                continue;
            }
            boolean hasFarmSignal = sec.hasAny(DeepScanModule::isFarmBlock);
            int secY = bottomY + (i << 4);

            for (int ly = 0; ly < 16; ly++) {
                int wy = secY + ly;
                for (int lx = 0; lx < 16; lx++) {
                    int wx = startX + lx;
                    for (int lz = 0; lz < 16; lz++) {
                        Block b = sec.getBlockState(lx, ly, lz).getBlock();
                        if (b == Blocks.WATER) {
                            if (hasFarmSignal) waterBlocks++;
                            continue;
                        }
                        long p = packPos(wx, wy, startZ + lz);

                        if (b == Blocks.FARMLAND) {
                            farmland++;
                            farmBuf.add(p);
                        } else if (b == Blocks.WHEAT || b == Blocks.CARROTS || b == Blocks.POTATOES
                                || b == Blocks.BEETROOTS || b == Blocks.NETHER_WART) {
                            crops++;
                            farmBuf.add(p);
                        } else if (b == Blocks.SUGAR_CANE || b == Blocks.BAMBOO) {
                            caneBamboo++;
                            farmBuf.add(p);
                        } else if (b == Blocks.MELON || b == Blocks.PUMPKIN) {
                            melonPumpkin++;
                            farmBuf.add(p);
                        } else if (b == Blocks.MELON_STEM || b == Blocks.ATTACHED_MELON_STEM
                                || b == Blocks.PUMPKIN_STEM || b == Blocks.ATTACHED_PUMPKIN_STEM) {
                            stems++;
                            farmBuf.add(p);
                        } else if (b == Blocks.COMPOSTER) {
                            composters++;
                        } else if (b == Blocks.REDSTONE_WIRE) {
                            redstoneDust++;
                            redBuf.add(p);
                        } else if (b == Blocks.REPEATER) {
                            repeaters++;
                            redBuf.add(p);
                        } else if (b == Blocks.COMPARATOR) {
                            comparators++;
                            redBuf.add(p);
                        } else if (b == Blocks.OBSERVER) {
                            observers++;
                            redBuf.add(p);
                        } else if (b == Blocks.PISTON) {
                            pistons++;
                            redBuf.add(p);
                        } else if (b == Blocks.STICKY_PISTON) {
                            stickyPistons++;
                            redBuf.add(p);
                        } else if (b == Blocks.REDSTONE_TORCH || b == Blocks.REDSTONE_WALL_TORCH
                                || b == Blocks.REDSTONE_BLOCK || b == Blocks.TARGET) {
                            redstoneMisc++;
                            redBuf.add(p);
                        } else if (b == Blocks.LEVER || b == Blocks.STONE_BUTTON || b == Blocks.OAK_BUTTON
                                || b == Blocks.NOTE_BLOCK || b == Blocks.REDSTONE_LAMP
                                || b == Blocks.LECTERN || b == Blocks.TRIPWIRE_HOOK) {
                            controls++;
                            ctrlBuf.add(p);
                        } else if (b == Blocks.RAIL) {
                            rails++;
                        } else if (b == Blocks.COBWEB) {
                            cobwebs++;
                        } else if (b == Blocks.OAK_FENCE || b == Blocks.DARK_OAK_FENCE) {
                            fences++;
                        }
                    }
                }
            }
        }

        long hash = beHash;
        hash = hash * 31L + farmland + (crops << 5) + (caneBamboo << 10);
        hash = hash * 31L + redstoneDust + (repeaters << 4) + (comparators << 8) + (observers << 12);
        hash = hash * 31L + pistons + (stickyPistons << 4) + (dispensers << 8) + (droppers << 12);
        hash = hash * 31L + controls + (rails << 6) + (melonPumpkin << 12);

        return new ChunkSnap(
                cp.x, cp.z, dim, hash, beHash,
                chests, copperChests, barrels, shulkers, shelves, hoppers, decoratedPots,
                farmland, crops, waterBlocks, caneBamboo, melonPumpkin, stems, composters,
                dispensers, droppers, controls, redstoneDust, repeaters, comparators, observers,
                pistons, stickyPistons, crafters, redstoneMisc,
                rails, cobwebs, fences, hasSpawner, hasTrialMarker,
                chestBuf.toArray(), contBuf.toArray(), farmBuf.toArray(),
                statBuf.toArray(), ctrlBuf.toArray(), redBuf.toArray()
        );
    }

    private void drawBox(DrawContext ctx, int sw, int sh,
                         double x0, double y0, double z0,
                         double x1, double y1, double z1,
                         int feather, int core, float w) {
        drawSeg(ctx, sw, sh, x0, y0, z0, x1, y0, z0, feather, core, w);
        drawSeg(ctx, sw, sh, x1, y0, z0, x1, y0, z1, feather, core, w);
        drawSeg(ctx, sw, sh, x1, y0, z1, x0, y0, z1, feather, core, w);
        drawSeg(ctx, sw, sh, x0, y0, z1, x0, y0, z0, feather, core, w);
        drawSeg(ctx, sw, sh, x0, y1, z0, x1, y1, z0, feather, core, w);
        drawSeg(ctx, sw, sh, x1, y1, z0, x1, y1, z1, feather, core, w);
        drawSeg(ctx, sw, sh, x1, y1, z1, x0, y1, z1, feather, core, w);
        drawSeg(ctx, sw, sh, x0, y1, z1, x0, y1, z0, feather, core, w);
        drawSeg(ctx, sw, sh, x0, y0, z0, x0, y1, z0, feather, core, w);
        drawSeg(ctx, sw, sh, x1, y0, z0, x1, y1, z0, feather, core, w);
        drawSeg(ctx, sw, sh, x1, y0, z1, x1, y1, z1, feather, core, w);
        drawSeg(ctx, sw, sh, x0, y0, z1, x0, y1, z1, feather, core, w);
    }

    private void drawSeg(DrawContext ctx, int sw, int sh,
                         double x0, double y0, double z0,
                         double x1, double y1, double z1,
                         int feather, int core, float w) {
        if (!WorldProjection.clipSegment(x0, y0, z0, x1, y1, z1, sw, sh, seg)) return;
        if (Math.hypot(seg[2] - seg[0], seg[3] - seg[1]) < 0.35) return;
        Gfx.smoothLine(ctx, seg[0], seg[1], seg[2], seg[3], feather, w + 2.0f);
        Gfx.smoothLine(ctx, seg[0], seg[1], seg[2], seg[3], core, w);
    }

    private static boolean isFarmBlock(BlockState state) {
        Block b = state.getBlock();
        return b == Blocks.FARMLAND || b == Blocks.WHEAT || b == Blocks.CARROTS
                || b == Blocks.POTATOES || b == Blocks.BEETROOTS || b == Blocks.NETHER_WART
                || b == Blocks.SUGAR_CANE || b == Blocks.BAMBOO || b == Blocks.MELON
                || b == Blocks.PUMPKIN || b == Blocks.MELON_STEM || b == Blocks.PUMPKIN_STEM
                || b == Blocks.ATTACHED_MELON_STEM || b == Blocks.ATTACHED_PUMPKIN_STEM;
    }

    private static boolean isRelevantBlock(BlockState state) {
        if (isFarmBlock(state)) return true;
        Block b = state.getBlock();
        return b == Blocks.COMPOSTER || b == Blocks.REDSTONE_WIRE || b == Blocks.REPEATER
                || b == Blocks.COMPARATOR || b == Blocks.OBSERVER || b == Blocks.PISTON
                || b == Blocks.STICKY_PISTON || b == Blocks.REDSTONE_TORCH || b == Blocks.REDSTONE_WALL_TORCH
                || b == Blocks.REDSTONE_BLOCK || b == Blocks.TARGET || b == Blocks.LEVER
                || b == Blocks.STONE_BUTTON || b == Blocks.OAK_BUTTON || b == Blocks.NOTE_BLOCK
                || b == Blocks.REDSTONE_LAMP || b == Blocks.LECTERN || b == Blocks.TRIPWIRE_HOOK
                || b == Blocks.RAIL || b == Blocks.COBWEB || b == Blocks.OAK_FENCE || b == Blocks.DARK_OAK_FENCE;
    }

    private static long computeBeHash(WorldChunk chunk) {
        long h = 17L;
        h = h * 31L + chunk.getBlockEntities().size();
        for (BlockEntity be : chunk.getBlockEntities().values()) {
            h ^= be.getPos().asLong() * 0x9E3779B97F4A7C15L;
            h = h * 31L + System.identityHashCode(be.getCachedState().getBlock());
        }
        return h;
    }

    private static int countDoubleChests(long[] pts) {
        Set<Long> set = new HashSet<>(pts.length * 2 + 1);
        for (long p : pts) set.add(p);
        int pairs = 0;
        for (long p : pts) {
            int x = unpackX(p), y = unpackY(p), z = unpackZ(p);
            if (set.contains(packPos(x + 1, y, z))) pairs++;
            if (set.contains(packPos(x, y, z + 1))) pairs++;
        }
        return pairs;
    }

    private static double alignmentRatio(long[] pts, int maxDist, boolean sameY) {
        int n = Math.min(pts.length, 320);
        if (n < 3) return 0.0;
        int aligned = 0;
        for (int i = 0; i < n; i++) {
            int xi = unpackX(pts[i]), yi = unpackY(pts[i]), zi = unpackZ(pts[i]);
            for (int j = 0; j < n; j++) {
                if (i == j) continue;
                int xj = unpackX(pts[j]), yj = unpackY(pts[j]), zj = unpackZ(pts[j]);
                if (sameY && Math.abs(yi - yj) > 1) continue;
                if ((xi == xj && zi != zj && Math.abs(zi - zj) <= maxDist)
                        || (zi == zj && xi != xj && Math.abs(xi - xj) <= maxDist)) {
                    aligned++;
                    break;
                }
            }
        }
        return aligned / (double) n;
    }

    private static List<int[]> clusterStations(long[] pts, int radius) {
        List<int[]> list = new ArrayList<>();
        for (long p : pts) {
            int x = unpackX(p), y = unpackY(p), z = unpackZ(p);
            boolean merged = false;
            for (int[] st : list) {
                if (Math.abs(st[0] - x) + Math.abs(st[1] - y) + Math.abs(st[2] - z) <= radius) {
                    merged = true;
                    break;
                }
            }
            if (!merged) list.add(new int[]{x, y, z});
        }
        return list;
    }

    private static boolean hasNearby(long[] pts, int x, int y, int z, int dist) {
        for (long p : pts) {
            if (Math.abs(unpackX(p) - x) <= dist
                    && Math.abs(unpackY(p) - y) <= dist
                    && Math.abs(unpackZ(p) - z) <= dist) {
                return true;
            }
        }
        return false;
    }

    private static double levelConsistency(List<int[]> stations) {
        if (stations.isEmpty()) return 0.0;
        Map<Integer, Integer> counts = new HashMap<>();
        int best = 0;
        for (int[] st : stations) {
            int c = counts.merge(st[1], 1, Integer::sum);
            if (c > best) best = c;
        }
        return best / (double) stations.size();
    }

    private static Bounds boundsOf(long[] pts) {
        if (pts.length == 0) return null;
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        double sumY = 0.0;
        for (long p : pts) {
            int x = unpackX(p), y = unpackY(p), z = unpackZ(p);
            sumY += y;
            if (x < minX) minX = x;
            if (y < minY) minY = y;
            if (z < minZ) minZ = z;
            if (x > maxX) maxX = x;
            if (y > maxY) maxY = y;
            if (z > maxZ) maxZ = z;
        }
        return new Bounds(minX, minY, minZ, maxX, maxY, maxZ, sumY / pts.length);
    }

    private void ensureWorker() {
        if (worker == null || worker.isShutdown()) {
            worker = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "JernClient-DeepScan");
                t.setDaemon(true);
                return t;
            });
        }
    }

    private void shutdownWorker() {
        if (worker != null) {
            worker.shutdownNow();
            worker = null;
        }
        pendingTasks.set(0);
    }

    private static void addIfNotNull(List<Candidate> list, Candidate c) {
        if (c != null) list.add(c);
    }

    private static long chunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }

    private static boolean outside(long k, int cx, int cz, int rad) {
        return Math.abs((int) (k >> 32) - cx) > rad || Math.abs((int) k - cz) > rad;
    }

    private static long packPos(int x, int y, int z) {
        return (((long) (x & 0x3FFFFFF)) << 38) | (((long) (z & 0x3FFFFFF)) << 12) | (y & 0xFFFL);
    }

    private static int unpackX(long p) {
        return (int) (p >> 38);
    }

    private static int unpackZ(long p) {
        return (int) ((p << 26) >> 38);
    }

    private static int unpackY(long p) {
        return (int) ((p << 52) >> 52);
    }

    private static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static int clampInt(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static final class LongBuf {
        private final long[] arr;
        private int size;

        LongBuf(int cap) {
            this.arr = new long[cap];
        }

        void add(long v) {
            if (size < arr.length) arr[size++] = v;
        }

        long[] toArray() {
            return Arrays.copyOf(arr, size);
        }
    }

    private static final class Agg {
        int chests, copperChests, barrels, shulkers, shelves, hoppers;
        int farmland, crops, waterBlocks, caneBamboo, melonPumpkin, stems, composters;
        int dispensers, droppers, controls;
        int redstoneDust, repeaters, comparators, observers, pistons, stickyPistons, crafters, redstoneMisc;
        boolean dungeonLike, mineshaftLike, trialLike;
        long[] chestPts, containerPts, farmPts, stationPts, controlPts, redstonePts;

        int totalContainers() {
            return chests + copperChests + barrels + shulkers + shelves;
        }

        int totalRedstoneLogic() {
            return redstoneDust + repeaters + comparators + observers
                    + pistons + stickyPistons + crafters + redstoneMisc;
        }

        static Agg from(List<ChunkSnap> list) {
            Agg a = new Agg();
            List<long[]> ch = new ArrayList<>(), co = new ArrayList<>(), fa = new ArrayList<>(),
                    st = new ArrayList<>(), ct = new ArrayList<>(), re = new ArrayList<>();
            for (ChunkSnap s : list) {
                a.chests += s.chests();
                a.copperChests += s.copperChests();
                a.barrels += s.barrels();
                a.shulkers += s.shulkers();
                a.shelves += s.shelves();
                a.hoppers += s.hoppers();
                a.farmland += s.farmland();
                a.crops += s.crops();
                a.waterBlocks += s.waterBlocks();
                a.caneBamboo += s.caneBamboo();
                a.melonPumpkin += s.melonPumpkin();
                a.stems += s.stems();
                a.composters += s.composters();
                a.dispensers += s.dispensers();
                a.droppers += s.droppers();
                a.controls += s.controls();
                a.redstoneDust += s.redstoneDust();
                a.repeaters += s.repeaters();
                a.comparators += s.comparators();
                a.observers += s.observers();
                a.pistons += s.pistons();
                a.stickyPistons += s.stickyPistons();
                a.crafters += s.crafters();
                a.redstoneMisc += s.redstoneMisc();
                if (s.dungeonLike()) a.dungeonLike = true;
                if (s.mineshaftLike()) a.mineshaftLike = true;
                if (s.trialLike()) a.trialLike = true;
                ch.add(s.chestPts());
                co.add(s.containerPts());
                fa.add(s.farmPts());
                st.add(s.stationPts());
                ct.add(s.controlPts());
                re.add(s.redstonePts());
            }
            a.chestPts = merge(ch);
            a.containerPts = merge(co);
            a.farmPts = merge(fa);
            a.stationPts = merge(st);
            a.controlPts = merge(ct);
            a.redstonePts = merge(re);
            return a;
        }

        private static long[] merge(List<long[]> arrays) {
            int total = 0;
            for (long[] arr : arrays) total += arr.length;
            long[] out = new long[Math.min(total, MAX_COMBINED_SAMPLES)];
            int idx = 0;
            for (long[] arr : arrays) {
                for (long v : arr) {
                    if (idx >= out.length) return out;
                    out[idx++] = v;
                }
            }
            return out;
        }
    }
}
