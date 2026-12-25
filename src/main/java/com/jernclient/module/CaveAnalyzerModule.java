package com.jernclient.module;

import com.jernclient.basefinder.BaseFinder;
import com.jernclient.core.Category;
import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import com.jernclient.hud.HudModule;
import com.jernclient.render.Gate;
import com.jernclient.render.HudOverlay;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.ModeSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.Camera;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import net.minecraft.world.chunk.WorldChunk;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** High-FPS, standalone Cave Analyzer with multi-hotspot ranking, camera-locked beacons, and bubbly HUD card. */
public final class CaveAnalyzerModule extends HudModule implements HudOverlay {
    private static final double NEAR = 0.15;

    // Scanning & bounds
    private final ModeSetting preset = add(new ModeSetting("Scan speed", "Balanced", "Fast", "Balanced", "Deep"));
    private final NumberSetting radius = add(new NumberSetting("Range (chunks)", 5, 2, 10, 1));
    private final NumberSetting minAirRatio = add(new NumberSetting("Min open %", 30, 10, 75, 5));
    private final NumberSetting minY = add(new NumberSetting("Min Y", -58, -64, 32, 2));
    private final NumberSetting maxY = add(new NumberSetting("Max Y", 48, -16, 120, 4));
    private final NumberSetting maxMarkers = add(new NumberSetting("Max hotspots", 6, 1, 12, 1));

    // Feature toggles
    private final BoolSetting trackOres = add(new BoolSetting("Track ores", true));
    private final BoolSetting trackStructures = add(new BoolSetting("Track structures", true));
    private final BoolSetting trackBiomes = add(new BoolSetting("Track geodes/biomes", true));
    private final BoolSetting trackLava = add(new BoolSetting("Track lava", true));

    // Visuals
    private final BoolSetting showHud = add(new BoolSetting("Show in HUD", true));
    private final BoolSetting showMarkers = add(new BoolSetting("3D markers", true));
    private final BoolSetting showBeacon = add(new BoolSetting("Best beacon pillar", true));
    private final BoolSetting showTracer = add(new BoolSetting("Tracer to best", false));
    private final NumberSetting markerSize = add(new NumberSetting("Marker size", 6, 3, 10, 1));

    private record CaveSpot(
            int cx, int cz,
            double wx, double wy, double wz,
            int score, int openPct,
            String type, int color,
            int diamonds, int gold, int emeralds, int spawners, int trials, int lava,
            String detail
    ) {}

    // Rolling scan state (client thread only)
    private int tickCounter = 0;
    private int scanCursor = 0;
    private int lastRadius = -1;
    private World lastWorld = null;
    private long passAir = 0;
    private long passTotal = 0;
    private int passDiamonds = 0;
    private int passGold = 0;
    private int passEmeralds = 0;
    private int passSpawners = 0;
    private int passTrials = 0;
    private int passLava = 0;
    private final List<CaveSpot> passCandidates = new ArrayList<>(64);
    private final BlockPos.Mutable mutablePos = new BlockPos.Mutable();

    // Immutable published snapshots for HUD & overlay rendering
    private volatile CaveSpot[] hotspots = new CaveSpot[0];
    private volatile int openPercent = 0;
    private volatile float scanProgress = 0.0f;
    private volatile int totalDiamonds = 0;
    private volatile int totalGold = 0;
    private volatile int totalEmeralds = 0;
    private volatile int totalSpawners = 0;
    private volatile int totalLava = 0;
    private volatile int cachedHudW = 176;
    private volatile int cachedHudH = 92;
    private volatile boolean gateOk = false;

    public CaveAnalyzerModule() {
        super("Cave Analyzer",
              "Ranks nearby caves, classifies structures/biomes/ores, and draws sleek camera-locked markers.",
              Category.BASE_FINDING, false, "Top Left", 8, 96);
    }

    private int chunksPerCycle() {
        if (preset.is("Fast")) return 2;
        if (preset.is("Deep")) return 5;
        return 3;
    }

    private int tickInterval() {
        if (preset.is("Fast")) return 6;
        if (preset.is("Deep")) return 3;
        return 4;
    }

