package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import com.jernclient.render.Gate;
import com.jernclient.render.HudOverlay;
import com.jernclient.render.Overlay3D;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.ColorSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.chunk.WorldChunk;

import java.util.HashMap;
import java.util.Map;

/** Sleek Sus Chunk Finder with true 3D perspective rings, smooth side-fading pillars, and pill badges. */
public class SusChunkFinderModule extends Module implements HudOverlay {
    public final NumberSetting minScore = add(new NumberSetting("Min Score", 15, 5, 100, 1));
    public final NumberSetting maxRange = add(new NumberSetting("Range (chunks)", 8, 2, 16, 1));
    private final ColorSetting color = add(new ColorSetting("Color", 0xFFFFCC33));
    private final NumberSetting cornerRadius = add(new NumberSetting("Corner Radius", 2.0, 0.0, 4.0, 0.5));
    private final NumberSetting fadeDepth = add(new NumberSetting("Side Fade Depth", 36, 12, 96, 4));
    private final BoolSetting toBedrock = add(new BoolSetting("To Bedrock", true));
    private final BoolSetting showLabels = add(new BoolSetting("Labels", true));
    private final BoolSetting showTracers = add(new BoolSetting("Tracers", false));

    private final Map<ChunkPos, Integer> susChunks = new HashMap<>();
    private int tickCounter = 0;
    private int scanCursor = 0;

    public SusChunkFinderModule() {
        super("Sus Chunk Finder", "Highlights chunks that may contain hidden bases with smooth fading 3D borders.", Category.BASE_FINDING, false);
    }

    @Override
    public void onTick(MinecraftClient mc) {
        if (!Gate.ok(mc) || mc.player == null || mc.world == null) {
            susChunks.clear();
            return;
        }

        // Scan up to 4 chunks every 10 ticks (0.5s) cycling through the whole range
        tickCounter++;
        if (tickCounter < 10) return;
        tickCounter = 0;

        ChunkPos playerChunk = mc.player.getChunkPos();
        int range = maxRange.get().intValue();
        int threshold = minScore.get().intValue();

        susChunks.entrySet().removeIf(entry ->
                Math.abs(entry.getKey().x - playerChunk.x) > range ||
                Math.abs(entry.getKey().z - playerChunk.z) > range
        );

        int side = range * 2 + 1;
        int total = side * side;
        int scanned = 0;
        int attempts = 0;

        while (scanned < 4 && attempts < total) {
            int idx = scanCursor % total;
            scanCursor = (scanCursor + 1) % total;
            attempts++;

            int dx = (idx % side) - range;
            int dz = (idx / side) - range;
            ChunkPos cp = new ChunkPos(playerChunk.x + dx, playerChunk.z + dz);
            if (!mc.world.isChunkLoaded(cp.x, cp.z)) continue;

            WorldChunk chunk = mc.world.getChunk(cp.x, cp.z);
            int score = scoreChunk(chunk);
            if (score >= threshold) {
                susChunks.put(cp, score);
            } else {
                susChunks.remove(cp);
            }
            scanned++;
        }
    }

