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
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.BarrelBlockEntity;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.ChestBlockEntity;
import net.minecraft.block.entity.HopperBlockEntity;
import net.minecraft.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.Heightmap;
import net.minecraft.world.chunk.WorldChunk;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Standalone DonutSMP chunk-activity detector that marks flagged chunks with a
 * glowing vertical beam reaching from above the surface down to bedrock (y = -64).
 */
public final class PlayerBypassModule extends Module implements HudOverlay {
    public static volatile PlayerBypassModule instance;

    private static final double BEDROCK_Y = -64.0;
    private static final int BEAM_RGB = 0x00E5FF; // soft cyan glow
    private static final int CORE_RGB = 0xFFFFFF;

    private final NumberSetting rangeChunks = add(new NumberSetting("Range (chunks)", 8.0, 2.0, 16.0, 1.0));
    private final NumberSetting minScore = add(new NumberSetting("Min Score", 4.0, 1.0, 20.0, 1.0));
    private final NumberSetting beamWidth = add(new NumberSetting("Beam Width", 0.35, 0.1, 2.0, 0.05));
    private final NumberSetting beamOpacity = add(new NumberSetting("Beam Opacity", 0.75, 0.1, 1.0, 0.05));
    private final NumberSetting beamHeight = add(new NumberSetting("Beam Height", 32.0, 8.0, 128.0, 4.0));
    private final BoolSetting checkStorage = add(new BoolSetting("Check Storage", true));
    private final BoolSetting checkPlants = add(new BoolSetting("Check Grown Plants", true));
    private final BoolSetting checkUtilities = add(new BoolSetting("Check Utilities", true));
    private final BoolSetting showChunkOutline = add(new BoolSetting("Chunk Outline", true));

    // Stores flagged chunks and their detected surface Y level
    public static final Map<ChunkPos, Integer> FLAGGED_CHUNKS = new ConcurrentHashMap<>();

    private final float[] seg = new float[4];
    private int tickCounter = 0;

    public PlayerBypassModule() {
        super("Player Bypass", "Flags long-activity chunks with a beam from surface to bedrock.", Category.MISC, false);
        instance = this;
    }

    @Override
    protected void onEnable() {
        tickCounter = 20; // scan immediately on the next tick
    }

    @Override
    protected void onDisable() {
        FLAGGED_CHUNKS.clear();
        tickCounter = 0;
    }

    @Override
    public void onTick(MinecraftClient mc) {
        if (!enabled() || mc == null || mc.world == null || mc.player == null) {
            return;
        }

        // Scan every 20 ticks (1 second) to keep FPS smooth
        tickCounter++;
        if (tickCounter < 20) return;
        tickCounter = 0;

        int rad = rangeChunks.get().intValue();
        int threshold = minScore.get().intValue();
        ChunkPos playerChunk = mc.player.getChunkPos();

        FLAGGED_CHUNKS.keySet().removeIf(cp ->
                Math.abs(cp.x - playerChunk.x) > rad || Math.abs(cp.z - playerChunk.z) > rad
        );

        for (int dx = -rad; dx <= rad; dx++) {
            for (int dz = -rad; dz <= rad; dz++) {
                int cx = playerChunk.x + dx;
                int cz = playerChunk.z + dz;
                if (!mc.world.getChunkManager().isChunkLoaded(cx, cz)) continue;

                WorldChunk chunk = mc.world.getWorldChunk(new BlockPos(cx * 16, 0, cz * 16));
                int score = scoreChunk(chunk);
                ChunkPos cp = new ChunkPos(cx, cz);

                if (score >= threshold) {
                    int centerX = cx * 16 + 8;
                    int centerZ = cz * 16 + 8;
                    int surfaceY = mc.world.getTopY(Heightmap.Type.WORLD_SURFACE, centerX, centerZ);
                    FLAGGED_CHUNKS.put(cp, surfaceY);
                } else {
                    FLAGGED_CHUNKS.remove(cp);
                }
            }
        }
    }

