package com.jernclient.module;

import com.jernclient.basefinder.BaseFinder;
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
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.BedBlockEntity;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.block.entity.SignBlockEntity;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.Camera;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.Heightmap;
import net.minecraft.world.World;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.WorldChunk;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Surface-to-bedrock cave analyzer focused on base-sign detection, 3D cavity highlights, live colors, and tracers. */
public final class CaveAnalyzerModule extends HudModule implements HudOverlay {
    private static final double NEAR = 0.25;
    private static final int MAX_LABELS_CACHE = 40;

    // Scan settings
    private final ModeSetting scanMode = add(new ModeSetting("Scan mode", "Balanced", "Fast", "Balanced", "Deep"));
    private final NumberSetting radius = add(new NumberSetting("Range (chunks)", 6, 2, 12, 1));
    private final BoolSetting fullY = add(new BoolSetting("Surf to Bedrock", true));
    private final NumberSetting minY = add(new NumberSetting("Min Y", -64, -64, 64, 4));
    private final NumberSetting maxY = add(new NumberSetting("Max Y", 64, -32, 320, 8));
    private final NumberSetting surfaceTrim = add(new NumberSetting("Surface trim", 0, 0, 16, 1));
    private final NumberSetting rescanSec = add(new NumberSetting("Rescan (s)", 20, 5, 90, 5));

    // Base & cave filters
    private final NumberSetting minBasePct = add(new NumberSetting("Min base %", 20, 5, 90, 5));
    private final BoolSetting ignoreNatural = add(new BoolSetting("Ignore natural", true));
    private final BoolSetting highlightCaves = add(new BoolSetting("Highlight caves", true));
    private final NumberSetting minCavePct = add(new NumberSetting("Min cave %", 26, 8, 75, 2));
    private final BoolSetting trackLighting = add(new BoolSetting("Track lighting", true));
    private final BoolSetting trackRedstone = add(new BoolSetting("Track redstone", true));
    private final BoolSetting trackFarms = add(new BoolSetting("Track farms", true));
    private final BoolSetting trackBuilds = add(new BoolSetting("Track builds", true));

    // Highlight & tracer styling
    private final ModeSetting highlightMode = add(new ModeSetting("Highlight", "Box + Corners", "Box + Corners", "Wireframe", "Grid Box", "Brackets", "Off"));
    private final NumberSetting lineWidth = add(new NumberSetting("Line width", 1.25, 0.5, 3.0, 0.25));
    private final NumberSetting boxAlpha = add(new NumberSetting("Box opacity", 0.78, 0.15, 1.0, 0.05));
    private final NumberSetting maxShown = add(new NumberSetting("Max shown", 12, 1, 32, 1));
    private final ModeSetting tracerMode = add(new ModeSetting("Tracers", "Base Signs", "Base Signs", "Top Target", "All Shown", "Off"));
    private final ModeSetting tracerOrigin = add(new ModeSetting("Tracer origin", "Bottom", "Crosshair", "Bottom", "Top"));
    private final NumberSetting maxTracers = add(new NumberSetting("Max tracers", 6, 1, 20, 1));
    private final NumberSetting tracerWidth = add(new NumberSetting("Tracer width", 1.1, 0.5, 2.5, 0.1));
    private final NumberSetting tracerAlpha = add(new NumberSetting("Tracer alpha", 0.55, 0.1, 1.0, 0.05));
    private final BoolSetting showLabels = add(new BoolSetting("3D labels", true));
    private final BoolSetting verticalGuide = add(new BoolSetting("Vertical line", true));

    // Changeable category colors (applied live without rescanning)
    private final ColorSetting baseColor = add(new ColorSetting("Base Color", 0xFFFF3B5C));
    private final ColorSetting stashColor = add(new ColorSetting("Stash Color", 0xFFFFB703));
    private final ColorSetting farmColor = add(new ColorSetting("Farm / RS Color", 0xFFA855F7));
    private final ColorSetting exploredColor = add(new ColorSetting("Explored Color", 0xFFFACC15));
    private final ColorSetting caveColor = add(new ColorSetting("Cave Color", 0xFF2DD4BF));
    private final ColorSetting naturalColor = add(new ColorSetting("Natural Color", 0xFF64748B));

    // HUD settings
    private final BoolSetting showHud = add(new BoolSetting("Show in HUD", true));
    private final NumberSetting hudRows = add(new NumberSetting("HUD rows", 5, 1, 8, 1));

    private enum Kind {
        BASE(5),
        STASH(4),
        FARM(3),
        EXPLORED(2),
        NATURAL(1),
        CAVERN(0);

        final int priority;
        Kind(int priority) { this.priority = priority; }

        boolean isBaseSign() {
            return this == BASE || this == STASH || this == FARM || this == EXPLORED;
        }
    }

    private record ChunkScan(
            int cx, int cz,
            long scannedAtMs,
            int openPct,
            int cavMinX, int cavMinY, int cavMinZ, int cavMaxX, int cavMaxY, int cavMaxZ,
            boolean hasCavern,
            boolean hasSignBox,
            int signMinX, int signMinY, int signMinZ, int signMaxX, int signMaxY, int signMaxZ,
            int coreX, int coreY, int coreZ,
            int shulkers, int enderChests, int beacons, int underBeds, int surfBeds,
            int portals, int tier1Blocks, int workstations,
            int chests, int barrels, int hoppers, int furnaces,
            int redstone, int farms, int lights, int utilityBlocks, int buildBlocks, int signs,
            int spawners, int trialSpawners, int sculk,
            int natMineshaft, int natDungeon, int natTrial, int natGeode, int natStronghold,
            boolean isSurfaceColumn
    ) {}

    private record Target(
            int cx, int cz,
            Kind kind,
            String tag,
            int confidence,
            int score,
            int openPct,
            int coreX, int coreY, int coreZ,
            double bx0, double by0, double bz0,
            double bx1, double by1, double bz1,
            double centerX, double centerY, double centerZ,
            boolean hasCavern,
            double cx0, double cy0, double cz0,
            double cx1, double cy1, double cz1,
            String detail
    ) {}

    private record HudSnapshot(
            Target[] rows,
            int baseCount,
            int signCount,
            int caveCount,
            int scannedChunks,
            int totalChunks,
            int avgOpenPct,
            int hudW,
            int hudH
    ) {}

    // Client-thread scan cache
    private final Map<Long, ChunkScan> cache = new HashMap<>();
    private final List<long[]> sweepQueue = new ArrayList<>();
    private int sweepCursor = 0;
    private int lastCenterX = Integer.MIN_VALUE;
    private int lastCenterZ = Integer.MIN_VALUE;
    private int lastScanConfigHash = 0;
    private int lastFilterConfigHash = 0;
    private World lastWorld = null;
    private long lastPublishMs = 0;
    private boolean dirtyPublish = false;

    // Reusable label overlap buffer (no per-frame allocation)
    private final int[] labelBoxX0 = new int[MAX_LABELS_CACHE];
    private final int[] labelBoxY0 = new int[MAX_LABELS_CACHE];
    private final int[] labelBoxX1 = new int[MAX_LABELS_CACHE];
    private final int[] labelBoxY1 = new int[MAX_LABELS_CACHE];

    // Reusable Liang-Barsky clipped coordinates
    private double clipX0, clipY0, clipX1, clipY1;

    // Published immutable snapshots for renderOverlay / drawHud
    private volatile Target[] activeTargets = new Target[0];
    private volatile HudSnapshot hudSnap = new HudSnapshot(new Target[0], 0, 0, 0, 0, 0, 0, 174, 62);
    private volatile boolean gateOk = false;

    public CaveAnalyzerModule() {
        super("Cave Analyzer",
              "Surface-to-bedrock cave and base-sign analyzer with 3D highlights, changeable colors, and tracers.",
              Category.BASE_FINDING, false, "Top Left", 8, 96);
    }

    private int colorOf(Kind kind) {
        return switch (kind) {
            case BASE -> 0xFF000000 | (baseColor.rgb() & 0xFFFFFF);
            case STASH -> 0xFF000000 | (stashColor.rgb() & 0xFFFFFF);
            case FARM -> 0xFF000000 | (farmColor.rgb() & 0xFFFFFF);
            case EXPLORED -> 0xFF000000 | (exploredColor.rgb() & 0xFFFFFF);
            case NATURAL -> 0xFF000000 | (naturalColor.rgb() & 0xFFFFFF);
            case CAVERN -> 0xFF000000 | (caveColor.rgb() & 0xFFFFFF);
        };
    }

