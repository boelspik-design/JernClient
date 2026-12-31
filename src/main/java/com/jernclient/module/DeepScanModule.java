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
import net.minecraft.block.ButtonBlock;
import net.minecraft.block.ChestBlock;
import net.minecraft.block.ShelfBlock;
import net.minecraft.block.ShulkerBoxBlock;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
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
 * DeepScan v3: separates natural ocean kelp from real underground/automated
 * kelp farms using roof detection + mandatory farm-hardware gates, while
 * keeping STASH/GAMBLE arbitration safe underneath oceans.
 */
public final class DeepScanModule extends Module implements HudOverlay {
    public static volatile DeepScanModule instance;

    @FunctionalInterface
    public interface AlertHook {
        void onAlert(String title, String body, BaseType type);
    }

    public static volatile AlertHook alertHook;

    private static final int MAX_RANGE = 12;
    private static final int MAX_SAMPLES_PER_CHUNK = 240;
    private static final int MAX_COMBINED_SAMPLES = 1080;
    private static final int MAX_PENDING_TASKS = 3;
    private static final int MAX_ROOF_CHECK_DIST = 32;
    private static final int UNSET_COL_Y = Integer.MIN_VALUE;
    private static final int NO_ROOF_Y = Integer.MIN_VALUE + 1;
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

    private static final class BoundsAcc {
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        double sumY = 0.0;
        int count = 0;

        void add(int x, int y, int z) {
            if (x < minX) minX = x;
            if (y < minY) minY = y;
            if (z < minZ) minZ = z;
            if (x > maxX) maxX = x;
            if (y > maxY) maxY = y;
            if (z > maxZ) maxZ = z;
            sumY += y;
            count++;
        }

        void merge(BoundsAcc other) {
            if (other == null || other.count == 0) return;
            if (other.minX < minX) minX = other.minX;
            if (other.minY < minY) minY = other.minY;
            if (other.minZ < minZ) minZ = other.minZ;
            if (other.maxX > maxX) maxX = other.maxX;
            if (other.maxY > maxY) maxY = other.maxY;
            if (other.maxZ > maxZ) maxZ = other.maxZ;
            sumY += other.sumY;
            count += other.count;
        }

        boolean valid() {
            return count > 0;
        }

        double avgY() {
            return count > 0 ? sumY / count : 0.0;
        }
    }

    private record ChunkSnap(
            int cx, int cz, String dim, long hash, long beHash,
            int chests, int copperChests, int barrels, int shulkers, int shelves,
            int hoppers, int smelters,
            int farmland, int crops, int caneBamboo, int melonPumpkin, int stems,
            int roofedKelp, int openKelp, int seagrass, int cactus, int miscPlants,
            int waterBlocks, int iceBlocks, int composters,
            int dispensers, int droppers, int controls,
            int redstoneDust, int repeaters, int comparators, int observers,
            int pistons, int stickyPistons, int crafters, int redstoneMisc,
            int normalRails, int poweredRails, int cobwebs, int fences,
            boolean hasSpawner, boolean hasTrialMarker,
            BoundsAcc contBounds, BoundsAcc farmBounds, BoundsAcc stationBounds,
            long[] chestPts, long[] containerPts, long[] farmPts,
            long[] stationPts, long[] controlPts, long[] redstonePts
    ) {
        int totalContainers() {
            return chests + copperChests + barrels + shulkers + shelves;
        }
    }

    private record PendingAlert(BaseType type, String archetype, double confidence, double matchPct,
                                int x, int y, int z, String summary, boolean learned) {}

    private record LabelCard(
            StoredFind find,
            double dist,
            float anchorX,
            float anchorY,
            int x0,
            int y0,
            int w,
            int h,
            String archetype,
            String confText,
            String coordsLine,
            String distText,
            String detailLine,
            int baseRgb,
            int accentRgb
    ) {
        LabelCard withY(int newY) {
            return new LabelCard(find, dist, anchorX, anchorY, x0, newY, w, h,
                    archetype, confText, coordsLine, distText, detailLine, baseRgb, accentRgb);
        }
    }

    // --- Scope & categories ---
    private final BoolSetting singleplayerOnly = add(new BoolSetting("Singleplayer Only", false));
    private final BoolSetting detectStash = add(new BoolSetting("Detect Stashes", true));
    private final BoolSetting detectFarm = add(new BoolSetting("Detect Farms", true));
    private final BoolSetting detectGamble = add(new BoolSetting("Detect Gamble", true));
    private final NumberSetting maxUndergroundY = add(new NumberSetting("Max Base Y", 52.0, -32.0, 320.0, 4.0));

    // --- Hard large-base gates ---
    private final NumberSetting minContainers = add(new NumberSetting("Min Stash Containers", 12.0, 6.0, 64.0, 1.0));
    private final NumberSetting minFarmBlocks = add(new NumberSetting("Min Farm Blocks", 32.0, 12.0, 200.0, 4.0));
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

    // --- Upgraded visuals ---
    private final BoolSetting showMarkers = add(new BoolSetting("World Markers", true));
    private final BoolSetting cornerBrackets = add(new BoolSetting("Corner Brackets", true));
    private final BoolSetting scanSweep = add(new BoolSetting("Scan Sweep", true));
    private final BoolSetting beaconBeam = add(new BoolSetting("Beacon Beam", true));
    private final BoolSetting cardDetails = add(new BoolSetting("Card Details", true));
    private final NumberSetting markerRange = add(new NumberSetting("Marker Range", 256.0, 32.0, 1024.0, 16.0));
    private final NumberSetting markerOpacity = add(new NumberSetting("Marker Opacity", 0.88, 0.20, 1.0, 0.04));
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
        super("DeepScan", "Flags large underground farm, stash, and gamble bases with sleek 3D visuals.", Category.MISC, false);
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

            Candidate farmCand = checkFarm(dim, agg, maxY, minFarm);
            Candidate stashCand = checkStash(dim, agg, maxY, minCont, farmCand != null);
            Candidate gambleCand = checkGamble(dim, agg, maxY, farmCand != null);

            Candidate chosen = arbitrate(farmCand, stashCand, gambleCand, agg, doFarm, doStash, doGamble);
            if (chosen == null) continue;

            EvalOutcome out = brain.evaluateAndStore(chosen, alertConf, learning, auto, autoConf, nowMs);
            if (out.find() != null) updated = true;

