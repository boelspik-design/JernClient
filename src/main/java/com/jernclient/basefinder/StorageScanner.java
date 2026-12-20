package com.jernclient.basefinder;

import net.minecraft.block.Block;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.registry.Registries;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.chunk.WorldChunk;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** Lists the storage blocks in the chunks the server has already sent you. */
public final class StorageScanner {
    public enum Kind {
        CHEST("Chests"), BARREL("Barrels"), ENDER("Ender chests"), SHULKER("Shulker boxes"),
        FURNACE("Furnaces"), HOPPER("Hoppers / droppers");
        public final String label;
        Kind(String label) { this.label = label; }
    }

    public record Spot(Kind kind, int x, int y, int z) {}

    private static final Map<Block, Kind> KINDS = new IdentityHashMap<>();
    private static final int[] COUNTS = new int[Kind.values().length];
    private static boolean ready;
    private static List<Spot> spots = new ArrayList<>();

    private StorageScanner() {}

    private static void init() {
        if (ready) return;
        for (Block b : Registries.BLOCK) {
            String p = Registries.BLOCK.getId(b).getPath();
            Kind k = null;
            if (p.equals("chest") || p.equals("trapped_chest")) k = Kind.CHEST;
            else if (p.equals("barrel")) k = Kind.BARREL;
            else if (p.equals("ender_chest")) k = Kind.ENDER;
            else if (p.endsWith("shulker_box")) k = Kind.SHULKER;
            else if (p.equals("furnace") || p.equals("blast_furnace") || p.equals("smoker")) k = Kind.FURNACE;
            else if (p.equals("hopper") || p.equals("dropper") || p.equals("dispenser")) k = Kind.HOPPER;
            if (k != null) KINDS.put(b, k);
        }
        ready = true;
    }

    public static void update(MinecraftClient mc, int radiusChunks) {
        ClientWorld w = mc.world;
        Arrays.fill(COUNTS, 0);
        if (w == null || mc.player == null) {
            spots = new ArrayList<>();
            return;
        }
        init();
        List<Spot> out = new ArrayList<>();
        int pcx = mc.player.getBlockX() >> 4, pcz = mc.player.getBlockZ() >> 4;
        for (int dx = -radiusChunks; dx <= radiusChunks; dx++) {
            for (int dz = -radiusChunks; dz <= radiusChunks; dz++) {
                WorldChunk c = w.getChunkManager().getWorldChunk(pcx + dx, pcz + dz);
                if (c == null) continue;
                for (BlockPos p : c.getBlockEntityPositions()) {
                    Kind k = KINDS.get(c.getBlockState(p).getBlock());
                    if (k == null) continue;
                    COUNTS[k.ordinal()]++;
                    if (out.size() < 4000) out.add(new Spot(k, p.getX(), p.getY(), p.getZ()));
                }
            }
        }
        spots = out;
    }

    public static List<Spot> spots() { return spots; }
    public static int count(Kind k) { return COUNTS[k.ordinal()]; }
}