    private void resetPass() {
        scanCursor = 0;
        passAir = 0;
        passTotal = 0;
        passDiamonds = 0;
        passGold = 0;
        passEmeralds = 0;
        passSpawners = 0;
        passTrials = 0;
        passLava = 0;
        passCandidates.clear();
    }

    @Override
    protected void onDisable() {
        resetPass();
        hotspots = new CaveSpot[0];
        scanProgress = 0f;
    }

    @Override
    public void onTick(MinecraftClient mc) {
        gateOk = Gate.ok(mc);
        if (!gateOk || mc.player == null || mc.world == null) {
            hotspots = new CaveSpot[0];
            resetPass();
            lastWorld = null;
            return;
        }

        if (mc.world != lastWorld) {
            lastWorld = mc.world;
            hotspots = new CaveSpot[0];
            resetPass();
        }

        int r = radius.intValue();
        if (r != lastRadius) {
            lastRadius = r;
            resetPass();
        }

        tickCounter++;
        if (tickCounter < tickInterval()) return;
        tickCounter = 0;

        ChunkPos pc = mc.player.getChunkPos();
        int side = r * 2 + 1;
        int total = side * side;
        int yLo = minY.intValue();
        int yHi = Math.max(yLo + 8, maxY.intValue());
        int batch = chunksPerCycle();

        for (int s = 0; s < batch; s++) {
            int idx = scanCursor % total;
            scanCursor++;

            int dx = (idx % side) - r;
            int dz = (idx / side) - r;
            int cx = pc.x + dx;
            int cz = pc.z + dz;

            if (mc.world.isChunkLoaded(cx, cz)) {
                analyzeChunk(mc.world.getChunk(cx, cz), yLo, yHi);
            }

            scanProgress = Math.min(1.0f, scanCursor / (float) total);

            if (scanCursor >= total) {
                finalizeSweep(mc);
                resetPass();
                break;
            }
        }
    }

