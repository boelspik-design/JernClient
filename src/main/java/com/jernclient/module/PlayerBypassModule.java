package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import com.jernclient.render.HudOverlay;
import com.jernclient.render.WorldProjection;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.block.entity.BarrelBlockEntity;
import net.minecraft.block.entity.BeaconBlockEntity;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.ChestBlockEntity;
import net.minecraft.block.entity.CrafterBlockEntity;
import net.minecraft.block.entity.DecoratedPotBlockEntity;
import net.minecraft.block.entity.EnchantingTableBlockEntity;
import net.minecraft.block.entity.EnderChestBlockEntity;
import net.minecraft.block.entity.HopperBlockEntity;
import net.minecraft.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.state.property.Properties;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.Heightmap;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.WorldChunk;
import org.joml.Vector4f;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Advanced standalone chunk-activity & inhabited-time forensic module.
 * Combines random-tick growth clocks, live delta tracking, live player dwell,
 * high-precision block-entity/automation scoring, natural structure filtering,
 * connected-zone clustering, depth brackets, and projection labels.
 */
public final class PlayerBypassModule extends Module implements HudOverlay {
    public static volatile PlayerBypassModule instance;

    private static final double BEDROCK_Y = -64.0;
    private static final int MAX_SUPPORTED_RANGE = 16;
    private static final long CACHE_TTL_TICKS = 200L;     // rescan each chunk every 10s
    private static final long DELTA_HIGHLIGHT_TICKS = 1200L; // keep DELTA badge hot for 60s
    private static final float NEAR_W = 0.05f;

    // Color palette
    private static final int COLOR_GROWTH = 0x00E5FF;   // cyan: long-ticked age-25 clock
    private static final int COLOR_DWELL = 0xFFAA00;    // amber: live player dwell
    private static final int COLOR_DELTA = 0x22FF88;    // emerald: changed/grew while loaded
    private static final int COLOR_BASE = 0xC084FC;     // purple: cluster/storage/automation
    private static final int COLOR_CRITICAL = 0xFF4D8D; // rose: high-confidence (>= 82%) multi-signal
    private static final int CORE_RGB = 0xFFFFFF;

    // Signal bitmask tags
    private static final int TAG_DWELL = 1;
    private static final int TAG_DELTA = 2;
    private static final int TAG_GROWTH = 4;
    private static final int TAG_STORAGE = 8;
    private static final int TAG_AUTO = 16;
    private static final int TAG_LIGHTS = 32;
    private static final int TAG_STACK = 64;
    private static final int TAG_FILTERED = 128;

    private static final int[][] DIRS_4 = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final int[][] SCAN_ORDER;

    static {
        int side = MAX_SUPPORTED_RANGE * 2 + 1;
        SCAN_ORDER = new int[side * side][2];
        int idx = 0;
        for (int dx = -MAX_SUPPORTED_RANGE; dx <= MAX_SUPPORTED_RANGE; dx++) {
            for (int dz = -MAX_SUPPORTED_RANGE; dz <= MAX_SUPPORTED_RANGE; dz++) {
                SCAN_ORDER[idx][0] = dx;
                SCAN_ORDER[idx][1] = dz;
                idx++;
            }
        }
        Arrays.sort(SCAN_ORDER, Comparator.comparingInt(o -> o[0] * o[0] + o[1] * o[1]));
    }

    private enum FlagReason {
        LIVE_DWELL,
        LIVE_DELTA,
        CRITICAL_BASE,
        BASE_CLUSTER,
        GROWTH_AGE
    }

    private record ScanSnapshot(
            int growthTips,
            int maxAgeTips,
            int ageSum,
            int blockEntityCount,
            int shulkerCount,
            int chestLikeCount,
            int autoCount,
            int lightCount,
            int tallStackCount,
            int composterFilled,
            boolean dungeonLike,
            boolean mineshaftLike,
            boolean trialLike,
            double storagePoints,
            double utilityPoints,
            int surfaceY,
            int coreY,
            long scannedAtTick,
            long lastDeltaTick
    ) {}

    private record ChunkReport(
            ChunkPos pos,
            double confidence,
            int signalCount,
            int tagMask,
            int dwellSecs,
            int surfaceY,
            int coreY,
            boolean hasDelta,
            FlagReason reason
    ) {}

    private record ClusterZone(
            Set<ChunkPos> chunks,
            ChunkPos anchor,
            double confidence,
            int maxSignals,
            int tagMask,
            int dwellSecs,
            int surfaceY,
            int coreY,
            boolean hasDelta,
            FlagReason reason
    ) {}

    // --- Scanning Settings ---
    private final NumberSetting rangeChunks = add(new NumberSetting("Range (chunks)", 8.0, 2.0, 16.0, 1.0));
    private final NumberSetting scanBudgetMs = add(new NumberSetting("Scan Budget (ms)", 2.5, 0.5, 8.0, 0.5));
    private final NumberSetting minConfidence = add(new NumberSetting("Min Confidence %", 48.0, 15.0, 95.0, 1.0));

    // --- Detection Engines ---
    private final BoolSetting checkGrowthAge = add(new BoolSetting("Growth Age Clock", true));
    private final NumberSetting minGrowthTips = add(new NumberSetting("Min Growth Tips", 4.0, 1.0, 20.0, 1.0));
    private final NumberSetting minMaxAgePct = add(new NumberSetting("Min Max-Age %", 65.0, 25.0, 100.0, 5.0));
    private final BoolSetting checkBaseAuto = add(new BoolSetting("Base & Automation", true));
    private final BoolSetting trackLiveDelta = add(new BoolSetting("Live Delta Monitor", true));
    private final BoolSetting trackLiveDwell = add(new BoolSetting("Track Live Dwell", true));
    private final BoolSetting ignoreSelf = add(new BoolSetting("Ignore Self", true));
    private final NumberSetting minDwellSec = add(new NumberSetting("Min Dwell (sec)", 30.0, 5.0, 600.0, 5.0));
    private final BoolSetting filterStructures = add(new BoolSetting("Filter Structures", true));
    private final BoolSetting mergeZones = add(new BoolSetting("Merge Zones", true));

