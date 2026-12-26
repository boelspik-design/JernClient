package com.jernclient.module;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import com.jernclient.render.Gate;
import com.jernclient.render.HudOverlay;
import com.jernclient.render.Overlay3D;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.World;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.WorldChunk;

import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Upgraded Block ESP with fast ChunkSection scanning, instant-break cleanup, 26-connected vein merging,
 * exposed-edge-only outlines, de-overlapped clamped pill badges, and crosshair detail expansion.
 */
public final class BlockFinderModule extends Module implements HudOverlay {
    private static final File CONFIG_FILE = new File("config", "jernclient_blockesp.json");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final double NEAR_Z = 0.2;
    private static final long SCAN_BUDGET_NS = 2_000_000L; // 2ms/tick budget keeps FPS rock solid

    private final NumberSetting radius = add(new NumberSetting("Scan radius", 24, 8, 48, 4));
    private final NumberSetting maxTargets = add(new NumberSetting("Max targets", 80, 10, 200, 10));
    private final NumberSetting lineWidth = add(new NumberSetting("Thickness", 1, 1, 4, 1));
    private final BoolSetting boxFill = add(new BoolSetting("Box ESP fill", true));
    private final BoolSetting outline = add(new BoolSetting("Outline ESP", true));
    private final BoolSetting mergeVeins = add(new BoolSetting("Merge veins", true));
    private final BoolSetting tracer = add(new BoolSetting("Tracer ESP", false));
    private final BoolSetting showLabels = add(new BoolSetting("Show labels", true));
    private final NumberSetting labelRange = add(new NumberSetting("Label range", 32, 8, 64, 4));
    private final NumberSetting maxLabels = add(new NumberSetting("Max labels", 10, 1, 24, 1));

    // Block ID (e.g. "minecraft:diamond_ore") -> RGB color
    private final Map<String, Integer> selected = new LinkedHashMap<>();
    private final Map<Block, TargetSpec> targetBlocks = new IdentityHashMap<>();
    private final Map<Long, List<FoundBlock>> chunkHits = new HashMap<>();

    private record TargetSpec(String id, String groupKey, String fullName, String shortName, int rgb) {}
    private record FoundBlock(int x, int y, int z, String groupKey, String fullName, String shortName, int rgb, double dist) {}

    private static final class Vein {
        final List<FoundBlock> blocks = new ArrayList<>();
        final Set<Long> posSet = new HashSet<>();
        final String fullName;
        final String shortName;
        final int rgb;
        double cx, cy, cz;
        int minY = Integer.MAX_VALUE;
        int maxY = Integer.MIN_VALUE;
        double dist;

        Vein(String fullName, String shortName, int rgb) {
            this.fullName = fullName;
            this.shortName = shortName;
            this.rgb = rgb;
        }
    }

    private static final class LabelNode {
        final int accent;
        final double anchorX, anchorY;
        final boolean hovered;
        int x, y, w, h;
        final String line1, line2;

        LabelNode(int accent, double anchorX, double anchorY, boolean hovered,
                  int x, int y, int w, int h, String line1, String line2) {
            this.accent = accent;
            this.anchorX = anchorX;
            this.anchorY = anchorY;
            this.hovered = hovered;
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
            this.line1 = line1;
            this.line2 = line2;
        }
    }

    private volatile List<FoundBlock> cache = List.of();
    private volatile List<Vein> veins = List.of();

    private List<int[]> spiralOffsets = new ArrayList<>();
    private int lastChunkRange = -1;
    private int scanCursor = 0;
    private int tickCounter = 0;
    private int lastRadius = -1;
    private int lastMaxTargets = -1;
    private int lastPX, lastPY, lastPZ;
    private boolean lastMerge = true;
    private boolean targetsDirty = true;
    private boolean cacheDirty = true;
    private World lastWorld = null;

    public BlockFinderModule() {
        super("Block ESP", "Highlight any selected blocks through walls with custom colors.", Category.BASE_FINDING, false);
        loadConfig();
        if (selected.isEmpty()) {
            selected.put("minecraft:diamond_ore", 0x38D9FF);
            selected.put("minecraft:deepslate_diamond_ore", 0x38D9FF);
            selected.put("minecraft:ancient_debris", 0xFF8A4C);
            saveConfig();
        }
        targetsDirty = true;
    }