    private void analyzeChunk(WorldChunk chunk, int yLo, int yHi) {
        int startX = chunk.getPos().getStartX();
        int startZ = chunk.getPos().getStartZ();

        int air = 0, total = 0, score = 0;
        int cDiamonds = 0, cGold = 0, cEmeralds = 0;
        int cSpawners = 0, cTrials = 0, cChests = 0, cSculk = 0;
        int cLava = 0, cMineshaft = 0, cAmethyst = 0, cLush = 0, cDripstone = 0;

        long airYSum = 0;
        long featYSum = 0;
        int featCount = 0;

        boolean doOres = trackOres.get();
        boolean doStructs = trackStructures.get();
        boolean doBiomes = trackBiomes.get();
        boolean doLava = trackLava.get();

        // Pass 1: exact BlockEntity scan (instant, catches 100% of spawners, trial spawners, chests, sculk)
        if (doStructs) {
            for (BlockEntity be : chunk.getBlockEntities().values()) {
                BlockPos bp = be.getPos();
                int by = bp.getY();
                if (by < yLo || by > yHi) continue;

                Block b = chunk.getBlockState(bp).getBlock();
                if (b == Blocks.SPAWNER) {
                    cSpawners++;
                    passSpawners++;
                    score += 80;
                    featYSum += by;
                    featCount++;
                } else if (b == Blocks.TRIAL_SPAWNER) {
                    cTrials++;
                    passTrials++;
                    passSpawners++;
                    score += 95;
                    featYSum += by;
                    featCount++;
                } else if (b == Blocks.SCULK_SHRIEKER || b == Blocks.SCULK_CATALYST) {
                    cSculk++;
                    score += 55;
                    featYSum += by;
                    featCount++;
                } else if (b == Blocks.CHEST) {
                    cChests++;
                    score += 18;
                    featYSum += by;
                    featCount++;
                }
            }
        }

        // Pass 2: fast stride-2 block sampling for cavern volume, ores, lava, and cave biome signatures
        for (int x = 0; x < 16; x += 2) {
            for (int z = 0; z < 16; z += 2) {
                for (int y = yLo; y <= yHi; y += 2) {
                    mutablePos.set(startX + x, y, startZ + z);
                    Block b = chunk.getBlockState(mutablePos).getBlock();
                    total++;

                    if (b == Blocks.AIR || b == Blocks.CAVE_AIR) {
                        air++;
                        airYSum += y;
                        score += 1;
                    } else if (doLava && b == Blocks.LAVA) {
                        cLava++;
                        passLava++;
                        score += 2;
                    } else if (doOres) {
                        if (b == Blocks.DIAMOND_ORE || b == Blocks.DEEPSLATE_DIAMOND_ORE) {
                            cDiamonds++;
                            passDiamonds++;
                            score += 24;
                            featYSum += y;
                            featCount++;
                        } else if (b == Blocks.ANCIENT_DEBRIS) {
                            cGold++;
                            passGold++;
                            score += 38;
                            featYSum += y;
                            featCount++;
                        } else if (b == Blocks.EMERALD_ORE || b == Blocks.DEEPSLATE_EMERALD_ORE) {
                            cEmeralds++;
                            passEmeralds++;
                            score += 16;
                        } else if (b == Blocks.GOLD_ORE || b == Blocks.DEEPSLATE_GOLD_ORE) {
                            cGold++;
                            passGold++;
                            score += 6;
                        }
                    }

                    if (doStructs && (b == Blocks.RAIL || b == Blocks.COBWEB)) {
                        cMineshaft++;
                        score += 10;
                    } else if (doBiomes) {
                        if (b == Blocks.BUDDING_AMETHYST || b == Blocks.AMETHYST_CLUSTER) {
                            cAmethyst++;
                            score += 14;
                            featYSum += y;
                            featCount++;
                        } else if (b == Blocks.MOSS_BLOCK) {
                            cLush++;
                            score += 2;
                        } else if (b == Blocks.POINTED_DRIPSTONE) {
                            cDripstone++;
                            score += 2;
                        }
                    }
                }
            }
        }

        passAir += air;
        passTotal += total;

        int airPct = total > 0 ? (int) Math.round((air * 100.0) / total) : 0;
        boolean qualifies = airPct >= minAirRatio.intValue()
                || cSpawners > 0
                || cTrials > 0
                || cSculk > 0
                || cAmethyst >= 2
                || (cMineshaft >= 2 && airPct >= 10)
                || cDiamonds >= 2;

        if (!qualifies || score <= 0) return;

        String type;
        int color;
        if (cSculk > 0) {
            type = "ANCIENT CITY";
            color = 0xFF00B4D8;
        } else if (cTrials > 0) {
            type = "TRIAL";
            color = 0xFFFF9F1C;
        } else if (cSpawners > 0) {
            type = "SPAWNER";
            color = 0xFFFF595E;
        } else if (cAmethyst >= 2) {
            type = "GEODE";
            color = 0xFFC77DFF;
        } else if (cMineshaft >= 2) {
            type = "MINESHAFT";
            color = 0xFFE9C46A;
        } else if (cDiamonds >= 2) {
            type = "DIAMONDS";
            color = 0xFF4DEEEA;
        } else if (cLush >= 4) {
            type = "LUSH";
            color = 0xFF8AC926;
        } else if (cDripstone >= 5) {
            type = "DRIPSTONE";
            color = 0xFFD4A373;
        } else if (cLava >= 12) {
            type = "LAVA LAKE";
            color = 0xFFFF7B54;
        } else {
            type = "CAVERN";
            color = 0xFF28DCBE;
        }

        int targetY;
        if (featCount > 0) {
            targetY = (int) Math.round(featYSum / (double) featCount);
        } else if (air > 0) {
            targetY = (int) Math.round(airYSum / (double) air);
        } else {
            targetY = (yLo + yHi) / 2;
        }

        StringBuilder det = new StringBuilder();
        if (cTrials > 0) det.append(cTrials).append(" trial");
        if (cSpawners > 0) appendSep(det, cSpawners + " spw");
        if (cChests > 0) appendSep(det, cChests + " chest");
        if (cDiamonds > 0) appendSep(det, cDiamonds + " dia");
        if (cGold > 0) appendSep(det, cGold + " gld");
        if (cEmeralds > 0) appendSep(det, cEmeralds + " em");
        if (det.isEmpty()) det.append(airPct).append("% open");

        passCandidates.add(new CaveSpot(
                chunk.getPos().x, chunk.getPos().z,
                startX + 8.0, targetY + 0.5, startZ + 8.0,
                score, airPct, type, color,
                cDiamonds, cGold, cEmeralds, cSpawners, cTrials, cLava,
                det.toString()
        ));
    }