    // --- Visual Settings ---
    private final NumberSetting beamWidth = add(new NumberSetting("Beam Width", 0.40, 0.10, 2.00, 0.05));
    private final NumberSetting beamOpacity = add(new NumberSetting("Beam Opacity", 0.80, 0.10, 1.00, 0.05));
    private final NumberSetting beamHeight = add(new NumberSetting("Beam Height", 36.0, 8.0, 128.0, 4.0));
    private final BoolSetting pulseEffect = add(new BoolSetting("Pulse Effect", true));
    private final BoolSetting depthRings = add(new BoolSetting("Depth Rings", true));
    private final BoolSetting showOutlines = add(new BoolSetting("Chunk Outlines", true));
    private final BoolSetting showLabels = add(new BoolSetting("Labels", true));
    private final NumberSetting maxLabels = add(new NumberSetting("Max Labels", 8.0, 1.0, 20.0, 1.0));
    private final BoolSetting showTracers = add(new BoolSetting("Tracers", false));
    private final BoolSetting showHudCounter = add(new BoolSetting("HUD Counter", true));

    // Kept public for backwards compatibility with any external references
    public static final Map<ChunkPos, Integer> FLAGGED_CHUNKS = new ConcurrentHashMap<>();

    private final Map<ChunkPos, ScanSnapshot> scanCache = new ConcurrentHashMap<>();
    private final Map<ChunkPos, ChunkReport> reports = new ConcurrentHashMap<>();
    private final Map<ChunkPos, Integer> dwellSeconds = new ConcurrentHashMap<>();
    private final Set<ChunkPos> occupiedThisSecond = new HashSet<>();

    // Immutable render snapshot swapped atomically when clusters rebuild
    private volatile List<ClusterZone> activeClusters = List.of();
    private volatile double lastScanMs = 0.0;
    private volatile int cachedChunkCount = 0;

    private final float[] seg = new float[4];
    private final Vector4f proj = new Vector4f();
    private long totalTicks = 0L;
    private boolean clustersDirty = false;

    public PlayerBypassModule() {
        super("Player Bypass", "Multi-signal chunk forensic scanner with depth beams and clustering.", Category.MISC, false);
        instance = this;
    }

    @Override
    protected void onEnable() {
        clearState();
        clustersDirty = true;
    }

    @Override
    protected void onDisable() {
        clearState();
    }

    private void clearState() {
        FLAGGED_CHUNKS.clear();
        scanCache.clear();
        reports.clear();
        dwellSeconds.clear();
        occupiedThisSecond.clear();
        activeClusters = List.of();
        totalTicks = 0L;
        lastScanMs = 0.0;
        cachedChunkCount = 0;
        clustersDirty = false;
    }

    @Override
    public void onTick(MinecraftClient mc) {
        if (!enabled() || mc == null || mc.world == null || mc.player == null) {
            return;
        }

        totalTicks++;
        int rad = rangeChunks.get().intValue();
        int keepRad = rad + 4;
        ChunkPos playerChunk = mc.player.getChunkPos();

        // Prune out-of-range entries
        boolean pruned = reports.keySet().removeIf(cp -> isOutside(cp, playerChunk, rad));
        FLAGGED_CHUNKS.keySet().removeIf(cp -> isOutside(cp, playerChunk, rad));
        scanCache.keySet().removeIf(cp -> isOutside(cp, playerChunk, keepRad));
        dwellSeconds.keySet().removeIf(cp -> isOutside(cp, playerChunk, keepRad));
        if (pruned) clustersDirty = true;

        // 1. Live player dwell tracking (every 20 ticks = 1 second)
        if (trackLiveDwell.get() && totalTicks % 20L == 0L) {
            occupiedThisSecond.clear();
            for (PlayerEntity p : mc.world.getPlayers()) {
                if (ignoreSelf.get() && p.getUuid().equals(mc.player.getUuid())) continue;
                ChunkPos cp = p.getChunkPos();
                if (!isOutside(cp, playerChunk, rad)) {
                    occupiedThisSecond.add(cp);
                }
            }
            for (ChunkPos cp : occupiedThisSecond) {
                int secs = dwellSeconds.merge(cp, 1, Integer::sum);
                if (mc.world.getChunkManager().isChunkLoaded(cp.x, cp.z)) {
                    ScanSnapshot snap = scanCache.get(cp);
                    int surfaceY = snap != null
                            ? snap.surfaceY()
                            : mc.world.getTopY(Heightmap.Type.WORLD_SURFACE, cp.getStartX() + 8, cp.getStartZ() + 8);
                    updateReport(cp, snap, secs, surfaceY);
                }
            }
        }

        // 2. Time-budgeted spiral scanner (closest chunks first)
        long startNs = System.nanoTime();
        long budgetNs = (long) (scanBudgetMs.get() * 1_000_000.0);
        int scanned = 0;

        if (checkGrowthAge.get() || checkBaseAuto.get()) {
            for (int[] offset : SCAN_ORDER) {
                int dx = offset[0];
                int dz = offset[1];
                if (Math.abs(dx) > rad || Math.abs(dz) > rad) continue;

                int cx = playerChunk.x + dx;
                int cz = playerChunk.z + dz;
                if (!mc.world.getChunkManager().isChunkLoaded(cx, cz)) continue;

                ChunkPos cp = new ChunkPos(cx, cz);
                ScanSnapshot prev = scanCache.get(cp);
                if (prev != null && (totalTicks - prev.scannedAtTick()) < CACHE_TTL_TICKS) {
                    continue;
                }

                WorldChunk chunk = mc.world.getWorldChunk(new BlockPos(cx * 16, 0, cz * 16));
                int surfaceY = mc.world.getTopY(Heightmap.Type.WORLD_SURFACE, cx * 16 + 8, cz * 16 + 8);
                ScanSnapshot fresh = scanChunk(chunk, prev, surfaceY, totalTicks);
                scanCache.put(cp, fresh);
                updateReport(cp, fresh, dwellSeconds.getOrDefault(cp, 0), surfaceY);
                scanned++;

                if (scanned >= 2 && (System.nanoTime() - startNs) >= budgetNs) {
                    break;
                }
            }
        }

        cachedChunkCount = scanCache.size();
        if (scanned > 0) {
            double ms = (System.nanoTime() - startNs) / 1_000_000.0;
            lastScanMs = lastScanMs * 0.75 + ms * 0.25;
        }

        // 3. Recompute connected clusters whenever results changed
        if (clustersDirty || totalTicks % 40L == 0L) {
            rebuildClusters();
            clustersDirty = false;
        }
    }

