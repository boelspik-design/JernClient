package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import com.jernclient.render.Gate;
import com.jernclient.render.HudOverlay;
import com.jernclient.render.Overlay3D;
import com.jernclient.render.SusChunkGlowRenderer;
import com.jernclient.render.WorldProjection;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.ColorSetting;
import com.jernclient.setting.ModeSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.block.BedBlock;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.ShulkerBoxBlock;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.World;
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

/**
 * High-precision Sus Chunk Finder with spiral chunk-section scanning, natural structure filtering,
 * surface-locked merged glowing chunk sheets via WorldProjection, de-overlapped pills, and HUD readout.
 */
public class SusChunkFinderModule extends Module implements HudOverlay {
    private static final double NEAR_Z = 0.35;
    private static final long SCAN_BUDGET_NS = 2_000_000L; // Hard 2ms/tick budget keeps FPS flat
    private static final int MAX_HYSTERESIS_MISSES = 2;
    private static final int HYSTERESIS_BAND = 4;

    private static final int COL_LOW  = 0xFF7FA6C9; // Cool slate-blue
    private static final int COL_SUS  = 0xFFF2C14E; // Muted tactical gold
    private static final int COL_HIGH = 0xFFFF8C42; // Amber-orange
    private static final int COL_CRIT = 0xFFFF4D5A; // Crisp coral-crimson

    // 4x4 grid (16 columns) keeps surface height pinned to terrain/water even with tall pillars/overhangs
    private static final int[] SURFACE_SAMPLES = {
            2, 2,   6, 2,   10, 2,   14, 2,
            2, 6,   6, 6,   10, 6,   14, 6,
            2, 10,  6, 10,  10, 10,  14, 10,
            2, 14,  6, 14,  10, 14,  14, 14
    };

    // Public API fields preserved for compatibility
    public final NumberSetting minScore = add(new NumberSetting("Min Score", 20, 5, 100, 1));
    public final NumberSetting maxRange = add(new NumberSetting("Range (chunks)", 8, 2, 16, 1));

    private final ModeSetting style = add(new ModeSetting("Style", "Glow Sheet", "Glow Sheet", "Brackets", "Prism", "Minimal"));
    private final ModeSetting anchor = add(new ModeSetting("Anchor", "Surface", "Surface", "Anomaly", "Player Y"));
    private final ModeSetting colorMode = add(new ModeSetting("Color Mode", "Tiered", "Tiered", "Theme", "Custom"));
    private final ColorSetting color = add(new ColorSetting("Custom Color", 0xFFFFCC33));
    private final BoolSetting glowTint = add(new BoolSetting("Tint Glow", false));
    private final NumberSetting glowOpacity = add(new NumberSetting("Glow Opacity", 1.0, 0.25, 1.4, 0.05));
    private final NumberSetting cornerRadius = add(new NumberSetting("Corner Radius", 2.6, 0.5, 5.0, 0.1));
    private final NumberSetting glowWidth = add(new NumberSetting("Glow Width", 3.2, 1.0, 6.0, 0.1));
    private final BoolSetting mergeZones = add(new BoolSetting("Merge Zones", true));
    private final BoolSetting filterNatural = add(new BoolSetting("Filter Natural", true));
    private final BoolSetting softGlow = add(new BoolSetting("Soft Glow", false));
    private final NumberSetting fadeDepth = add(new NumberSetting("Side Fade", 24, 6, 72, 2));
    private final BoolSetting showLabels = add(new BoolSetting("Labels", true));
    private final NumberSetting maxLabels = add(new NumberSetting("Max Labels", 6, 1, 16, 1));
    private final BoolSetting showTracers = add(new BoolSetting("Tracers", false));
    private final BoolSetting showHud = add(new BoolSetting("Show HUD", false));
    private final NumberSetting hudX = add(new NumberSetting("HUD X", 6, 0, 1200, 4));
    private final NumberSetting hudY = add(new NumberSetting("HUD Y", 120, 0, 800, 4));

    private final Map<ChunkPos, Integer> susChunks = new HashMap<>();
    private final Map<ChunkPos, ChunkData> dataMap = new HashMap<>();
    private final Map<Long, Long> clusterSeenMs = new HashMap<>();

    // Scratch buffers for WorldProjection path
    private final Vector4f tmpClip = new Vector4f();
    private final float[] segOut = new float[4];

    private List<Cluster> clusters = new ArrayList<>();
    private List<int[]> spiralOffsets = new ArrayList<>();
    private int lastSpiralRange = -1;
    private int lastThreshold = -1;
    private int tickCounter = 0;
    private int scanCursor = 0;
    private int scannedTotal = 0;
    private boolean clustersDirty = true;
    private World lastWorld = null;

    private record ChunkData(
            ChunkPos pos,
            int score,
            int rawScore,
            int minY, int maxY, int surfaceY,
            double cx, double cy, double cz,
            int shulkers, int storage, int hoppers,
            int stations, int redstone, int lighting,
            int portals, int beacons, int enderChests,
            String naturalTag,
            int missStreak,
            long updatedMs
    ) {
        ChunkData withMiss(int misses) {
            return new ChunkData(pos, score, rawScore, minY, maxY, surfaceY, cx, cy, cz,
                    shulkers, storage, hoppers, stations, redstone, lighting,
                    portals, beacons, enderChests, naturalTag, misses, updatedMs);
        }
    }

    private static final class Cluster {
        final long key;
        final List<ChunkData> chunks = new ArrayList<>();
        final Set<ChunkPos> memberSet = new HashSet<>();
        int peakScore;
        int rawTotal;
        int minY = Integer.MAX_VALUE;
        int maxY = Integer.MIN_VALUE;
        int surfaceY = Integer.MIN_VALUE;
        double cx, cy, cz;
        int shulkers, storage, hoppers, stations, redstone, lighting, portals, beacons, enderChests;
        String topReason = "BUILD";
        String breakdown = "";
        String naturalTag = "";
        long firstSeenMs;

        Cluster(long key) {
            this.key = key;
        }
    }

    private static final class LabelNode {
        final Cluster cluster;
        final int accent;
        final double dist;
        final double anchorX, anchorY;
        final boolean hovered;
        int x, y, w, h;
        final String line1, line1Right, line2, line3;

        LabelNode(Cluster cluster, int accent, double dist, double anchorX, double anchorY,
                  boolean hovered, int x, int y, int w, int h,
                  String line1, String line1Right, String line2, String line3) {
            this.cluster = cluster;
            this.accent = accent;
            this.dist = dist;
            this.anchorX = anchorX;
            this.anchorY = anchorY;
            this.hovered = hovered;
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
            this.line1 = line1;
            this.line1Right = line1Right;
            this.line2 = line2;
            this.line3 = line3;
        }
    }

    public SusChunkFinderModule() {
        super("Sus Chunk Finder",
                "Detects likely hidden bases with smart filtering, merged zones, and frosted glow overlays.",
                Category.BASE_FINDING, false);
    }

    @Override
    protected void onEnable() {
        resetState();
    }

    @Override
    protected void onDisable() {
        resetState();
    }

