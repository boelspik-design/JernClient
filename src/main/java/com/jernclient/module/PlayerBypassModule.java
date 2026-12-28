package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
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
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.Heightmap;
import net.minecraft.world.chunk.WorldChunk;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Detects chunks showing signs of extended player activity (DonutSMP-focused)
 * and exposes flagged chunk positions + surface Y so your renderer can draw
 * a vertical beam from the surface down to bedrock (y = -64).
 */
public final class PlayerBypassModule extends Module {
    public static volatile PlayerBypassModule instance;

    private final NumberSetting rangeChunks = add(new NumberSetting("Range (chunks)", 8.0, 2.0, 16.0, 1.0));
    private final NumberSetting minScore = add(new NumberSetting("Min Score", 4.0, 1.0, 20.0, 1.0));
    private final NumberSetting beamWidth = add(new NumberSetting("Beam Width", 0.35, 0.1, 2.0, 0.05));
    private final NumberSetting beamOpacity = add(new NumberSetting("Beam Opacity", 0.65, 0.1, 1.0, 0.05));
    private final BoolSetting checkStorage = add(new BoolSetting("Check Storage", true));
    private final BoolSetting checkPlants = add(new BoolSetting("Check Grown Plants", true));
    private final BoolSetting checkUtilities = add(new BoolSetting("Check Utilities", true));

    // Stores flagged chunks and the detected surface Y height for the beam top
    public static final Map<ChunkPos, Integer> FLAGGED_CHUNKS = new ConcurrentHashMap<>();

    private volatile boolean enabled = false;
    private int tickCounter = 0;

    public PlayerBypassModule() {
        super("Player Bypass", "Flags long-activity chunks with a beam from surface to bedrock.", Category.MISC, false);
        instance = this;
    }

    @Override
    protected void onEnable() {
        enabled = true;
        tickCounter = 20; // scan right away on the next tick
    }

    @Override
    protected void onDisable() {
        enabled = false;
        FLAGGED_CHUNKS.clear();
        tickCounter = 0;
    }

    public boolean isActive() {
        return enabled;
    }

    /** Call once per client tick from your client tick handler. */
    public void onTick(MinecraftClient mc) {
        if (!enabled || mc == null || mc.world == null || mc.player == null) {
            return;
        }

        // Scan every 20 ticks (1 second) to keep FPS smooth
        tickCounter++;
        if (tickCounter < 20) return;
        tickCounter = 0;

        int rad = rangeChunks.get().intValue();
        int threshold = minScore.get().intValue();
        ChunkPos playerChunk = mc.player.getChunkPos();

        // Remove chunks outside scan range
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
                    // Ensure the beam starts above ground level so it's clearly visible from the surface
                    FLAGGED_CHUNKS.put(cp, Math.max(surfaceY + 24, 64));
                } else {
                    FLAGGED_CHUNKS.remove(cp);
                }
            }
        }
    }

    private int scoreChunk(WorldChunk chunk) {
        int score = 0;

        // 1. Storage & base block entities
        if (checkStorage.get()) {
            for (BlockEntity be : chunk.getBlockEntities().values()) {
                if (be instanceof ShulkerBoxBlockEntity) score += 4;
                else if (be instanceof ChestBlockEntity || be instanceof BarrelBlockEntity) score += 2;
                else if (be instanceof HopperBlockEntity) score += 2;
            }
        }

        // 2. Quick vertical sample for grown plants / utilities (keeps scanning fast)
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

                    if (kelpCount >= 4) score += 2;
                    if (caneCount >= 2) score += 2;
                }
            }
        }

        return score;
    }

    public float getBeamWidth() {
        return beamWidth.get().floatValue();
    }

    public float getBeamOpacity() {
        return beamOpacity.get().floatValue();
    }
}