    private ScanSnapshot scanChunk(WorldChunk chunk, ScanSnapshot prev, int surfaceY, long tickNow) {
        int growthTips = 0;
        int maxAgeTips = 0;
        int ageSum = 0;
        int autoCount = 0;
        int lightCount = 0;
        int tallStackCount = 0;
        int composterFilled = 0;
        int railCount = 0;
        int cobwebCount = 0;
        int fencePlankCount = 0;
        boolean hasSpawner = false;
        boolean hasTrialMarker = false;

        double storagePoints = 0.0;
        double utilityPoints = 0.0;
        int blockEntityCount = 0;
        int shulkerCount = 0;
        int chestLikeCount = 0;

        double weightedY = 0.0;
        double totalWeight = 0.0;

        // 1. Exact block-entity scan (never skips any storage or station)
        if (checkBaseAuto.get()) {
            for (BlockEntity be : chunk.getBlockEntities().values()) {
                blockEntityCount++;
                int wy = be.getPos().getY();
                double pts = 0.0;

                if (be instanceof ShulkerBoxBlockEntity) {
                    shulkerCount++;
                    storagePoints += 16.0;
                    pts = 16.0;
                } else if (be instanceof BeaconBlockEntity) {
                    utilityPoints += 22.0;
                    pts = 22.0;
                } else if (be instanceof CrafterBlockEntity) {
                    utilityPoints += 10.0;
                    autoCount += 2;
                    pts = 10.0;
                } else if (be instanceof EnchantingTableBlockEntity || be instanceof EnderChestBlockEntity) {
                    utilityPoints += 8.0;
                    pts = 8.0;
                } else if (be instanceof HopperBlockEntity) {
                    storagePoints += 4.5;
                    autoCount++;
                    pts = 4.5;
                } else if (be instanceof ChestBlockEntity || be instanceof BarrelBlockEntity) {
                    chestLikeCount++;
                    storagePoints += 3.5;
                    pts = 3.5;
                } else if (be instanceof AbstractFurnaceBlockEntity) {
                    utilityPoints += 3.5;
                    pts = 3.5;
                } else if (be instanceof DecoratedPotBlockEntity) {
                    storagePoints += 2.0;
                    pts = 2.0;
                } else {
                    Block b = be.getCachedState().getBlock();
                    if (b == Blocks.BREWING_STAND) {
                        utilityPoints += 5.0;
                        pts = 5.0;
                    } else if (b == Blocks.SPAWNER) {
                        hasSpawner = true;
                    } else if (b == Blocks.TRIAL_SPAWNER || b == Blocks.VAULT) {
                        hasTrialMarker = true;
                    }
                }

                if (pts > 0.0) {
                    weightedY += wy * pts;
                    totalWeight += pts;
                }
            }
        }

        // 2. Fast palette-filtered ChunkSection scan
        boolean wantGrowth = checkGrowthAge.get();
        boolean wantBlocks = checkBaseAuto.get();
        boolean wantFilter = filterStructures.get();

        if (wantGrowth || wantBlocks || wantFilter) {
            ChunkSection[] sections = chunk.getSectionArray();
            int bottomY = chunk.getBottomY();
            int maxY = bottomY + chunk.getHeight();

            for (int i = 0; i < sections.length; i++) {
                ChunkSection sec = sections[i];
                if (sec == null || sec.isEmpty()) continue;

                boolean scanThis = (wantGrowth && sec.hasAny(PlayerBypassModule::isGrowthTip))
                        || (wantBlocks && sec.hasAny(PlayerBypassModule::isActivityBlock))
                        || (wantFilter && sec.hasAny(PlayerBypassModule::isStructureMarker));
                if (!scanThis) continue;

                int secBaseY = bottomY + (i << 4);
                for (int ly = 0; ly < 16; ly++) {
                    int wy = secBaseY + ly;
                    for (int lx = 0; lx < 16; lx++) {
                        for (int lz = 0; lz < 16; lz++) {
                            BlockState state = sec.getBlockState(lx, ly, lz);
                            Block b = state.getBlock();

                            // Growth-age random-tick clock
                            if (wantGrowth && isGrowthTip(state) && state.contains(Properties.AGE_25)) {
                                boolean unblocked;
                                if (b == Blocks.KELP) {
                                    unblocked = getState(sections, bottomY, maxY, lx, wy + 1, lz).getBlock() == Blocks.WATER;
                                } else if (b == Blocks.TWISTING_VINES) {
                                    unblocked = getState(sections, bottomY, maxY, lx, wy + 1, lz).isAir();
                                } else {
                                    unblocked = getState(sections, bottomY, maxY, lx, wy - 1, lz).isAir();
                                }

                                if (unblocked) {
                                    int age = state.get(Properties.AGE_25);
                                    growthTips++;
                                    ageSum += age;
                                    if (age >= 25) maxAgeTips++;
                                    weightedY += wy * 1.5;
                                    totalWeight += 1.5;
                                }
                            }

                            // Automation, workstations, underground lighting, player-stacked plants
                            if (wantBlocks) {
                                if (isAutomationBlock(b)) {
                                    autoCount++;
                                    weightedY += wy * 3.0;
                                    totalWeight += 3.0;
                                } else if (isWorkstationBlock(b)) {
                                    utilityPoints += 2.5;
                                    weightedY += wy * 2.5;
                                    totalWeight += 2.5;
                                } else if (wy < 48 && isPlayerLightBlock(b)) {
                                    lightCount++;
                                    weightedY += wy * 0.6;
                                    totalWeight += 0.6;
                                } else if (b == Blocks.COMPOSTER && state.contains(Properties.LEVEL_8)
                                        && state.get(Properties.LEVEL_8) > 0) {
                                    composterFilled++;
                                    weightedY += wy * 2.0;
                                    totalWeight += 2.0;
                                } else if ((b == Blocks.SUGAR_CANE || b == Blocks.CACTUS)
                                        && getState(sections, bottomY, maxY, lx, wy - 1, lz).getBlock() != b) {
                                    // Natural gen/growth caps at 3 blocks; 4+ signals manual stacking
                                    int h = 1;
                                    while (h < 6 && getState(sections, bottomY, maxY, lx, wy + h, lz).getBlock() == b) {
                                        h++;
                                    }
                                    if (h >= 4) {
                                        tallStackCount++;
                                        weightedY += wy * 4.0;
                                        totalWeight += 4.0;
                                    }
                                }
                            }

                            // Natural structure signatures for false-positive suppression
                            if (wantFilter) {
                                if (b == Blocks.RAIL) railCount++;
                                else if (b == Blocks.COBWEB) cobwebCount++;
                                else if (b == Blocks.OAK_FENCE || b == Blocks.DARK_OAK_FENCE
                                        || b == Blocks.OAK_PLANKS || b == Blocks.DARK_OAK_PLANKS) {
                                    fencePlankCount++;
                                } else if (b == Blocks.SPAWNER) {
                                    hasSpawner = true;
                                } else if (b == Blocks.TRIAL_SPAWNER || b == Blocks.VAULT) {
                                    hasTrialMarker = true;
                                }
                            }
                        }
                    }
                }
            }
        }

        boolean dungeonLike = hasSpawner && chestLikeCount <= 2 && shulkerCount == 0 && autoCount == 0;
        boolean mineshaftLike = railCount >= 2 && (cobwebCount >= 1 || fencePlankCount >= 4)
                && shulkerCount == 0 && autoCount <= 1;
        boolean trialLike = hasTrialMarker && shulkerCount == 0 && autoCount <= 1;

        int coreY = totalWeight > 0.0
                ? (int) Math.round(Math.max(BEDROCK_Y, Math.min(319.0, weightedY / totalWeight)))
                : surfaceY;

        // Live delta detection against prior scan
        long lastDeltaTick = prev != null ? prev.lastDeltaTick() : -DELTA_HIGHLIGHT_TICKS - 1L;
        if (trackLiveDelta.get() && prev != null) {
            boolean tipsAged = growthTips >= 2 && growthTips == prev.growthTips() && ageSum > prev.ageSum();
            boolean maxAgeIncreased = growthTips >= 2 && maxAgeTips > prev.maxAgeTips() && growthTips <= prev.growthTips() + 1;
            boolean beChanged = blockEntityCount != prev.blockEntityCount();
            if (tipsAged || maxAgeIncreased || beChanged) {
                lastDeltaTick = tickNow;
            }
        }

        return new ScanSnapshot(
                growthTips, maxAgeTips, ageSum, blockEntityCount,
                shulkerCount, chestLikeCount, autoCount, lightCount,
                tallStackCount, composterFilled,
                dungeonLike, mineshaftLike, trialLike,
                storagePoints, utilityPoints,
                surfaceY, coreY, tickNow, lastDeltaTick
        );
    }