    private void resetState() {
        susChunks.clear();
        dataMap.clear();
        clusters.clear();
        clusterSeenMs.clear();
        scanCursor = 0;
        tickCounter = 0;
        scannedTotal = 0;
        clustersDirty = true;
        lastWorld = null;
        lastThreshold = -1;
    }

    @Override
    public void onTick(MinecraftClient mc) {
        if (!Gate.ok(mc) || mc.player == null || mc.world == null) {
            resetState();
            return;
        }

        if (mc.world != lastWorld) {
            resetState();
            lastWorld = mc.world;
        }

        int range = maxRange.intValue();
        int threshold = minScore.intValue();

        if (range != lastSpiralRange) {
            rebuildSpiral(range);
            lastSpiralRange = range;
            scanCursor = 0;
        }

        ChunkPos playerChunk = mc.player.getChunkPos();
        boolean changed = false;

        // Instant filter update when player changes Min Score or Range
        if (threshold != lastThreshold) {
            lastThreshold = threshold;
            changed |= dataMap.entrySet().removeIf(e -> e.getValue().score < threshold);
            changed |= susChunks.entrySet().removeIf(e -> e.getValue() < threshold);
        }

        changed |= dataMap.entrySet().removeIf(e ->
                Math.abs(e.getKey().x - playerChunk.x) > range
                        || Math.abs(e.getKey().z - playerChunk.z) > range);
        changed |= susChunks.entrySet().removeIf(e ->
                Math.abs(e.getKey().x - playerChunk.x) > range
                        || Math.abs(e.getKey().z - playerChunk.z) > range);

        // Run a fast spiral scan every 4 ticks under a 2ms frame budget
        tickCounter++;
        if (tickCounter >= 4 && !spiralOffsets.isEmpty()) {
            tickCounter = 0;
            long deadline = System.nanoTime() + SCAN_BUDGET_NS;
            int total = spiralOffsets.size();
            int scanned = 0;
            int attempts = 0;
            long now = System.currentTimeMillis();

            while (scanned < 6 && attempts < total && System.nanoTime() < deadline) {
                int[] off = spiralOffsets.get(scanCursor);
                scanCursor = (scanCursor + 1) % total;
                attempts++;

                ChunkPos cp = new ChunkPos(playerChunk.x + off[0], playerChunk.z + off[1]);
                if (!mc.world.isChunkLoaded(cp.x, cp.z)) continue;

                WorldChunk chunk = mc.world.getChunk(cp.x, cp.z);
                ChunkData result = analyzeChunk(mc.world, chunk, now);
                scanned++;
                scannedTotal++;

                ChunkData prev = dataMap.get(cp);
                if (result != null && result.score >= threshold) {
                    if (prev == null || prev.score != result.score
                            || prev.minY != result.minY || prev.maxY != result.maxY
                            || prev.surfaceY != result.surfaceY) {
                        changed = true;
                    }
                    dataMap.put(cp, result);
                    susChunks.put(cp, result.score);
                } else if (prev != null && result != null
                        && result.score >= Math.max(5, threshold - HYSTERESIS_BAND)
                        && prev.missStreak < MAX_HYSTERESIS_MISSES) {
                    dataMap.put(cp, prev.withMiss(prev.missStreak + 1));
                } else if (prev != null) {
                    dataMap.remove(cp);
                    susChunks.remove(cp);
                    changed = true;
                }
            }
        }

        if (changed || clustersDirty) {
            rebuildClusters(System.currentTimeMillis());
            clustersDirty = false;
        }
    }

    private void rebuildSpiral(int range) {
        List<int[]> list = new ArrayList<>((range * 2 + 1) * (range * 2 + 1));
        for (int dx = -range; dx <= range; dx++) {
            for (int dz = -range; dz <= range; dz++) {
                list.add(new int[]{dx, dz});
            }
        }
        list.sort(Comparator.comparingInt(a -> a[0] * a[0] + a[1] * a[1]));
        spiralOffsets = list;
    }

    private static boolean isIgnoredSurfaceBlock(Block b) {
        return b == Blocks.OAK_LEAVES || b == Blocks.BIRCH_LEAVES || b == Blocks.SPRUCE_LEAVES
                || b == Blocks.JUNGLE_LEAVES || b == Blocks.ACACIA_LEAVES || b == Blocks.DARK_OAK_LEAVES
                || b == Blocks.MANGROVE_LEAVES || b == Blocks.CHERRY_LEAVES
                || b == Blocks.AZALEA_LEAVES || b == Blocks.FLOWERING_AZALEA_LEAVES
                || b == Blocks.SHORT_GRASS || b == Blocks.TALL_GRASS
                || b == Blocks.FERN || b == Blocks.LARGE_FERN
                || b == Blocks.DANDELION || b == Blocks.POPPY || b == Blocks.CORNFLOWER
                || b == Blocks.VINE;
    }

    private static int sampleSurfaceY(World world, ChunkSection[] sections, int bottomY, int fallbackY) {
        boolean isNether = world.getRegistryKey() == World.NETHER;
        int maxScanY = isNether ? 118 : world.getTopYInclusive();
        int[] ys = new int[SURFACE_SAMPLES.length / 2];
        int found = 0;

        for (int s = 0; s < SURFACE_SAMPLES.length; s += 2) {
            int lx = SURFACE_SAMPLES[s];
            int lz = SURFACE_SAMPLES[s + 1];
            int colY = Integer.MIN_VALUE;
            boolean passedAir = !isNether;

            for (int si = sections.length - 1; si >= 0 && colY == Integer.MIN_VALUE; si--) {
                ChunkSection sec = sections[si];
                int baseY = bottomY + (si << 4);
                if (baseY > maxScanY) continue;
                if (sec == null || sec.isEmpty()) {
                    passedAir = true;
                    continue;
                }
                int lyStart = Math.min(15, maxScanY - baseY);
                for (int ly = lyStart; ly >= 0; ly--) {
                    BlockState st = sec.getBlockState(lx, ly, lz);
                    if (st.isAir()) {
                        passedAir = true;
                        continue;
                    }
                    if (!passedAir || isIgnoredSurfaceBlock(st.getBlock())) continue;
                    colY = baseY + ly + 1;
                    break;
                }
            }
            if (colY != Integer.MIN_VALUE) {
                ys[found++] = colY;
            }
        }
        if (found == 0) return fallbackY;
        Arrays.sort(ys, 0, found);
        // Lower-third pick stays glued to ground/water even when a pillar or platform overhangs the chunk
        return ys[Math.min(found - 1, found / 3)];
    }

