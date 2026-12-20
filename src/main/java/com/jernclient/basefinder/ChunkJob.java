package com.jernclient.basefinder;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.WorldChunk;

import java.util.Arrays;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Resumable analysis of one loaded chunk. Works section by section so a single chunk never
 * blocks the game for long; BaseFinder calls step() until the per-tick time budget is spent.
 * Only reads data the server already sent to the client.
 */
final class ChunkJob {
    static final byte AIR = 0, SOLID = 1, UNKNOWN = 2, PASS = 3, FLUID = 4;
    private static final Predicate<BlockState> NOT_OPAQUE = s -> !s.isOpaque();
    private static byte[] buf = new byte[0];

    final DimData dd;
    final Dim dim;
    final WorldChunk chunk;
    final double priority;
    private final boolean tunnels;
    private final int yMin, yMax;
    private final int cx, cz;
    private final Predicate<BlockState> interesting;
    private final Map<Block, BlockCatalog.Entry> table;
    private final Map<Block, Integer> markerMap;

    private boolean init;
    private ChunkSection[] secs;
    private int bottomSec, idx, y0, yH;
    private ChunkResult res;
    private int[] markers;

    ChunkJob(DimData dd, Dim dim, WorldChunk chunk, double priority, boolean tunnels, int yMin, int yMax) {
        this.dd = dd;
        this.dim = dim;
        this.chunk = chunk;
        this.priority = priority;
        this.tunnels = tunnels;
        this.yMin = yMin;
        this.yMax = yMax;
        this.cx = chunk.getPos().x;
        this.cz = chunk.getPos().z;
        this.table = BlockCatalog.table(dim);
        this.markerMap = BlockCatalog.markers();
        this.interesting = s -> BlockCatalog.interesting(dim, s);
    }

    long key() { return BaseFinder.key(cx, cz); }

    /** @return true when the chunk is completely analysed */
    boolean step(long deadline) {
        if (!init) init();
        boolean first = true;
        while (idx < secs.length) {
            if (!first && System.nanoTime() >= deadline) return false;
            processSection(idx++);
            first = false;
        }
        if (tunnels) tunnelPass();
        finish();
        return true;
    }

    private void init() {
        secs = chunk.getSectionArray();
        bottomSec = chunk.getBottomSectionCoord();
        y0 = bottomSec << 4;
        yH = secs.length << 4;
        res = new ChunkResult(cx, cz);
        markers = new int[Marker.N];
        if (tunnels) {
            int need = yH * 256;
            if (buf.length < need) buf = new byte[need];
            Arrays.fill(buf, 0, need, UNKNOWN);
        }
        init = true;
    }

    private void fillCls(int sec, byte v) {
        int from = sec << 12;
        Arrays.fill(buf, from, from + 4096, v);
    }

    private static byte classify(BlockState st) {
        if (st.isAir()) return AIR;
        if (st.isOpaque()) return SOLID;
        return st.getFluidState().isEmpty() ? PASS : FLUID;
    }

    private void processSection(int i) {
        ChunkSection s = secs[i];
        if (s == null || s.isEmpty()) {
            if (tunnels) fillCls(i, AIR);
            return;
        }
        int sy = (bottomSec + i) << 4;
        boolean tally = s.hasAny(interesting);
        boolean read = false;
        if (tunnels && sy + 16 > yMin && sy <= yMax) {
            read = s.hasAny(NOT_OPAQUE);
            if (!read) fillCls(i, SOLID);
        }
        if (!tally && !read) return;

        int baseX = cx << 4, baseZ = cz << 4;
        for (int yy = 0; yy < 16; yy++) {
            for (int zz = 0; zz < 16; zz++) {
                for (int xx = 0; xx < 16; xx++) {
                    BlockState st = s.getBlockState(xx, yy, zz);
                    if (read) buf[(i << 12) | (yy << 8) | (zz << 4) | xx] = classify(st);
                    if (tally && !st.isAir()) tally(st, baseX + xx, sy + yy, baseZ + zz);
                }
            }
        }
    }

    private void tally(BlockState st, int wx, int wy, int wz) {
        Block b = st.getBlock();
        BlockCatalog.Entry e = table.get(b);
        if (e != null) {
            res.raw[e.cat().ordinal()] += e.weight();
            if (e.weight() > res.bestW) {
                res.bestW = e.weight();
                res.bestPos = BlockPos.asLong(wx, wy, wz);
            }
        }
        Integer m = markerMap.get(b);
        if (m != null) markers[m]++;
    }

    // ------------------------------------------------------------------ tunnels

    private int cls(int x, int y, int z) {
        if (x < 0 || x > 15 || z < 0 || z > 15 || y < y0 || y >= y0 + yH) return UNKNOWN;
        return buf[((y - y0) << 8) | (z << 4) | x];
    }