    private static void appendSep(StringBuilder sb, String part) {
        if (!sb.isEmpty()) sb.append(" \u00B7 ");
        sb.append(part);
    }

    private void finalizeSweep(MinecraftClient mc) {
        passCandidates.sort(Comparator.comparingInt(CaveSpot::score).reversed());

        int cap = Math.max(1, maxMarkers.intValue());
        List<CaveSpot> picked = new ArrayList<>(cap);
        for (CaveSpot c : passCandidates) {
            boolean tooClose = false;
            for (CaveSpot existing : picked) {
                int dcx = c.cx - existing.cx;
                int dcz = c.cz - existing.cz;
                if (dcx * dcx + dcz * dcz < 4) {
                    tooClose = true;
                    break;
                }
            }
            if (!tooClose) {
                picked.add(c);
                if (picked.size() >= cap) break;
            }
        }

        openPercent = passTotal > 0 ? (int) Math.round((passAir * 100.0) / passTotal) : 0;
        totalDiamonds = passDiamonds;
        totalGold = passGold;
        totalEmeralds = passEmeralds;
        totalSpawners = passSpawners;
        totalLava = passLava;

        int hudRows = Math.min(4, picked.size());
        int w = Math.max(172, Gfx.width("CAVE ANALYZER") + Gfx.width("100% OPEN") + 42);
        if (mc.player != null) {
            double px = mc.player.getX(), pz = mc.player.getZ();
            for (int i = 0; i < hudRows; i++) {
                CaveSpot cs = picked.get(i);
                String left = cs.type;
                String right = BaseFinder.compass(cs.wx - px, cs.wz - pz) + " "
                        + BaseFinder.fmtDist(Math.hypot(cs.wx - px, cs.wz - pz))
                        + "  Y" + (int) Math.floor(cs.wy);
                w = Math.max(w, 22 + Gfx.width(left) + 14 + Gfx.width(right) + 12);
            }
        }

        cachedHudW = w;
        cachedHudH = 26 + Math.max(1, hudRows) * 12 + 34 + 12;
        hotspots = picked.toArray(new CaveSpot[0]);
    }

    /** Exact same orthonormal camera projection as StorageFinderModule (no Matrix3x2fStack or Overlay3D dependency). */
    private static double[] projectPoint(double wx, double wy, double wz,
                                         double cx, double cy, double cz,
                                         double fx, double fy, double fz,
                                         double rx, double rz,
                                         double ux, double uy, double uz,
                                         double invTanHalfAspect, double invTanHalf,
                                         int w, int h) {
        double dx = wx - cx, dy = wy - cy, dz = wz - cz;
        double pz = dx * fx + dy * fy + dz * fz;
        double px = dx * rx + dz * rz;
        double py = dx * ux + dy * uy + dz * uz;
        if (pz <= NEAR) {
            return new double[]{ px, py, pz };
        }
        double ndcX = (px / pz) * invTanHalfAspect;
        double ndcY = -(py / pz) * invTanHalf;
        return new double[]{ (ndcX * 0.5 + 0.5) * w, (ndcY * 0.5 + 0.5) * h, pz };
    }

    private static void drawSharpBracket(DrawContext ctx, int sx, int sy, int r, int col, float alpha, boolean focused) {
        int len = Math.max(2, (r >> 1) + 1);
        int x1 = sx - r, y1 = sy - r, x2 = sx + r, y2 = sy + r;
        int stroke = Theme.alpha(focused ? 0xFFFFFFFF : col, alpha);
        int shadow = Theme.alpha(0xFF000000, 0.55f * alpha);

        if (focused) {
            Gfx.rect(ctx, x1, y1, r * 2, r * 2, Theme.alpha(col, 0.16f * alpha));
            Gfx.border(ctx, x1 - 1, y1 - 1, r * 2 + 2, r * 2 + 2, Theme.alpha(col, 0.90f * alpha));
        }

        // Top-Left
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

        Gfx.rect(ctx, sx, sy, 1, 1, Theme.alpha(0xFFFFFFFF, (focused ? 1.0f : 0.78f) * alpha));
    }