    private ChunkData analyzeChunk(World world, WorldChunk chunk, long now) {
        ChunkPos cp = chunk.getPos();
        int startX = cp.getStartX();
        int startZ = cp.getStartZ();
        int bottomY = world.getBottomY();

        int shulkers = 0, storage = 0, hoppers = 0, stations = 0, redstone = 0;
        int lighting = 0, brightLights = 0, portals = 0, beacons = 0, enderChests = 0;
        int beds = 0, valuables = 0, buildBlocks = 0;
        int redstoneCore = 0;

        int cobwebs = 0, fences = 0, planks = 0, rails = 0;
        int trialMarkers = 0, ancientMarkers = 0, spawners = 0, mossy = 0, endPortalFrames = 0;

        double wx = 0, wy = 0, wz = 0, weightSum = 0;
        int minY = Integer.MAX_VALUE;
        int maxY = Integer.MIN_VALUE;

        // Pass 1: O(k) BlockEntity pass
        for (Map.Entry<BlockPos, BlockEntity> e : chunk.getBlockEntities().entrySet()) {
            BlockPos bp = e.getKey();
            Block b = e.getValue().getCachedState().getBlock();
            double bw = 0;

            if (b instanceof ShulkerBoxBlock) {
                shulkers++; bw = 10;
            } else if (b == Blocks.BEACON) {
                beacons++; bw = 14;
            } else if (b == Blocks.ENDER_CHEST) {
                enderChests++; bw = 8;
            } else if (b == Blocks.CHEST || b == Blocks.TRAPPED_CHEST || b == Blocks.BARREL) {
                storage++; bw = 3;
            } else if (b == Blocks.HOPPER) {
                hoppers++; bw = 5;
            } else if (b == Blocks.ENCHANTING_TABLE || b == Blocks.BREWING_STAND) {
                stations++; bw = 6;
            } else if (b == Blocks.FURNACE || b == Blocks.BLAST_FURNACE || b == Blocks.SMOKER
                    || b == Blocks.LECTERN || b == Blocks.JUKEBOX || b == Blocks.BELL) {
                stations++; bw = 3;
            } else if (b == Blocks.CRAFTER || b == Blocks.DROPPER || b == Blocks.DISPENSER) {
                redstoneCore++; bw = 4;
            } else if (b == Blocks.COMPARATOR) {
                redstoneCore++; bw = 4;
            } else if (b == Blocks.SPAWNER) {
                spawners++;
            } else if (b == Blocks.TRIAL_SPAWNER || b == Blocks.VAULT) {
                trialMarkers += 2;
            } else if (b == Blocks.SCULK_SHRIEKER || b == Blocks.SCULK_CATALYST) {
                ancientMarkers += 2;
            } else if (b instanceof BedBlock) {
                beds++; bw = 4;
            }

            if (bw > 0) {
                int y = bp.getY();
                wx += (bp.getX() + 0.5) * bw;
                wy += (y + 0.5) * bw;
                wz += (bp.getZ() + 0.5) * bw;
                weightSum += bw;
                if (y < minY) minY = y;
                if (y > maxY) maxY = y;
            }
        }

        // Pass 2: ChunkSection scan
        ChunkSection[] sections = chunk.getSectionArray();
        for (int si = 0; si < sections.length; si++) {
            ChunkSection sec = sections[si];
            if (sec == null || sec.isEmpty()) continue;
            int baseY = bottomY + (si << 4);
            if (baseY > 319) continue;

            for (int ly = 0; ly < 16; ly++) {
                int y = baseY + ly;
                boolean underground = y < 52;
                for (int lx = 0; lx < 16; lx++) {
                    for (int lz = 0; lz < 16; lz++) {
                        BlockState state = sec.getBlockState(lx, ly, lz);
                        if (state.isAir()) continue;
                        Block b = state.getBlock();

                        if (b == Blocks.STONE || b == Blocks.DEEPSLATE || b == Blocks.DIRT
                                || b == Blocks.GRANITE || b == Blocks.DIORITE || b == Blocks.ANDESITE
                                || b == Blocks.TUFF || b == Blocks.GRAVEL || b == Blocks.WATER
                                || b == Blocks.LAVA || b == Blocks.BEDROCK || b == Blocks.GRASS_BLOCK
                                || b == Blocks.SAND || b == Blocks.SANDSTONE || b == Blocks.COBBLED_DEEPSLATE
                                || b == Blocks.NETHERRACK || b == Blocks.SNOW_BLOCK || b == Blocks.PACKED_ICE) {
                            continue;
                        }

                        double bw = 0;
                        if (b == Blocks.NETHER_PORTAL) {
                            portals++; bw = 10;
                        } else if (b == Blocks.RESPAWN_ANCHOR || b == Blocks.CONDUIT) {
                            valuables++; bw = 10;
                        } else if (b == Blocks.NETHERITE_BLOCK || b == Blocks.DIAMOND_BLOCK || b == Blocks.EMERALD_BLOCK) {
                            valuables++; bw = 9;
                        } else if (b == Blocks.ANVIL || b == Blocks.CHIPPED_ANVIL || b == Blocks.DAMAGED_ANVIL) {
                            stations++; bw = 6;
                        } else if (b == Blocks.CRAFTING_TABLE || b == Blocks.GRINDSTONE || b == Blocks.SMITHING_TABLE
                                || b == Blocks.STONECUTTER || b == Blocks.LOOM || b == Blocks.CARTOGRAPHY_TABLE
                                || b == Blocks.FLETCHING_TABLE || b == Blocks.COMPOSTER
                                || b == Blocks.CAULDRON || b == Blocks.WATER_CAULDRON || b == Blocks.LAVA_CAULDRON) {
                            stations++; bw = 3;
                        } else if (b == Blocks.OBSERVER || b == Blocks.REPEATER || b == Blocks.PISTON || b == Blocks.STICKY_PISTON) {
                            redstoneCore++; bw = 4;
                        } else if (b == Blocks.REDSTONE_WIRE || b == Blocks.REDSTONE_BLOCK || b == Blocks.REDSTONE_TORCH
                                || b == Blocks.REDSTONE_WALL_TORCH || b == Blocks.TARGET
                                || b == Blocks.SLIME_BLOCK || b == Blocks.HONEY_BLOCK) {
                            redstone++; bw = 1.5;
                        } else if (b == Blocks.TORCH || b == Blocks.WALL_TORCH || b == Blocks.LANTERN || b == Blocks.SOUL_LANTERN) {
                            lighting++;
                            if (b == Blocks.SOUL_LANTERN) ancientMarkers++;
                            bw = 0.4;
                        } else if (b == Blocks.GLOWSTONE || b == Blocks.SEA_LANTERN || b == Blocks.SHROOMLIGHT || b == Blocks.END_ROD) {
                            brightLights++; bw = 1.5;
                        } else if (b == Blocks.COBWEB) {
                            cobwebs++;
                        } else if (b == Blocks.OAK_FENCE || b == Blocks.DARK_OAK_FENCE) {
                            fences++;
                        } else if (b == Blocks.OAK_PLANKS || b == Blocks.DARK_OAK_PLANKS) {
                            planks++;
                        } else if (b == Blocks.RAIL) {
                            rails++;
                        } else if (b == Blocks.TUFF_BRICKS) {
                            trialMarkers++;
                        } else if (b == Blocks.REINFORCED_DEEPSLATE || b == Blocks.SCULK_SENSOR) {
                            ancientMarkers += 2;
                        } else if (b == Blocks.MOSSY_COBBLESTONE) {
                            mossy++;
                        } else if (b == Blocks.END_PORTAL_FRAME) {
                            endPortalFrames++;
                        } else if (underground && (b == Blocks.BOOKSHELF || b == Blocks.GLASS || b == Blocks.TINTED_GLASS
                                || b == Blocks.LADDER || b == Blocks.SCAFFOLDING || b == Blocks.FARMLAND
                                || b == Blocks.SUGAR_CANE || b == Blocks.CRYING_OBSIDIAN)) {
                            buildBlocks++; bw = 1.2;
                        }

                        if (bw > 0) {
                            wx += (startX + lx + 0.5) * bw;
                            wy += (y + 0.5) * bw;
                            wz += (startZ + lz + 0.5) * bw;
                            weightSum += bw;
                            if (y < minY) minY = y;
                            if (y > maxY) maxY = y;
                        }
                    }
                }
            }
        }

        if (weightSum <= 0.0) return null;

        String naturalTag = "";
        boolean hasHighPlayerProof = shulkers > 0 || beacons > 0 || enderChests > 0 || hoppers >= 2 || portals > 0 || valuables > 0;
        if (trialMarkers >= 6) {
            naturalTag = "TRIAL";
        } else if (ancientMarkers >= 4) {
            naturalTag = "CITY";
        } else if (endPortalFrames >= 2) {
            naturalTag = "STRONGHOLD";
        } else if (spawners > 0 && mossy >= 4 && !hasHighPlayerProof) {
            naturalTag = "DUNGEON";
        } else if (cobwebs >= 4 && fences >= 6 && planks >= 14 && (rails >= 2 || fences >= 14) && !hasHighPlayerProof) {
            naturalTag = "MINE";
        }

        int storagePts = Math.min(34, storage * 4) + Math.min(30, hoppers * 6);
        int rarePts = Math.min(60, shulkers * 20) + Math.min(35, beacons * 30)
                + Math.min(28, enderChests * 12) + Math.min(28, portals * 18) + Math.min(32, valuables * 14);
        int stationPts = Math.min(26, stations * 4 + beds * 5);
        int redstonePts = Math.min(28, redstoneCore * 5 + Math.min(14, redstone));
        int lightPts = Math.min(8, lighting) + Math.min(10, brightLights * 2);
        int buildPts = Math.min(14, buildBlocks);

        int activeCats = 0;
        if (storagePts > 0) activeCats++;
        if (rarePts > 0) activeCats++;
        if (stationPts > 0) activeCats++;
        if (redstonePts >= 5) activeCats++;
        if (lightPts >= 2 || buildPts >= 3) activeCats++;

        int synergy = switch (activeCats) {
            case 2 -> 6;
            case 3 -> 14;
            case 4 -> 22;
            default -> activeCats >= 5 ? 28 : 0;
        };

        int rawScore = rarePts + storagePts + stationPts + redstonePts + lightPts + buildPts + synergy;
        int finalScore = rawScore;
        if (filterNatural.get() && !naturalTag.isEmpty() && !hasHighPlayerProof) {
            finalScore = Math.round(rawScore * switch (naturalTag) {
                case "TRIAL", "CITY" -> 0.15f;
                case "MINE", "DUNGEON" -> 0.25f;
                case "STRONGHOLD" -> 0.30f;
                default -> 0.40f;
            });
        }

        if (rarePts == 0 && storagePts == 0 && stationPts == 0 && redstonePts == 0 && buildPts < 4) {
            finalScore = Math.min(finalScore, 10);
        }

        finalScore = Math.min(100, finalScore);
        if (finalScore <= 0) return null;

        double cx = wx / weightSum;
        double cy = wy / weightSum;
        double cz = wz / weightSum;
        if (minY == Integer.MAX_VALUE) {
            minY = (int) Math.floor(cy) - 2;
            maxY = (int) Math.floor(cy) + 2;
        }
        int surfaceY = sampleSurfaceY(world, sections, bottomY, maxY + 1);

        return new ChunkData(
                cp, finalScore, rawScore, minY, maxY, surfaceY, cx, cy, cz,
                shulkers, storage, hoppers, stations, redstone + redstoneCore,
                lighting + brightLights, portals, beacons, enderChests,
                naturalTag, 0, now
        );
    }