    private void updateReport(ChunkPos cp, ScanSnapshot snap, int dwellSecs, int surfaceY) {
        double confidence = 0.0;
        int signalCount = 0;
        int tagMask = 0;
        boolean hasDelta = false;
        int coreY = surfaceY;

        if (trackLiveDwell.get() && dwellSecs > 0) {
            int target = Math.max(5, minDwellSec.get().intValue());
            if (dwellSecs >= target) {
                confidence += Math.min(48.0, 28.0 + (dwellSecs - target) * 0.4);
                signalCount++;
                tagMask |= TAG_DWELL;
            } else if (dwellSecs >= target * 0.5) {
                confidence += (dwellSecs / (double) target) * 18.0;
            }
        }

        if (snap != null) {
            coreY = snap.coreY();

            // Live delta signal
            if (trackLiveDelta.get() && (totalTicks - snap.lastDeltaTick()) <= DELTA_HIGHLIGHT_TICKS) {
                hasDelta = true;
                confidence += 32.0;
                signalCount++;
                tagMask |= TAG_DELTA;
            }

            // Growth-age random-tick clock with sample-size damping
            if (checkGrowthAge.get() && snap.growthTips() >= minGrowthTips.get().intValue()) {
                double maxRatio = (double) snap.maxAgeTips() / snap.growthTips();
                double meanAgeNorm = (snap.ageSum() / (double) snap.growthTips()) / 25.0;
                double sampleTrust = 1.0 - Math.exp(-snap.growthTips() / 5.0);
                double pct = maxRatio * 100.0;

                if (pct >= minMaxAgePct.get()) {
                    double clockPts = (maxRatio * 0.72 + meanAgeNorm * 0.28) * sampleTrust * 58.0;
                    confidence += Math.min(54.0, clockPts);
                    signalCount++;
                    tagMask |= TAG_GROWTH;
                } else if (pct >= minMaxAgePct.get() * 0.65) {
                    confidence += maxRatio * sampleTrust * 18.0;
                }
            }

            // Base, automation, lighting, and manual stack signals (with structure discounts)
            if (checkBaseAuto.get()) {
                double storagePts = snap.storagePoints();
                double utilPts = snap.utilityPoints();
                double lightPts = Math.min(20.0, snap.lightCount() * 1.4);

                boolean discounted = false;
                if (filterStructures.get()) {
                    if (snap.trialLike()) {
                        storagePts *= 0.25;
                        utilPts *= 0.30;
                        discounted = true;
                    } else if (snap.dungeonLike()) {
                        storagePts *= 0.25;
                        discounted = true;
                    } else if (snap.mineshaftLike()) {
                        storagePts *= 0.25;
                        lightPts *= 0.20;
                        discounted = true;
                    }
                }
                if (discounted) tagMask |= TAG_FILTERED;

                double basePts = Math.min(34.0, storagePts * 0.95) + Math.min(28.0, utilPts * 1.05);
                if (basePts >= 12.0) {
                    confidence += Math.min(48.0, basePts);
                    signalCount++;
                    tagMask |= TAG_STORAGE;
                } else {
                    confidence += basePts * 0.65;
                }

                if (snap.autoCount() >= 3) {
                    confidence += Math.min(30.0, snap.autoCount() * 3.5);
                    signalCount++;
                    tagMask |= TAG_AUTO;
                } else if (snap.autoCount() > 0) {
                    confidence += snap.autoCount() * 2.5;
                }

                if (snap.lightCount() >= 5 && lightPts >= 6.0) {
                    confidence += Math.min(18.0, lightPts);
                    signalCount++;
                    tagMask |= TAG_LIGHTS;
                }

                if (snap.tallStackCount() > 0 || snap.composterFilled() >= 2) {
                    confidence += Math.min(16.0, snap.tallStackCount() * 9.0 + snap.composterFilled() * 3.0);
                    signalCount++;
                    tagMask |= TAG_STACK;
                }
            }
        }

        // Multi-signal agreement bonus (reward chunks backed by 2+ independent clues)
        if (signalCount >= 3) confidence += 16.0;
        else if (signalCount == 2) confidence += 8.0;

        confidence = Math.max(0.0, Math.min(100.0, confidence));

        if (confidence >= minConfidence.get()) {
            FlagReason reason;
            if ((tagMask & TAG_DWELL) != 0) reason = FlagReason.LIVE_DWELL;
            else if (hasDelta) reason = FlagReason.LIVE_DELTA;
            else if (confidence >= 82.0 && signalCount >= 2) reason = FlagReason.CRITICAL_BASE;
            else if ((tagMask & (TAG_STORAGE | TAG_AUTO | TAG_STACK)) != 0) reason = FlagReason.BASE_CLUSTER;
            else reason = FlagReason.GROWTH_AGE;

            reports.put(cp, new ChunkReport(cp, confidence, signalCount, tagMask, dwellSecs, surfaceY, coreY, hasDelta, reason));
            FLAGGED_CHUNKS.put(cp, surfaceY);
            clustersDirty = true;
        } else {
            if (reports.remove(cp) != null) clustersDirty = true;
            FLAGGED_CHUNKS.remove(cp);
        }
    }