            if (alertsOn && out.shouldAlert() && out.find() != null) {
                StoredFind sf = out.find();
                Long lastMs = lastAlertedMs.get(sf.id());
                if (lastMs == null || (nowMs - lastMs) >= alertCdMs) {
                    lastAlertedMs.put(sf.id(), nowMs);
                    alertQueue.add(new PendingAlert(
                            sf.type(), sf.archetype(), out.finalConfidence(), out.matchPct(),
                            (int) Math.round(sf.centerX()),
                            (int) Math.round(sf.centerY()),
                            (int) Math.round(sf.centerZ()),
                            sf.summary(),
                            out.autoLearned()
                    ));
                }
            }
        }

        if (updated) {
            renderFinds = brain.allFinds();
        }
    }

    private static Candidate arbitrate(
            Candidate farm, Candidate stash, Candidate gamble, Agg agg,
            boolean allowFarm, boolean allowStash, boolean allowGamble
    ) {
        if (farm != null && farm.baseConfidence() >= 58.0) {
            boolean trueShulkerVault = stash != null && agg.shulkers >= 12 && agg.effectiveFarmPlants() < 20;
            if (!trueShulkerVault) {
                return allowFarm ? farm : null;
            }
            return allowStash ? stash : null;
        }

        Candidate best = null;
        if (allowFarm && farm != null) best = farm;
        if (allowStash && stash != null && (best == null || stash.baseConfidence() > best.baseConfidence())) {
            best = stash;
        }
        if (allowGamble && gamble != null && (best == null || gamble.baseConfidence() > best.baseConfidence())) {
            best = gamble;
        }
        return best;
    }

    /**
     * Detects crop/melon/cane/bamboo farms, roofed underground kelp farms
     * (with real farm hardware), and automated redstone farms — while rejecting
     * natural ocean kelp and wild cave dripstone/moss/mushrooms.
     */
    private static Candidate checkFarm(String dim, Agg agg, double maxY, int minFarmBlocks) {
        int auto = agg.totalAutomation();
        int coreFarm = agg.farmland + agg.crops;
        int melonTotal = agg.melonPumpkin + agg.stems;
        int nonKelpWildProof = agg.coreNonKelpPlants();
        boolean hasHardware = agg.hasFarmHardware();
        boolean kelpFarmScale = agg.hasKelpFarm();
        int effectiveKelp = agg.effectiveKelp();

        boolean miscPlantScale = agg.miscPlants >= 22 && hasHardware;
        boolean cactusScale = agg.cactus >= 18 && (hasHardware || agg.hoppers >= 1);

        boolean plantScale = coreFarm >= minFarmBlocks
                || agg.caneBamboo >= 22
                || melonTotal >= 14
                || cactusScale
                || miscPlantScale
                || nonKelpWildProof >= Math.max(minFarmBlocks, 34);

        boolean autoScale = auto >= 14 && (agg.hoppers >= 4 || agg.poweredRails >= 5
                || agg.waterBlocks >= 8 || (agg.dispensers + agg.droppers) >= 4
                || agg.crafters >= 2 || nonKelpWildProof >= 6 || effectiveKelp >= 6 || agg.smelters >= 6);

        boolean megaCollectionFarm = agg.hoppers >= 18 && (agg.smelters >= 8
                || agg.poweredRails >= 6 || agg.crafters >= 3 || agg.iceBlocks >= 10
                || nonKelpWildProof >= 10 || effectiveKelp >= 10);

        if (!plantScale && !kelpFarmScale && !autoScale && !megaCollectionFarm) {
            return null;
        }

        BoundsAcc b = agg.farmBounds;
        if (!b.valid() || b.avgY() > maxY) return null;

        double align = alignmentRatio(agg.farmPts, 6, true);
        if (!autoScale && !megaCollectionFarm && !kelpFarmScale && align < 0.30 && agg.hoppers < 2 && agg.waterBlocks < 4) {
            return null;
        }

        int miscForScore = hasHardware ? agg.miscPlants : 0;
        double score = 0.0;
        score += Math.min(34.0,
                agg.farmland * 0.38 + agg.crops * 0.36 + agg.caneBamboo * 0.78
                        + melonTotal * 1.40 + effectiveKelp * 0.72 + agg.cactus * 0.80 + miscForScore * 0.65);
        score += Math.min(32.0,
                auto * 1.15 + agg.poweredRails * 1.6 + agg.smelters * 1.45 + agg.crafters * 2.5);
        // Water capped tightly so oceans never inflate confidence.
        score += Math.min(18.0,
                Math.min(8.0, agg.waterBlocks * 0.08) + agg.hoppers * 1.25 + agg.composters * 1.8 + agg.iceBlocks * 0.8);
        if (align >= 0.40) score += Math.min(16.0, align * 18.0);
        if (b.avgY() < 52.0) score += 8.0;

        String arch;
        if (kelpFarmScale || (agg.smelters >= 10 && agg.waterBlocks >= 8 && agg.roofedKelp >= 6)) {
            arch = "KELP FARM";
        } else if (melonTotal >= 14) {
            arch = "MELON/PUMP";
        } else if (agg.caneBamboo >= 22) {
            arch = "CANE/BAMBOO";
        } else if (auto >= 16) {
            arch = "AUTO FARM";
        } else if (agg.smelters >= 10) {
            arch = "SMELTER";
        } else {
            arch = "CROP FARM";
        }

        int doublePairs = countDoubleChests(agg.chestPts);
        double[] feat = buildFeatures(agg, doublePairs, 0.0, align, b.avgY());
        String summary;
        if ("KELP FARM".equals(arch)) {
            summary = auto + " auto · " + agg.hoppers + " hop · " + effectiveKelp + " kelp"
                    + (agg.smelters > 0 ? " · " + agg.smelters + " smelt" : "");
        } else if (auto > 0) {
            summary = auto + " auto · " + agg.hoppers + " hop · "
                    + (nonKelpWildProof > 0 ? nonKelpWildProof + " crops" : agg.smelters + " smelt");
        } else {
            summary = nonKelpWildProof + " crops · " + Math.min(agg.waterBlocks, 999) + " water · " + agg.hoppers + " hop";
        }

        return new Candidate(dim, BaseType.FARM, arch, clamp(score, 0.0, 100.0),
                b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ, summary, feat);
    }

    /** Hard-gated STASH detector: ignores dungeons, farm rooms, yet still finds stashes under oceans. */
    private static Candidate checkStash(String dim, Agg agg, double maxY, int minContainers, boolean farmPresent) {
        int totalCont = agg.totalContainers();
        if (totalCont < minContainers && !(agg.shulkers >= 3 && totalCont >= 6)) {
            return null;
        }
        BoundsAcc b = agg.contBounds;
        if (!b.valid() || b.avgY() > maxY) return null;

        int plants = agg.effectiveFarmPlants();
        int auto = agg.totalAutomation();

        if (agg.shulkers < 4 && (plants >= 14 || auto >= 12 || agg.poweredRails >= 6 || agg.smelters >= 8)) {
            return null;
        }
        if (farmPresent && agg.shulkers < 12) {
            return null;
        }

        int doublePairs = countDoubleChests(agg.chestPts);
        double align = alignmentRatio(agg.containerPts, 6, true);

        double score = 0.0;
        score += Math.min(34.0, (agg.chests + agg.copperChests * 1.1 + agg.barrels * 1.05 + agg.shelves * 0.9) * 1.15);
        score += Math.min(30.0, agg.shulkers * 7.5);
        score += Math.min(16.0, agg.hoppers * 1.5);
        score += Math.min(12.0, doublePairs * 0.9);
        if (align >= 0.40) score += Math.min(16.0, align * 18.0);
        if (b.avgY() < 52.0) score += 6.0;

        if (auto >= 6) score -= Math.min(28.0, auto * 1.8);
        if (plants >= 8) score -= Math.min(24.0, plants * 1.1);
        if (agg.dungeonLike()) score -= 28.0;
        else if (agg.mineshaftLike()) score -= 24.0;
        else if (agg.trialLike()) score -= 20.0;

        if (score < 40.0) return null;

        String arch = agg.shulkers >= 6 ? "SHULKER VAULT" : (doublePairs >= 8 ? "CHEST STASH" : "STORAGE");
        double[] feat = buildFeatures(agg, doublePairs, align, 0.0, b.avgY());
        String summary = (agg.chests + agg.copperChests) + " ch · " + agg.barrels + " brl · "
                + agg.shulkers + " shulk · " + agg.hoppers + " hop";

        return new Candidate(dim, BaseType.STASH, arch, clamp(score, 0.0, 100.0),
                b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ, summary, feat);
    }

    /** Hard-gated GAMBLE detector: requires real controls near dispenser/dropper bays. */
    private static Candidate checkGamble(String dim, Agg agg, double maxY, boolean farmPresent) {
        if (farmPresent) return null;
        if (agg.effectiveFarmPlants() >= 10) return null;
        if (agg.pistons + agg.stickyPistons >= 10) return null;
        if (agg.observers >= 12) return null;
        if (agg.poweredRails >= 6) return null;
        if (agg.smelters >= 6) return null;
        if (agg.hoppers >= 16 && agg.controls < 6) return null;

        int devices = agg.dispensers + agg.droppers;
        int logic = agg.totalRedstoneLogic();
        if (devices < 3 || agg.controls < 3 || logic < 6) {
            return null;
        }

        List<int[]> stations = clusterStations(agg.stationPts, 3);
        int paired = 0;
        for (int[] st : stations) {
            if (hasNearby(agg.controlPts, st[0], st[1], st[2], 4)) {
                paired++;
            }
        }
        if (paired < 2) return null;

        BoundsAcc b = agg.stationBounds;
        if (!b.valid() || b.avgY() > maxY) return null;

        double yUniform = levelConsistency(stations);
        double score = 0.0;
        score += Math.min(28.0, paired * 8.5);
        score += Math.min(18.0, devices * 2.0);
        score += Math.min(18.0, logic * 1.0);
        score += Math.min(14.0, agg.controls * 2.2);
        if (yUniform >= 0.65) score += 10.0;
        if (b.avgY() < 52.0) score += 6.0;

        double cap = (paired >= 4 && logic >= 12) ? 88.0 : 76.0;
        String arch = paired >= 4 ? "CASINO HALL" : "DISPENSER BAY";
        double[] feat = buildFeatures(agg, 0, 0.0, 0.0, b.avgY());
        String summary = paired + " bays · " + devices + " disp · " + agg.controls + " btn · " + logic + " logic";

        return new Candidate(dim, BaseType.GAMBLE, arch, clamp(score, 0.0, cap),
                b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ, summary, feat);
    }

    private static double[] buildFeatures(Agg agg, int doublePairs, double storAlign, double farmAlign, double avgY) {
        double[] f = new double[DeepScanBrain.FEATURE_COUNT];
        f[DeepScanBrain.F_DOUBLE_CHEST] = clamp(doublePairs / 16.0, 0.0, 1.0);
        f[DeepScanBrain.F_SHULKER] = clamp(agg.shulkers / 12.0, 0.0, 1.0);
        f[DeepScanBrain.F_BARREL_SHELF] = clamp((agg.barrels + agg.copperChests + agg.shelves) / 28.0, 0.0, 1.0);
        f[DeepScanBrain.F_HOPPER] = clamp(agg.hoppers / 24.0, 0.0, 1.0);
        f[DeepScanBrain.F_STORAGE_ALIGN] = clamp(storAlign, 0.0, 1.0);
        f[DeepScanBrain.F_FARM_PLANT] = clamp(agg.effectiveFarmPlants() / 120.0, 0.0, 1.0);
        f[DeepScanBrain.F_FARM_AUTO] = clamp((agg.totalAutomation() * 1.2 + agg.poweredRails * 1.5
                + agg.smelters * 1.4 + agg.crafters * 2.0
                + Math.min(40, agg.waterBlocks) * 0.25 + agg.iceBlocks * 0.8) / 70.0, 0.0, 1.0);
        f[DeepScanBrain.F_FARM_ALIGN] = clamp(farmAlign, 0.0, 1.0);
        f[DeepScanBrain.F_DISP_DROP] = clamp((agg.dispensers + agg.droppers) / 14.0, 0.0, 1.0);
        f[DeepScanBrain.F_CONTROLS] = clamp(agg.controls / 14.0, 0.0, 1.0);
        f[DeepScanBrain.F_REDSTONE] = clamp(agg.totalRedstoneLogic() / 50.0, 0.0, 1.0);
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
        String title = "DeepScan | " + a.archetype() + " " + Math.round(a.confidence())
                + "% (M:" + Math.round(a.matchPct()) + "%)" + learnTag;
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
        double camX = cam.getX(), camY = cam.getY(), camZ = cam.getZ();
        double maxDist = markerRange.get();
        float baseOpacity = markerOpacity.get().floatValue();
        boolean useBrackets = cornerBrackets.get();
        boolean useSweep = scanSweep.get();
        boolean useBeam = beaconBeam.get();
        boolean useTracers = showTracers.get();
        boolean showDetails = cardDetails.get();

        double timeSec = (System.currentTimeMillis() % 60_000L) / 1000.0;
        List<LabelCard> cards = new ArrayList<>();

        for (StoredFind f : list) {
            if (!f.dimension().equals(dim) || f.status() == FindStatus.REJECTED) continue;

            double cx = f.centerX(), cy = f.centerY(), cz = f.centerZ();
            double dist = Math.sqrt((cx - camX) * (cx - camX) + (cy - camY) * (cy - camY) + (cz - camZ) * (cz - camZ));
            if (dist > maxDist) continue;

            float distFade = dist > maxDist * 0.78
                    ? clamp01((float) ((maxDist - dist) / (maxDist * 0.22)))
                    : 1.0f;
            float alpha = baseOpacity * (0.25f + 0.75f * distFade);

            int baseRgb = 0xFF000000 | f.type().rgb();
            int accentRgb = 0xFF000000 | f.type().accentRgb();
            int white = 0xFFFFFFFF;

            double x0 = f.minX(), y0 = f.minY(), z0 = f.minZ();
            double x1 = f.maxX() + 1.0, y1 = f.maxY() + 1.0, z1 = f.maxZ() + 1.0;

            drawDepthWireBox(ctx, sw, sh, x0, y0, z0, x1, y1, z1, camX, camY, camZ, dist, baseRgb, alpha);
            drawGroundFrame(ctx, sw, sh, x0, y0, z0, x1, z1, baseRgb, alpha * 0.45f);

            if (useSweep && (y1 - y0) >= 1.5) {
                double phase = ((timeSec * 0.28) + (f.id().hashCode() & 0xFF) * 0.01) % 1.0;
                double wave = 0.5 - 0.5 * Math.cos(phase * Math.PI * 2.0);
                double trailPhase = (phase + 0.94) % 1.0;
                double trailWave = 0.5 - 0.5 * Math.cos(trailPhase * Math.PI * 2.0);

                float edgeFade = (float) Math.sin(wave * Math.PI);
                double sy = y0 + (y1 - y0) * (0.04 + 0.92 * wave);
                double ty = y0 + (y1 - y0) * (0.04 + 0.92 * trailWave);

                drawHorizLoop(ctx, sw, sh, x0, ty, z0, x1, z1, baseRgb, alpha * 0.16f * edgeFade, 1.0f);
                drawHorizLoop(ctx, sw, sh, x0, sy, z0, x1, z1, accentRgb, alpha * (0.20f + 0.50f * edgeFade), 1.3f);
            }

            if (useBrackets) {
                drawCornerBrackets(ctx, sw, sh, x0, y0, z0, x1, y1, z1, baseRgb, accentRgb, white, alpha);
            }

            double anchorY = y1 + (useBeam ? Math.min(7.5, Math.max(3.0, dist * 0.04)) : 1.4);
            if (useBeam) {
                drawBeacon(ctx, sw, sh, cx, y1, anchorY, cz, baseRgb, accentRgb, white, alpha, timeSec);
            }

            WorldProjection.toClip(cx, anchorY, cz, proj);
            if (proj.w < NEAR_W) {
                WorldProjection.toClip(cx, cy, cz, proj);
            }
            if (proj.w >= NEAR_W) {
                float sx = (proj.x / proj.w * 0.5f + 0.5f) * sw;
                float sy = (0.5f - proj.y / proj.w * 0.5f) * sh;

                if (Float.isFinite(sx) && Float.isFinite(sy)) {
                    if (useTracers) {
                        Gfx.smoothLine(ctx, sw * 0.5f, sh * 0.92f, sx, sy, Theme.alpha(baseRgb, alpha * 0.18f), 3.0f);
                        Gfx.smoothLine(ctx, sw * 0.5f, sh * 0.92f, sx, sy, Theme.alpha(accentRgb, alpha * 0.55f), 1.1f);
                    }

                    if (sx >= -30 && sx <= sw + 30 && sy >= -30 && sy <= sh + 30) {
                        drawReticleDiamond(ctx, sx, sy, 4.5f, baseRgb, accentRgb, white, alpha);

                        if (mc.textRenderer != null) {
                            LabelCard card = buildCard(mc.textRenderer, f, dist, sx, sy, sw, sh, showDetails, baseRgb, accentRgb);
                            cards.add(card);
                        }
                    }
                }
            }
        }

        if (mc.textRenderer != null && !cards.isEmpty()) {
            cards.sort(Comparator.comparingDouble(LabelCard::dist));
            List<LabelCard> placed = resolveOverlaps(cards, sh);
            for (LabelCard c : placed) {
                drawGlassCard(ctx, mc.textRenderer, c, baseOpacity);
            }
        }
    }

    private void drawDepthWireBox(
            DrawContext ctx, int sw, int sh,
            double x0, double y0, double z0, double x1, double y1, double z1,
            double camX, double camY, double camZ, double centerDist,
            int baseRgb, float alpha
    ) {
        double[][] edges = {
                {x0, y0, z0, x1, y0, z0}, {x1, y0, z0, x1, y0, z1}, {x1, y0, z1, x0, y0, z1}, {x0, y0, z1, x0, y0, z0},
                {x0, y1, z0, x1, y1, z0}, {x1, y1, z0, x1, y1, z1}, {x1, y1, z1, x0, y1, z1}, {x0, y1, z1, x0, y1, z0},
                {x0, y0, z0, x0, y1, z0}, {x1, y0, z0, x1, y1, z0}, {x1, y0, z1, x1, y1, z1}, {x0, y0, z1, x0, y1, z1}
        };
        double span = Math.max(8.0, Math.sqrt((x1 - x0) * (x1 - x0) + (z1 - z0) * (z1 - z0)) * 0.5);
        for (double[] e : edges) {
            double mx = (e[0] + e[3]) * 0.5, my = (e[1] + e[4]) * 0.5, mz = (e[2] + e[5]) * 0.5;
            double ed = Math.sqrt((mx - camX) * (mx - camX) + (my - camY) * (my - camY) + (mz - camZ) * (mz - camZ));
            float depth = clamp01((float) (1.0 - (ed - (centerDist - span)) / (span * 2.2)));
            float ea = alpha * (0.10f + 0.22f * depth);
            drawSimpleSeg(ctx, sw, sh, e[0], e[1], e[2], e[3], e[4], e[5], Theme.alpha(baseRgb, ea), 1.0f);
        }
    }

    private void drawGroundFrame(
            DrawContext ctx, int sw, int sh,
            double x0, double y0, double z0, double x1, double z1,
            int baseRgb, float alpha
    ) {
        double y = y0 + 0.04;
        int col = Theme.alpha(baseRgb, alpha * 0.55f);
        double dx = (x1 - x0) * 0.14;
        double dz = (z1 - z0) * 0.14;
        drawSimpleSeg(ctx, sw, sh, x0 + dx, y, z0, x1 - dx, y, z0, col, 1.0f);
        drawSimpleSeg(ctx, sw, sh, x0 + dx, y, z1, x1 - dx, y, z1, col, 1.0f);
        drawSimpleSeg(ctx, sw, sh, x0, y, z0 + dz, x0, y, z1 - dz, col, 1.0f);
        drawSimpleSeg(ctx, sw, sh, x1, y, z0 + dz, x1, y, z1 - dz, col, 1.0f);
    }

    private void drawHorizLoop(
            DrawContext ctx, int sw, int sh,
            double x0, double y, double z0, double x1, double z1,
            int rgb, float alpha, float width
    ) {
        if (alpha <= 0.02f) return;
        int glow = Theme.alpha(rgb, alpha * 0.28f);
        int core = Theme.alpha(rgb, alpha);
        drawGlowSeg(ctx, sw, sh, x0, y, z0, x1, y, z0, glow, core, width);
        drawGlowSeg(ctx, sw, sh, x1, y, z0, x1, y, z1, glow, core, width);
        drawGlowSeg(ctx, sw, sh, x1, y, z1, x0, y, z1, glow, core, width);
        drawGlowSeg(ctx, sw, sh, x0, y, z1, x0, y, z0, glow, core, width);
    }

    private void drawCornerBrackets(
            DrawContext ctx, int sw, int sh,
            double x0, double y0, double z0, double x1, double y1, double z1,
            int baseRgb, int accentRgb, int white, float alpha
    ) {
        double wx = x1 - x0, wy = y1 - y0, wz = z1 - z0;
        double lx = Math.min(wx * 0.40, Math.max(1.2, Math.min(wx * 0.22, 8.5)));
        double ly = Math.min(wy * 0.40, Math.max(1.0, Math.min(wy * 0.26, 5.5)));
        double lz = Math.min(wz * 0.40, Math.max(1.2, Math.min(wz * 0.22, 8.5)));

        int glow = Theme.alpha(baseRgb, alpha * 0.28f);
        int core = Theme.alpha(accentRgb, alpha * 0.95f);
        int hot = Theme.alpha(white, alpha * 0.50f);

        double[] xs = {x0, x1}, ys = {y0, y1}, zs = {z0, z1};
        for (int ix = 0; ix < 2; ix++) {
            double cx = xs[ix], sx = ix == 0 ? lx : -lx;
            for (int iy = 0; iy < 2; iy++) {
                double cy = ys[iy], sy = iy == 0 ? ly : -ly;
                for (int iz = 0; iz < 2; iz++) {
                    double cz = zs[iz], sz = iz == 0 ? lz : -lz;
                    drawTripleSeg(ctx, sw, sh, cx, cy, cz, cx + sx, cy, cz, glow, core, hot, 2.0f);
                    drawTripleSeg(ctx, sw, sh, cx, cy, cz, cx, cy + sy, cz, glow, core, hot, 2.0f);
                    drawTripleSeg(ctx, sw, sh, cx, cy, cz, cx, cy, cz + sz, glow, core, hot, 2.0f);
                }
            }
        }
    }

    private void drawBeacon(
            DrawContext ctx, int sw, int sh,
            double cx, double yStart, double yTop, double cz,
            int baseRgb, int accentRgb, int white, float alpha, double timeSec
    ) {
        double pulse = 0.80 + 0.20 * Math.sin(timeSec * 3.4);
        double midY = (yStart + yTop) * 0.5;
        drawGlowSeg(ctx, sw, sh, cx, yStart, cz, cx, midY, cz,
                Theme.alpha(baseRgb, alpha * 0.14f * (float) pulse),
                Theme.alpha(baseRgb, alpha * 0.42f * (float) pulse), 1.3f);
        drawTripleSeg(ctx, sw, sh, cx, midY, cz, cx, yTop, cz,
                Theme.alpha(baseRgb, alpha * 0.24f * (float) pulse),
                Theme.alpha(accentRgb, alpha * 0.85f * (float) pulse),
                Theme.alpha(white, alpha * 0.50f * (float) pulse), 1.4f);

        double r = 1.1;
        int ringCol = Theme.alpha(accentRgb, alpha * 0.55f);
        drawSimpleSeg(ctx, sw, sh, cx - r, yStart + 0.05, cz, cx + r, yStart + 0.05, cz, ringCol, 1.0f);
        drawSimpleSeg(ctx, sw, sh, cx, yStart + 0.05, cz - r, cx, yStart + 0.05, cz + r, ringCol, 1.0f);
    }

    private static void drawReticleDiamond(
            DrawContext ctx, float x, float y, float r,
            int baseRgb, int accentRgb, int white, float alpha
    ) {
        int glow = Theme.alpha(baseRgb, alpha * 0.35f);
        int core = Theme.alpha(accentRgb, alpha);
        Gfx.smoothLine(ctx, x, y - r, x + r, y, glow, 3.4f);
        Gfx.smoothLine(ctx, x + r, y, x, y + r, glow, 3.4f);
        Gfx.smoothLine(ctx, x, y + r, x - r, y, glow, 3.4f);
        Gfx.smoothLine(ctx, x - r, y, x, y - r, glow, 3.4f);

        Gfx.smoothLine(ctx, x, y - r, x + r, y, core, 1.25f);
        Gfx.smoothLine(ctx, x + r, y, x, y + r, core, 1.25f);
        Gfx.smoothLine(ctx, x, y + r, x - r, y, core, 1.25f);
        Gfx.smoothLine(ctx, x - r, y, x, y - r, core, 1.25f);

        int ix = Math.round(x), iy = Math.round(y);
        ctx.fill(ix - 1, iy - 1, ix + 1, iy + 1, Theme.alpha(white, alpha * 0.95f));
    }

    private static LabelCard buildCard(
            TextRenderer tr, StoredFind f, double dist,
            float sx, float sy, int sw, int sh, boolean showDetails,
            int baseRgb, int accentRgb
    ) {
        String ok = f.status() == FindStatus.CONFIRMED ? "✓ " : "";
        String arch = ok + f.archetype();
        String confText = Math.round(f.confidence()) + "%";
        String coordsLine = (int) Math.round(f.centerX()) + ", "
                + (int) Math.round(f.centerY()) + ", " + (int) Math.round(f.centerZ());
        String distText = Math.round(dist) + "m";
        String detailLine = showDetails ? f.summary() : "";

        int row1W = 10 + tr.getWidth(arch) + 12 + tr.getWidth(confText) + 10;
        int row2W = tr.getWidth(coordsLine) + 10 + tr.getWidth(distText);
        int row3W = showDetails ? tr.getWidth(detailLine) : 0;
        int contentW = Math.max(row1W, Math.max(row2W, row3W));

        int w = contentW + 14;
        int h = showDetails ? 42 : 31;

        int x0 = clampInt(Math.round(sx - w * 0.5f), 6, Math.max(6, sw - w - 6));
        int y0 = clampInt(Math.round(sy - h - 14), 6, Math.max(6, sh - h - 6));

        return new LabelCard(f, dist, sx, sy, x0, y0, w, h,
                arch, confText, coordsLine, distText, detailLine, baseRgb, accentRgb);
    }

    private static List<LabelCard> resolveOverlaps(List<LabelCard> sorted, int sh) {
        List<LabelCard> placed = new ArrayList<>(sorted.size());
        for (LabelCard c : sorted) {
            int y = c.y0();
            for (int tries = 0; tries < 10; tries++) {
                LabelCard hit = findOverlap(placed, c.x0(), y, c.w(), c.h());
                if (hit == null) break;
                int upY = hit.y0() - c.h() - 5;
                if (upY >= 6) {
                    y = upY;
                } else {
                    y = clampInt(hit.y0() + hit.h() + 5, 6, Math.max(6, sh - c.h() - 6));
                }
            }
            placed.add(c.withY(y));
        }
        return placed;
    }

    private static LabelCard findOverlap(List<LabelCard> placed, int x, int y, int w, int h) {
        for (LabelCard p : placed) {
            if (x - 4 < p.x0() + p.w() && x + w + 4 > p.x0()
                    && y - 4 < p.y0() + p.h() && y + h + 4 > p.y0()) {
                return p;
            }
        }
        return null;
    }

    private static void drawGlassCard(DrawContext ctx, TextRenderer tr, LabelCard c, float alpha) {
        int x0 = c.x0(), y0 = c.y0(), w = c.w(), h = c.h();

        float cardAttachX = clampFloat(c.anchorX(), x0 + 10, x0 + w - 10);
        float cardAttachY = c.anchorY() >= y0 + h ? y0 + h : y0;
        if (Math.hypot(cardAttachX - c.anchorX(), cardAttachY - c.anchorY()) > 4.0) {
            Gfx.smoothLine(ctx, c.anchorX(), c.anchorY(), cardAttachX, cardAttachY,
                    Theme.alpha(c.baseRgb(), alpha * 0.25f), 2.5f);
            Gfx.smoothLine(ctx, c.anchorX(), c.anchorY(), cardAttachX, cardAttachY,
                    Theme.alpha(c.accentRgb(), alpha * 0.72f), 1.0f);
        }

        int halo = Theme.alpha(c.baseRgb(), alpha * 0.14f);
        ctx.fill(x0 - 1, y0 + 1, x0 + w + 1, y0 + h - 1, halo);
        ctx.fill(x0 + 1, y0 - 1, x0 + w - 1, y0 + h + 1, halo);

        int bg = Theme.alpha(0xFF0A0E17, Math.min(0.88f, alpha * 0.94f));
        ctx.fill(x0 + 1, y0, x0 + w - 1, y0 + h, bg);
        ctx.fill(x0, y0 + 1, x0 + w, y0 + h - 1, bg);

        ctx.fill(x0 + 2, y0 + 1, x0 + w - 2, y0 + 2, Theme.alpha(0xFFFFFFFF, alpha * 0.11f));

        int border = Theme.alpha(c.baseRgb(), alpha * 0.42f);
        ctx.fill(x0 + 2, y0, x0 + w - 2, y0 + 1, border);
        ctx.fill(x0 + 2, y0 + h - 1, x0 + w - 2, y0 + h, border);
        ctx.fill(x0, y0 + 2, x0 + 1, y0 + h - 2, border);
        ctx.fill(x0 + w - 1, y0 + 2, x0 + w, y0 + h - 2, border);

        ctx.fill(x0 + 1, y0 + 2, x0 + 3, y0 + h - 2, Theme.alpha(c.accentRgb(), alpha * 0.95f));

        int textX = x0 + 7;
        ctx.fill(textX, y0 + 6, textX + 4, y0 + 10, Theme.alpha(c.accentRgb(), alpha));
        ctx.drawTextWithShadow(tr, c.archetype(), textX + 7, y0 + 4, Theme.alpha(0xFFF8FAFC, alpha));

        int confW = tr.getWidth(c.confText()) + 6;
        int pillX = x0 + w - confW - 5;
        ctx.fill(pillX, y0 + 3, pillX + confW, y0 + 13, Theme.alpha(c.baseRgb(), alpha * 0.28f));
        ctx.fill(pillX, y0 + 3, pillX + confW, y0 + 4, Theme.alpha(c.accentRgb(), alpha * 0.55f));
        ctx.drawTextWithShadow(tr, c.confText(), pillX + 3, y0 + 4, Theme.alpha(c.accentRgb(), alpha));

        int barX = textX;
        int barW = w - 12;
        int barY = y0 + 15;
        ctx.fill(barX, barY, barX + barW, barY + 2, Theme.alpha(0xFF1E293B, alpha * 0.85f));
        int fillW = Math.max(2, (int) Math.round(barW * clamp01((float) (c.find().confidence() / 100.0))));
        ctx.fill(barX, barY, barX + fillW, barY + 2, Theme.alpha(c.baseRgb(), alpha * 0.92f));
        ctx.fill(barX + Math.max(0, fillW - 3), barY, barX + fillW, barY + 2, Theme.alpha(c.accentRgb(), alpha));

        ctx.drawTextWithShadow(tr, c.coordsLine(), textX, y0 + 20, Theme.alpha(0xFFE2E8F0, alpha));
        int dw = tr.getWidth(c.distText());
        ctx.drawTextWithShadow(tr, c.distText(), x0 + w - dw - 5, y0 + 20, Theme.alpha(c.accentRgb(), alpha * 0.95f));

        if (!c.detailLine().isEmpty()) {
            ctx.drawTextWithShadow(tr, c.detailLine(), textX, y0 + 30, Theme.alpha(0xFF94A3B8, alpha * 0.95f));
        }
    }

    private void drawSimpleSeg(DrawContext ctx, int sw, int sh,
                               double x0, double y0, double z0,
                               double x1, double y1, double z1,
                               int color, float width) {
        if (!WorldProjection.clipSegment(x0, y0, z0, x1, y1, z1, sw, sh, seg)) return;
        if (Math.hypot(seg[2] - seg[0], seg[3] - seg[1]) < 0.35) return;
        Gfx.smoothLine(ctx, seg[0], seg[1], seg[2], seg[3], color, width);
    }

    private void drawGlowSeg(DrawContext ctx, int sw, int sh,
                             double x0, double y0, double z0,
                             double x1, double y1, double z1,
                             int glow, int core, float width) {
        if (!WorldProjection.clipSegment(x0, y0, z0, x1, y1, z1, sw, sh, seg)) return;
        if (Math.hypot(seg[2] - seg[0], seg[3] - seg[1]) < 0.35) return;
        Gfx.smoothLine(ctx, seg[0], seg[1], seg[2], seg[3], glow, width + 2.4f);
        Gfx.smoothLine(ctx, seg[0], seg[1], seg[2], seg[3], core, width);
    }

    private void drawTripleSeg(DrawContext ctx, int sw, int sh,
                               double x0, double y0, double z0,
                               double x1, double y1, double z1,
                               int glow, int core, int hot, float width) {
        if (!WorldProjection.clipSegment(x0, y0, z0, x1, y1, z1, sw, sh, seg)) return;
        if (Math.hypot(seg[2] - seg[0], seg[3] - seg[1]) < 0.35) return;
        Gfx.smoothLine(ctx, seg[0], seg[1], seg[2], seg[3], glow, width + 3.0f);
        Gfx.smoothLine(ctx, seg[0], seg[1], seg[2], seg[3], core, width);
        Gfx.smoothLine(ctx, seg[0], seg[1], seg[2], seg[3], hot, Math.max(0.6f, width * 0.38f));
    }

    private ChunkSnap extractSnap(WorldChunk chunk, String dim, long beHash) {
        ChunkPos cp = chunk.getPos();
        int startX = cp.getStartX();
        int startZ = cp.getStartZ();

        int chests = 0, copperChests = 0, barrels = 0, shulkers = 0, shelves = 0;
        int hoppers = 0, smelters = 0;
        int farmland = 0, crops = 0, caneBamboo = 0, melonPumpkin = 0, stems = 0;
        int roofedKelp = 0, openKelp = 0, seagrass = 0, cactus = 0, miscPlants = 0;
        int waterBlocks = 0, iceBlocks = 0, composters = 0;
        int dispensers = 0, droppers = 0, controls = 0;
        int redstoneDust = 0, repeaters = 0, comparators = 0, observers = 0;
        int pistons = 0, stickyPistons = 0, crafters = 0, redstoneMisc = 0;
        int normalRails = 0, poweredRails = 0, cobwebs = 0, fences = 0;
        boolean hasSpawner = false, hasTrialMarker = false;

        BoundsAcc contBounds = new BoundsAcc();
        BoundsAcc farmBounds = new BoundsAcc();
        BoundsAcc stationBounds = new BoundsAcc();

        LongBuf chestBuf = new LongBuf(MAX_SAMPLES_PER_CHUNK);
        LongBuf contBuf = new LongBuf(MAX_SAMPLES_PER_CHUNK);
        LongBuf farmBuf = new LongBuf(MAX_SAMPLES_PER_CHUNK);
        LongBuf statBuf = new LongBuf(MAX_SAMPLES_PER_CHUNK);
        LongBuf ctrlBuf = new LongBuf(MAX_SAMPLES_PER_CHUNK);
        LongBuf redBuf = new LongBuf(MAX_SAMPLES_PER_CHUNK);

        for (BlockEntity be : chunk.getBlockEntities().values()) {
            Block b = be.getCachedState().getBlock();
            BlockPos bp = be.getPos();
            int bx = bp.getX(), by = bp.getY(), bz = bp.getZ();
            long packed = packPos(bx, by, bz);

            if (b instanceof ShulkerBoxBlock) {
                shulkers++;
                contBounds.add(bx, by, bz);
                contBuf.add(packed);
            } else if (b instanceof ChestBlock) {
                if (b == Blocks.CHEST || b == Blocks.TRAPPED_CHEST) chests++;
                else copperChests++;
                contBounds.add(bx, by, bz);
                chestBuf.add(packed);
                contBuf.add(packed);
            } else if (b == Blocks.BARREL) {
                barrels++;
                contBounds.add(bx, by, bz);
                contBuf.add(packed);
            } else if (b instanceof ShelfBlock) {
                shelves++;
                contBounds.add(bx, by, bz);
                contBuf.add(packed);
            } else if (b == Blocks.HOPPER) {
                hoppers++;
                redBuf.add(packed);
            } else if (b == Blocks.SMOKER || b == Blocks.FURNACE || b == Blocks.BLAST_FURNACE) {
                smelters++;
                farmBounds.add(bx, by, bz);
            } else if (b == Blocks.DISPENSER) {
                dispensers++;
                stationBounds.add(bx, by, bz);
                statBuf.add(packed);
                redBuf.add(packed);
            } else if (b == Blocks.DROPPER) {
                droppers++;
                stationBounds.add(bx, by, bz);
                statBuf.add(packed);
                redBuf.add(packed);
            } else if (b == Blocks.CRAFTER) {
                crafters++;
                farmBounds.add(bx, by, bz);
                redBuf.add(packed);
            } else if (b == Blocks.SPAWNER) {
                hasSpawner = true;
            } else if (b == Blocks.TRIAL_SPAWNER || b == Blocks.VAULT) {
                hasTrialMarker = true;
            }
        }

        int[] colRoofY = new int[256];
        Arrays.fill(colRoofY, UNSET_COL_Y);

        ChunkSection[] sections = chunk.getSectionArray();
        int bottomY = chunk.getBottomY();
        for (int i = 0; i < sections.length; i++) {
            ChunkSection sec = sections[i];
            if (sec == null || sec.isEmpty() || !sec.hasAny(DeepScanModule::isRelevantBlock)) {
                continue;
            }
            boolean secHasFarmCue = sec.hasAny(DeepScanModule::isFarmCueBlock);
            int secY = bottomY + (i << 4);

            for (int ly = 0; ly < 16; ly++) {
                int wy = secY + ly;
                for (int lx = 0; lx < 16; lx++) {
                    int wx = startX + lx;
                    for (int lz = 0; lz < 16; lz++) {
                        int wz = startZ + lz;
                        Block b = sec.getBlockState(lx, ly, lz).getBlock();
                        if (b == Blocks.WATER) {
                            if (secHasFarmCue) waterBlocks++;
                            continue;
                        }
                        if (b == Blocks.SEAGRASS || b == Blocks.TALL_SEAGRASS) {
                            seagrass++;
                            continue;
                        }
                        long p = packPos(wx, wy, wz);

                        if (b == Blocks.FARMLAND) {
                            farmland++;
                            farmBounds.add(wx, wy, wz);
                            farmBuf.add(p);
                        } else if (b == Blocks.WHEAT || b == Blocks.CARROTS || b == Blocks.POTATOES
                                || b == Blocks.BEETROOTS || b == Blocks.NETHER_WART
                                || b == Blocks.TORCHFLOWER || b == Blocks.PITCHER_CROP) {
                            crops++;
                            farmBounds.add(wx, wy, wz);
                            farmBuf.add(p);
                        } else if (b == Blocks.SUGAR_CANE || b == Blocks.BAMBOO) {
                            caneBamboo++;
                            farmBounds.add(wx, wy, wz);
                            farmBuf.add(p);
                        } else if (b == Blocks.MELON || b == Blocks.PUMPKIN) {
                            melonPumpkin++;
                            farmBounds.add(wx, wy, wz);
                            farmBuf.add(p);
                        } else if (b == Blocks.MELON_STEM || b == Blocks.ATTACHED_MELON_STEM
                                || b == Blocks.PUMPKIN_STEM || b == Blocks.ATTACHED_PUMPKIN_STEM) {
                            stems++;
                            farmBounds.add(wx, wy, wz);
                            farmBuf.add(p);
                        } else if (b == Blocks.KELP || b == Blocks.KELP_PLANT) {
                            int cIdx = (lx << 4) | lz;
                            int roofY = colRoofY[cIdx];
                            if (roofY == UNSET_COL_Y || (roofY != NO_ROOF_Y && roofY <= wy)) {
                                roofY = findRoofAbove(sections, bottomY, lx, wy, lz, MAX_ROOF_CHECK_DIST);
                                colRoofY[cIdx] = roofY;
                            }
                            if (roofY > wy && (roofY - wy) <= MAX_ROOF_CHECK_DIST) {
                                roofedKelp++;
                                farmBounds.add(wx, wy, wz);
                                farmBuf.add(p);
                            } else {
                                openKelp++;
                            }
                        } else if (b == Blocks.CACTUS) {
                            cactus++;
                            farmBounds.add(wx, wy, wz);
                            farmBuf.add(p);
                        } else if (b == Blocks.SEA_PICKLE || b == Blocks.SWEET_BERRY_BUSH
                                || b == Blocks.CAVE_VINES || b == Blocks.CAVE_VINES_PLANT
                                || b == Blocks.COCOA || b == Blocks.MOSS_BLOCK
                                || b == Blocks.CHORUS_PLANT || b == Blocks.CHORUS_FLOWER
                                || b == Blocks.POINTED_DRIPSTONE || b == Blocks.RED_MUSHROOM
                                || b == Blocks.BROWN_MUSHROOM || b == Blocks.CRIMSON_FUNGUS
                                || b == Blocks.WARPED_FUNGUS) {
                            miscPlants++;
                        } else if (b == Blocks.PACKED_ICE || b == Blocks.BLUE_ICE) {
                            iceBlocks++;
                            if (secHasFarmCue) farmBounds.add(wx, wy, wz);
                        } else if (b == Blocks.COMPOSTER) {
                            composters++;
                            farmBounds.add(wx, wy, wz);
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
                            farmBounds.add(wx, wy, wz);
                            farmBuf.add(p);
                            redBuf.add(p);
                        } else if (b == Blocks.PISTON) {
                            pistons++;
                            farmBounds.add(wx, wy, wz);
                            farmBuf.add(p);
                            redBuf.add(p);
                        } else if (b == Blocks.STICKY_PISTON) {
                            stickyPistons++;
                            farmBounds.add(wx, wy, wz);
                            farmBuf.add(p);
                            redBuf.add(p);
                        } else if (b == Blocks.REDSTONE_TORCH || b == Blocks.REDSTONE_WALL_TORCH
                                || b == Blocks.REDSTONE_BLOCK || b == Blocks.TARGET) {
                            redstoneMisc++;
                            redBuf.add(p);
                        } else if (b == Blocks.LEVER || b == Blocks.LECTERN || b instanceof ButtonBlock) {
                            controls++;
                            ctrlBuf.add(p);
                        } else if (b == Blocks.POWERED_RAIL || b == Blocks.DETECTOR_RAIL || b == Blocks.ACTIVATOR_RAIL) {
                            poweredRails++;
                            farmBounds.add(wx, wy, wz);
                            farmBuf.add(p);
                        } else if (b == Blocks.RAIL) {
                            normalRails++;
                        } else if (b == Blocks.COBWEB) {
                            cobwebs++;
                        } else if (b == Blocks.OAK_FENCE || b == Blocks.DARK_OAK_FENCE) {
                            fences++;
                        }
                    }
                }
            }
        }

        // Only fold collection chests into farmBounds when real crops or farm hardware sit in this chunk.
        int chunkTech = pistons + stickyPistons + observers + hoppers + smelters + crafters + dispensers + droppers + poweredRails;
        if (farmland + crops + caneBamboo + melonPumpkin + stems + cactus >= 4
                || (roofedKelp >= 4 && chunkTech >= 2)
                || pistons + stickyPistons + observers >= 3
                || poweredRails >= 2
                || smelters >= 3) {
            farmBounds.merge(contBounds);
        }

        long hash = beHash;
        hash = hash * 31L + farmland + (crops << 5) + (caneBamboo << 9) + (roofedKelp << 13);
        hash = hash * 31L + redstoneDust + (repeaters << 4) + (comparators << 8) + (observers << 12);
        hash = hash * 31L + pistons + (stickyPistons << 4) + (dispensers << 8) + (droppers << 12);
        hash = hash * 31L + controls + (poweredRails << 6) + (melonPumpkin << 11) + (smelters << 15);

        return new ChunkSnap(
                cp.x, cp.z, dim, hash, beHash,
                chests, copperChests, barrels, shulkers, shelves, hoppers, smelters,
                farmland, crops, caneBamboo, melonPumpkin, stems,
                roofedKelp, openKelp, seagrass, cactus, miscPlants,
                waterBlocks, iceBlocks, composters,
                dispensers, droppers, controls,
                redstoneDust, repeaters, comparators, observers,
                pistons, stickyPistons, crafters, redstoneMisc,
                normalRails, poweredRails, cobwebs, fences,
                hasSpawner, hasTrialMarker,
                contBounds, farmBounds, stationBounds,
                chestBuf.toArray(), contBuf.toArray(), farmBuf.toArray(),
                statBuf.toArray(), ctrlBuf.toArray(), redBuf.toArray()
        );
    }

    /**
     * Searches up to maxDist blocks above a kelp block for a solid ceiling.
     * Air, water, kelp, seagrass, ice, bubble columns, and snow do NOT count as a roof.
     */
    private static int findRoofAbove(ChunkSection[] sections, int bottomY, int lx, int wy, int lz, int maxDist) {
        int topCheckY = wy + maxDist;
        int startSec = (wy + 1 - bottomY) >> 4;
        int endSec = (topCheckY - bottomY) >> 4;
        if (startSec < 0) startSec = 0;
        if (endSec >= sections.length) endSec = sections.length - 1;

        for (int si = startSec; si <= endSec; si++) {
            ChunkSection sec = sections[si];
            if (sec == null || sec.isEmpty()) continue;
            int secY = bottomY + (si << 4);
            int lyStart = Math.max(0, (wy + 1) - secY);
            int lyEnd = Math.min(15, topCheckY - secY);
            for (int ly = lyStart; ly <= lyEnd; ly++) {
                Block b = sec.getBlockState(lx, ly, lz).getBlock();
                if (!isOpenOceanOrSkyBlock(b)) {
                    return secY + ly;
                }
            }
        }
        return NO_ROOF_Y;
    }

    private static boolean isOpenOceanOrSkyBlock(Block b) {
        return b == Blocks.AIR || b == Blocks.CAVE_AIR || b == Blocks.VOID_AIR
                || b == Blocks.WATER || b == Blocks.KELP || b == Blocks.KELP_PLANT
                || b == Blocks.SEAGRASS || b == Blocks.TALL_SEAGRASS
                || b == Blocks.SEA_PICKLE || b == Blocks.BUBBLE_COLUMN
                || b == Blocks.LILY_PAD || b == Blocks.SNOW
                || b == Blocks.ICE || b == Blocks.FROSTED_ICE
                || b == Blocks.PACKED_ICE || b == Blocks.BLUE_ICE;
    }

    /** True farm cues (excludes wild ocean kelp and cave moss/dripstone/mushrooms). */
    private static boolean isFarmCueBlock(BlockState state) {
        Block b = state.getBlock();
        return b == Blocks.FARMLAND || b == Blocks.WHEAT || b == Blocks.CARROTS
                || b == Blocks.POTATOES || b == Blocks.BEETROOTS || b == Blocks.NETHER_WART
                || b == Blocks.TORCHFLOWER || b == Blocks.PITCHER_CROP
                || b == Blocks.SUGAR_CANE || b == Blocks.BAMBOO || b == Blocks.MELON
                || b == Blocks.PUMPKIN || b == Blocks.MELON_STEM || b == Blocks.PUMPKIN_STEM
                || b == Blocks.ATTACHED_MELON_STEM || b == Blocks.ATTACHED_PUMPKIN_STEM
                || b == Blocks.CACTUS || b == Blocks.COMPOSTER
                || b == Blocks.PISTON || b == Blocks.STICKY_PISTON || b == Blocks.OBSERVER
                || b == Blocks.POWERED_RAIL || b == Blocks.DETECTOR_RAIL || b == Blocks.ACTIVATOR_RAIL;
    }

    private static boolean isRelevantBlock(BlockState state) {
        if (isFarmCueBlock(state)) return true;
        Block b = state.getBlock();
        return b == Blocks.KELP || b == Blocks.KELP_PLANT
                || b == Blocks.SEA_PICKLE || b == Blocks.SWEET_BERRY_BUSH
                || b == Blocks.CAVE_VINES || b == Blocks.CAVE_VINES_PLANT
                || b == Blocks.COCOA || b == Blocks.MOSS_BLOCK
                || b == Blocks.CHORUS_PLANT || b == Blocks.CHORUS_FLOWER
                || b == Blocks.POINTED_DRIPSTONE || b == Blocks.RED_MUSHROOM
                || b == Blocks.BROWN_MUSHROOM || b == Blocks.CRIMSON_FUNGUS
                || b == Blocks.WARPED_FUNGUS
                || b == Blocks.WATER || b == Blocks.PACKED_ICE || b == Blocks.BLUE_ICE
                || b == Blocks.REDSTONE_WIRE || b == Blocks.REPEATER || b == Blocks.COMPARATOR
                || b == Blocks.REDSTONE_TORCH || b == Blocks.REDSTONE_WALL_TORCH
                || b == Blocks.REDSTONE_BLOCK || b == Blocks.TARGET
                || b == Blocks.LEVER || b == Blocks.LECTERN || b instanceof ButtonBlock
                || b == Blocks.RAIL || b == Blocks.COBWEB
                || b == Blocks.OAK_FENCE || b == Blocks.DARK_OAK_FENCE;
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
        int stride = Math.max(1, pts.length / n);
        int aligned = 0;
        int tested = 0;
        for (int i = 0; i < pts.length && tested < n; i += stride) {
            tested++;
            int xi = unpackX(pts[i]), yi = unpackY(pts[i]), zi = unpackZ(pts[i]);
            for (int j = 0; j < pts.length; j += stride) {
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
        return tested > 0 ? aligned / (double) tested : 0.0;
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

    private static float clamp01(float v) {
        return v < 0.0f ? 0.0f : (v > 1.0f ? 1.0f : v);
    }

    private static float clampFloat(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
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
        int chests, copperChests, barrels, shulkers, shelves, hoppers, smelters;
        int farmland, crops, caneBamboo, melonPumpkin, stems;
        int roofedKelp, openKelp, seagrass, cactus, miscPlants;
        int waterBlocks, iceBlocks, composters;
        int dispensers, droppers, controls;
        int redstoneDust, repeaters, comparators, observers, pistons, stickyPistons, crafters, redstoneMisc;
        int normalRails, poweredRails, cobwebs, fences;
        boolean hasSpawner, hasTrialMarker;
        BoundsAcc contBounds = new BoundsAcc();
        BoundsAcc farmBounds = new BoundsAcc();
        BoundsAcc stationBounds = new BoundsAcc();
        long[] chestPts, containerPts, farmPts, stationPts, controlPts, redstonePts;

        int totalContainers() {
            return chests + copperChests + barrels + shulkers + shelves;
        }

        int totalAutomation() {
            return pistons + stickyPistons + observers;
        }

        int totalFarmHardware() {
            return totalAutomation() + hoppers + smelters + crafters
                    + poweredRails + dispensers + droppers;
        }

        int totalFarmTech() {
            return totalFarmHardware() + redstoneDust + repeaters + comparators;
        }

        boolean hasFarmHardware() {
            return totalAutomation() >= 2
                    || hoppers >= 2
                    || smelters >= 2
                    || crafters >= 1
                    || (dispensers + droppers) >= 2
                    || poweredRails >= 2;
        }

        boolean hasRoofedKelpFarm() {
            return roofedKelp >= 12 && hasFarmHardware() && totalFarmTech() >= 4;
        }

        boolean hasOpenOceanKelpFarm() {
            return openKelp >= 12
                    && (totalAutomation() >= 8
                            || (hoppers >= 6 && smelters >= 4)
                            || crafters >= 2);
        }

        boolean hasKelpFarm() {
            return hasRoofedKelpFarm() || hasOpenOceanKelpFarm();
        }

        int effectiveKelp() {
            if (hasOpenOceanKelpFarm()) return roofedKelp + openKelp;
            if (hasRoofedKelpFarm()) return roofedKelp;
            return 0;
        }

        int coreNonKelpPlants() {
            return farmland + crops + caneBamboo + melonPumpkin + stems + cactus;
        }

        int effectiveFarmPlants() {
            return coreNonKelpPlants() + effectiveKelp() + (hasFarmHardware() ? miscPlants : 0);
        }

        int totalRedstoneLogic() {
            return redstoneDust + repeaters + comparators + observers
                    + pistons + stickyPistons + crafters + redstoneMisc;
        }

        boolean dungeonLike() {
            return hasSpawner && totalContainers() <= 4 && shulkers == 0 && hoppers == 0;
        }

        boolean mineshaftLike() {
            return normalRails >= 3 && (cobwebs >= 1 || fences >= 4)
                    && poweredRails == 0 && shulkers == 0 && hoppers <= 1 && effectiveFarmPlants() < 6;
        }

        boolean trialLike() {
            return hasTrialMarker && shulkers == 0 && hoppers <= 2;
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
                a.smelters += s.smelters();
                a.farmland += s.farmland();
                a.crops += s.crops();
                a.caneBamboo += s.caneBamboo();
                a.melonPumpkin += s.melonPumpkin();
                a.stems += s.stems();
                a.roofedKelp += s.roofedKelp();
                a.openKelp += s.openKelp();
                a.seagrass += s.seagrass();
                a.cactus += s.cactus();
                a.miscPlants += s.miscPlants();
                a.waterBlocks += s.waterBlocks();
                a.iceBlocks += s.iceBlocks();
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
                a.normalRails += s.normalRails();
                a.poweredRails += s.poweredRails();
                a.cobwebs += s.cobwebs();
                a.fences += s.fences();
                if (s.hasSpawner()) a.hasSpawner = true;
                if (s.hasTrialMarker()) a.hasTrialMarker = true;
                a.contBounds.merge(s.contBounds());
                a.farmBounds.merge(s.farmBounds());
                a.stationBounds.merge(s.stationBounds());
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