    private void rebuildClusters(long now) {
        List<Cluster> built = new ArrayList<>();
        if (dataMap.isEmpty()) {
            clusters = built;
            clusterSeenMs.clear();
            return;
        }

        Set<ChunkPos> visited = new HashSet<>();
        boolean doMerge = mergeZones.get();
        int[] dx = {1, -1, 0, 0};
        int[] dz = {0, 0, 1, -1};
        Set<Long> liveKeys = new HashSet<>();

        for (ChunkData seed : dataMap.values()) {
            if (!visited.add(seed.pos)) continue;

            List<ChunkData> members = new ArrayList<>();
            Deque<ChunkData> q = new ArrayDeque<>();
            q.add(seed);

            while (!q.isEmpty()) {
                ChunkData cur = q.poll();
                members.add(cur);
                if (!doMerge) continue;
                for (int i = 0; i < 4; i++) {
                    ChunkPos npos = new ChunkPos(cur.pos.x + dx[i], cur.pos.z + dz[i]);
                    ChunkData next = dataMap.get(npos);
                    if (next != null && visited.add(npos)) {
                        q.add(next);
                    }
                }
            }

            ChunkPos keyChunk = members.get(0).pos;
            for (ChunkData m : members) {
                if (m.pos.x < keyChunk.x || (m.pos.x == keyChunk.x && m.pos.z < keyChunk.z)) {
                    keyChunk = m.pos;
                }
            }
            long key = ChunkPos.toLong(keyChunk.x, keyChunk.z);
            liveKeys.add(key);

            Cluster c = new Cluster(key);
            c.firstSeenMs = clusterSeenMs.computeIfAbsent(key, k -> now);

            double wx = 0, wy = 0, wz = 0, wSum = 0;
            int[] surfVals = new int[members.size()];
            int sIdx = 0;

            for (ChunkData m : members) {
                c.chunks.add(m);
                c.memberSet.add(m.pos);
                surfVals[sIdx++] = m.surfaceY;
                if (m.score > c.peakScore) c.peakScore = m.score;
                c.rawTotal += m.rawScore;
                if (m.minY < c.minY) c.minY = m.minY;
                if (m.maxY > c.maxY) c.maxY = m.maxY;
                c.shulkers += m.shulkers;
                c.storage += m.storage;
                c.hoppers += m.hoppers;
                c.stations += m.stations;
                c.redstone += m.redstone;
                c.lighting += m.lighting;
                c.portals += m.portals;
                c.beacons += m.beacons;
                c.enderChests += m.enderChests;
                if (c.naturalTag.isEmpty() && !m.naturalTag.isEmpty()) {
                    c.naturalTag = m.naturalTag;
                }

                double w = Math.max(1.0, m.score * m.score);
                wx += m.cx * w;
                wy += m.cy * w;
                wz += m.cz * w;
                wSum += w;
            }

            Arrays.sort(surfVals);
            c.surfaceY = surfVals[Math.min(surfVals.length - 1, surfVals.length / 3)];
            c.cx = wx / wSum;
            c.cy = wy / wSum;
            c.cz = wz / wSum;
            c.topReason = pickTopReason(c);
            c.breakdown = formatBreakdown(c);
            built.add(c);
        }

        clusterSeenMs.keySet().retainAll(liveKeys);
        built.sort(Comparator.comparingInt((Cluster c) -> c.peakScore).reversed());
        clusters = built;
    }