    private void rebuildClusters() {
        if (reports.isEmpty()) {
            activeClusters = List.of();
            return;
        }

        if (!mergeZones.get()) {
            List<ClusterZone> singles = new ArrayList<>(reports.size());
            for (ChunkReport r : reports.values()) {
                singles.add(new ClusterZone(
                        Set.of(r.pos()), r.pos(), r.confidence(), r.signalCount(),
                        r.tagMask(), r.dwellSecs(), r.surfaceY(), r.coreY(), r.hasDelta(), r.reason()
                ));
            }
            singles.sort(Comparator.comparingDouble(ClusterZone::confidence).reversed());
            activeClusters = List.copyOf(singles);
            return;
        }

        Map<ChunkPos, ChunkReport> snapshot = new HashMap<>(reports);
        Set<ChunkPos> visited = new HashSet<>();
        List<ClusterZone> built = new ArrayList<>();
        Deque<ChunkPos> queue = new ArrayDeque<>();

        for (ChunkReport seed : snapshot.values()) {
            if (!visited.add(seed.pos())) continue;

            Set<ChunkPos> members = new HashSet<>();
            queue.clear();
            queue.add(seed.pos());

            ChunkReport anchor = seed;
            int unionMask = 0;
            int maxSignals = 0;
            int maxDwell = 0;
            int maxSurfaceY = seed.surfaceY();
            double sumCoreY = 0.0;
            double sumWeight = 0.0;
            boolean anyDelta = false;

            while (!queue.isEmpty()) {
                ChunkPos cur = queue.poll();
                ChunkReport r = snapshot.get(cur);
                if (r == null) continue;

                members.add(cur);
                unionMask |= r.tagMask();
                if (r.signalCount() > maxSignals) maxSignals = r.signalCount();
                if (r.dwellSecs() > maxDwell) maxDwell = r.dwellSecs();
                if (r.surfaceY() > maxSurfaceY) maxSurfaceY = r.surfaceY();
                if (r.hasDelta()) anyDelta = true;
                if (r.confidence() > anchor.confidence()) anchor = r;

                double w = Math.max(1.0, r.confidence());
                sumCoreY += r.coreY() * w;
                sumWeight += w;

                for (int[] d : DIRS_4) {
                    ChunkPos nb = new ChunkPos(cur.x + d[0], cur.z + d[1]);
                    if (snapshot.containsKey(nb) && visited.add(nb)) {
                        queue.add(nb);
                    }
                }
            }

            // Cluster synergy bonus when multiple adjacent chunks agree
            double synergy = members.size() > 1 ? Math.min(18.0, (members.size() - 1) * 5.0) : 0.0;
            double finalConf = Math.min(100.0, anchor.confidence() + synergy);
            int avgCoreY = sumWeight > 0.0 ? (int) Math.round(sumCoreY / sumWeight) : anchor.coreY();

            FlagReason primary = anchor.reason();
            if ((unionMask & TAG_DWELL) != 0) primary = FlagReason.LIVE_DWELL;
            else if (anyDelta) primary = FlagReason.LIVE_DELTA;
            else if (finalConf >= 82.0 && (maxSignals >= 2 || members.size() >= 2)) primary = FlagReason.CRITICAL_BASE;

            built.add(new ClusterZone(
                    Set.copyOf(members), anchor.pos(), finalConf, maxSignals,
                    unionMask, maxDwell, maxSurfaceY, avgCoreY, anyDelta, primary
            ));
        }

        built.sort(Comparator.comparingDouble(ClusterZone::confidence).reversed());
        activeClusters = List.copyOf(built);
    }

