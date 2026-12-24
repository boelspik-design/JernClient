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

public class SusChunkFinderModule extends Module implements HudOverlay {
    public final NumberSetting minScore = add(new NumberSetting("Min Score", 15, 5, 100, 1));
    public final NumberSetting maxRange = add(new NumberSetting("Range (chunks)", 8, 2, 16, 1));
    private final ColorSetting color = add(new ColorSetting("Color", 0xFFFF3333));
    private final NumberSetting fillOpacity = add(new NumberSetting("Fill Opacity", 20, 0, 80, 5));
    private final NumberSetting cornerRadius = add(new NumberSetting("Corner Radius", 2.0, 0.0, 4.0, 0.5));
    private final BoolSetting toBedrock = add(new BoolSetting("To Bedrock", true));
    private final BoolSetting showLabels = add(new BoolSetting("Labels", true));
    private final BoolSetting showTracers = add(new BoolSetting("Tracers", false));

    private final Map<ChunkPos, Integer> susChunks = new HashMap<>();
    private int tickCounter = 0;
    private int scanCursor = 0;

    public SusChunkFinderModule() {
        super("Sus Chunk Finder", "Highlights chunks that may contain hidden bases", Category.BASE_FINDING, false);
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

    private void drawRoundedRing(Overlay3D o, DrawContext ctx, double x0, double z0, double x1, double z1,
                                 double y, double r, int lineCol, int glowCol, int fillCol) {
        int segs = 8;

        if ((fillCol >>> 24) > 0) {
            double[] p0 = o.project(x0, y, z0);
            double[] p1 = o.project(x1, y, z0);
            double[] p2 = o.project(x1, y, z1);
            double[] p3 = o.project(x0, y, z1);
            if (p0[2] > 0.08 && p1[2] > 0.08 && p2[2] > 0.08 && p3[2] > 0.08) {
                double minX = Math.min(Math.min(p0[0], p1[0]), Math.min(p2[0], p3[0]));
                double maxX = Math.max(Math.max(p0[0], p1[0]), Math.max(p2[0], p3[0]));
                double minY = Math.min(Math.min(p0[1], p1[1]), Math.min(p2[1], p3[1]));
                double maxY = Math.max(Math.max(p0[1], p1[1]), Math.max(p2[1], p3[1]));
                int fx = Math.max(0, (int) Math.floor(minX));
                int fy = Math.max(0, (int) Math.floor(minY));
                int fw = Math.min(o.w, (int) Math.ceil(maxX)) - fx;
                int fh = Math.min(o.h, (int) Math.ceil(maxY)) - fy;
                if (fw > 2 && fh > 2 && fw < o.w && fh < o.h) {
                    int pxRad = Math.max(2, Math.min(10, Math.min(fw, fh) / 6));
                    Gfx.roundRect(ctx, fx, fy, fw, fh, pxRad, fillCol);
                }
            }
        }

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

    @Override
    public void renderOverlay(DrawContext ctx, MinecraftClient mc, float tickDelta) {
        if (!Gate.ok(mc) || mc.player == null || susChunks.isEmpty()) return;

        Overlay3D o = Overlay3D.begin(ctx, mc, tickDelta);
        if (o == null) return;

        int rgb = color.rgb() & 0xFFFFFF;
        int lineCol = 0xFF000000 | rgb;
        int glowCol = Theme.alpha(lineCol, 0.22f);
        float fillAlpha = fillOpacity.get().floatValue() / 100.0f;
        int fillCol = Theme.alpha(lineCol, fillAlpha);
        double r = Math.min(cornerRadius.get(), 4.0);

        double topY = Math.floor(mc.player.getY());
        double bottomY = -64.0;
        boolean fullDepth = toBedrock.get() && topY > bottomY;

        for (Map.Entry<ChunkPos, Integer> entry : susChunks.entrySet()) {
            ChunkPos cp = entry.getKey();
            int score = entry.getValue();
            double x0 = cp.getStartX() + 0.1;
            double z0 = cp.getStartZ() + 0.1;
            double x1 = cp.getStartX() + 15.9;
            double z1 = cp.getStartZ() + 15.9;
            double cx = cp.getStartX() + 8.0;
            double cz = cp.getStartZ() + 8.0;

            // Top rounded ring at player height
            drawRoundedRing(o, ctx, x0, z0, x1, z1, topY, r, lineCol, glowCol, fillCol);

            if (fullDepth) {
                // Bottom rounded ring at bedrock (Y = -64)
                drawRoundedRing(o, ctx, x0, z0, x1, z1, bottomY, r, lineCol, glowCol, fillCol);

                // Vertical corner pillars connecting top ring down to bedrock
                double d = r * (1.0 - 0.7071); // sits smoothly on the rounded corner arc
                drawEdgePair(o, x0 + d, topY, z0 + d, x0 + d, bottomY, z0 + d, glowCol, lineCol);
                drawEdgePair(o, x1 - d, topY, z0 + d, x1 - d, bottomY, z0 + d, glowCol, lineCol);
                drawEdgePair(o, x1 - d, topY, z1 - d, x1 - d, bottomY, z1 - d, glowCol, lineCol);
                drawEdgePair(o, x0 + d, topY, z1 - d, x0 + d, bottomY, z1 - d, glowCol, lineCol);
            }

            if (showTracers.get()) {
                o.tracer("Center", cx, topY, cz, Theme.alpha(lineCol, 0.55f), 1);
            }
            if (showLabels.get()) {
                o.label("SUS " + score, cx, topY + 1.5, cz, lineCol, 1.0f);
            }
        }
    }

    public Map<ChunkPos, Integer> getSusChunks() {
        return susChunks;
    }
}