    @Override
    public void renderOverlay(DrawContext ctx, MinecraftClient mc, float tickDelta) {
        if (!enabled() || FLAGGED_CHUNKS.isEmpty() || !WorldProjection.isValid()) return;
        if (mc == null || mc.world == null || mc.player == null) return;

        int sw = mc.getWindow().getScaledWidth();
        int sh = mc.getWindow().getScaledHeight();
        if (sw <= 0 || sh <= 0) return;

        Entity camEntity = mc.getCameraEntity() != null ? mc.getCameraEntity() : mc.player;
        float opacity = beamOpacity.get().floatValue();
        double widthSetting = beamWidth.get();
        double extraTop = beamHeight.get();
        boolean drawOutline = showChunkOutline.get();

        int baseColor = 0xFF000000 | (BEAM_RGB & 0x00FFFFFF);
        int coreColor = 0xFF000000 | (CORE_RGB & 0x00FFFFFF);

        for (Map.Entry<ChunkPos, Integer> entry : FLAGGED_CHUNKS.entrySet()) {
            ChunkPos cp = entry.getKey();
            double x0 = cp.getStartX();
            double z0 = cp.getStartZ();
            double x1 = x0 + 16.0;
            double z1 = z0 + 16.0;
            double cx = x0 + 8.0;
            double cz = z0 + 8.0;

            double surfaceY = entry.getValue();
            double topY = Math.max(surfaceY, 64.0) + extraTop;

            double dist = Math.max(4.0, Math.hypot(cx - camEntity.getX(), cz - camEntity.getZ()));
            float coreThick = (float) Math.max(1.5, Math.min(8.0, (widthSetting * 140.0) / dist));

            // 1. Vertical glowing beam from bedrock (y = -64) up past the surface
            if (WorldProjection.clipSegment(cx, BEDROCK_Y, cz, cx, topY, cz, sw, sh, seg)
                    && Math.hypot(seg[2] - seg[0], seg[3] - seg[1]) >= 0.35) {
                Gfx.smoothLine(ctx, seg[0], seg[1], seg[2], seg[3], Theme.alpha(baseColor, opacity * 0.16f), coreThick * 3.8f);
                Gfx.smoothLine(ctx, seg[0], seg[1], seg[2], seg[3], Theme.alpha(baseColor, opacity * 0.34f), coreThick * 2.1f);
                Gfx.smoothLine(ctx, seg[0], seg[1], seg[2], seg[3], Theme.alpha(baseColor, opacity * 0.90f), coreThick);
                Gfx.smoothLine(ctx, seg[0], seg[1], seg[2], seg[3], Theme.alpha(coreColor, opacity * 0.70f), Math.max(0.8f, coreThick * 0.4f));
            }

            // 2. Subtle chunk perimeter outline at surface level and bedrock
            if (drawOutline) {
                int rimFeather = Theme.alpha(baseColor, opacity * 0.28f);
                int rimCore = Theme.alpha(baseColor, opacity * 0.75f);
                drawChunkRect(ctx, sw, sh, x0, z0, x1, z1, surfaceY + 0.08, rimFeather, rimCore, 1.8f);
                drawChunkRect(ctx, sw, sh, x0, z0, x1, z1, BEDROCK_Y, rimFeather, rimCore, 1.6f);
            }
        }
    }

    private void drawChunkRect(DrawContext ctx, int sw, int sh,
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

    private int scoreChunk(WorldChunk chunk) {
        int score = 0;

        if (checkStorage.get()) {
            for (BlockEntity be : chunk.getBlockEntities().values()) {
                if (be instanceof ShulkerBoxBlockEntity) score += 4;
                else if (be instanceof ChestBlockEntity || be instanceof BarrelBlockEntity) score += 2;
                else if (be instanceof HopperBlockEntity) score += 2;
            }
        }

        if (checkPlants.get() || checkUtilities.get()) {
            int startX = chunk.getPos().getStartX();
            int startZ = chunk.getPos().getStartZ();
            BlockPos.Mutable pos = new BlockPos.Mutable();

            for (int x = 0; x < 16; x += 2) {
                for (int z = 0; z < 16; z += 2) {
                    int kelpCount = 0;
                    int caneCount = 0;

                    for (int y = -60; y <= 100; y += 2) {
                        pos.set(startX + x, y, startZ + z);
                        Block block = chunk.getBlockState(pos).getBlock();

                        if (checkPlants.get()) {
                            if (block == Blocks.KELP || block == Blocks.KELP_PLANT) kelpCount++;
                            else if (block == Blocks.SUGAR_CANE) caneCount++;
                        }

                        if (checkUtilities.get()) {
                            if (block == Blocks.CRAFTING_TABLE || block == Blocks.ENCHANTING_TABLE
                                    || block == Blocks.BEACON || block == Blocks.FURNACE
                                    || block == Blocks.BLAST_FURNACE || block == Blocks.SMOKER) {
                                score += 2;
                            }
                        }
                    }

                    if (kelpCount >= 3) score += 2;
                    if (caneCount >= 2) score += 2;
                }
            }
        }

        return score;
    }
}