    private static long chunkKey(int cx, int cz) {
        return (((long) cx) << 32) | (cz & 0xFFFFFFFFL);
    }

    private int scanConfigHash() {
        int h = scanMode.get().hashCode();
        h = 31 * h + radius.intValue();
        h = 31 * h + (fullY.get() ? 1 : 0);
        h = 31 * h + minY.intValue();
        h = 31 * h + maxY.intValue();
        h = 31 * h + surfaceTrim.intValue();
        h = 31 * h + (trackLighting.get() ? 1 : 0);
        h = 31 * h + (trackRedstone.get() ? 1 : 0);
        h = 31 * h + (trackFarms.get() ? 1 : 0);
        h = 31 * h + (trackBuilds.get() ? 1 : 0);
        return h;
    }

    private int filterConfigHash() {
        int h = minBasePct.intValue();
        h = 31 * h + (ignoreNatural.get() ? 1 : 0);
        h = 31 * h + (highlightCaves.get() ? 1 : 0);
        h = 31 * h + minCavePct.intValue();
        h = 31 * h + maxShown.intValue();
        h = 31 * h + hudRows.intValue();
        return h;
    }

    private long tickBudgetNs() {
        if (scanMode.is("Fast")) return 1_000_000L;
        if (scanMode.is("Deep")) return 3_500_000L;
        return 2_000_000L;
    }

    @Override
    protected void onDisable() {
        cache.clear();
        sweepQueue.clear();
        sweepCursor = 0;
        activeTargets = new Target[0];
        hudSnap = new HudSnapshot(new Target[0], 0, 0, 0, 0, 0, 0, 174, 62);
        lastWorld = null;
        lastCenterX = Integer.MIN_VALUE;
        lastCenterZ = Integer.MIN_VALUE;
    }

    @Override
    public void onTick(MinecraftClient mc) {
        gateOk = Gate.ok(mc);
        if (!gateOk || mc.player == null || mc.world == null) {
            if (activeTargets.length > 0) onDisable();
            return;
        }

        if (mc.world != lastWorld) {
            cache.clear();
            sweepQueue.clear();
            sweepCursor = 0;
            lastWorld = mc.world;
            lastCenterX = Integer.MIN_VALUE;
            lastCenterZ = Integer.MIN_VALUE;
            dirtyPublish = true;
        }

        int scHash = scanConfigHash();
        if (scHash != lastScanConfigHash) {
            lastScanConfigHash = scHash;
            cache.clear();
            sweepQueue.clear();
            sweepCursor = 0;
            lastCenterX = Integer.MIN_VALUE;
            lastCenterZ = Integer.MIN_VALUE;
            dirtyPublish = true;
        }

        int fcHash = filterConfigHash();
        if (fcHash != lastFilterConfigHash) {
            lastFilterConfigHash = fcHash;
            dirtyPublish = true;
        }

        ChunkPos pc = mc.player.getChunkPos();
        int r = radius.intValue();
        if (pc.x != lastCenterX || pc.z != lastCenterZ || sweepQueue.isEmpty()) {
            lastCenterX = pc.x;
            lastCenterZ = pc.z;
            rebuildSweepQueue(pc.x, pc.z, r);
            evictOutOfRange(pc.x, pc.z, r + 2);
            dirtyPublish = true;
        }

        long nowMs = System.currentTimeMillis();
        long staleMs = rescanSec.intValue() * 1000L;
        long deadline = System.nanoTime() + tickBudgetNs();
        int checked = 0;
        int queueSize = sweepQueue.size();

        // Nearest-first chunk scanning under a hard frame-time budget
        while (checked < queueSize && System.nanoTime() < deadline) {
            if (sweepCursor >= queueSize) sweepCursor = 0;
            long[] entry = sweepQueue.get(sweepCursor++);
            int cx = (int) entry[0];
            int cz = (int) entry[1];
            checked++;

            if (!mc.world.isChunkLoaded(cx, cz)) continue;
            long key = chunkKey(cx, cz);
            ChunkScan prev = cache.get(key);
            if (prev != null && (nowMs - prev.scannedAtMs) < staleMs) continue;

            WorldChunk chunk = mc.world.getChunk(cx, cz);
            ChunkScan scanned = scanChunk(chunk, nowMs);
            cache.put(key, scanned);
            dirtyPublish = true;
        }

        if (dirtyPublish && (nowMs - lastPublishMs) >= 120L) {
            rebuildPublished(mc);
            dirtyPublish = false;
            lastPublishMs = nowMs;
        }
    }

    private void rebuildSweepQueue(int centerX, int centerZ, int r) {
        sweepQueue.clear();
        for (int dz = -r; dz <= r; dz++) {
            for (int dx = -r; dx <= r; dx++) {
                sweepQueue.add(new long[]{ centerX + dx, centerZ + dz, (long) dx * dx + (long) dz * dz });
            }
        }
        sweepQueue.sort(Comparator.comparingLong(a -> a[2]));
        sweepCursor = 0;
    }

    private void evictOutOfRange(int centerX, int centerZ, int maxR) {
        cache.values().removeIf(cs -> Math.abs(cs.cx - centerX) > maxR || Math.abs(cs.cz - centerZ) > maxR);
    }