    private static void drawPillTag(DrawContext ctx, int sx, int sy, int r, String top, String sub, int col, float alpha, boolean focused) {
        int topW = Gfx.width(top);
        int subW = sub != null ? Gfx.width(sub) : 0;
        int pw = Math.max(topW, subW) + 8;
        int ph = sub != null ? 20 : 11;
        int px = sx - pw / 2;
        int py = sy - r - ph - 3;

        if (focused) {
            Gfx.roundRect(ctx, px - 1, py - 1, pw + 2, ph + 2, 4, Theme.alpha(col, 0.42f * alpha));
        }
        Gfx.roundRect(ctx, px, py, pw, ph, 3, Theme.alpha(0xFF0A0E17, 0.82f * alpha));
        Gfx.rect(ctx, px + 2, py + ph - 1, pw - 4, 1, Theme.alpha(col, 0.72f * alpha));
        Gfx.text(ctx, top, px + (pw - topW) / 2, py + 2, Theme.alpha(focused ? 0xFFFFFFFF : col, alpha));
        if (sub != null) {
            Gfx.text(ctx, sub, px + (pw - subW) / 2, py + 11, Theme.alpha(0xFFD5E1EE, 0.85f * alpha));
        }
    }

    @Override
    public void renderOverlay(DrawContext ctx, MinecraftClient mc, float tickDelta) {
        if (!gateOk || mc.player == null) return;
        CaveSpot[] arr = hotspots;
        if (arr.length == 0 || (!showMarkers.get() && !showBeacon.get() && !showTracer.get())) return;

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
        double invTanHalf = 1.0 / tanHalf;
        double invTanHalfAspect = 1.0 / (tanHalf * (w / (double) h));

        int edgePad = 16;
        int baseMs = markerSize.intValue();
        double maxView = radius.get() * 18.0 + 24.0;
        double playerY = mc.player.getY();

        // Fading vertical beacon pillar on the #1 best hotspot
        if (showBeacon.get()) {
            CaveSpot best = arr[0];
            int steps = 8;
            double pillarH = 26.0;
            for (int i = 0; i < steps; i++) {
                double y0 = best.wy + (pillarH / steps) * i;
                double y1 = best.wy + (pillarH / steps) * (i + 1);
                double[] p0 = projectPoint(best.wx, y0, best.wz, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanHalfAspect, invTanHalf, w, h);
                double[] p1 = projectPoint(best.wx, y1, best.wz, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanHalfAspect, invTanHalf, w, h);
                if (p0[2] <= NEAR || p1[2] <= NEAR) continue;
                float t = 1.0f - (i / (float) steps);
                float a = 0.78f * t * t;
                if (a > 0.03f) {
                    Gfx.smoothLine(ctx, p0[0], p0[1], p1[0], p1[1], Theme.alpha(best.color, a * 0.25f), 3.2f);
                    Gfx.smoothLine(ctx, p0[0], p0[1], p1[0], p1[1], Theme.alpha(best.color, a), 1.4f);
                }
            }
        }

        int focusedIdx = -1;
        int focusedSx = 0, focusedSy = 0, focusedR = baseMs;
        double focusedDistSq = 3025.0; // within ~55px of crosshair

        for (int i = 0; i < arr.length; i++) {
            CaveSpot cs = arr[i];
            double[] proj = projectPoint(cs.wx, cs.wy, cs.wz, cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, invTanHalfAspect, invTanHalf, w, h);
            double dist = Math.sqrt((cs.wx - cx) * (cs.wx - cx) + (cs.wy - cy) * (cs.wy - cy) + (cs.wz - cz) * (cs.wz - cz));
            float fade = (float) Math.max(0.35, Math.min(1.0, 1.0 - (dist / (maxView * 1.2))));

            boolean behind = proj[2] <= NEAR;
            int sx, sy;
            if (behind) {
                if (!showTracer.get() || i != 0) continue;
                double len = Math.hypot(proj[0], proj[1]);
                double ndcX = len < 1e-4 ? 0.0 : (proj[0] / len) * 2.0;
                double ndcY = len < 1e-4 ? -1.0 : -(proj[1] / len) * 2.0;
                sx = (int) Math.round((ndcX * 0.5 + 0.5) * w);
                sy = (int) Math.round((ndcY * 0.5 + 0.5) * h);
            } else {
                sx = (int) Math.round(proj[0]);
                sy = (int) Math.round(proj[1]);
            }

            boolean offscreen = behind || sx < edgePad || sx > w - edgePad || sy < edgePad || sy > h - edgePad;
            if (offscreen) {
                if (showTracer.get() && i == 0) {
                    double dirX = sx - halfW, dirY = sy - halfH;
                    double scaleX = dirX == 0 ? 1e9 : (halfW - edgePad) / Math.abs(dirX);
                    double scaleY = dirY == 0 ? 1e9 : (halfH - edgePad) / Math.abs(dirY);
                    double scale = Math.min(scaleX, scaleY);
                    int ex = (int) Math.round(halfW + dirX * scale);
                    int ey = (int) Math.round(halfH + dirY * scale);
                    Gfx.smoothLine(ctx, halfW, halfH, ex, ey, Theme.alpha(cs.color, 0.45f), 1.0f);
                    Gfx.rect(ctx, ex - 2, ey - 2, 4, 4, Theme.alpha(0xFF000000, 0.65f));
                    Gfx.rect(ctx, ex - 1, ey - 1, 2, 2, Theme.alpha(cs.color, 0.95f));
                }
                continue;
            }

            double screenDistSq = (sx - halfW) * (sx - halfW) + (sy - halfH) * (sy - halfH);
            if (showTracer.get() && i == 0) {
                float centerFade = (float) Math.max(0.22, Math.min(1.0, screenDistSq / 4200.0));
                Gfx.smoothLine(ctx, halfW, halfH, sx, sy, Theme.alpha(cs.color, 0.52f * centerFade), 1.0f);
            }

            if (!showMarkers.get()) continue;

            double distFactor = Math.max(0.65, Math.min(1.25, 1.25 - (dist / (maxView * 0.95))));
            int r = Math.max(3, (int) Math.round(baseMs * distFactor));

            if (screenDistSq < focusedDistSq) {
                focusedDistSq = screenDistSq;
                focusedIdx = i;
                focusedSx = sx;
                focusedSy = sy;
                focusedR = r + 1;
            }

            drawSharpBracket(ctx, sx, sy, r, cs.color, fade, false);
            int yDiff = (int) Math.round(cs.wy - playerY);
            String yTag = "Y" + (int) Math.floor(cs.wy) + (yDiff > 2 ? " +" + yDiff : (yDiff < -2 ? " " + yDiff : " ="));
            drawPillTag(ctx, sx, sy, r, cs.type + " \u00B7 " + Math.round(dist) + "m", i == 0 ? yTag : null, cs.color, fade, false);
        }

        // Draw crosshair-focused hotspot on top with full detail readout
        if (focusedIdx >= 0) {
            CaveSpot cs = arr[focusedIdx];
            int yDiff = (int) Math.round(cs.wy - playerY);
            String yDelta = yDiff > 2 ? "+" + yDiff : (yDiff < -2 ? String.valueOf(yDiff) : "LVL");
            String top = cs.type + " \u00B7 Y" + (int) Math.floor(cs.wy) + " (" + yDelta + ")";
            drawSharpBracket(ctx, focusedSx, focusedSy, focusedR, cs.color, 1.0f, true);
            drawPillTag(ctx, focusedSx, focusedSy, focusedR, top, cs.detail, cs.color, 1.0f, true);
        }
    }