    private static String pickTopReason(Cluster c) {
        if (c.beacons > 0) return "BEACON";
        if (c.shulkers > 0) return "SHULKERS";
        if (c.portals > 0) return "PORTAL";
        if (c.enderChests > 0) return "ECHEST";
        if (c.hoppers >= 2) return "SORTER";
        if (c.redstone >= 5) return "REDSTONE";
        if (c.storage >= 2) return "STORAGE";
        if (c.stations >= 1) return "STATIONS";
        if (c.lighting >= 3) return "LIT AREA";
        return "ACTIVITY";
    }

    private static String formatBreakdown(Cluster c) {
        StringBuilder sb = new StringBuilder();
        appendCount(sb, "SHK", c.shulkers);
        appendCount(sb, "BCN", c.beacons);
        appendCount(sb, "EC", c.enderChests);
        appendCount(sb, "PRT", c.portals);
        appendCount(sb, "CH", c.storage);
        appendCount(sb, "HOP", c.hoppers);
        appendCount(sb, "RED", c.redstone);
        appendCount(sb, "STN", c.stations);
        if (sb.length() == 0) return "LIT×" + c.lighting;
        return sb.toString();
    }

    private static void appendCount(StringBuilder sb, String tag, int n) {
        if (n <= 0 || sb.length() >= 22) return;
        if (sb.length() > 0) sb.append(" · ");
        sb.append(tag).append('×').append(n);
    }

    private static String tierName(int score) {
        if (score >= 85) return "CRIT";
        if (score >= 60) return "HIGH";
        if (score >= 35) return "SUS";
        return "LOW";
    }

    private int accentFor(int score) {
        if (colorMode.is("Custom")) {
            return 0xFF000000 | (color.rgb() & 0xFFFFFF);
        }
        if (colorMode.is("Theme")) {
            float t = Math.max(0f, Math.min(1f, (score - 15f) / 85f));
            return Theme.lerp(Theme.SILVER, Theme.ELECTRIC, t);
        }
        if (score >= 85) return COL_CRIT;
        if (score >= 60) return COL_HIGH;
        if (score >= 35) return COL_SUS;
        return COL_LOW;
    }

    private double resolvePlaneY(Cluster c, double playerY) {
        if (anchor.is("Anomaly")) return c.maxY + 1.15;
        if (anchor.is("Player Y")) return Math.floor(playerY) + 0.05;
        // Surface mode: stay permanently locked to terrain/water Y (never chase playerY)
        return c.surfaceY + 0.08;
    }

    @Override
    public void renderOverlay(DrawContext ctx, MinecraftClient mc, float tickDelta) {
        if (!Gate.ok(mc) || mc.player == null) return;

        if (showHud.get()) {
            drawSummaryHud(ctx, mc);
        }

        if (clusters.isEmpty()) return;

        boolean useMatrix = WorldProjection.isValid();
        Overlay3D o = useMatrix ? null : Overlay3D.begin(ctx, mc, tickDelta);
        if (!useMatrix && o == null) return;

        int sw = useMatrix ? mc.getWindow().getScaledWidth() : o.w;
        int sh = useMatrix ? mc.getWindow().getScaledHeight() : o.h;
        if (sw <= 0 || sh <= 0) return;

        double px = mc.player.getX();
        double py = mc.player.getY();
        double pz = mc.player.getZ();
        double maxDist = maxRange.get() * 16.0 + 24.0;
        long now = System.currentTimeMillis();
        String drawStyle = style.get();
        boolean useAnomalyY = anchor.is("Anomaly");
        boolean glow = softGlow.get() && !Theme.isCleen();
        boolean tintSheet = glowTint.get();
        float gOpacity = glowOpacity.get().floatValue();
        double cRad = cornerRadius.get();
        double gWidth = glowWidth.get();
        double depth = fadeDepth.get();

        // Draw farthest-to-nearest so near sheets stay clean on top
        List<Cluster> sorted = new ArrayList<>(clusters);
        sorted.sort(Comparator.comparingDouble((Cluster c) -> distSq(px, py, pz, c.cx, c.cy, c.cz)).reversed());

        for (Cluster c : sorted) {
            double dist = Math.sqrt(distSq(px, py, pz, c.cx, c.cy, c.cz));
            if (dist > maxDist) continue;

            float ageFade = Math.min(1f, (now - c.firstSeenMs) / 280f);
            float distFade = 1f - Math.max(0f, Math.min(1f, (float) ((dist - 40.0) / Math.max(20.0, maxDist - 40.0))));
            float alpha = ageFade * (0.28f + 0.72f * distFade);
            int accent = accentFor(c.peakScore);

            double topY = resolvePlaneY(c, py);
            double botY = useAnomalyY ? Math.max(c.minY - 0.15, topY - depth) : (topY - Math.min(depth, 18.0));

            if (drawStyle.equals("Glow Sheet") && useMatrix) {
                int sheetRgb = tintSheet ? accent : 0xFFFFFFFF;
                float intensity = Math.min(1.2f, alpha * gOpacity);
                SusChunkGlowRenderer.drawCluster(ctx, sw, sh, c.memberSet, topY,
                        sheetRgb, cRad, gWidth, 0.65, 2.3f, intensity);
            } else if (drawStyle.equals("Minimal")) {
                drawMinimalMarker(o, ctx, sw, sh, c.cx, useAnomalyY ? c.cy : topY, c.cz, botY, accent, alpha, glow, c.peakScore >= 85, now);
            } else if (drawStyle.equals("Prism")) {
                drawClusterPerimeter(o, ctx, sw, sh, c, topY, botY, accent, alpha, glow, false);
            } else {
                drawClusterPerimeter(o, ctx, sw, sh, c, topY, botY, accent, alpha, glow, true);
            }
        }

        if (showTracers.get()) {
            drawTracers(o, ctx, sw, sh, px, py, pz, useAnomalyY);
        }

        if (showLabels.get()) {
            drawLabels(o, ctx, sw, sh, px, py, pz, useAnomalyY, now);
        }
    }

    private double[] projectPoint(Overlay3D o, int sw, int sh, double wx, double wy, double wz) {
        if (o == null) {
            WorldProjection.toClip(wx, wy, wz, tmpClip);
            if (tmpClip.w < 0.05f || (tmpClip.z + tmpClip.w) < 0f) return null;
            float invW = 1.0f / tmpClip.w;
            double sx = (tmpClip.x * invW * 0.5 + 0.5) * sw;
            double sy = (0.5 - tmpClip.y * invW * 0.5) * sh;
            if (!finite(sx) || !finite(sy)) return null;
            return new double[]{sx, sy, tmpClip.w};
        }
        return o.project(wx, wy, wz);
    }

    private void drawMinimalMarker(Overlay3D o, DrawContext ctx, int sw, int sh,
                                   double cx, double cy, double cz, double botY,
                                   int accent, float alpha, boolean glow, boolean pulse, long now) {
        double r = pulse ? (1.1 + 0.15 * Math.sin(now * 0.0045)) : 0.9;
        int col = Theme.alpha(accent, alpha * 0.9f);
        double[] dx = {r, 0, -r, 0};
        double[] dz = {0, r, 0, -r};

        for (int i = 0; i < 4; i++) {
            int j = (i + 1) & 3;
            if (glow) {
                drawLine3Clipped(o, ctx, sw, sh, cx + dx[i], cy, cz + dz[i], cx + dx[j], cy, cz + dz[j],
                        Theme.alpha(accent, alpha * 0.18f), 3.0f);
            }
            drawLine3Clipped(o, ctx, sw, sh, cx + dx[i], cy, cz + dz[i], cx + dx[j], cy, cz + dz[j], col, 1.8f);
        }
        drawFadingRail(o, ctx, sw, sh, cx, cy, botY, cz, accent, alpha * 0.55f);
    }

