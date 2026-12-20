package com.jernclient.basefinder;

import net.minecraft.block.Block;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.registry.Registries;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.WorldChunk;

import java.util.*;
import java.util.function.Predicate;

/**
 * Finds a chosen block type (ores, spawners, amethyst...) in chunks the game has already loaded.
 * Reads only what the client was sent, scans a little each tick, and groups hits into veins.
 */
public final class BlockFinder {
    public static final String[] TARGETS = {
        "Diamond", "Ancient Debris", "Emerald", "Spawner", "Amethyst", "Gold",
        "Iron", "Copper", "Redstone", "Lapis", "Coal", "Quartz"
    };

    public record Vein(int count, int x, int y, int z) {}

    private static final Map<Long, long[]> FOUND = new HashMap<>();
    private static final Set<Long> DONE = new HashSet<>();
    private static Set<Block> targets = Collections.newSetFromMap(new IdentityHashMap<>());
    private static String targetName = "";
    private static String dimKey = "";
    private static Scan scan;
    private static List<Vein> veins = new ArrayList<>();
    private static List<int[]> points = new ArrayList<>();
    private static boolean dirty;
    private static long ticks;

    private BlockFinder() {}

    private static Predicate<String> predicate(String name) {
        switch (name) {
            case "Diamond": return p -> p.equals("diamond_ore") || p.equals("deepslate_diamond_ore");
            case "Ancient Debris": return p -> p.equals("ancient_debris");
            case "Emerald": return p -> p.equals("emerald_ore") || p.equals("deepslate_emerald_ore");
            case "Spawner": return p -> p.equals("spawner");
            case "Amethyst": return p -> p.contains("amethyst_bud") || p.equals("amethyst_cluster") || p.equals("budding_amethyst");
            case "Gold": return p -> p.endsWith("gold_ore");
            case "Iron": return p -> p.endsWith("iron_ore");
            case "Copper": return p -> p.endsWith("copper_ore");
            case "Redstone": return p -> p.endsWith("redstone_ore");
            case "Lapis": return p -> p.endsWith("lapis_ore");
            case "Coal": return p -> p.endsWith("coal_ore");
            case "Quartz": return p -> p.equals("nether_quartz_ore");
            default: return p -> false;
        }
    }

    private static void reset(String name, String dim) {
        FOUND.clear();
        DONE.clear();
        scan = null;
        veins = new ArrayList<>();
        targetName = name;
        dimKey = dim;
        targets = Collections.newSetFromMap(new IdentityHashMap<>());
        Predicate<String> pr = predicate(name);
        for (Block b : Registries.BLOCK) {
            if (pr.test(Registries.BLOCK.getId(b).getPath())) targets.add(b);
        }
        dirty = true;
    }

    private static long key(int cx, int cz) { return BaseFinder.key(cx, cz); }

    /** One chunk, scanned one section per step so no single step is expensive. */
    private static final class Scan {
        final WorldChunk chunk;
        final int cx, cz;
        final ChunkSection[] secs;
        final int bottomSec;
        int idx;
        long[] hits = new long[32];
        int n;

        Scan(WorldChunk c) {
            chunk = c;
            cx = c.getPos().x;
            cz = c.getPos().z;
            secs = c.getSectionArray();
            bottomSec = c.getBottomSectionCoord();
        }

        boolean step(Set<Block> t) {
            ChunkSection s = secs[idx];
            if (s != null && !s.isEmpty() && s.hasAny(st -> t.contains(st.getBlock()))) {
                int sy = (bottomSec + idx) << 4;
                for (int yy = 0; yy < 16; yy++)
                    for (int zz = 0; zz < 16; zz++)
                        for (int xx = 0; xx < 16; xx++) {
                            if (!t.contains(s.getBlockState(xx, yy, zz).getBlock())) continue;
                            if (n >= 512) continue;
                            if (n == hits.length) hits = Arrays.copyOf(hits, n * 2);
                            hits[n++] = BlockPos.asLong((cx << 4) + xx, sy + yy, (cz << 4) + zz);
                        }
            }
            idx++;
            return idx >= secs.length;
        }
    }