    @Override
    public void renderOverlay(DrawContext ctx, MinecraftClient mc, float tickDelta) {
        if (!enabled() || mc == null || mc.world == null || mc.player == null) return;

        int sw = mc.getWindow().getScaledWidth();
        int sh = mc.getWindow().getScaledHeight();
        if (sw <= 0 || sh <= 0) return;

        List<ClusterZone> zones = activeClusters;

        if (showHudCounter.get()) {
            drawHudBadge(ctx, mc, zones.size());
        }

        if (zones.isEmpty() || !WorldProjection.isValid()) return;

        Entity camEntity = mc.getCameraEntity() != null ? mc.getCameraEntity() : mc.player;
        float baseOpacity = beamOpacity.get().floatValue();
        double widthSetting = beamWidth.get();
        double extraTop = beamHeight.get();
        boolean pulse = pulseEffect.get();
        boolean drawDepth = depthRings.get();
        boolean drawOutline = showOutlines.get();
        boolean drawLabels = showLabels.get();
        int labelBudget = maxLabels.get().intValue();
        boolean drawTracers = showTracers.get();
        double timeSec = System.currentTimeMillis() / 1000.0;

        int coreWhite = 0xFF000000 | (CORE_RGB & 0x00FFFFFF);
        int labelsDrawn = 0;

        for (int idx = 0; idx < zones.size(); idx++) {
            ClusterZone zone = zones.get(idx);
            int rgb = colorForReason(zone.reason());
            int baseColor = 0xFF000000 | (rgb & 0x00FFFFFF);

            float wave = pulse
                    ? (float) (0.86 + 0.14 * Math.sin(timeSec * 3.1 + idx * 1.17))
                    : 1.0f;
            float confScale = (float) (0.72 + 0.28 * (zone.confidence() / 100.0));
            float opacity = clamp01(baseOpacity * wave * confScale);

            ChunkPos anchor = zone.anchor();
            double acx = anchor.getStartX() + 8.0;
            double acz = anchor.getStartZ() + 8.0;
            double topY = Math.max(zone.surfaceY(), 64.0) + extraTop;
            double dist = Math.max(4.0, Math.hypot(acx - camEntity.getX(), acz - camEntity.getZ()));
            float masterThick = (float) Math.max(1.6, Math.min(9.0, (widthSetting * 155.0) / dist));

            // 1. Secondary thinner beams for member chunks inside a merged base cluster
            if (zone.chunks().size() > 1) {
                float subThick = Math.max(1.0f, masterThick * 0.42f);
                for (ChunkPos cp : zone.chunks()) {
                    if (cp.equals(anchor)) continue;
                    double mx = cp.getStartX() + 8.0;
                    double mz = cp.getStartZ() + 8.0;
                    drawBeam(ctx, sw, sh, mx, BEDROCK_Y, mz, topY - extraTop * 0.35,
                            baseColor, coreWhite, opacity * 0.36f, subThick);
                }
            }

            // 2. Primary glowing vertical beam from bedrock (-64) up past the surface
            drawBeam(ctx, sw, sh, acx, BEDROCK_Y, acz, topY, baseColor, coreWhite, opacity, masterThick);

            // 3. Core depth bracket ring along the beam (shows exact Y of detected base/growth)
            if (drawDepth) {
                double ringY = Math.max(BEDROCK_Y, Math.min(zone.surfaceY(), zone.coreY()));
                double r = 2.2;
                int ringFeather = Theme.alpha(baseColor, opacity * 0.32f);
                int ringCore = Theme.alpha(coreWhite, opacity * 0.88f);
                drawHorizontalBox(ctx, sw, sh, acx - r, acz - r, acx + r, acz + r, ringY, ringFeather, ringCore, 1.5f);
            }

            // 4. Merged outer perimeter outline at surface and bedrock
            if (drawOutline) {
                int rimFeather = Theme.alpha(baseColor, opacity * 0.28f);
                int rimCore = Theme.alpha(baseColor, opacity * 0.78f);
                drawClusterPerimeter(ctx, sw, sh, zone.chunks(), zone.surfaceY() + 0.08, rimFeather, rimCore, 1.8f);
                drawClusterPerimeter(ctx, sw, sh, zone.chunks(), BEDROCK_Y, rimFeather, rimCore, 1.5f);
            }

            // 5. Optional tracer from lower-center screen to zone core
            if (drawTracers && idx < 4) {
                WorldProjection.toClip(acx, zone.coreY(), acz, proj);
                if (proj.w >= NEAR_W) {
                    float tx = (proj.x / proj.w * 0.5f + 0.5f) * sw;
                    float ty = (0.5f - proj.y / proj.w * 0.5f) * sh;
                    if (Float.isFinite(tx) && Float.isFinite(ty)
                            && tx >= -sw && tx <= sw * 2f && ty >= -sh && ty <= sh * 2f) {
                        Gfx.smoothLine(ctx, sw * 0.5f, sh * 0.90f, tx, ty,
                                Theme.alpha(baseColor, opacity * 0.45f), 1.3f);
                    }
                }
            }

            // 6. Floating frosted label above the beam
            if (drawLabels && labelsDrawn < labelBudget && mc.textRenderer != null) {
                WorldProjection.toClip(acx, topY + 2.0, acz, proj);
                if (proj.w >= NEAR_W) {
                    float sx = (proj.x / proj.w * 0.5f + 0.5f) * sw;
                    float sy = (0.5f - proj.y / proj.w * 0.5f) * sh;
                    if (Float.isFinite(sx) && Float.isFinite(sy)
                            && sx >= 0 && sx <= sw && sy >= 0 && sy <= sh) {
                        drawZoneLabel(ctx, mc, sw, sh, sx, sy, zone, baseColor, dist);
                        labelsDrawn++;
                    }
                }
            }
        }
    }