    private void drawClusterPerimeter(Overlay3D o, DrawContext ctx, int sw, int sh, Cluster c,
                                      double topY, double botY, int accent,
                                      float alpha, boolean glow, boolean bracketsOnly) {
        int topCol = Theme.alpha(accent, alpha * 0.92f);
        int topSub = Theme.alpha(accent, alpha * 0.24f);
        int botCol = Theme.alpha(accent, alpha * 0.26f);
        int glowCol = Theme.alpha(accent, alpha * 0.14f);
        double bLen = 3.2;

        Set<ChunkPos> set = c.memberSet;
        for (ChunkData m : c.chunks) {
            ChunkPos cp = m.pos;
            double x0 = cp.getStartX();
            double z0 = cp.getStartZ();
            double x1 = x0 + 16.0;
            double z1 = z0 + 16.0;

            boolean n = !set.contains(new ChunkPos(cp.x, cp.z - 1));
            boolean s = !set.contains(new ChunkPos(cp.x, cp.z + 1));
            boolean w = !set.contains(new ChunkPos(cp.x - 1, cp.z));
            boolean e = !set.contains(new ChunkPos(cp.x + 1, cp.z));

            if (bracketsOnly) {
                if (n) {
                    if (w) drawEdge(o, ctx, sw, sh, x0, topY, z0, x0 + bLen, topY, z0, glow, glowCol, topCol, 2.0f);
                    if (e) drawEdge(o, ctx, sw, sh, x1 - bLen, topY, z0, x1, topY, z0, glow, glowCol, topCol, 2.0f);
                    drawLine3Clipped(o, ctx, sw, sh, x0, topY, z0, x1, topY, z0, topSub, 1.0f);
                }
                if (s) {
                    if (w) drawEdge(o, ctx, sw, sh, x0, topY, z1, x0 + bLen, topY, z1, glow, glowCol, topCol, 2.0f);
                    if (e) drawEdge(o, ctx, sw, sh, x1 - bLen, topY, z1, x1, topY, z1, glow, glowCol, topCol, 2.0f);
                    drawLine3Clipped(o, ctx, sw, sh, x0, topY, z1, x1, topY, z1, topSub, 1.0f);
                }
                if (w) {
                    if (n) drawEdge(o, ctx, sw, sh, x0, topY, z0, x0, topY, z0 + bLen, glow, glowCol, topCol, 2.0f);
                    if (s) drawEdge(o, ctx, sw, sh, x0, topY, z1 - bLen, x0, topY, z1, glow, glowCol, topCol, 2.0f);
                    drawLine3Clipped(o, ctx, sw, sh, x0, topY, z0, x0, topY, z1, topSub, 1.0f);
                }
                if (e) {
                    if (n) drawEdge(o, ctx, sw, sh, x1, topY, z0, x1, topY, z0 + bLen, glow, glowCol, topCol, 2.0f);
                    if (s) drawEdge(o, ctx, sw, sh, x1, topY, z1 - bLen, x1, topY, z1, glow, glowCol, topCol, 2.0f);
                    drawLine3Clipped(o, ctx, sw, sh, x1, topY, z0, x1, topY, z1, topSub, 1.0f);
                }
            } else {
                if (n) {
                    drawEdge(o, ctx, sw, sh, x0, topY, z0, x1, topY, z0, glow, glowCol, topCol, 1.8f);
                    drawLine3Clipped(o, ctx, sw, sh, x0, botY, z0, x1, botY, z0, botCol, 1.0f);
                }
                if (s) {
                    drawEdge(o, ctx, sw, sh, x0, topY, z1, x1, topY, z1, glow, glowCol, topCol, 1.8f);
                    drawLine3Clipped(o, ctx, sw, sh, x0, botY, z1, x1, botY, z1, botCol, 1.0f);
                }
                if (w) {
                    drawEdge(o, ctx, sw, sh, x0, topY, z0, x0, topY, z1, glow, glowCol, topCol, 1.8f);
                    drawLine3Clipped(o, ctx, sw, sh, x0, botY, z0, x0, botY, z1, botCol, 1.0f);
                }
                if (e) {
                    drawEdge(o, ctx, sw, sh, x1, topY, z0, x1, topY, z1, glow, glowCol, topCol, 1.8f);
                    drawLine3Clipped(o, ctx, sw, sh, x1, botY, z0, x1, botY, z1, botCol, 1.0f);
                }
            }

            if (n && w) drawFadingRail(o, ctx, sw, sh, x0, topY, botY, z0, accent, alpha * 0.72f);
            if (n && e) drawFadingRail(o, ctx, sw, sh, x1, topY, botY, z0, accent, alpha * 0.72f);
            if (s && w) drawFadingRail(o, ctx, sw, sh, x0, topY, botY, z1, accent, alpha * 0.72f);
            if (s && e) drawFadingRail(o, ctx, sw, sh, x1, topY, botY, z1, accent, alpha * 0.72f);
        }
    }

    private void drawEdge(Overlay3D o, DrawContext ctx, int sw, int sh,
                          double x0, double y0, double z0,
                          double x1, double y1, double z1,
                          boolean glow, int glowCol, int lineCol, float width) {
        if (glow) {
            drawLine3Clipped(o, ctx, sw, sh, x0, y0, z0, x1, y1, z1, glowCol, width + 1.8f);
        }
        drawLine3Clipped(o, ctx, sw, sh, x0, y0, z0, x1, y1, z1, lineCol, width);
    }

    private void drawFadingRail(Overlay3D o, DrawContext ctx, int sw, int sh,
                                double x, double topY, double botY, double z,
                                int accent, float maxAlpha) {
        if (Math.abs(topY - botY) < 0.25) return;
        int steps = 7;
        double dy = (botY - topY) / steps;
        for (int i = 0; i < steps; i++) {
            float t = 1f - (i / (float) steps);
            float a = maxAlpha * t * t;
            if (a < 0.03f) continue;
            drawLine3Clipped(o, ctx, sw, sh, x, topY + dy * i, z, x, topY + dy * (i + 1), z,
                    Theme.alpha(accent, a), 1.4f);
        }
    }