    private ChunkScan scanChunk(WorldChunk chunk, long nowMs) {
        int chunkX = chunk.getPos().x;
        int chunkZ = chunk.getPos().z;
        int startX = chunk.getPos().getStartX();
        int startZ = chunk.getPos().getStartZ();
        int worldBottom = chunk.getBottomY();
        int worldTopExcl = worldBottom + chunk.getHeight();
        int bottomSec = chunk.getBottomSectionCoord();
        ChunkSection[] sections = chunk.getSectionArray();

        boolean useFullY = fullY.get();
        int trim = surfaceTrim.intValue();
        int userLo = Math.max(worldBottom, minY.intValue());
        int userHi = Math.min(worldTopExcl - 1, Math.max(userLo + 1, maxY.intValue()));

        // Sample ground surface Y across all 256 columns (ignores leaf canopies)
        int[] colSurf = new int[256];
        int chunkMaxSurf = worldBottom;
        for (int z = 0; z < 16; z++) {
            int rowOff = z << 4;
            for (int x = 0; x < 16; x++) {
                int sy = chunk.sampleHeightmap(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, x, z);
                if (sy < worldBottom) sy = worldBottom;
                else if (sy >= worldTopExcl) sy = worldTopExcl - 1;
                colSurf[rowOff | x] = sy;
                if (sy > chunkMaxSurf) chunkMaxSurf = sy;
            }
        }

        int yLo = useFullY ? worldBottom : userLo;
        int yHi = useFullY ? Math.max(worldBottom, chunkMaxSurf - trim) : userHi;

        // Player base sign counters
        int shulkers = 0, enderChests = 0, beacons = 0, underBeds = 0, surfBeds = 0;
        int portals = 0, tier1Blocks = 0, workstations = 0;
        int chests = 0, barrels = 0, hoppers = 0, furnaces = 0;
        int redstone = 0, farms = 0, lights = 0, utilityBlocks = 0, buildBlocks = 0, signs = 0;

        // Natural signature counters
        int spawners = 0, trialSpawners = 0, sculk = 0;
        int natMineshaft = 0, natDungeon = 0, natTrial = 0, natGeode = 0, natStronghold = 0;

        // Tight sign-cluster bounding box + highest-priority anchor coordinate
        int sMinX = Integer.MAX_VALUE, sMinY = Integer.MAX_VALUE, sMinZ = Integer.MAX_VALUE;
        int sMaxX = Integer.MIN_VALUE, sMaxY = Integer.MIN_VALUE, sMaxZ = Integer.MIN_VALUE;
        boolean hasSignBox = false;
        int bestCoreWeight = -1;
        int coreX = startX + 8, coreY = (yLo + yHi) / 2, coreZ = startZ + 8;

        boolean doLight = trackLighting.get();
        boolean doRs = trackRedstone.get();
        boolean doFarm = trackFarms.get();
        boolean doBuild = trackBuilds.get();

        // Pass 1: exact BlockEntity sweep (catches 100% of storage, shulkers, beds, beacons, hoppers, spawners)
        for (BlockEntity be : chunk.getBlockEntities().values()) {
            BlockPos bp = be.getPos();
            int bx = bp.getX(), by = bp.getY(), bz = bp.getZ();
            int cSurf = colSurf[((bz & 15) << 4) | (bx & 15)];

            if (!useFullY && (by < yLo || by > yHi)) continue;
            if (useFullY && trim > 0 && by > cSurf - trim) continue;

            Block b = chunk.getBlockState(bp).getBlock();
            int weight = 0;
            boolean isPlayerSign = false;

            if (be instanceof ShulkerBoxBlockEntity) {
                shulkers++;
                weight = 120;
                isPlayerSign = true;
            } else if (b == Blocks.ENDER_CHEST) {
                enderChests++;
                weight = 110;
                isPlayerSign = true;
            } else if (b == Blocks.BEACON) {
                beacons++;
                weight = 130;
                isPlayerSign = true;
            } else if (be instanceof BedBlockEntity) {
                if (by < cSurf - 3) {
                    underBeds++;
                    weight = 92;
                } else {
                    surfBeds++;
                    weight = 22;
                }
                isPlayerSign = true;
            } else if (b == Blocks.ENCHANTING_TABLE || b == Blocks.BREWING_STAND) {
                tier1Blocks++;
                weight = 80;
                isPlayerSign = true;
            } else if (b == Blocks.CRAFTER) {
                redstone++;
                weight = 88;
                isPlayerSign = true;
            } else if (b == Blocks.HOPPER) {
                hoppers++;
                weight = 52;
                isPlayerSign = true;
            } else if (b == Blocks.CHEST || b == Blocks.TRAPPED_CHEST) {
                chests++;
                weight = 32;
                isPlayerSign = true;
            } else if (b == Blocks.BARREL) {
                barrels++;
                weight = 32;
                isPlayerSign = true;
            } else if (b == Blocks.FURNACE || b == Blocks.BLAST_FURNACE || b == Blocks.SMOKER) {
                furnaces++;
                weight = 36;
                isPlayerSign = true;
            } else if (b == Blocks.DISPENSER || b == Blocks.DROPPER) {
                redstone++;
                weight = 38;
                isPlayerSign = true;
            } else if (b == Blocks.LECTERN) {
                workstations++;
                weight = 42;
                isPlayerSign = true;
            } else if (be instanceof SignBlockEntity) {
                signs++;
                weight = 26;
                isPlayerSign = true;
            } else if (b == Blocks.SPAWNER) {
                spawners++;
            } else if (b == Blocks.TRIAL_SPAWNER) {
                trialSpawners++;
            } else if (b == Blocks.SCULK_SHRIEKER || b == Blocks.SCULK_CATALYST) {
                sculk++;
            }

            if (isPlayerSign) {
                hasSignBox = true;
                if (bx < sMinX) sMinX = bx;
                if (by < sMinY) sMinY = by;
                if (bz < sMinZ) sMinZ = bz;
                if (bx > sMaxX) sMaxX = bx;
                if (by > sMaxY) sMaxY = by;
                if (bz > sMaxZ) sMaxZ = bz;
                if (weight > bestCoreWeight) {
                    bestCoreWeight = weight;
                    coreX = bx;
                    coreY = by;
                    coreZ = bz;
                }
            }
        }

        // Pass 2: fast ChunkSection scan from bedrock up to surface
        int stepXZ = scanMode.is("Deep") ? 1 : 2;
        int stepY = scanMode.is("Fast") ? 2 : 1;

        int numBands = Math.max(1, (worldTopExcl - worldBottom + 7) >> 3);
        int[] airBand = new int[numBands];
        int totalAir = 0;
        int totalUndergroundSamples = 0;
        int aMinX = Integer.MAX_VALUE, aMinZ = Integer.MAX_VALUE;
        int aMaxX = Integer.MIN_VALUE, aMaxZ = Integer.MIN_VALUE;

        for (int si = 0; si < sections.length; si++) {
            ChunkSection sec = sections[si];
            if (sec == null || sec.isEmpty()) continue;

            int secBaseY = (bottomSec + si) << 4;
            int secTopY = secBaseY + 15;
            if (secTopY < yLo || secBaseY > yHi) continue;

            int localY0 = Math.max(0, yLo - secBaseY);
            int localY1 = Math.min(15, yHi - secBaseY);

            for (int z = 0; z < 16; z += stepXZ) {
                int rowOff = z << 4;
                int wz = startZ + z;
                for (int x = 0; x < 16; x += stepXZ) {
                    int wx = startX + x;
                    int cSurf = colSurf[rowOff | x];
                    int colTopY = useFullY ? Math.min(yHi, cSurf - trim) : yHi;
                    int maxLy = Math.min(localY1, colTopY - secBaseY);
                    if (maxLy < localY0) continue;

                    for (int ly = localY0; ly <= maxLy; ly += stepY) {
                        Block b = sec.getBlockState(x, ly, z).getBlock();
                        int wy = secBaseY + ly;
                        boolean underground = wy < cSurf - 2;

                        if (underground) totalUndergroundSamples++;

                        if (b == Blocks.AIR || b == Blocks.CAVE_AIR) {
                            if (underground) {
                                totalAir++;
                                int bi = (wy - worldBottom) >> 3;
                                if (bi >= 0 && bi < numBands) airBand[bi]++;
                                if (wx < aMinX) aMinX = wx;
                                if (wz < aMinZ) aMinZ = wz;
                                if (wx > aMaxX) aMaxX = wx;
                                if (wz > aMaxZ) aMaxZ = wz;
                            }
                            continue;
                        }

                        // Natural structure signatures
                        if (b == Blocks.COBWEB || b == Blocks.RAIL || b == Blocks.OAK_FENCE) {
                            if (underground) natMineshaft++;
                        } else if (b == Blocks.MOSSY_COBBLESTONE) {
                            if (underground) natDungeon++;
                        } else if (b == Blocks.TUFF_BRICKS) {
                            if (underground) natTrial++;
                        } else if (b == Blocks.BUDDING_AMETHYST || b == Blocks.AMETHYST_CLUSTER) {
                            natGeode++;
                        } else if (b == Blocks.STONE_BRICKS || b == Blocks.CRACKED_STONE_BRICKS || b == Blocks.IRON_BARS) {
                            if (underground) natStronghold++;
                        }

                        int weight = 0;
                        boolean isPlayerSign = false;

                        // Tier 1 non-BE base signs (always tracked)
                        if (b == Blocks.NETHER_PORTAL) {
                            portals++;
                            weight = 100;
                            isPlayerSign = true;
                        } else if (b == Blocks.ANVIL || b == Blocks.CHIPPED_ANVIL || b == Blocks.DAMAGED_ANVIL
                                || b == Blocks.RESPAWN_ANCHOR || b == Blocks.LODESTONE) {
                            tier1Blocks++;
                            weight = 86;
                            isPlayerSign = true;
                        } else if (doBuild && (b == Blocks.CRAFTING_TABLE || b == Blocks.GRINDSTONE
                                || b == Blocks.SMITHING_TABLE || b == Blocks.STONECUTTER
                                || b == Blocks.LOOM || b == Blocks.CARTOGRAPHY_TABLE
                                || b == Blocks.FLETCHING_TABLE)) {
                            workstations++;
                            weight = 48;
                            isPlayerSign = true;
                        } else if (doRs && (b == Blocks.REDSTONE_WIRE || b == Blocks.REPEATER
                                || b == Blocks.COMPARATOR || b == Blocks.OBSERVER
                                || b == Blocks.PISTON || b == Blocks.STICKY_PISTON
                                || b == Blocks.REDSTONE_LAMP || b == Blocks.SLIME_BLOCK
                                || b == Blocks.HONEY_BLOCK || b == Blocks.REDSTONE_BLOCK
                                || b == Blocks.TARGET || b == Blocks.DAYLIGHT_DETECTOR)) {
                            redstone++;
                            weight = 56;
                            isPlayerSign = true;
                        } else if (doFarm && (b == Blocks.FARMLAND || b == Blocks.WHEAT
                                || b == Blocks.CARROTS || b == Blocks.POTATOES
                                || b == Blocks.BEETROOTS || b == Blocks.SUGAR_CANE
                                || b == Blocks.NETHER_WART || b == Blocks.BAMBOO)) {
                            if (underground) {
                                farms++;
                                weight = 44;
                                isPlayerSign = true;
                            }
                        } else if (doLight && underground && (b == Blocks.TORCH || b == Blocks.WALL_TORCH
                                || b == Blocks.SOUL_TORCH || b == Blocks.SOUL_WALL_TORCH
                                || b == Blocks.LANTERN || b == Blocks.SOUL_LANTERN
                                || b == Blocks.SEA_LANTERN || b == Blocks.GLOWSTONE
                                || b == Blocks.END_ROD || b == Blocks.SHROOMLIGHT
                                || b == Blocks.JACK_O_LANTERN)) {
                            lights++;
                            weight = 24;
                            isPlayerSign = true;
                        } else if (doBuild && underground && (b == Blocks.LADDER || b == Blocks.SCAFFOLDING
                                || b == Blocks.GLASS || b == Blocks.CAULDRON
                                || b == Blocks.WATER_CAULDRON || b == Blocks.LAVA_CAULDRON
                                || b == Blocks.COMPOSTER || b == Blocks.JUKEBOX
                                || b == Blocks.NOTE_BLOCK || b == Blocks.CAMPFIRE
                                || b == Blocks.SOUL_CAMPFIRE)) {
                            utilityBlocks++;
                            weight = 28;
                            isPlayerSign = true;
                        } else if (doBuild && underground && (b == Blocks.SPRUCE_PLANKS
                                || b == Blocks.BIRCH_PLANKS || b == Blocks.DARK_OAK_PLANKS
                                || b == Blocks.POLISHED_DEEPSLATE)) {
                            buildBlocks++;
                        }

                        if (isPlayerSign) {
                            hasSignBox = true;
                            if (wx < sMinX) sMinX = wx;
                            if (wy < sMinY) sMinY = wy;
                            if (wz < sMinZ) sMinZ = wz;
                            if (wx > sMaxX) sMaxX = wx;
                            if (wy > sMaxY) sMaxY = wy;
                            if (wz > sMaxZ) sMaxZ = wz;
                            if (weight > bestCoreWeight) {
                                bestCoreWeight = weight;
                                coreX = wx;
                                coreY = wy;
                                coreZ = wz;
                            }
                        }
                    }
                }
            }
        }

        // Isolate the densest contiguous 8-block vertical cavern band so highlight boxes hug actual caves
        int peakBand = 0;
        int peakAir = 0;
        for (int i = 0; i < numBands; i++) {
            if (airBand[i] > peakAir) {
                peakAir = airBand[i];
                peakBand = i;
            }
        }
        int bandThreshold = Math.max(2, peakAir / 3);
        int bStart = peakBand, bEnd = peakBand;
        while (bStart > 0 && airBand[bStart - 1] >= bandThreshold) bStart--;
        while (bEnd + 1 < numBands && airBand[bEnd + 1] >= bandThreshold) bEnd++;

        int cavMinY = worldBottom + (bStart << 3);
        int cavMaxY = Math.min(worldTopExcl - 1, worldBottom + ((bEnd + 1) << 3));
        boolean hasCavern = totalAir >= (scanMode.is("Deep") ? 180 : scanMode.is("Fast") ? 28 : 55) && aMinX <= aMaxX;
        int openPct = totalUndergroundSamples > 0 ? Math.min(100, (int) Math.round(totalAir * 100.0 / totalUndergroundSamples)) : 0;

        if (!hasSignBox && hasCavern) {
            coreX = (aMinX + aMaxX) / 2;
            coreY = (cavMinY + cavMaxY) / 2;
            coreZ = (aMinZ + aMaxZ) / 2;
        }

        boolean isSurfaceCol = hasSignBox && sMinY >= chunkMaxSurf - 3;

        return new ChunkScan(
                chunkX, chunkZ, nowMs, openPct,
                hasCavern ? aMinX : startX, cavMinY, hasCavern ? aMinZ : startZ,
                hasCavern ? aMaxX + stepXZ : startX + 16, cavMaxY, hasCavern ? aMaxZ + stepXZ : startZ + 16,
                hasCavern,
                hasSignBox, sMinX, sMinY, sMinZ, sMaxX, sMaxY, sMaxZ,
                coreX, coreY, coreZ,
                shulkers, enderChests, beacons, underBeds, surfBeds,
                portals, tier1Blocks, workstations,
                chests, barrels, hoppers, furnaces,
                redstone, farms, lights, utilityBlocks, buildBlocks, signs,
                spawners, trialSpawners, sculk,
                natMineshaft, natDungeon, natTrial, natGeode, natStronghold,
                isSurfaceCol
        );
    }