    public Map<String, Integer> selectedBlocks() {
        return selected;
    }

    public void addBlock(String blockId, int rgb) {
        selected.put(blockId, rgb & 0xFFFFFF);
        saveConfig();
        invalidateAll();
    }

    public void removeBlock(String blockId) {
        selected.remove(blockId);
        saveConfig();
        invalidateAll();
    }

    private void invalidateAll() {
        targetsDirty = true;
        chunkHits.clear();
        cache = List.of();
        veins = List.of();
        scanCursor = 0;
        tickCounter = 0;
        cacheDirty = true;
    }

    /** Helper for the searchable ClickGUI block picker. */
    public static List<Identifier> searchBlocks(String query) {
        String q = query == null ? "" : query.trim().toLowerCase();
        List<Identifier> out = new ArrayList<>();
        for (Identifier id : Registries.BLOCK.getIds()) {
            if (q.isEmpty() || id.toString().toLowerCase().contains(q)) {
                out.add(id);
                if (out.size() >= 60) break;
            }
        }
        return out;
    }

    private void loadConfig() {
        if (!CONFIG_FILE.exists()) return;
        try (FileReader reader = new FileReader(CONFIG_FILE, StandardCharsets.UTF_8)) {
            JsonObject obj = JsonParser.parseReader(reader).getAsJsonObject();
            selected.clear();
            for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
                selected.put(e.getKey(), e.getValue().getAsInt() & 0xFFFFFF);
            }
        } catch (Exception ignored) {}
    }

    private void saveConfig() {
        try {
            File parent = CONFIG_FILE.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            try (FileWriter writer = new FileWriter(CONFIG_FILE, StandardCharsets.UTF_8)) {
                GSON.toJson(selected, writer);
            }
        } catch (Exception ignored) {}
    }

    private void rebuildTargets() {
        targetBlocks.clear();
        if (!selected.isEmpty()) {
            for (Block block : Registries.BLOCK) {
                String id = Registries.BLOCK.getId(block).toString();
                Integer rgb = selected.get(id);
                if (rgb != null) {
                    String full = block.getName().getString();
                    String shortName = compactName(full);
                    String groupKey = normalizeGroupKey(id) + "#" + (rgb & 0xFFFFFF);
                    targetBlocks.put(block, new TargetSpec(id, groupKey, full, shortName, rgb & 0xFFFFFF));
                }
            }
        }
        targetsDirty = false;
    }

    /** Pairs regular and deepslate ore variants so veins crossing Y=0 stay one clean cluster. */
    private static String normalizeGroupKey(String id) {
        if (id.endsWith("_ore")) {
            return id.replace(":deepslate_", ":");
        }
        return id;
    }

    private static String compactName(String full) {
        if (full == null || full.isEmpty()) return "Block";
        if (full.startsWith("Deepslate ") && full.endsWith(" Ore")) {
            return full.substring("Deepslate ".length());
        }
        return full;
    }

    private void rebuildSpiral(int chunkRange) {
        List<int[]> list = new ArrayList<>((chunkRange * 2 + 1) * (chunkRange * 2 + 1));
        for (int dx = -chunkRange; dx <= chunkRange; dx++) {
            for (int dz = -chunkRange; dz <= chunkRange; dz++) {
                list.add(new int[]{dx, dz});
            }
        }
        list.sort(Comparator.comparingInt(a -> a[0] * a[0] + a[1] * a[1]));
        spiralOffsets = list;
    }

    @Override
    public void onTick(MinecraftClient mc) {
        if (!Gate.ok(mc) || mc.player == null || mc.world == null || selected.isEmpty()) {
            chunkHits.clear();
            cache = List.of();
            veins = List.of();
            lastWorld = null;
            return;
        }

        if (mc.world != lastWorld) {
            lastWorld = mc.world;
            chunkHits.clear();
            cache = List.of();
            veins = List.of();
            scanCursor = 0;
            cacheDirty = true;
        }

        if (targetsDirty) {
            rebuildTargets();
            chunkHits.clear();
            scanCursor = 0;
            cacheDirty = true;
        }

        if (targetBlocks.isEmpty()) {
            cache = List.of();
            veins = List.of();
            return;
        }

        int r = radius.intValue();
        int cap = maxTargets.intValue();
        boolean doMerge = mergeVeins.get();
        int chunkRange = (r >> 4) + 1;
        ChunkPos playerChunk = mc.player.getChunkPos();

        if (chunkRange != lastChunkRange) {
            lastChunkRange = chunkRange;
            rebuildSpiral(chunkRange);
            scanCursor = 0;
        }

        // Remove chunks that left scan range
        cacheDirty |= chunkHits.entrySet().removeIf(e -> {
            int cx = ChunkPos.getPackedX(e.getKey());
            int cz = ChunkPos.getPackedZ(e.getKey());
            return Math.abs(cx - playerChunk.x) > chunkRange || Math.abs(cz - playerChunk.z) > chunkRange;
        });

        // Instant-break check (< 0.01ms): mined ores vanish on the very next tick
        BlockPos.Mutable verifyPos = new BlockPos.Mutable();
        for (List<FoundBlock> list : chunkHits.values()) {
            if (list.isEmpty()) continue;
            boolean removed = list.removeIf(b -> {
                verifyPos.set(b.x, b.y, b.z);
                return !targetBlocks.containsKey(mc.world.getBlockState(verifyPos).getBlock());
            });
            if (removed) cacheDirty = true;
        }

        // Spiral ChunkSection scan under a strict 2ms/tick budget
        int minY = Math.max(mc.world.getBottomY(), mc.player.getBlockY() - r);
        int maxY = Math.min(mc.world.getTopYInclusive(), mc.player.getBlockY() + r);
        long deadline = System.nanoTime() + SCAN_BUDGET_NS;
        int total = spiralOffsets.size();
        int attempts = 0;

        while (attempts < total && System.nanoTime() < deadline) {
            int[] off = spiralOffsets.get(scanCursor);
            scanCursor = (scanCursor + 1) % total;
            attempts++;

            int cx = playerChunk.x + off[0];
            int cz = playerChunk.z + off[1];
            if (!mc.world.isChunkLoaded(cx, cz)) continue;

            WorldChunk chunk = mc.world.getChunk(cx, cz);
            List<FoundBlock> found = scanChunk(chunk, mc.world.getBottomY(), minY, maxY);
            long key = ChunkPos.toLong(cx, cz);
            List<FoundBlock> prev = chunkHits.put(key, found);
            if (prev == null || prev.size() != found.size() || !sameCoords(prev, found)) {
                cacheDirty = true;
            }
        }

        int px = mc.player.getBlockX();
        int py = mc.player.getBlockY();
        int pz = mc.player.getBlockZ();
        boolean moved = Math.abs(px - lastPX) + Math.abs(py - lastPY) + Math.abs(pz - lastPZ) >= 2;
        tickCounter++;

        if (cacheDirty || moved || r != lastRadius || cap != lastMaxTargets || doMerge != lastMerge || tickCounter >= 15) {
            lastPX = px;
            lastPY = py;
            lastPZ = pz;
            lastRadius = r;
            lastMaxTargets = cap;
            lastMerge = doMerge;
            tickCounter = 0;
            cacheDirty = false;
            rebuildCacheAndVeins(mc.player.getX(), mc.player.getY(), mc.player.getZ(), r, cap, doMerge);
        }
    }

    private List<FoundBlock> scanChunk(WorldChunk chunk, int worldBottomY, int minY, int maxY) {
        List<FoundBlock> found = new ArrayList<>();
        ChunkSection[] sections = chunk.getSectionArray();
        int startX = chunk.getPos().getStartX();
        int startZ = chunk.getPos().getStartZ();

        for (int si = 0; si < sections.length; si++) {
            ChunkSection sec = sections[si];
            if (sec == null || sec.isEmpty()) continue;

            int secBaseY = worldBottomY + (si << 4);
            int secTopY = secBaseY + 15;
            if (secTopY < minY || secBaseY > maxY) continue;

            int ly0 = Math.max(0, minY - secBaseY);
            int ly1 = Math.min(15, maxY - secBaseY);

            for (int ly = ly0; ly <= ly1; ly++) {
                int y = secBaseY + ly;
                for (int lx = 0; lx < 16; lx++) {
                    for (int lz = 0; lz < 16; lz++) {
                        BlockState state = sec.getBlockState(lx, ly, lz);
                        if (state.isAir()) continue;
                        TargetSpec spec = targetBlocks.get(state.getBlock());
                        if (spec != null) {
                            found.add(new FoundBlock(
                                    startX + lx, y, startZ + lz,
                                    spec.groupKey, spec.fullName, spec.shortName, spec.rgb, 0.0
                            ));
                        }
                    }
                }
            }
        }
        return found;
    }

    private static boolean sameCoords(List<FoundBlock> a, List<FoundBlock> b) {
        for (int i = 0; i < a.size(); i++) {
            FoundBlock x = a.get(i);
            FoundBlock y = b.get(i);
            if (x.x != y.x || x.y != y.y || x.z != y.z || x.rgb != y.rgb) return false;
        }
        return true;
    }

    private void rebuildCacheAndVeins(double px, double py, double pz, int r, int cap, boolean doMerge) {
        double rSq = (double) r * (double) r;
        List<FoundBlock> all = new ArrayList<>();

        for (List<FoundBlock> list : chunkHits.values()) {
            for (FoundBlock b : list) {
                double dx = (b.x + 0.5) - px;
                double dy = (b.y + 0.5) - py;
                double dz = (b.z + 0.5) - pz;
                double dSq = dx * dx + dy * dy + dz * dz;
                if (dSq <= rSq) {
                    all.add(new FoundBlock(
                            b.x, b.y, b.z, b.groupKey, b.fullName, b.shortName, b.rgb, Math.sqrt(dSq)
                    ));
                }
            }
        }

        all.sort(Comparator.comparingDouble(FoundBlock::dist));
        if (all.size() > cap) {
            all = new ArrayList<>(all.subList(0, cap));
        }
        cache = all;

        // Build 26-connected veins (merges adjacent + diagonal matching blocks cleanly)
        List<Vein> built = new ArrayList<>();
        if (all.isEmpty()) {
            veins = built;
            return;
        }

        if (!doMerge) {
            for (FoundBlock b : all) {
                Vein v = new Vein(b.fullName, b.shortName, b.rgb);
                v.blocks.add(b);
                v.posSet.add(BlockPos.asLong(b.x, b.y, b.z));
                v.cx = b.x + 0.5;
                v.cy = b.y + 0.5;
                v.cz = b.z + 0.5;
                v.minY = b.y;
                v.maxY = b.y;
                v.dist = b.dist;
                built.add(v);
            }
            veins = built;
            return;
        }

        Map<Long, FoundBlock> lookup = new HashMap<>(all.size() * 2);
        for (FoundBlock b : all) {
            lookup.put(BlockPos.asLong(b.x, b.y, b.z), b);
        }

        Set<Long> visited = new HashSet<>(all.size() * 2);
        Deque<FoundBlock> queue = new ArrayDeque<>();

        for (FoundBlock seed : all) {
            long seedKey = BlockPos.asLong(seed.x, seed.y, seed.z);
            if (!visited.add(seedKey)) continue;

            Vein v = new Vein(seed.fullName, seed.shortName, seed.rgb);
            queue.clear();
            queue.add(seed);

            double sx = 0, sy = 0, sz = 0;
            while (!queue.isEmpty()) {
                FoundBlock cur = queue.poll();
                long curKey = BlockPos.asLong(cur.x, cur.y, cur.z);
                v.blocks.add(cur);
                v.posSet.add(curKey);
                sx += cur.x + 0.5;
                sy += cur.y + 0.5;
                sz += cur.z + 0.5;
                if (cur.y < v.minY) v.minY = cur.y;
                if (cur.y > v.maxY) v.maxY = cur.y;

                for (int dx = -1; dx <= 1; dx++) {
                    for (int dy = -1; dy <= 1; dy++) {
                        for (int dz = -1; dz <= 1; dz++) {
                            if (dx == 0 && dy == 0 && dz == 0) continue;
                            long nk = BlockPos.asLong(cur.x + dx, cur.y + dy, cur.z + dz);
                            if (visited.contains(nk)) continue;
                            FoundBlock nb = lookup.get(nk);
                            if (nb != null && nb.groupKey.equals(cur.groupKey)) {
                                visited.add(nk);
                                queue.add(nb);
                            }
                        }
                    }
                }
            }

            int count = v.blocks.size();
            v.cx = sx / count;
            v.cy = sy / count;
            v.cz = sz / count;
            double dx = v.cx - px;
            double dy = v.cy - py;
            double dz = v.cz - pz;
            v.dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
            built.add(v);
        }

        built.sort(Comparator.comparingDouble(v -> v.dist));
        veins = built;
    }

    @Override
    public void renderOverlay(DrawContext ctx, MinecraftClient mc, float tickDelta) {
        if (!Gate.ok(mc) || mc.player == null) return;
        List<Vein> currentVeins = veins;
        if (currentVeins.isEmpty()) return;

        boolean doFill = boxFill.get();
        boolean doOutline = outline.get();
        boolean doTracer = tracer.get();
        boolean doLabels = showLabels.get();
        boolean doMerge = mergeVeins.get();
        if (!doFill && !doOutline && !doTracer && !doLabels) return;

        Overlay3D o = Overlay3D.begin(ctx, mc, tickDelta);
        if (o == null) return;

        int thick = lineWidth.intValue();
        double maxD = radius.get() * 1.15;

        // Draw 3D fills & exposed outer outlines back-to-front so nearer veins stay crisp
        for (int i = currentVeins.size() - 1; i >= 0; i--) {
            Vein v = currentVeins.get(i);
            float distFade = Math.max(0.32f, 1.0f - (float) Math.min(1.0, v.dist / maxD) * 0.62f);
            // Soften fill right under your feet so mining directly on top never washes out the screen
            float closeFade = Math.min(1.0f, Math.max(0.28f, (float) ((v.dist - 0.6) / 1.8)));
            int base = 0xFF000000 | v.rgb;
            int fillCol = Theme.alpha(base, distFade * closeFade * 0.16f);
            int outCol = Theme.alpha(base, distFade * 0.96f);

            if (doFill || (doOutline && !doMerge)) {
                for (FoundBlock b : v.blocks) {
                    o.blockEsp(b.x, b.y, b.z, doFill, doOutline && !doMerge, fillCol, outCol, thick);
                }
            }

            if (doOutline && doMerge) {
                drawVeinOuterEdges(o, v, outCol, thick);
            }
        }

        // One tracer per vein (capped to keep screens clean)
        if (doTracer) {
            int tCap = Math.min(currentVeins.size(), Math.max(6, maxLabels.intValue()));
            for (int i = 0; i < tCap; i++) {
                Vein v = currentVeins.get(i);
                float alpha = Math.max(0.28f, 1.0f - (float) Math.min(1.0, v.dist / maxD) * 0.65f);
                o.tracer("Crosshair", v.cx, v.cy, v.cz, Theme.alpha(0xFF000000 | v.rgb, alpha * 0.55f), thick);
            }
        }

        // De-overlapped, viewport-clamped pill labels (one per vein)
        if (doLabels) {
            drawVeinLabels(o, ctx, mc, currentVeins);
        }
    }

    /** Draws only exposed outer silhouette and concave crease edges of a 26-connected voxel cluster. */
    private static void drawVeinOuterEdges(Overlay3D o, Vein v, int color, int thick) {
        Set<Long> set = v.posSet;
        for (FoundBlock b : v.blocks) {
            int x = b.x, y = b.y, z = b.z;

            // X-axis edges: (x..x+1, y+oy, z+oz)
            for (int oy = 0; oy <= 1; oy++) {
                int sy = oy == 0 ? -1 : 1;
                for (int oz = 0; oz <= 1; oz++) {
                    int sz = oz == 0 ? -1 : 1;
                    boolean a = set.contains(BlockPos.asLong(x, y + sy, z));
                    boolean nb = set.contains(BlockPos.asLong(x, y, z + sz));
                    boolean ab = set.contains(BlockPos.asLong(x, y + sy, z + sz));
                    if (shouldEmitEdge(sy, sz, a, nb, ab)) {
                        o.line3(x, y + oy, z + oz, x + 1, y + oy, z + oz, color, thick);
                    }
                }
            }

            // Y-axis edges: (x+ox, y..y+1, z+oz)
            for (int ox = 0; ox <= 1; ox++) {
                int sx = ox == 0 ? -1 : 1;
                for (int oz = 0; oz <= 1; oz++) {
                    int sz = oz == 0 ? -1 : 1;
                    boolean a = set.contains(BlockPos.asLong(x + sx, y, z));
                    boolean nb = set.contains(BlockPos.asLong(x, y, z + sz));
                    boolean ab = set.contains(BlockPos.asLong(x + sx, y, z + sz));
                    if (shouldEmitEdge(sx, sz, a, nb, ab)) {
                        o.line3(x + ox, y, z + oz, x + ox, y + 1, z + oz, color, thick);
                    }
                }
            }

            // Z-axis edges: (x+ox, y+oy, z..z+1)
            for (int ox = 0; ox <= 1; ox++) {
                int sx = ox == 0 ? -1 : 1;
                for (int oy = 0; oy <= 1; oy++) {
                    int sy = oy == 0 ? -1 : 1;
                    boolean a = set.contains(BlockPos.asLong(x + sx, y, z));
                    boolean nb = set.contains(BlockPos.asLong(x, y + sy, z));
                    boolean ab = set.contains(BlockPos.asLong(x + sx, y + sy, z));
                    if (shouldEmitEdge(sx, sy, a, nb, ab)) {
                        o.line3(x + ox, y + oy, z, x + ox, y + oy, z + 1, color, thick);
                    }
                }
            }
        }
    }

    /** Canonical owner + flat-seam cull: every exposed outer/crease edge emits exactly once. */
    private static boolean shouldEmitEdge(int s1, int s2, boolean a, boolean b, boolean ab) {
        if (s1 < 0 && s2 < 0) {
            if (a || b || ab) return false;
        } else if (s1 < 0) {
            if (a) return false;
        } else if (s2 < 0) {
            if (b) return false;
        }
        return (a != b) ? ab : !(a && ab);
    }

    private void drawVeinLabels(Overlay3D o, DrawContext ctx, MinecraftClient mc, List<Vein> currentVeins) {
        double maxDist = labelRange.get();
        int cap = maxLabels.intValue();
        double centerX = o.w * 0.5;
        double centerY = o.h * 0.5;
        double playerY = mc.player.getY();

        List<LabelNode> nodes = new ArrayList<>();
        for (Vein v : currentVeins) {
            if (nodes.size() >= cap) break;
            if (v.dist > maxDist) break; // sorted ascending by distance

            double anchorWorldY = v.maxY + 1.3;
            double[] p = o.project(v.cx, anchorWorldY, v.cz);
            if (p == null || p[2] <= NEAR_Z || Double.isNaN(p[0]) || Double.isNaN(p[1])) continue;
            if (p[0] < -40 || p[0] > o.w + 40 || p[1] < -20 || p[1] > o.h + 20) continue;

            boolean hovered = Math.hypot(p[0] - centerX, p[1] - centerY) <= 36.0;
            int accent = 0xFF000000 | v.rgb;
            int count = v.blocks.size();
            String countStr = count > 1 ? (" ×" + count) : "";
            String distStr = Math.round(v.dist) + "m";

            if (hovered) {
                String l1 = v.fullName + countStr;
                int dy = (int) Math.round(v.cy - playerY);
                String elev = dy > 1 ? ("▲ +" + dy + "m") : (dy < -1 ? ("▼ " + dy + "m") : "• level");
                String l2 = distStr + " · Y " + v.minY + (v.maxY != v.minY ? ".." + v.maxY : "") + "  " + elev;
                int w = Math.max(Gfx.width(l1), Gfx.width(l2)) + 14;
                int h = 23;
                int bx = clampInt((int) Math.round(p[0] - w * 0.5), 4, Math.max(4, o.w - w - 4));
                int by = clampInt((int) Math.round(p[1] - h - 4), 4, Math.max(4, o.h - h - 4));
                nodes.add(new LabelNode(accent, p[0], p[1], true, bx, by, w, h, l1, l2));
            } else {
                String l1 = v.shortName + countStr + " · " + distStr;
                int w = Gfx.width(l1) + 12;
                int h = 13;
                int bx = clampInt((int) Math.round(p[0] - w * 0.5), 4, Math.max(4, o.w - w - 4));
                int by = clampInt((int) Math.round(p[1] - h * 0.5), 4, Math.max(4, o.h - h - 4));
                nodes.add(new LabelNode(accent, p[0], p[1], false, bx, by, w, h, l1, ""));
            }
        }

        if (nodes.isEmpty()) return;

        // Lightweight screen-space push pass stops neighboring vein badges from stacking
        for (int iter = 0; iter < 4; iter++) {
            for (int i = 0; i < nodes.size(); i++) {
                LabelNode a = nodes.get(i);
                for (int j = i + 1; j < nodes.size(); j++) {
                    LabelNode b = nodes.get(j);
                    int ox = Math.min(a.x + a.w + 3, b.x + b.w + 3) - Math.max(a.x, b.x);
                    int oy = Math.min(a.y + a.h + 2, b.y + b.h + 2) - Math.max(a.y, b.y);
                    if (ox > 0 && oy > 0) {
                        int push = (oy + 1) / 2;
                        if (b.y >= a.y) {
                            b.y = clampInt(b.y + push, 4, Math.max(4, o.h - b.h - 4));
                            a.y = clampInt(a.y - (oy - push), 4, Math.max(4, o.h - a.h - 4));
                        } else {
                            a.y = clampInt(a.y + push, 4, Math.max(4, o.h - a.h - 4));
                            b.y = clampInt(b.y - (oy - push), 4, Math.max(4, o.h - b.h - 4));
                        }
                    }
                }
            }
        }

        // Draw back-to-front so closer / hovered veins always sit cleanly on top
        for (int i = nodes.size() - 1; i >= 0; i--) {
            LabelNode n = nodes.get(i);
            float cx = n.x + n.w * 0.5f;
            float cy = n.y + n.h * 0.5f;

            // Subtle leader line if de-overlapping nudged the pill away from its vein
            if (Math.hypot(cx - n.anchorX, cy - n.anchorY) > (n.hovered ? 22 : 12)) {
                Gfx.smoothLine(ctx, n.anchorX, n.anchorY, cx, cy, Theme.alpha(n.accent, 0.42f), 1.0f);
                Gfx.rect(ctx, (int) Math.round(n.anchorX) - 1, (int) Math.round(n.anchorY) - 1, 2, 2,
                        Theme.alpha(n.accent, 0.85f));
            }

            float bgAlpha = n.hovered ? 0.94f : (0.84f + 0.08f * Theme.blend());
            int rim = Theme.isCleen()
                    ? Theme.alpha(Theme.lerp(Theme.BORDER, n.accent, 0.55f), n.hovered ? 0.90f : 0.62f)
                    : Theme.alpha(n.accent, n.hovered ? 0.88f : 0.55f);

            Gfx.roundRect(ctx, n.x, n.y, n.w, n.h, 4, Theme.alpha(Theme.BG_MAIN, bgAlpha));
            Gfx.roundBorder(ctx, n.x, n.y, n.w, n.h, 4, rim);
            Gfx.rect(ctx, n.x + 2, n.y + 3, 2, n.h - 6, n.accent);

            if (n.hovered) {
                Gfx.text(ctx, n.line1, n.x + 7, n.y + 3, Theme.WHITE);
                Gfx.text(ctx, n.line2, n.x + 7, n.y + 13, Theme.SILVER);
            } else {
                Gfx.text(ctx, n.line1, n.x + 7, n.y + 3, Theme.WHITE);
            }
        }
    }

    private static int clampInt(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
