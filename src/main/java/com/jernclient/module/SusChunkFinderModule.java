package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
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

    @Override
    public void renderOverlay(DrawContext ctx, MinecraftClient mc, float tickDelta) {
        if (!Gate.ok(mc) || mc.player == null || susChunks.isEmpty()) return;

        Overlay3D o = Overlay3D.begin(ctx, mc, tickDelta);
        if (o == null) return;

        int argb = 0xFF000000 | (color.rgb() & 0xFFFFFF);
        double y = Math.floor(mc.player.getY());

        for (Map.Entry<ChunkPos, Integer> entry : susChunks.entrySet()) {
            ChunkPos cp = entry.getKey();
            int score = entry.getValue();
            double x0 = cp.getStartX();
            double z0 = cp.getStartZ();
            double x1 = x0 + 16.0;
            double z1 = z0 + 16.0;
            double cx = x0 + 8.0;
            double cz = z0 + 8.0;

            // Smooth chunk border square at player height
            o.line3(x0, y, z0, x1, y, z0, argb, 2);
            o.line3(x1, y, z0, x1, y, z1, argb, 2);
            o.line3(x1, y, z1, x0, y, z1, argb, 2);
            o.line3(x0, y, z1, x0, y, z0, argb, 2);

            if (showTracers.get()) {
                o.tracer("Center", cx, y, cz, Theme.alpha(argb, 0.55f), 1);
            }
            if (showLabels.get()) {
                o.label("SUS " + score, cx, y + 1.5, cz, argb, 1.0f);
            }
        }
    }

    public Map<ChunkPos, Integer> getSusChunks() {
        return susChunks;
    }
}