    private static boolean open(int c) { return c == AIR || c == PASS; }

    /** Is (x,y,z) the floor-level cell of an enclosed corridor with the given cross-section? */
    private boolean corridor(boolean alongX, int x, int y, int z, int hw, int hh) {
        // u = coordinate across the corridor, v = along it
        for (int du = -hw; du <= hw; du++) {
            for (int dy = 0; dy < hh; dy++) {
                int c = alongX ? cls(x, y + dy, z + du) : cls(x + du, y + dy, z);
                if (!open(c)) return false;
            }
            int floor = alongX ? cls(x, y - 1, z + du) : cls(x + du, y - 1, z);
            int ceil = alongX ? cls(x, y + hh, z + du) : cls(x + du, y + hh, z);
            if (floor != SOLID || ceil != SOLID) return false;
        }
        for (int dy = 0; dy < hh; dy++) {
            int w1 = alongX ? cls(x, y + dy, z - hw - 1) : cls(x - hw - 1, y + dy, z);
            int w2 = alongX ? cls(x, y + dy, z + hw + 1) : cls(x + hw + 1, y + dy, z);
            if (w1 != SOLID || w2 != SOLID) return false;
        }
        return true;
    }

    private void tunnelPass() {
        int bx = cx << 4, bz = cz << 4;
        for (int cfg = 0; cfg < 2; cfg++) {
            int hw = cfg == 0 ? 0 : 1;
            int hh = cfg == 0 ? 2 : 3;
            int yLo = Math.max(yMin, y0 + 1);
            int yHi = Math.min(yMax, y0 + yH - hh - 2);
            for (int axis = 0; axis < 2; axis++) {
                boolean alongX = axis == 0;
                for (int y = yLo; y <= yHi; y++) {
                    for (int o = hw + 1; o <= 14 - hw; o++) {
                        int runStart = -1;
                        for (int v = 0; v <= 16; v++) {
                            boolean ok = v < 16 && (alongX ? corridor(true, v, y, o, hw, hh)
                                                          : corridor(false, o, y, v, hw, hh));
                            if (ok) {
                                if (runStart < 0) runStart = v;
                            } else if (runStart >= 0) {
                                int len = v - runStart;
                                if (len >= 4 || runStart == 0 || v == 16) {
                                    if (alongX) dd.tunnels.add(0, y, bz + o, hw, hh, bx + runStart, bx + v - 1);
                                    else dd.tunnels.add(1, y, bx + o, hw, hh, bz + runStart, bz + v - 1);
                                }
                                runStart = -1;
                            }
                        }
                    }
                }
            }
        }
        // vertical shafts
        int yLo = Math.max(yMin, y0 + 1);
        int yHi = Math.min(yMax, y0 + yH - 2);
        for (int x = 1; x <= 14; x++) {
            for (int z = 1; z <= 14; z++) {
                int runStart = Integer.MIN_VALUE;
                for (int y = yLo; y <= yHi + 1; y++) {
                    boolean ok = y <= yHi && open(cls(x, y, z))
                            && cls(x - 1, y, z) == SOLID && cls(x + 1, y, z) == SOLID
                            && cls(x, y, z - 1) == SOLID && cls(x, y, z + 1) == SOLID;
                    if (ok) {
                        if (runStart == Integer.MIN_VALUE) runStart = y;
                    } else if (runStart != Integer.MIN_VALUE) {
                        if (y - runStart >= 6) dd.tunnels.add(2, bx + x, bz + z, 0, 1, runStart, y - 1);
                        runStart = Integer.MIN_VALUE;
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ result

    private void finish() {
        int mask = 0;
        for (Signature sg : Signature.values()) {
            if (sg.dim != dim) continue;
            float st = sg.strength(markers);
            if (st <= 0f) continue;
            mask |= 1 << sg.ordinal();
            int r = sg.radius;
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    int dist = Math.max(Math.abs(dx), Math.abs(dz));
                    float v = st * (1f - dist / (float) (r + 1));
                    float[] f = dd.sigField.computeIfAbsent(BaseFinder.key(cx + dx, cz + dz), k -> new float[Signature.N]);
                    if (v > f[sg.ordinal()]) f[sg.ordinal()] = v;
                }
            }
        }
        res.sigMask = mask;
        if (dd.results.put(key(), res) == null) {
            dd.regionCounts.merge(BaseFinder.key(Math.floorDiv(cx, 32), Math.floorDiv(cz, 32)), 1, Integer::sum);
        }
        dd.pending.remove(key());
        dd.dirty = true;
        BaseFinder.scannedTotal++;
    }
}