    @Override
    protected int hudWidth(MinecraftClient mc) {
        if (!showHud.get()) return 0;
        return !gateOk ? Gfx.width(Gate.MESSAGE) + 20 : cachedHudW;
    }

    @Override
    protected int hudHeight(MinecraftClient mc) {
        if (!showHud.get()) return 0;
        return !gateOk ? 36 : cachedHudH;
    }

    @Override
    protected void drawHud(DrawContext ctx, MinecraftClient mc, int x, int y) {
        int w = hudWidth(mc);
        int h = hudHeight(mc);
        if (w <= 0 || h <= 0) return;

        CaveSpot[] arr = hotspots;
        int accentCol = arr.length > 0 ? arr[0].color : Theme.ELECTRIC;

        Gfx.bubbleCard(ctx, x, y, w, h, 10, Theme.alpha(Theme.BG_SECOND, 0.88f), Theme.ELECTRIC);
        Gfx.text(ctx, "CAVE ANALYZER", x + 10, y + 7, Theme.ELECTRIC);

        if (!gateOk) {
            Gfx.rect(ctx, x + 10, y + 18, w - 20, 1, Theme.alpha(Theme.BORDER, 0.45f));
            Gfx.text(ctx, Gate.MESSAGE, x + 10, y + 23, Theme.alpha(0xFFB8C7D9, 0.85f));
            return;
        }

        // Open-air % pill badge on header right
        String openBadge = openPercent + "% OPEN";
        int bw = Gfx.width(openBadge) + 8;
        Gfx.roundRect(ctx, x + w - bw - 10, y + 6, bw, 9, 4, Theme.alpha(accentCol, 0.18f));
        Gfx.text(ctx, openBadge, x + w - bw - 6, y + 7, Theme.WHITE);

        Gfx.rect(ctx, x + 10, y + 18, w - 20, 1, Theme.alpha(Theme.BORDER, 0.45f));

        int ly = y + 23;
        if (arr.length == 0) {
            Gfx.text(ctx, "Scanning caverns...", x + 10, ly, Theme.alpha(0xFFB8C7D9, 0.70f));
            ly += 12;
        } else {
            double px = mc.player != null ? mc.player.getX() : 0;
            double pz = mc.player != null ? mc.player.getZ() : 0;
            int shown = Math.min(4, arr.length);
            for (int i = 0; i < shown; i++) {
                CaveSpot cs = arr[i];
                String dir = BaseFinder.compass(cs.wx - px, cs.wz - pz) + " "
                        + BaseFinder.fmtDist(Math.hypot(cs.wx - px, cs.wz - pz))
                        + "  Y" + (int) Math.floor(cs.wy);
                Gfx.roundRect(ctx, x + 10, ly + 2, 4, 5, 2, cs.color);
                Gfx.text(ctx, cs.type, x + 18, ly, i == 0 ? Theme.WHITE : Theme.alpha(0xFFE6EDF5, 0.88f));
                Gfx.textRight(ctx, dir, x + w - 10, ly, i == 0 ? cs.color : Theme.alpha(0xFFB8C7D9, 0.78f));
                ly += 12;
            }
        }

        // Compact ore & hazard tally strip
        Gfx.rect(ctx, x + 10, ly + 2, w - 20, 1, Theme.alpha(Theme.BORDER, 0.45f));
        ly += 7;

        Gfx.text(ctx, "Dia / Gld / Em", x + 10, ly, Theme.alpha(0xFFB8C7D9, 0.75f));
        Gfx.textRight(ctx, totalDiamonds + " / " + totalGold + " / " + totalEmeralds, x + w - 10, ly, 0xFF4DEEEA);
        ly += 12;

        Gfx.text(ctx, "Spawners / Lava", x + 10, ly, Theme.alpha(0xFFB8C7D9, 0.75f));
        Gfx.textRight(ctx, totalSpawners + " / " + totalLava, x + w - 10, ly, 0xFFFF7B54);

        // Smooth scan progress bar along the bottom
        int barX = x + 10;
        int barY = y + h - 7;
        int barW = w - 20;
        Gfx.roundRect(ctx, barX, barY, barW, 2, 1, Theme.alpha(0xFFFFFFFF, 0.12f));
        int fillW = Math.max(2, Math.round(barW * scanProgress));
        Gfx.roundRect(ctx, barX, barY, fillW, 2, 1, accentCol);
    }
}