    private static Scan next(ClientWorld w, int pcx, int pcz, int r) {
        WorldChunk best = null;
        int bestD = Integer.MAX_VALUE;
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                if (DONE.contains(key(pcx + dx, pcz + dz))) continue;
                int d = dx * dx + dz * dz;
                if (d >= bestD) continue;
                WorldChunk c = w.getChunkManager().getWorldChunk(pcx + dx, pcz + dz);
                if (c == null) continue;
                best = c;
                bestD = d;
            }
        }
        return best == null ? null : new Scan(best);
    }

    public static void tick(MinecraftClient mc, String name, int radius) {
        ClientWorld w = mc.world;
        if (w == null || mc.player == null) return;
        String dim = Dim.keyOf(w);
        if (!name.equals(targetName) || !dim.equals(dimKey)) reset(name, dim);
        ticks++;

        int pcx = mc.player.getBlockX() >> 4, pcz = mc.player.getBlockZ() >> 4;
        long deadline = System.nanoTime() + 1_500_000L;
        while (System.nanoTime() < deadline) {
            if (scan == null) {
                scan = next(w, pcx, pcz, radius);
                if (scan == null) break;
            }
            if (scan.step(targets)) {
                long[] arr = Arrays.copyOf(scan.hits, scan.n);
                FOUND.put(key(scan.cx, scan.cz), arr);
                DONE.add(key(scan.cx, scan.cz));
                scan = null;
                dirty = true;
            }
        }

        if (ticks % 100 == 0) {
            int keep = radius + 3;
            int before = FOUND.size();
            FOUND.keySet().removeIf(k -> {
                int cx = (int) (k & 0xFFFFFFFFL), cz = (int) (k >>> 32);
                return Math.abs(cx - pcx) > keep || Math.abs(cz - pcz) > keep;
            });
            DONE.removeIf(k -> {
                int cx = (int) (k & 0xFFFFFFFFL), cz = (int) (k >>> 32);
                return Math.abs(cx - pcx) > keep || Math.abs(cz - pcz) > keep;
            });
            if (FOUND.size() != before) dirty = true;
        }
        if (dirty && ticks % 10 == 0) {
            rebuild(mc.player.getX(), mc.player.getZ());
            dirty = false;
        }
    }

    private static void rebuild(double px, double pz) {
        List<int[]> pts = new ArrayList<>();
        for (long[] arr : FOUND.values()) {
            for (long l : arr) {
                BlockPos p = BlockPos.fromLong(l);
                pts.add(new int[] {p.getX(), p.getY(), p.getZ()});
            }
        }
        pts.sort(Comparator.comparingDouble(a -> (a[0] - px) * (a[0] - px) + (a[2] - pz) * (a[2] - pz)));
        if (pts.size() > 1500) pts = new ArrayList<>(pts.subList(0, 1500));

        int n = pts.size();
        int[] group = new int[n];
        Arrays.fill(group, -1);
        List<Vein> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (group[i] != -1) continue;
            ArrayDeque<Integer> q = new ArrayDeque<>();
            q.add(i);
            group[i] = i;
            int count = 0;
            while (!q.isEmpty()) {
                int a = q.poll();
                count++;
                int[] pa = pts.get(a);
                for (int b = 0; b < n; b++) {
                    if (group[b] != -1) continue;
                    int[] pb = pts.get(b);
                    if (Math.abs(pa[0] - pb[0]) <= 3 && Math.abs(pa[1] - pb[1]) <= 3 && Math.abs(pa[2] - pb[2]) <= 3) {
                        group[b] = i;
                        q.add(b);
                    }
                }
            }
            int[] first = pts.get(i); // points are sorted nearest-first, so i is the closest block of the vein
            out.add(new Vein(count, first[0], first[1], first[2]));
        }
        veins = out;
        points = pts;
    }

    public static List<Vein> veins() { return veins; }
    /** Hit blocks, nearest first (x, y, z). */
    public static List<int[]> points() { return points; }
    public static boolean scanning() { return scan != null; }
    public static String target() { return targetName; }
}