    private void rebuildPublished(MinecraftClient mc) {
        int minBase = minBasePct.intValue();
        boolean hideNat = ignoreNatural.get();
        boolean showCaves = highlightCaves.get();
        int minCave = minCavePct.intValue();

        long airSum = 0;
        int scanned = cache.size();
        int baseCount = 0;
        int signCount = 0;
        int caveCount = 0;

        List<Target> candidates = new ArrayList<>(Math.min(scanned, 64));

        for (ChunkScan s : cache.values()) {
            airSum += s.openPct;

            boolean isDungeon = s.spawners > 0 && (s.natDungeon >= 1 || (s.shulkers + s.enderChests + s.beacons + s.underBeds + s.workstations + s.redstone + s.portals) == 0);
            boolean isTrial = s.trialSpawners > 0 || s.natTrial >= 3;
            boolean isAncient = s.sculk > 0;
            boolean isMineshaft = s.natMineshaft >= 2 && (s.shulkers + s.enderChests + s.beacons + s.underBeds + s.redstone + s.farms + s.portals) == 0;
            boolean isStronghold = s.natStronghold >= 3 && (s.shulkers + s.enderChests + s.beacons + s.underBeds + s.redstone + s.farms + s.portals) == 0;
            boolean isGeode = s.natGeode >= 2;
            boolean anyNat = isDungeon || isTrial || isAncient || isMineshaft || isStronghold || isGeode;

            int containers = s.chests + s.barrels;
            int nonNatContainers = anyNat ? Math.max(0, containers - 3) : containers;
            int nonNatLights = (isMineshaft || isTrial || isAncient || isStronghold) ? Math.max(0, s.lights - 4) : s.lights;

            // Don't treat a lone ender chest as a stash
            boolean enderWithLoot = s.enderChests > 0
                    && (s.shulkers > 0 || nonNatContainers >= 1 || s.hoppers >= 1);
            boolean loneEnder = s.enderChests > 0
                    && !enderWithLoot && s.beacons == 0 && s.underBeds == 0
                    && s.portals == 0 && s.tier1Blocks == 0 && s.workstations == 0
                    && s.redstone == 0 && s.furnaces == 0 && s.farms == 0;

            // Compute confidence % from distinct tiers and evidence (independent of scan stride)
            int conf = 0;
            int cats = 0;
            if (s.shulkers > 0) { conf += 58 + Math.min(24, (s.shulkers - 1) * 8); cats++; }
            if (s.enderChests > 0) { conf += loneEnder ? 18 : 48; cats++; }
            if (s.beacons > 0) { conf += 68; cats++; }
            if (s.underBeds > 0) { conf += 40; cats++; }
            else if (s.surfBeds > 0 && s.isSurfaceColumn && s.shulkers == 0 && s.enderChests == 0 && s.redstone == 0) { conf += 8; }
            if (s.portals > 0) { conf += 44; cats++; }
            if (s.tier1Blocks > 0) { conf += 38; cats++; }
            if (s.workstations > 0) { conf += s.workstations >= 2 ? 30 : 20; cats++; }
            if (s.redstone > 0) { conf += Math.min(46, s.redstone * 11); cats++; }
            if (s.hoppers > 0) { conf += Math.min(46, s.hoppers * 15); cats++; }
            if (nonNatContainers > 0) { conf += Math.min(48, nonNatContainers * 11); cats++; }
            if (s.furnaces > 0) { conf += Math.min(26, s.furnaces * 9); cats++; }
            if (s.farms > 0) { conf += Math.min(34, s.farms * 7); cats++; }
            if (s.signs > 0) { conf += 14; }
            if (s.utilityBlocks > 0) { conf += Math.min(20, s.utilityBlocks * 6); }
            if (nonNatLights > 0) { conf += Math.min(20, nonNatLights * 5); }
            if (s.buildBlocks >= 3 && !anyNat) { conf += 12; }
            if (cats >= 3) conf += 14;
            if (conf > 99) conf = 99;

            boolean strongPlayer = s.shulkers > 0 || enderWithLoot || s.beacons > 0
                    || s.portals > 0 || s.tier1Blocks > 0 || s.underBeds > 0
                    || s.redstone >= 2 || s.hoppers >= 2 || nonNatContainers >= 3 || s.farms >= 2;

            Kind kind = null;
            String tag = null;
            int score = 0;

            if (strongPlayer || conf >= minBase) {
                if (s.beacons > 0 || (s.shulkers > 0 && (s.underBeds > 0 || s.workstations > 0 || s.redstone > 0))
                        || (conf >= 65 && cats >= 3)) {
                    kind = Kind.BASE;
                    tag = "BASE";
                    score = 500 + conf * 3;
                    baseCount++;
                } else if (s.shulkers > 0 || enderWithLoot || nonNatContainers >= 3
                        || (nonNatContainers >= 1 && s.hoppers >= 1)) {
                    kind = Kind.STASH;
                    tag = "STASH";
                    score = 420 + conf * 2 + s.shulkers * 25 + nonNatContainers * 6;
                    baseCount++;
                } else if (s.redstone >= 2 || s.hoppers >= 2 || s.farms >= 2) {
                    kind = Kind.FARM;
                    tag = s.redstone >= s.farms ? "REDSTONE" : "FARM";
                    score = 340 + conf * 2;
                    signCount++;
                } else if (strongPlayer) {
                    kind = Kind.BASE;
                    tag = "SIGN";
                    score = 290 + conf * 2;
                    signCount++;
                } else if (!anyNat && (nonNatLights >= 2 || s.utilityBlocks >= 2 || s.workstations >= 1 || nonNatContainers >= 1 || s.furnaces >= 1 || s.signs > 0)) {
                    kind = Kind.EXPLORED;
                    tag = "LIT";
                    score = 200 + conf;
                    signCount++;
                }
            }

            if (kind == null && anyNat && !hideNat) {
                kind = Kind.NATURAL;
                if (isAncient) tag = "ANCIENT";
                else if (isTrial) tag = "TRIAL";
                else if (isDungeon) tag = "DUNGEON";
                else if (isMineshaft) tag = "MINESHAFT";
                else if (isStronghold) tag = "STRONGHOLD";
                else tag = "GEODE";
                score = 120 + (s.spawners + s.trialSpawners) * 20;
            }

            if (kind == null && showCaves && s.hasCavern && s.openPct >= minCave) {
                kind = Kind.CAVERN;
                tag = "CAVERN";
                score = s.openPct;
                caveCount++;
            } else if (kind != null && s.hasCavern && s.openPct >= minCave) {
                caveCount++;
            }

            if (kind == null) continue;

            // Choose tight bounding box: sign cluster for base signs, densest cave band for caverns
            double bx0, by0, bz0, bx1, by1, bz1;
            if (kind.isBaseSign() && s.hasSignBox) {
                double pad = (s.signMaxX - s.signMinX <= 1 && s.signMaxZ - s.signMinZ <= 1) ? 0.85 : 0.65;
                bx0 = s.signMinX - pad;
                by0 = s.signMinY - 0.35;
                bz0 = s.signMinZ - pad;
                bx1 = s.signMaxX + 1.0 + pad;
                by1 = s.signMaxY + 1.0 + 0.35;
                bz1 = s.signMaxZ + 1.0 + pad;
                // Cap runaway single-chunk spread to keep boxes focused around the core if needed
                if (by1 - by0 > 28) {
                    by0 = Math.max(by0, s.coreY - 12);
                    by1 = Math.min(by1, s.coreY + 14);
                }
            } else {
                bx0 = s.cavMinX;
                by0 = s.cavMinY;
                bz0 = s.cavMinZ;
                bx1 = s.cavMaxX;
                by1 = s.cavMaxY;
                bz1 = s.cavMaxZ;
            }

            StringBuilder det = new StringBuilder();
            if (kind == Kind.CAVERN) {
                det.append(s.openPct).append("% open  Y").append(s.cavMinY).append("..").append(s.cavMaxY);
            } else if (kind == Kind.NATURAL) {
                if (s.spawners > 0) appendSep(det, s.spawners + " spw");
                if (s.trialSpawners > 0) appendSep(det, s.trialSpawners + " trial");
                if (s.sculk > 0) appendSep(det, "sculk");
                if (s.chests > 0) appendSep(det, s.chests + " ch");
                if (det.isEmpty()) det.append(s.openPct).append("% open");
            } else {
                if (s.shulkers > 0) appendSep(det, s.shulkers + " shk");
                if (s.enderChests > 0) appendSep(det, s.enderChests + " ec");
                if (s.beacons > 0) appendSep(det, s.beacons + " bcn");
                if (s.underBeds > 0) appendSep(det, s.underBeds + " bed");
                if (containers > 0) appendSep(det, containers + " ch");
                if (s.hoppers > 0) appendSep(det, s.hoppers + " hop");
                if (s.redstone > 0) appendSep(det, s.redstone + " rs");
                if (s.portals > 0) appendSep(det, "portal");
                if (s.tier1Blocks > 0) appendSep(det, s.tier1Blocks + " t1");
                if (s.workstations > 0) appendSep(det, s.workstations + " ws");
                if (s.furnaces > 0) appendSep(det, s.furnaces + " fn");
                if (s.farms > 0) appendSep(det, s.farms + " farm");
                if (s.lights > 0 && det.length() < 18) appendSep(det, s.lights + " lt");
                if (det.isEmpty()) det.append(s.openPct).append("% open");
            }

            candidates.add(new Target(
                    s.cx, s.cz, kind, tag, conf, score, s.openPct,
                    s.coreX, s.coreY, s.coreZ,
                    bx0, by0, bz0, bx1, by1, bz1,
                    (bx0 + bx1) * 0.5, (by0 + by1) * 0.5, (bz0 + bz1) * 0.5,
                    s.hasCavern && s.openPct >= minCave,
                    s.cavMinX, s.cavMinY, s.cavMinZ, s.cavMaxX, s.cavMaxY, s.cavMaxZ,
                    det.toString()
            ));
        }

        // Priority sort: BASE > STASH > FARM > EXPLORED > NATURAL > CAVERN, then confidence/score
        candidates.sort((a, b) -> {
            int p = Integer.compare(b.kind.priority, a.kind.priority);
            if (p != 0) return p;
            int sc = Integer.compare(b.score, a.score);
            if (sc != 0) return sc;
            return Integer.compare(b.openPct, a.openPct);
        });

        // Deduplicate plain caverns within 2 chunks so one large cave doesn't clutter the view
        int cap = Math.max(1, maxShown.intValue());
        List<Target> picked = new ArrayList<>(cap);
        for (Target t : candidates) {
            if (t.kind == Kind.CAVERN || t.kind == Kind.NATURAL) {
                boolean nearExisting = false;
                for (Target ex : picked) {
                    int dx = t.cx - ex.cx, dz = t.cz - ex.cz;
                    if (dx * dx + dz * dz < 5) {
                        nearExisting = true;
                        break;
                    }
                }
                if (nearExisting) continue;
            }
            picked.add(t);
            if (picked.size() >= cap) break;
        }

        Target[] arr = picked.toArray(new Target[0]);
        int rowsShown = Math.min(hudRows.intValue(), arr.length);
        int avgOpen = scanned > 0 ? (int) Math.round(airSum / (double) scanned) : 0;

        int w = Math.max(176, Gfx.width("CAVE ANALYZER") + Gfx.width("SURF-BR 100%") + 34);
        if (mc.player != null) {
            double px = mc.player.getX(), pz = mc.player.getZ();
            for (int i = 0; i < rowsShown; i++) {
                Target t = arr[i];
                String left = t.kind.isBaseSign() ? (t.tag + " " + t.confidence + "%") : t.tag;
                String right = BaseFinder.compass(t.coreX - px, t.coreZ - pz) + " "
                        + BaseFinder.fmtDist(Math.hypot(t.coreX - px, t.coreZ - pz))
                        + "  Y" + t.coreY;
                w = Math.max(w, 20 + Gfx.width(left) + 14 + Gfx.width(right) + 10);
            }
        }
        int h = 23 + Math.max(1, rowsShown) * 12 + 22 + 9;

        activeTargets = arr;
        hudSnap = new HudSnapshot(arr, baseCount, signCount, caveCount, scanned, sweepQueue.size(), avgOpen, w, h);
    }