    private void drawBeam(DrawContext ctx, int sw, int sh,
                          double x, double yMin, double z, double yMax,
                          int baseColor, int coreWhite, float opacity, float thick) {
        if (!WorldProjection.clipSegment(x, yMin, z, x, yMax, z, sw, sh, seg)) return;
        if (Math.hypot(seg[2] - seg[0], seg[3] - seg[1]) < 0.35) return;

        Gfx.smoothLine(ctx, seg[0], seg[1], seg[2], seg[3], Theme.alpha(baseColor, opacity * 0.14f), thick * 4.2f);
        Gfx.smoothLine(ctx, seg[0], seg[1], seg[2], seg[3], Theme.alpha(baseColor, opacity * 0.32f), thick * 2.2f);
        Gfx.smoothLine(ctx, seg[0], seg[1], seg[2], seg[3], Theme.alpha(baseColor, opacity * 0.92f), thick);
        Gfx.smoothLine(ctx, seg[0], seg[1], seg[2], seg[3], Theme.alpha(coreWhite, opacity * 0.72f), Math.max(0.75f, thick * 0.38f));
    }

    private void drawClusterPerimeter(DrawContext ctx, int sw, int sh,
                                      Set<ChunkPos> chunks, double y,
                                      int featherCol, int coreCol, float thick) {
        for (ChunkPos cp : chunks) {
            double x0 = cp.getStartX();
            double z0 = cp.getStartZ();
            double x1 = x0 + 16.0;
            double z1 = z0 + 16.0;

            if (!chunks.contains(new ChunkPos(cp.x, cp.z - 1))) {
                drawSeg(ctx, sw, sh, x0, y, z0, x1, y, z0, featherCol, coreCol, thick);
            }
            if (!chunks.contains(new ChunkPos(cp.x, cp.z + 1))) {
                drawSeg(ctx, sw, sh, x1, y, z1, x0, y, z1, featherCol, coreCol, thick);
            }
            if (!chunks.contains(new ChunkPos(cp.x - 1, cp.z))) {
                drawSeg(ctx, sw, sh, x0, y, z1, x0, y, z0, featherCol, coreCol, thick);
            }
            if (!chunks.contains(new ChunkPos(cp.x + 1, cp.z))) {
                drawSeg(ctx, sw, sh, x1, y, z0, x1, y, z1, featherCol, coreCol, thick);
            }
        }
    }

    private void drawHorizontalBox(DrawContext ctx, int sw, int sh,
                                   double x0, double z0, double x1, double z1, double y,
                                   int featherCol, int coreCol, float thick) {
        drawSeg(ctx, sw, sh, x0, y, z0, x1, y, z0, featherCol, coreCol, thick);
        drawSeg(ctx, sw, sh, x1, y, z0, x1, y, z1, featherCol, coreCol, thick);
        drawSeg(ctx, sw, sh, x1, y, z1, x0, y, z1, featherCol, coreCol, thick);
        drawSeg(ctx, sw, sh, x0, y, z1, x0, y, z0, featherCol, coreCol, thick);
    }

    private void drawSeg(DrawContext ctx, int sw, int sh,
                         double x0, double y0, double z0,
                         double x1, double y1, double z1,
                         int featherCol, int coreCol, float thick) {
        if (!WorldProjection.clipSegment(x0, y0, z0, x1, y1, z1, sw, sh, seg)) return;
        if (Math.hypot(seg[2] - seg[0], seg[3] - seg[1]) < 0.35) return;
        Gfx.smoothLine(ctx, seg[0], seg[1], seg[2], seg[3], featherCol, thick + 2.4f);
        Gfx.smoothLine(ctx, seg[0], seg[1], seg[2], seg[3], coreCol, thick);
    }

    private void drawZoneLabel(DrawContext ctx, MinecraftClient mc, int sw, int sh,
                               float sx, float sy, ClusterZone zone, int accentColor, double dist) {
        String title = labelTitle(zone.reason()) + " " + Math.round(zone.confidence()) + "%";
        String meta = Math.round(dist) + "m | Y:" + zone.coreY();
        if (zone.chunks().size() > 1) meta += " | " + zone.chunks().size() + "ch";

        String tags = formatTags(zone.tagMask(), zone.dwellSecs());
        int w1 = mc.textRenderer.getWidth(title);
        int w2 = mc.textRenderer.getWidth(meta);
        int w3 = tags.isEmpty() ? 0 : mc.textRenderer.getWidth(tags);
        int boxW = Math.max(w1, Math.max(w2, w3)) + 10;
        int boxH = tags.isEmpty() ? 22 : 32;

        int x0 = clampInt(Math.round(sx - boxW * 0.5f), 4, Math.max(4, sw - boxW - 4));
        int y0 = clampInt(Math.round(sy - boxH - 4), 4, Math.max(4, sh - boxH - 4));

        // Frosted dark pill with accent left bar
        ctx.fill(x0, y0, x0 + boxW, y0 + boxH, 0xC40D1117);
        ctx.fill(x0, y0, x0 + 2, y0 + boxH, accentColor);

        ctx.drawTextWithShadow(mc.textRenderer, title, x0 + 6, y0 + 3, accentColor);
        ctx.drawTextWithShadow(mc.textRenderer, meta, x0 + 6, y0 + 13, 0xFFD0D7DE);
        if (!tags.isEmpty()) {
            ctx.drawTextWithShadow(mc.textRenderer, tags, x0 + 6, y0 + 22, 0xFF8B949E);
        }
    }

