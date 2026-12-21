package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.render.Gate;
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

/**
 * SusChunkFinderModule
 * Scans loaded chunks around the player and scores them based on
 * indicators of player activity (storage, utilities, light sources).
 *
 * NOTE: Register this module in ModuleManager.java:
 *   register(new SusChunkFinderModule());
 */
public class SusChunkFinderModule extends Module {
    public final NumberSetting minScore = new NumberSetting("Min Score", 15, 5, 100, 1);
    public final NumberSetting maxRange = new NumberSetting("Range (chunks)", 8, 2, 16, 1);

    private final Map<ChunkPos, Integer> susChunks = new HashMap<>();
    private int tickCounter = 0;

    public SusChunkFinderModule() {
        super("Sus Chunk Finder", "Highlights chunks that may contain hidden bases", Category.BASE_FINDING);
        addSetting(minScore);
        addSetting(maxRange);
    }

    @Override
    public void onTick(MinecraftClient mc) {
        if (!Gate.ok(mc)) {
            susChunks.clear();
            return;
        }

        // Throttle scanning to reduce lag (runs once every 20 ticks / 1 second)
        tickCounter++;
        if (tickCounter < 20) return;
        tickCounter = 0;

        ChunkPos playerChunk = mc.player.getChunkPos();
        int range = (int) maxRange.get();
        int threshold = (int) minScore.get();

        // Remove chunks outside range
        susChunks.entrySet().removeIf(entry ->
                Math.abs(entry.getKey().x - playerChunk.x) > range ||
                Math.abs(entry.getKey().z - playerChunk.z) > range
        );

        // Scan up to 4 chunks per cycle to keep FPS smooth
        int scanned = 0;
        for (int dx = -range; dx <= range && scanned < 4; dx++) {
            for (int dz = -range; dz <= range && scanned < 4; dz++) {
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

    public Map<ChunkPos, Integer> getSusChunks() {
        return susChunks;
    }
}