    private static void appendSep(StringBuilder sb, String part) {
        if (!sb.isEmpty()) sb.append(" \u00B7 ");
        sb.append(part);
    }

    // ---- Zero-allocation 3D near-plane + 2D Liang-Barsky clipped line renderer ----

    private boolean clipAndLine(DrawContext ctx,
                                double x1, double y1, double z1,
                                double x2, double y2, double z2,
                                double cx, double cy, double cz,
                                double fx, double fy, double fz,
                                double rx, double rz,
                                double ux, double uy, double uz,
                                double invTanX, double invTanY,
                                int w, int h, int color, float width) {
        double dx1 = x1 - cx, dy1 = y1 - cy, dz1 = z1 - cz;
        double dx2 = x2 - cx, dy2 = y2 - cy, dz2 = z2 - cz;

        double az = dx1 * fx + dy1 * fy + dz1 * fz;
        double bz = dx2 * fx + dy2 * fy + dz2 * fz;
        if (az <= NEAR && bz <= NEAR) return false;

        double ax = dx1 * rx + dz1 * rz;
        double ay = dx1 * ux + dy1 * uy + dz1 * uz;
        double bx = dx2 * rx + dz2 * rz;
        double by = dx2 * ux + dy2 * uy + dz2 * uz;

        if (az < NEAR) {
            double t = (NEAR - az) / (bz - az);
            ax += (bx - ax) * t;
            ay += (by - ay) * t;
            az = NEAR;
        } else if (bz < NEAR) {
            double t = (NEAR - bz) / (az - bz);
            bx += (ax - bx) * t;
            by += (ay - by) * t;
            bz = NEAR;
        }

        double sx1 = ((ax / az) * invTanX * 0.5 + 0.5) * w;
        double sy1 = (-(ay / az) * invTanY * 0.5 + 0.5) * h;
        double sx2 = ((bx / bz) * invTanX * 0.5 + 0.5) * w;
        double sy2 = (-(by / bz) * invTanY * 0.5 + 0.5) * h;

        if (!clip2D(sx1, sy1, sx2, sy2, -4.0, -4.0, w + 4.0, h + 4.0)) return false;
        Gfx.smoothLine(ctx, clipX0, clipY0, clipX1, clipY1, color, width);
        return true;
    }