    private int scoreChunk(WorldChunk chunk) {
        int score = 0;
        BlockPos.Mutable pos = new BlockPos.Mutable();
        int startX = chunk.getPos().getStartX();
        int startZ = chunk.getPos().getStartZ();

        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                for (int y = -64; y < 120; y++) {
                    pos.set(startX + x, y, startZ + z);
                    Block b = chunk.getBlockState(pos).getBlock();

                    if (b == Blocks.CHEST || b == Blocks.TRAPPED_CHEST || b == Blocks.BARREL) score += 2;
                    else if (b == Blocks.ENDER_CHEST || b == Blocks.SHULKER_BOX || b == Blocks.HOPPER) score += 5;
                    else if (b == Blocks.FURNACE || b == Blocks.BLAST_FURNACE || b == Blocks.SMOKER) score += 2;
                    else if (b == Blocks.CRAFTING_TABLE || b == Blocks.ANVIL || b == Blocks.ENCHANTING_TABLE) score += 3;
                    else if (b == Blocks.TORCH || b == Blocks.WALL_TORCH || b == Blocks.LANTERN) score += 1;
                    else if (b == Blocks.NETHER_PORTAL || b == Blocks.BEACON) score += 15;
                }
            }
        }
        return score;
    }

    /** Draws a true 3D rounded ring without the broken 2D bounding-box square. */
    private void drawRoundedRing(Overlay3D o, double x0, double z0, double x1, double z1,
                                 double y, double r, int lineCol, int glowCol) {
        int segs = 12;

        drawEdgePair(o, x0 + r, y, z0, x1 - r, y, z0, glowCol, lineCol);
        drawEdgePair(o, x1, y, z0 + r, x1, y, z1 - r, glowCol, lineCol);
        drawEdgePair(o, x1 - r, y, z1, x0 + r, y, z1, glowCol, lineCol);
        drawEdgePair(o, x0, y, z1 - r, x0, y, z0 + r, glowCol, lineCol);

        drawArc(o, x0 + r, z0 + r, y, r, Math.PI, Math.PI * 1.5, segs, glowCol, lineCol);
        drawArc(o, x1 - r, z0 + r, y, r, Math.PI * 1.5, Math.PI * 2.0, segs, glowCol, lineCol);
        drawArc(o, x1 - r, z1 - r, y, r, 0.0, Math.PI * 0.5, segs, glowCol, lineCol);
        drawArc(o, x0 + r, z1 - r, y, r, Math.PI * 0.5, Math.PI, segs, glowCol, lineCol);
    }

    private void drawEdgePair(Overlay3D o, double x0, double y0, double z0, double x1, double y1, double z1,
                              int glowCol, int lineCol) {
        o.line3(x0, y0, z0, x1, y1, z1, glowCol, 4);
        o.line3(x0, y0, z0, x1, y1, z1, lineCol, 2);
    }

    private void drawArc(Overlay3D o, double cx, double cz, double y, double r,
                         double startAng, double endAng, int segs, int glowCol, int lineCol) {
        if (r <= 0.01) return;
        double prevX = cx + Math.cos(startAng) * r;
        double prevZ = cz + Math.sin(startAng) * r;
        for (int i = 1; i <= segs; i++) {
            double ang = startAng + (endAng - startAng) * (i / (double) segs);
            double nx = cx + Math.cos(ang) * r;
            double nz = cz + Math.sin(ang) * r;
            drawEdgePair(o, prevX, y, prevZ, nx, y, nz, glowCol, lineCol);
            prevX = nx;
            prevZ = nz;
        }
    }

    /** Draws a vertical pillar that smoothly fades out in alpha from topY down to endY. */
    private void drawFadingPillar(Overlay3D o, double x, double z, double topY, double endY, int baseCol, float maxAlpha) {
        int steps = 12;
        double dy = (endY - topY) / steps;
        for (int i = 0; i < steps; i++) {
            double yA = topY + dy * i;
            double yB = topY + dy * (i + 1);
            // Smooth quadratic falloff so it melts cleanly into the terrain/bottom
            float t = 1.0f - (i / (float) steps);
            float a = maxAlpha * t * t;
            if (a <= 0.02f) continue;

            o.line3(x, yA, z, x, yB, z, Theme.alpha(baseCol, a * 0.25f), 4);
            o.line3(x, yA, z, x, yB, z, Theme.alpha(baseCol, a), 2);
        }
    }

    /** Renders a clean rounded pill badge above the chunk rim. */
    private void drawPillLabel(Overlay3D o, DrawContext ctx, String text, double x, double y, double z, int accentCol) {
        double[] p = o.project(x, y, z);
        if (p[2] <= 0.15) return;

        int sx = (int) Math.round(p[0]);
        int sy = (int) Math.round(p[1]);
        int tw = Gfx.width(text);
        int padX = 5;
        int pillW = tw + padX * 2;
        int pillH = 12;
        int px = sx - pillW / 2;
        int py = sy - pillH / 2;

        if (px < -pillW || px > o.w + pillW || py < -pillH || py > o.h + pillH) return;

        // Soft glowing border + dark translucent pill
        Gfx.roundRect(ctx, px - 1, py - 1, pillW + 2, pillH + 2, 6, Theme.alpha(accentCol, 0.35f));
        Gfx.roundRect(ctx, px, py, pillW, pillH, 5, Theme.alpha(0xFF0A0E17, 0.80f));
        Gfx.text(ctx, text, px + padX, py + 2, Theme.alpha(accentCol, 1.0f));
    }

    @Override
    public void renderOverlay(DrawContext ctx, MinecraftClient mc, float tickDelta) {
        if (!Gate.ok(mc) || mc.player == null || susChunks.isEmpty()) return;

        Overlay3D o = Overlay3D.begin(ctx, mc, tickDelta);
        if (o == null) return;

        int rgb = color.rgb() & 0xFFFFFF;
        int baseCol = 0xFF000000 | rgb;
        int topLineCol = Theme.alpha(baseCol, 0.92f);
        int topGlowCol = Theme.alpha(baseCol, 0.20f);
        int botLineCol = Theme.alpha(baseCol, 0.22f);
        int botGlowCol = Theme.alpha(baseCol, 0.06f);
        double r = Math.min(cornerRadius.get(), 4.0);

        double topY = Math.floor(mc.player.getY());
        double depth = fadeDepth.get();
        double bedrockY = -64.0;
        double pillarEndY = toBedrock.get() ? Math.max(bedrockY, topY - depth) : topY - Math.min(depth, 16.0);

        for (Map.Entry<ChunkPos, Integer> entry : susChunks.entrySet()) {
            ChunkPos cp = entry.getKey();
            int score = entry.getValue();
            double x0 = cp.getStartX() + 0.1;
            double z0 = cp.getStartZ() + 0.1;
            double x1 = cp.getStartX() + 15.9;
            double z1 = cp.getStartZ() + 15.9;
            double cx = cp.getStartX() + 8.0;
            double cz = cp.getStartZ() + 8.0;

            // Main rounded 3D rim at player height (no broken flat 2D square)
            drawRoundedRing(o, x0, z0, x1, z1, topY, r, topLineCol, topGlowCol);

            // Smooth fading corner pillars descending from the rim
            double d = r * (1.0 - 0.7071);
            drawFadingPillar(o, x0 + d, z0 + d, topY, pillarEndY, baseCol, 0.85f);
            drawFadingPillar(o, x1 - d, z0 + d, topY, pillarEndY, baseCol, 0.85f);
            drawFadingPillar(o, x1 - d, z1 - d, topY, pillarEndY, baseCol, 0.85f);
            drawFadingPillar(o, x0 + d, z1 - d, topY, pillarEndY, baseCol, 0.85f);

            // Optional subtle bottom ring at bedrock
            if (toBedrock.get() && topY > bedrockY) {
                drawRoundedRing(o, x0, z0, x1, z1, bedrockY, r, botLineCol, botGlowCol);
            }

            if (showTracers.get()) {
                o.tracer("Center", cx, topY, cz, Theme.alpha(baseCol, 0.50f), 1);
            }
            if (showLabels.get()) {
                drawPillLabel(o, ctx, "SUS " + score, cx, topY + 1.4, cz, baseCol);
            }
        }
    }

    public Map<ChunkPos, Integer> getSusChunks() {
        return susChunks;
    }
}