    private void drawLine3Clipped(Overlay3D o, DrawContext ctx, int sw, int sh,
                                  double x0, double y0, double z0,
                                  double x1, double y1, double z1,
                                  int color, float width) {
        if (((color >>> 24) & 0xFF) < 4) return;
        if (o == null) {
            if (!WorldProjection.clipSegment(x0, y0, z0, x1, y1, z1, sw, sh, segOut)) return;
            if (Math.hypot(segOut[2] - segOut[0], segOut[3] - segOut[1]) < 0.75) return;
            Gfx.smoothLine(ctx, segOut[0], segOut[1], segOut[2], segOut[3], color, width);
            return;
        }

        double[] p0 = o.project(x0, y0, z0);
        double[] p1 = o.project(x1, y1, z1);
        if (p0 == null || p1 == null) return;

        double d0 = p0[2];
        double d1 = p1[2];
        if (!finite(d0) || !finite(d1)) return;

        boolean in0 = d0 >= NEAR_Z;
        boolean in1 = d1 >= NEAR_Z;
        if (!in0 && !in1) return;

        if (!in0) {
            double[] clipped = clipToNear(o, x1, y1, z1, x0, y0, z0, d1, d0);
            if (clipped == null) return;
            p0 = clipped;
        } else if (!in1) {
            double[] clipped = clipToNear(o, x0, y0, z0, x1, y1, z1, d0, d1);
            if (clipped == null) return;
            p1 = clipped;
        }

        double ax = p0[0], ay = p0[1], bx = p1[0], by = p1[1];
        if (!finite(ax) || !finite(ay) || !finite(bx) || !finite(by)) return;

        double dx = bx - ax, dy = by - ay;
        double t0 = 0.0, t1 = 1.0;
        double pad = 2.0;
        double[] p = {-dx, dx, -dy, dy};
        double[] q = {ax + pad, (sw + pad) - ax, ay + pad, (sh + pad) - ay};
        for (int i = 0; i < 4; i++) {
            if (Math.abs(p[i]) < 1e-9) {
                if (q[i] < 0.0) return;
            } else {
                double r = q[i] / p[i];
                if (p[i] < 0.0) {
                    if (r > t1) return;
                    if (r > t0) t0 = r;
                } else {
                    if (r < t0) return;
                    if (r < t1) t1 = r;
                }
            }
        }

        double cx0 = ax + t0 * dx, cy0 = ay + t0 * dy;
        double cx1 = ax + t1 * dx, cy1 = ay + t1 * dy;
        if (!finite(cx0) || !finite(cy0) || !finite(cx1) || !finite(cy1)) return;
        if (Math.hypot(cx1 - cx0, cy1 - cy0) < 0.75) return;

        Gfx.smoothLine(ctx, cx0, cy0, cx1, cy1, color, width);
    }

    private double[] clipToNear(Overlay3D o,
                                double inX, double inY, double inZ,
                                double outX, double outY, double outZ,
                                double inD, double outD) {
        if (outD < -1e-4 && inD > outD) {
            double t = Math.max(0.0, Math.min(1.0, (NEAR_Z - inD) / (outD - inD)));
            double[] mp = o.project(
                    inX + (outX - inX) * t,
                    inY + (outY - inY) * t,
                    inZ + (outZ - inZ) * t
            );
            if (mp != null && finite(mp[0]) && finite(mp[1]) && finite(mp[2]) && mp[2] >= NEAR_Z * 0.85) {
                return mp;
            }
        }
        double lo = 0.0, hi = 1.0;
        double[] best = o.project(inX, inY, inZ);
        for (int i = 0; i < 7; i++) {
            double mid = (lo + hi) * 0.5;
            double[] mp = o.project(
                    inX + (outX - inX) * mid,
                    inY + (outY - inY) * mid,
                    inZ + (outZ - inZ) * mid
            );
            if (mp != null && finite(mp[2]) && mp[2] >= NEAR_Z) {
                best = mp;
                lo = mid;
            } else {
                hi = mid;
            }
        }
        return (best != null && finite(best[0]) && finite(best[1]) && best[2] >= NEAR_Z * 0.85) ? best : null;
    }

    private void drawTracers(Overlay3D o, DrawContext ctx, int sw, int sh,
                             double px, double py, double pz, boolean useAnomalyY) {
        double startX = sw * 0.5;
        double startY = sh - 22.0;
        int drawn = 0;
        for (Cluster c : clusters) {
            if (drawn >= 4) break;
            double ay = useAnomalyY ? c.cy : resolvePlaneY(c, py);
            double[] p = projectPoint(o, sw, sh, c.cx, ay, c.cz);
            if (p == null || !finite(p[0]) || !finite(p[1]) || !finite(p[2]) || p[2] < NEAR_Z) continue;
            if (p[0] < -40 || p[0] > sw + 40 || p[1] < -40 || p[1] > sh + 40) continue;

            int accent = accentFor(c.peakScore);
            Gfx.smoothLine(ctx, startX, startY, p[0], p[1], Theme.alpha(accent, 0.36f), 1.0f);
            drawn++;
        }
    }