    private boolean clip2D(double x1, double y1, double x2, double y2,
                           double minX, double minY, double maxX, double maxY) {
        double dx = x2 - x1;
        double dy = y2 - y1;
        double t0 = 0.0;
        double t1 = 1.0;

        for (int edge = 0; edge < 4; edge++) {
            double p, q;
            switch (edge) {
                case 0 -> { p = -dx; q = x1 - minX; }
                case 1 -> { p = dx;  q = maxX - x1; }
                case 2 -> { p = -dy; q = y1 - minY; }
                default -> { p = dy; q = maxY - y1; }
            }
            if (Math.abs(p) < 1e-9) {
                if (q < 0.0) return false;
            } else {
                double r = q / p;
                if (p < 0.0) {
                    if (r > t1) return false;
                    if (r > t0) t0 = r;
                } else {
                    if (r < t0) return false;
                    if (r < t1) t1 = r;
                }
            }
        }

        clipX0 = x1 + t0 * dx;
        clipY0 = y1 + t0 * dy;
        clipX1 = x1 + t1 * dx;
        clipY1 = y1 + t1 * dy;
        return true;
    }

    private void drawBox3D(DrawContext ctx, double x0, double y0, double z0, double x1, double y1, double z1,
                           double cx, double cy, double cz,
                           double fx, double fy, double fz,
                           double rx, double rz,
                           double ux, double uy, double uz,
                           double invTanX, double invTanY,
                           int w, int h, int color, float alpha, float lw, String mode, boolean floorCross) {
        if (alpha <= 0.02f) return;
        int fullCol = Theme.alpha(color, alpha);

        if ("Wireframe".equals(mode) || "Grid Box".equals(mode)) {
            // Bottom ring
            clipAndLine(ctx, x0, y0, z0, x1, y0, z0, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, fullCol, lw);
            clipAndLine(ctx, x1, y0, z0, x1, y0, z1, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, fullCol, lw);
            clipAndLine(ctx, x1, y0, z1, x0, y0, z1, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, fullCol, lw);
            clipAndLine(ctx, x0, y0, z1, x0, y0, z0, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, fullCol, lw);
            // Top ring
            clipAndLine(ctx, x0, y1, z0, x1, y1, z0, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, fullCol, lw);
            clipAndLine(ctx, x1, y1, z0, x1, y1, z1, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, fullCol, lw);
            clipAndLine(ctx, x1, y1, z1, x0, y1, z1, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, fullCol, lw);
            clipAndLine(ctx, x0, y1, z1, x0, y1, z0, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, fullCol, lw);
            // Vertical pillars
            clipAndLine(ctx, x0, y0, z0, x0, y1, z0, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, fullCol, lw);
            clipAndLine(ctx, x1, y0, z0, x1, y1, z0, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, fullCol, lw);
            clipAndLine(ctx, x1, y0, z1, x1, y1, z1, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, fullCol, lw);
            clipAndLine(ctx, x0, y0, z1, x0, y1, z1, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, fullCol, lw);

            if ("Grid Box".equals(mode)) {
                double ym = (y0 + y1) * 0.5;
                int subCol = Theme.alpha(color, alpha * 0.42f);
                float subW = Math.max(0.55f, lw * 0.65f);
                clipAndLine(ctx, x0, ym, z0, x1, ym, z0, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, subCol, subW);
                clipAndLine(ctx, x1, ym, z0, x1, ym, z1, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, subCol, subW);
                clipAndLine(ctx, x1, ym, z1, x0, ym, z1, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, subCol, subW);
                clipAndLine(ctx, x0, ym, z1, x0, ym, z0, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, subCol, subW);
            }
        } else {
            // "Box + Corners": faint wireframe body + crisp 3D corner caps
            int faintCol = Theme.alpha(color, alpha * 0.28f);
            float faintW = Math.max(0.55f, lw * 0.65f);
            clipAndLine(ctx, x0, y0, z0, x1, y0, z0, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, faintCol, faintW);
            clipAndLine(ctx, x1, y0, z0, x1, y0, z1, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, faintCol, faintW);
            clipAndLine(ctx, x1, y0, z1, x0, y0, z1, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, faintCol, faintW);
            clipAndLine(ctx, x0, y0, z1, x0, y0, z0, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, faintCol, faintW);
            clipAndLine(ctx, x0, y1, z0, x1, y1, z0, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, faintCol, faintW);
            clipAndLine(ctx, x1, y1, z0, x1, y1, z1, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, faintCol, faintW);
            clipAndLine(ctx, x1, y1, z1, x0, y1, z1, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, faintCol, faintW);
            clipAndLine(ctx, x0, y1, z1, x0, y1, z0, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, faintCol, faintW);
            clipAndLine(ctx, x0, y0, z0, x0, y1, z0, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, faintCol, faintW);
            clipAndLine(ctx, x1, y0, z0, x1, y1, z0, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, faintCol, faintW);
            clipAndLine(ctx, x1, y0, z1, x1, y1, z1, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, faintCol, faintW);
            clipAndLine(ctx, x0, y0, z1, x0, y1, z1, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, faintCol, faintW);

            double lx = Math.min(2.6, (x1 - x0) * 0.28);
            double ly = Math.min(2.6, (y1 - y0) * 0.28);
            double lz = Math.min(2.6, (z1 - z0) * 0.28);

            for (int ix = 0; ix < 2; ix++) {
                double px = ix == 0 ? x0 : x1;
                double dx = ix == 0 ? lx : -lx;
                for (int iy = 0; iy < 2; iy++) {
                    double py = iy == 0 ? y0 : y1;
                    double dy = iy == 0 ? ly : -ly;
                    for (int iz = 0; iz < 2; iz++) {
                        double pz = iz == 0 ? z0 : z1;
                        double dz = iz == 0 ? lz : -lz;
                        clipAndLine(ctx, px, py, pz, px + dx, py, pz, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, fullCol, lw);
                        clipAndLine(ctx, px, py, pz, px, py + dy, pz, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, fullCol, lw);
                        clipAndLine(ctx, px, py, pz, px, py, pz + dz, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, fullCol, lw);
                    }
                }
            }
        }

        if (floorCross) {
            int crossCol = Theme.alpha(color, alpha * 0.45f);
            float crossW = Math.max(0.55f, lw * 0.65f);
            clipAndLine(ctx, x0, y0, z0, x1, y0, z1, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, crossCol, crossW);
            clipAndLine(ctx, x1, y0, z0, x0, y0, z1, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY, w, h, crossCol, crossW);
        }
    }