    private void drawHudBadge(DrawContext ctx, MinecraftClient mc, int zoneCount) {
        if (mc.textRenderer == null) return;
        String text = String.format("PB  %d zones | %d chunks | %.1fms",
                zoneCount, cachedChunkCount, lastScanMs);
        int w = mc.textRenderer.getWidth(text) + 12;
        int x = 8;
        int y = 8;
        ctx.fill(x, y, x + w, y + 15, 0xB80D1117);
        ctx.fill(x, y, x + 2, y + 15, zoneCount > 0 ? 0xFF00E5FF : 0xFF6E7681);
        ctx.drawTextWithShadow(mc.textRenderer, text, x + 6, y + 4, 0xFFE6EDF3);
    }

    private static String labelTitle(FlagReason reason) {
        return switch (reason) {
            case LIVE_DWELL -> "DWELL";
            case LIVE_DELTA -> "DELTA";
            case CRITICAL_BASE -> "BASE!";
            case BASE_CLUSTER -> "BASE";
            case GROWTH_AGE -> "CLOCK";
        };
    }

    private static int colorForReason(FlagReason reason) {
        return switch (reason) {
            case LIVE_DWELL -> COLOR_DWELL;
            case LIVE_DELTA -> COLOR_DELTA;
            case CRITICAL_BASE -> COLOR_CRITICAL;
            case BASE_CLUSTER -> COLOR_BASE;
            case GROWTH_AGE -> COLOR_GROWTH;
        };
    }

    private static String formatTags(int mask, int dwellSecs) {
        StringBuilder sb = new StringBuilder();
        if ((mask & TAG_DWELL) != 0) appendTag(sb, dwellSecs + "s");
        if ((mask & TAG_DELTA) != 0) appendTag(sb, "LIVE");
        if ((mask & TAG_GROWTH) != 0) appendTag(sb, "AGE25");
        if ((mask & TAG_STORAGE) != 0) appendTag(sb, "STOR");
        if ((mask & TAG_AUTO) != 0) appendTag(sb, "AUTO");
        if ((mask & TAG_STACK) != 0) appendTag(sb, "4H+");
        if ((mask & TAG_LIGHTS) != 0) appendTag(sb, "LIT");
        return sb.toString();
    }

    private static void appendTag(StringBuilder sb, String tag) {
        if (sb.length() > 0) sb.append(' ');
        sb.append(tag);
    }

    private static boolean isGrowthTip(BlockState state) {
        Block b = state.getBlock();
        return b == Blocks.KELP
                || b == Blocks.CAVE_VINES
                || b == Blocks.WEEPING_VINES
                || b == Blocks.TWISTING_VINES;
    }

    private static boolean isActivityBlock(BlockState state) {
        Block b = state.getBlock();
        return isAutomationBlock(b) || isWorkstationBlock(b) || isPlayerLightBlock(b)
                || b == Blocks.COMPOSTER || b == Blocks.SUGAR_CANE || b == Blocks.CACTUS;
    }

    private static boolean isAutomationBlock(Block b) {
        return b == Blocks.HOPPER || b == Blocks.OBSERVER || b == Blocks.COMPARATOR
                || b == Blocks.REPEATER || b == Blocks.PISTON || b == Blocks.STICKY_PISTON
                || b == Blocks.DISPENSER || b == Blocks.DROPPER || b == Blocks.REDSTONE_WIRE
                || b == Blocks.CRAFTER || b == Blocks.TARGET;
    }

    private static boolean isWorkstationBlock(Block b) {
        return b == Blocks.CRAFTING_TABLE || b == Blocks.ANVIL || b == Blocks.SMITHING_TABLE
                || b == Blocks.GRINDSTONE || b == Blocks.STONECUTTER || b == Blocks.LOOM
                || b == Blocks.CARTOGRAPHY_TABLE;
    }

    private static boolean isPlayerLightBlock(Block b) {
        return b == Blocks.TORCH || b == Blocks.WALL_TORCH || b == Blocks.LANTERN
                || b == Blocks.SOUL_LANTERN || b == Blocks.END_ROD || b == Blocks.GLOWSTONE
                || b == Blocks.SEA_LANTERN || b == Blocks.SHROOMLIGHT || b == Blocks.JACK_O_LANTERN;
    }

    private static boolean isStructureMarker(BlockState state) {
        Block b = state.getBlock();
        return b == Blocks.RAIL || b == Blocks.COBWEB || b == Blocks.OAK_FENCE
                || b == Blocks.DARK_OAK_FENCE || b == Blocks.OAK_PLANKS || b == Blocks.DARK_OAK_PLANKS
                || b == Blocks.SPAWNER || b == Blocks.TRIAL_SPAWNER || b == Blocks.VAULT;
    }

    private static BlockState getState(ChunkSection[] sections, int bottomY, int maxY, int lx, int wy, int lz) {
        if (wy < bottomY || wy >= maxY) return Blocks.AIR.getDefaultState();
        int idx = (wy - bottomY) >> 4;
        if (idx < 0 || idx >= sections.length) return Blocks.AIR.getDefaultState();
        ChunkSection sec = sections[idx];
        if (sec == null || sec.isEmpty()) return Blocks.AIR.getDefaultState();
        return sec.getBlockState(lx, wy & 15, lz);
    }

    private static boolean isOutside(ChunkPos cp, ChunkPos center, int rad) {
        return Math.abs(cp.x - center.x) > rad || Math.abs(cp.z - center.z) > rad;
    }

    private static float clamp01(float v) {
        return v < 0.0f ? 0.0f : (v > 1.0f ? 1.0f : v);
    }

    private static int clampInt(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