    private void drawLabels(Overlay3D o, DrawContext ctx, int sw, int sh,
                            double px, double py, double pz, boolean useAnomalyY, long now) {
        int cap = maxLabels.intValue();
        double centerX = sw * 0.5;
        double centerY = sh * 0.5;
        List<LabelNode> nodes = new ArrayList<>();

        for (Cluster c : clusters) {
            if (nodes.size() >= cap) break;
            double ay = useAnomalyY ? (c.maxY + 2.1) : (resolvePlaneY(c, py) + 1.25);
            double[] p = projectPoint(o, sw, sh, c.cx, ay, c.cz);
            if (p == null || !finite(p[0]) || !finite(p[1]) || !finite(p[2]) || p[2] < NEAR_Z) continue;
            if (p[0] < -60 || p[0] > sw + 60 || p[1] < -60 || p[1] > sh + 60) continue;

            double dist = Math.sqrt(distSq(px, py, pz, c.cx, c.cy, c.cz));
            boolean hovered = Math.hypot(p[0] - centerX, p[1] - centerY) <= 38.0;
            int accent = accentFor(c.peakScore);

            String tier = tierName(c.peakScore);
            String distStr = Math.round(dist) + "m";

            if (hovered) {
                String l1 = tier + " " + c.peakScore;
                String l1r = (c.chunks.size() > 1 ? c.chunks.size() + "ch · " : "") + distStr;
                String l2 = c.breakdown + (c.naturalTag.isEmpty() ? "" : " (" + c.naturalTag + ")");
                int dy = (int) Math.round(c.cy - py);
                String arrow = dy > 2 ? ("▲ +" + dy + "m") : (dy < -2 ? ("▼ " + dy + "m") : "• level");
                String l3 = "Y " + c.minY + ".." + c.maxY + "  " + arrow;

                int w = Math.max(Gfx.width(l1) + 12 + Gfx.width(l1r),
                        Math.max(Gfx.width(l2), Gfx.width(l3))) + 14;
                int h = 34;
                int bx = clampInt((int) Math.round(p[0] - w * 0.5), 4, Math.max(4, sw - w - 4));
                int by = clampInt((int) Math.round(p[1] - h - 4), 4, Math.max(4, sh - h - 4));
                nodes.add(new LabelNode(c, accent, dist, p[0], p[1], true, bx, by, w, h, l1, l1r, l2, l3));
            } else {
                String l1 = tier + " " + c.peakScore + " · " + distStr;
                int w = Gfx.width(l1) + 13;
                int h = 13;
                int bx = clampInt((int) Math.round(p[0] - w * 0.5), 4, Math.max(4, sw - w - 4));
                int by = clampInt((int) Math.round(p[1] - h * 0.5), 4, Math.max(4, sh - h - 4));
                nodes.add(new LabelNode(c, accent, dist, p[0], p[1], false, bx, by, w, h, l1, "", "", ""));
            }
        }

        if (nodes.isEmpty()) return;

        for (int iter = 0; iter < 4; iter++) {
            for (int i = 0; i < nodes.size(); i++) {
                LabelNode a = nodes.get(i);
                for (int j = i + 1; j < nodes.size(); j++) {
                    LabelNode b = nodes.get(j);
                    int ox = Math.min(a.x + a.w + 3, b.x + b.w + 3) - Math.max(a.x, b.x);
                    int oy = Math.min(a.y + a.h + 2, b.y + b.h + 2) - Math.max(a.y, b.y);
                    if (ox > 0 && oy > 0) {
                        int push = (oy + 1) / 2;
                        if (b.y >= a.y) {
                            b.y = clampInt(b.y + push, 4, Math.max(4, sh - b.h - 4));
                            a.y = clampInt(a.y - (oy - push), 4, Math.max(4, sh - a.h - 4));
                        } else {
                            a.y = clampInt(a.y + push, 4, Math.max(4, sh - a.h - 4));
                            b.y = clampInt(b.y - (oy - push), 4, Math.max(4, sh - b.h - 4));
                        }
                    }
                }
            }
        }

        for (int i = nodes.size() - 1; i >= 0; i--) {
            LabelNode n = nodes.get(i);
            float ageFade = Math.min(1f, (now - n.cluster.firstSeenMs) / 240f);
            float cx = n.x + n.w * 0.5f;
            float cy = n.y + n.h * 0.5f;

            if (Math.hypot(cx - n.anchorX, cy - n.anchorY) > (n.hovered ? 26 : 12)) {
                Gfx.smoothLine(ctx, n.anchorX, n.anchorY, cx, cy, Theme.alpha(n.accent, 0.42f * ageFade), 1.0f);
                Gfx.rect(ctx, (int) Math.round(n.anchorX) - 1, (int) Math.round(n.anchorY) - 1, 2, 2,
                        Theme.alpha(n.accent, 0.85f * ageFade));
            }

            int bg = Theme.alpha(Theme.BG_MAIN, (n.hovered ? 0.94f : 0.88f) * ageFade);
            int rim = Theme.alpha(Theme.isCleen() ? Theme.lerp(Theme.BORDER, n.accent, 0.55f) : n.accent,
                    (n.hovered ? 0.90f : 0.60f) * ageFade);

            Gfx.roundRect(ctx, n.x, n.y, n.w, n.h, 4, bg);
            Gfx.roundBorder(ctx, n.x, n.y, n.w, n.h, 4, rim);
            Gfx.rect(ctx, n.x + 2, n.y + 3, 2, n.h - 6, Theme.alpha(n.accent, ageFade));

            if (n.hovered) {
                Gfx.text(ctx, n.line1, n.x + 7, n.y + 3, Theme.alpha(Theme.WHITE, ageFade));
                Gfx.textRight(ctx, n.line1Right, n.x + n.w - 6, n.y + 3, Theme.alpha(n.accent, ageFade));
                Gfx.text(ctx, n.line2, n.x + 7, n.y + 13, Theme.alpha(Theme.SILVER, ageFade));
                Gfx.text(ctx, n.line3, n.x + 7, n.y + 23, Theme.alpha(Theme.MUTED, ageFade));
            } else {
                Gfx.text(ctx, n.line1, n.x + 7, n.y + 3, Theme.alpha(Theme.WHITE, ageFade));
            }
        }
    }

    private void drawSummaryHud(DrawContext ctx, MinecraftClient mc) {
        int x = hudX.intValue();
        int y = hudY.intValue();
        int rows = Math.min(5, clusters.size());

        String title = "SUS CHUNKS";
        boolean matrixOk = WorldProjection.isValid();
        String meta = matrixOk
                ? (clusters.size() + "z · " + susChunks.size() + "ch")
                : ("~FOV · " + clusters.size() + "z");

        int minW = Gfx.width(title) + 18 + Gfx.width(meta);
        String[] lefts = new String[rows];
        String[] rights = new String[rows];
        int[] accents = new int[rows];

        double px = mc.player.getX();
        double py = mc.player.getY();
        double pz = mc.player.getZ();

        for (int i = 0; i < rows; i++) {
            Cluster c = clusters.get(i);
            double dist = Math.sqrt(distSq(px, py, pz, c.cx, c.cy, c.cz));
            lefts[i] = tierName(c.peakScore) + " · " + c.topReason;
            rights[i] = c.peakScore + "  " + dirTo(c.cx - px, c.cz - pz) + " " + Math.round(dist) + "m";
            accents[i] = accentFor(c.peakScore);
            minW = Math.max(minW, Gfx.width(lefts[i]) + 16 + Gfx.width(rights[i]));
        }

        int w = Math.max(128, minW + 14);
        int h = 21 + (rows == 0 ? 12 : rows * 11 + 3);
        float bgAlpha = 0.84f + 0.12f * Theme.blend();
        Gfx.bubbleCard(ctx, x, y, w, h, 8, Theme.cardBg(bgAlpha), Theme.ELECTRIC);

        Gfx.text(ctx, title, x + 7, y + 5, Theme.WHITE);
        Gfx.textRight(ctx, meta, x + w - 7, y + 5, matrixOk ? Theme.MUTED : 0xFFFFB454);
        Gfx.rect(ctx, x + 6, y + 16, w - 12, 1, Theme.alpha(Theme.BORDER, 0.35f));

        if (rows == 0) {
            Gfx.text(ctx, "Scanning " + scannedTotal + " ch...", x + 7, y + 20, Theme.MUTED);
            return;
        }

        int ry = y + 20;
        for (int i = 0; i < rows; i++) {
            Gfx.rect(ctx, x + 6, ry + 1, 2, 8, accents[i]);
            Gfx.text(ctx, lefts[i], x + 11, ry, Theme.WHITE);
            Gfx.textRight(ctx, rights[i], x + w - 7, ry, Theme.SILVER);
            ry += 11;
        }
    }

    private static String dirTo(double dx, double dz) {
        if (Math.hypot(dx, dz) < 1.0) return "•";
        double deg = Math.toDegrees(Math.atan2(dx, dz));
        if (deg >= -22.5 && deg < 22.5) return "S";
        if (deg >= 22.5 && deg < 67.5) return "SE";
        if (deg >= 67.5 && deg < 112.5) return "E";
        if (deg >= 112.5 && deg < 157.5) return "NE";
        if (deg >= 157.5 || deg < -157.5) return "N";
        if (deg >= -157.5 && deg < -112.5) return "NW";
        if (deg >= -112.5 && deg < -67.5) return "W";
        return "SW";
    }

    private static double distSq(double ax, double ay, double az, double bx, double by, double bz) {
        double dx = ax - bx, dy = ay - by, dz = az - bz;
        return dx * dx + dy * dy + dz * dz;
    }

    private static boolean finite(double v) {
        return !Double.isNaN(v) && !Double.isInfinite(v);
    }

    private static int clampInt(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    public Map<ChunkPos, Integer> getSusChunks() {
        return susChunks;
    }
}