    private static void drawBrackets2D(DrawContext ctx, int sx, int sy, int r, int col, float alpha, boolean focused) {
        int len = Math.max(3, (r >> 1) + 1);
        int x1 = sx - r, y1 = sy - r, x2 = sx + r, y2 = sy + r;
        int stroke = Theme.alpha(focused ? 0xFFFFFFFF : col, alpha);
        int shadow = Theme.alpha(0xFF000000, 0.55f * alpha);

        Gfx.rect(ctx, x1 - 1, y1 - 1, len + 2, 1, shadow);
        Gfx.rect(ctx, x1 - 1, y1 - 1, 1, len + 2, shadow);
        Gfx.rect(ctx, x1, y1, len, 1, stroke);
        Gfx.rect(ctx, x1, y1, 1, len, stroke);

        Gfx.rect(ctx, x2 - len - 1, y1 - 1, len + 2, 1, shadow);
        Gfx.rect(ctx, x2, y1 - 1, 1, len + 2, shadow);
        Gfx.rect(ctx, x2 - len, y1, len, 1, stroke);
        Gfx.rect(ctx, x2 - 1, y1, 1, len, stroke);

        Gfx.rect(ctx, x1 - 1, y2, len + 2, 1, shadow);
        Gfx.rect(ctx, x1 - 1, y2 - len - 1, 1, len + 2, shadow);
        Gfx.rect(ctx, x1, y2 - 1, len, 1, stroke);
        Gfx.rect(ctx, x1, y2 - len, 1, len, stroke);

        Gfx.rect(ctx, x2 - len - 1, y2, len + 2, 1, shadow);
        Gfx.rect(ctx, x2, y2 - len - 1, 1, len + 2, shadow);
        Gfx.rect(ctx, x2 - len, y2 - 1, len, 1, stroke);
        Gfx.rect(ctx, x2 - 1, y2 - len, 1, len, stroke);
    }

    private static void drawOffscreenChevron(DrawContext ctx, double ex, double ey, double ux, double uy, int color, float alpha) {
        double wing = 5.0;
        double spread = 3.6;
        double bx = ex - ux * wing;
        double by = ey - uy * wing;
        double px = -uy * spread;
        double py = ux * spread;

        int shadow = Theme.alpha(0xFF000000, 0.55f * alpha);
        int col = Theme.alpha(color, alpha);
        Gfx.smoothLine(ctx, bx + px, by + py, ex, ey, shadow, 2.4f);
        Gfx.smoothLine(ctx, bx - px, by - py, ex, ey, shadow, 2.4f);
        Gfx.smoothLine(ctx, bx + px, by + py, ex, ey, col, 1.3f);
        Gfx.smoothLine(ctx, bx - px, by - py, ex, ey, col, 1.3f);
    }

    private static void drawTag(DrawContext ctx, int sx, int sy, String line1, String line2, int color, float alpha, boolean focused) {
        int w1 = Gfx.width(line1);
        int w2 = line2 != null ? Gfx.width(line2) : 0;
        int pw = Math.max(w1, w2) + 10;
        int ph = line2 != null ? 21 : 12;
        int px = sx - pw / 2;
        int py = sy - ph - 6;

        Gfx.roundRect(ctx, px, py, pw, ph, 3, Theme.alpha(0xFF0A0E15, (focused ? 0.90f : 0.78f) * alpha));
        Gfx.rect(ctx, px, py + 2, 2, ph - 4, Theme.alpha(color, alpha));
        Gfx.text(ctx, line1, px + 6, py + 2, Theme.alpha(focused ? 0xFFFFFFFF : 0xFFE6EDF5, alpha));
        if (line2 != null) {
            Gfx.text(ctx, line2, px + 6, py + 11, Theme.alpha(0xFFB8C7D9, 0.85f * alpha));
        }
    }

    private boolean overlapsLabel(int count, int x0, int y0, int x1, int y1) {
        for (int i = 0; i < count; i++) {
            if (x0 < labelBoxX1[i] + 3 && x1 + 3 > labelBoxX0[i]
                    && y0 < labelBoxY1[i] + 2 && y1 + 2 > labelBoxY0[i]) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void renderOverlay(DrawContext ctx, MinecraftClient mc, float tickDelta) {
        if (!gateOk || mc.player == null) return;
        Target[] arr = activeTargets;
        if (arr.length == 0) return;

        String hlMode = highlightMode.get();
        String trMode = tracerMode.get();
        if ("Off".equals(hlMode) && "Off".equals(trMode) && !showLabels.get()) return;

        Camera camera = mc.gameRenderer.getCamera();
        Vec3d pos = camera.getCameraPos();
        double cx = pos.x, cy = pos.y, cz = pos.z;

        double yaw = Math.toRadians(camera.getYaw());
        double pitch = Math.toRadians(camera.getPitch());
        double sinY = Math.sin(yaw), cosY = Math.cos(yaw);
        double sinP = Math.sin(pitch), cosP = Math.cos(pitch);

        double fx = -sinY * cosP, fy = -sinP, fz = cosY * cosP;
        double rx = -cosY, rz = -sinY;
        double ux = -rz * fy, uy = rz * fx - rx * fz, uz = rx * fy;

        int w = mc.getWindow().getScaledWidth();
        int h = mc.getWindow().getScaledHeight();
        double halfW = w * 0.5, halfH = h * 0.5;
        double tanHalf = Math.tan(Math.toRadians(mc.options.getFov().getValue()) * 0.5);
        double invTanY = 1.0 / tanHalf;
        double invTanX = 1.0 / (tanHalf * (w / (double) h));

        double originX = halfW;
        double originY = tracerOrigin.is("Crosshair") ? halfH : (tracerOrigin.is("Top") ? 1.0 : h - 1.0);
        boolean crosshairOrigin = tracerOrigin.is("Crosshair");

        float lw = lineWidth.get().floatValue();
        float bAlpha = boxAlpha.get().floatValue();
        float tWidth = tracerWidth.get().floatValue();
        float tAlphaBase = tracerAlpha.get().floatValue();
        int trCap = maxTracers.intValue();
        boolean doLabels = showLabels.get();
        boolean doVert = verticalGuide.get();
        double playerY = mc.player.getY();
        double maxView = radius.get() * 18.0 + 32.0;
        int edgePad = 14;

        int tracersDrawn = 0;
        int labelsDrawn = 0;
        int focusedIdx = -1;
        int focusedSx = 0, focusedSy = 0;
        double focusedDistSq = 2704.0; // within 52px of crosshair

        for (int i = 0; i < arr.length; i++) {
            Target t = arr[i];
            int color = colorOf(t.kind);

            double ddx = t.centerX - cx, ddy = t.centerY - cy, ddz = t.centerZ - cz;
            double dist = Math.sqrt(ddx * ddx + ddy * ddy + ddz * ddz);
            float distFade = (float) Math.max(0.32, Math.min(1.0, 1.0 - (dist / (maxView * 1.25))));
            float kindWeight = t.kind == Kind.CAVERN ? 0.58f : (t.kind == Kind.NATURAL ? 0.50f : 1.0f);
            float alpha = bAlpha * distFade * kindWeight;

            // 1. 3D Highlight geometry
            if (!"Off".equals(hlMode) && !"Brackets".equals(hlMode)) {
                if (t.kind.isBaseSign() && t.hasCavern && highlightCaves.get()) {
                    // Show soft surrounding cavern outline behind the sharper base-sign box
                    drawBox3D(ctx, t.cx0, t.cy0, t.cz0, t.cx1, t.cy1, t.cz1,
                            cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY,
                            w, h, colorOf(Kind.CAVERN), bAlpha * distFade * 0.24f, Math.max(0.55f, lw * 0.6f), "Wireframe", false);
                }
                drawBox3D(ctx, t.bx0, t.by0, t.bz0, t.bx1, t.by1, t.bz1,
                        cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY,
                        w, h, color, alpha, lw, hlMode, t.kind == Kind.BASE || t.kind == Kind.STASH);
            }

            // 2. Vertical elevation hairline on primary base hit so surface-to-bedrock depth reads instantly
            if (doVert && i == 0 && t.kind.isBaseSign()) {
                double vx = t.coreX + 0.5;
                double vz = t.coreZ + 0.5;
                double bot = t.by0 - 12.0;
                double top = t.by1 + 22.0;
                clipAndLine(ctx, vx, bot, vz, vx, top, vz, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanX, invTanY,
                        w, h, Theme.alpha(color, 0.35f * distFade), 1.0f);
            }

            // 3. Project target center for tracer, 2D brackets, focus check & labels
            double pz = ddx * fx + ddy * fy + ddz * fz;
            double px = ddx * rx + ddz * rz;
            double py = ddx * ux + ddy * uy + ddz * uz;
            boolean behind = pz <= NEAR;

            int sx, sy;
            if (behind) {
                double len = Math.hypot(px, py);
                double nx = len < 1e-4 ? 0.0 : px / len;
                double ny = len < 1e-4 ? -1.0 : -py / len;
                sx = (int) Math.round((nx + 0.5) * w);
                sy = (int) Math.round((ny + 0.5) * h);
            } else {
                sx = (int) Math.round(((px / pz) * invTanX * 0.5 + 0.5) * w);
                sy = (int) Math.round((-(py / pz) * invTanY * 0.5 + 0.5) * h);
            }

            boolean offscreen = behind || sx < edgePad || sx > w - edgePad || sy < edgePad || sy > h - edgePad;
            boolean wantsTracer = switch (trMode) {
                case "Base Signs" -> t.kind.isBaseSign();
                case "Top Target" -> i == 0;
                case "All Shown" -> true;
                default -> false;
            };

            if (offscreen) {
                if (wantsTracer && tracersDrawn < trCap) {
                    double dirX = sx - halfW, dirY = sy - halfH;
                    double scaleX = Math.abs(dirX) < 1e-4 ? 1e9 : (halfW - edgePad) / Math.abs(dirX);
                    double scaleY = Math.abs(dirY) < 1e-4 ? 1e9 : (halfH - edgePad) / Math.abs(dirY);
                    double scale = Math.min(scaleX, scaleY);
                    double ex = halfW + dirX * scale;
                    double ey = halfH + dirY * scale;
                    double ulen = Math.hypot(dirX, dirY);
                    double uxDir = ulen < 1e-4 ? 0.0 : dirX / ulen;
                    double uyDir = ulen < 1e-4 ? -1.0 : dirY / ulen;

                    Gfx.smoothLine(ctx, originX, originY, ex, ey, Theme.alpha(color, tAlphaBase * distFade * 0.65f), tWidth);
                    drawOffscreenChevron(ctx, ex, ey, uxDir, uyDir, color, Math.min(1.0f, distFade * 0.95f));
                    tracersDrawn++;
                }
                continue;
            }

            double screenDistSq = (sx - halfW) * (sx - halfW) + (sy - halfH) * (sy - halfH);
            if (wantsTracer && tracersDrawn < trCap) {
                float cFade = crosshairOrigin ? (float) Math.max(0.18, Math.min(1.0, screenDistSq / 3600.0)) : 1.0f;
                Gfx.smoothLine(ctx, originX, originY, sx, sy, Theme.alpha(color, tAlphaBase * distFade * cFade), tWidth);
                tracersDrawn++;
            }

            if ("Brackets".equals(hlMode)) {
                int r = t.kind == Kind.CAVERN ? 5 : 6;
                drawBrackets2D(ctx, sx, sy, r, color, Math.max(0.35f, alpha), false);
            }

            if (screenDistSq < focusedDistSq) {
                focusedDistSq = screenDistSq;
                focusedIdx = i;
                focusedSx = sx;
                focusedSy = sy;
            }

            if (doLabels && labelsDrawn < MAX_LABELS_CACHE) {
                String lbl = t.kind.isBaseSign()
                        ? t.tag + " " + t.confidence + "% \u00B7 " + Math.round(dist) + "m"
                        : t.tag + " \u00B7 " + Math.round(dist) + "m";
                int pw = Gfx.width(lbl) + 10;
                int ph = 12;
                int lx0 = sx - pw / 2;
                int ly0 = sy - ph - 6;
                if (!overlapsLabel(labelsDrawn, lx0, ly0, lx0 + pw, ly0 + ph)) {
                    labelBoxX0[labelsDrawn] = lx0;
                    labelBoxY0[labelsDrawn] = ly0;
                    labelBoxX1[labelsDrawn] = lx0 + pw;
                    labelBoxY1[labelsDrawn] = ly0 + ph;
                    labelsDrawn++;
                    drawTag(ctx, sx, sy, lbl, null, color, Math.max(0.45f, distFade * kindWeight), false);
                }
            }
        }

        // Crosshair-focused hit drawn cleanly on top with exact coords and sign breakdown
        if (focusedIdx >= 0 && doLabels) {
            Target t = arr[focusedIdx];
            int color = colorOf(t.kind);
            int yDiff = (int) Math.round(t.coreY - playerY);
            String yDelta = yDiff > 2 ? "+" + yDiff : (yDiff < -2 ? String.valueOf(yDiff) : "LVL");
            String top = (t.kind.isBaseSign() ? (t.tag + " " + t.confidence + "%") : t.tag)
                    + "  \u00B7  " + t.coreX + ", " + t.coreY + ", " + t.coreZ + " (" + yDelta + ")";
            drawTag(ctx, focusedSx, focusedSy, top, t.detail, color, 1.0f, true);
        }
    }

    @Override
    protected int hudWidth(MinecraftClient mc) {
        if (!showHud.get()) return 0;
        return !gateOk ? Gfx.width(Gate.MESSAGE) + 20 : hudSnap.hudW;
    }

    @Override
    protected int hudHeight(MinecraftClient mc) {
        if (!showHud.get()) return 0;
        return !gateOk ? 36 : hudSnap.hudH;
    }

    @Override
    protected void drawHud(DrawContext ctx, MinecraftClient mc, int x, int y) {
        int w = hudWidth(mc);
        int h = hudHeight(mc);
        if (w <= 0 || h <= 0) return;

        HudSnapshot snap = hudSnap;
        int accent = snap.rows.length > 0 ? colorOf(snap.rows[0].kind) : Theme.ELECTRIC;

        Gfx.bubbleCard(ctx, x, y, w, h, 9, Theme.alpha(Theme.BG_SECOND, 0.88f), Theme.ELECTRIC);
        Gfx.text(ctx, "CAVE ANALYZER", x + 10, y + 7, Theme.ELECTRIC);

        if (!gateOk) {
            Gfx.rect(ctx, x + 10, y + 18, w - 20, 1, Theme.alpha(Theme.BORDER, 0.45f));
            Gfx.text(ctx, Gate.MESSAGE, x + 10, y + 23, Theme.alpha(0xFFB8C7D9, 0.85f));
            return;
        }

        int pct = snap.totalChunks > 0 ? Math.min(100, (int) Math.round(snap.scannedChunks * 100.0 / snap.totalChunks)) : 0;
        String status = (fullY.get() ? "S\u2192B " : "Y ") + pct + "%";
        Gfx.textRight(ctx, status, x + w - 10, y + 7, Theme.alpha(0xFFB8C7D9, 0.85f));
        Gfx.rect(ctx, x + 10, y + 18, w - 20, 1, Theme.alpha(Theme.BORDER, 0.45f));

        int ly = y + 23;
        int shown = Math.min(hudRows.intValue(), snap.rows.length);
        if (shown == 0) {
            Gfx.text(ctx, pct < 100 ? "Scanning..." : "No targets found", x + 10, ly, Theme.alpha(0xFFB8C7D9, 0.68f));
            ly += 12;
        } else {
            double px = mc.player != null ? mc.player.getX() : 0;
            double pz = mc.player != null ? mc.player.getZ() : 0;
            for (int i = 0; i < shown; i++) {
                Target t = snap.rows[i];
                int col = colorOf(t.kind);
                String left = t.kind.isBaseSign() ? (t.tag + " " + t.confidence + "%") : t.tag;
                String right = BaseFinder.compass(t.coreX - px, t.coreZ - pz) + " "
                        + BaseFinder.fmtDist(Math.hypot(t.coreX - px, t.coreZ - pz))
                        + "  Y" + t.coreY;
                Gfx.rect(ctx, x + 10, ly + 1, 2, 7, col);
                Gfx.text(ctx, left, x + 16, ly, i == 0 ? Theme.WHITE : Theme.alpha(0xFFE6EDF5, 0.88f));
                Gfx.textRight(ctx, right, x + w - 10, ly, i == 0 ? col : Theme.alpha(0xFFB8C7D9, 0.78f));
                ly += 12;
            }
        }

        // Compact footer counters
        Gfx.rect(ctx, x + 10, ly + 1, w - 20, 1, Theme.alpha(Theme.BORDER, 0.42f));
        ly += 6;
        String statsLeft = "B:" + snap.baseCount + "  S:" + snap.signCount + "  C:" + snap.caveCount;
        Gfx.text(ctx, statsLeft, x + 10, ly, Theme.alpha(0xFFB8C7D9, 0.78f));
        Gfx.textRight(ctx, snap.avgOpenPct + "% open", x + w - 10, ly, Theme.alpha(0xFF2DD4BF, 0.88f));

        // Slim scan progress rail along the bottom
        int barX = x + 10;
        int barY = y + h - 5;
        int barW = w - 20;
        float frac = snap.totalChunks > 0 ? Math.min(1.0f, snap.scannedChunks / (float) snap.totalChunks) : 0f;
        Gfx.rect(ctx, barX, barY, barW, 1, Theme.alpha(0xFFFFFFFF, 0.12f));
        if (frac > 0f) {
            Gfx.rect(ctx, barX, barY, Math.max(2, Math.round(barW * frac)), 1, accent);
        }
    }
}
