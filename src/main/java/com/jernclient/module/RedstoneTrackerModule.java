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
import com.jernclient.setting.ModeSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.state.property.Properties;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.World;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.WorldChunk;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Clean Redstone Tracker with white 3D fills/outlines/tracers, crafting table & crafter support,
 * real-time activation/motion detection, smooth red pulse blinking, cluster badges, and HUD card.
 */
public final class RedstoneTrackerModule extends Module implements HudOverlay {
    private static final double NEAR_Z = 0.2;
    private static final long SCAN_BUDGET_NS = 2_000_000L; // Hard 2ms/tick budget keeps FPS high
    private static final int[] DX = {1, -1, 0, 0, 0, 0};
    private static final int[] DY = {0, 0, 1, -1, 0, 0};
    private static final int[] DZ = {0, 0, 0, 0, 1, -1};

    private enum Kind {
        REDSTONE_BLOCK(4, "Redstone Block", "RB"),
        CRAFTER(3, "Crafter", "CRAFTER"),
        CRAFTING_TABLE(3, "Crafting Table", "TABLE"),
        COMPONENT(2, "Redstone", "RED"),
        DUST_OR_UTIL(1, "Redstone Wire", "WIRE");

        final int priority;
        final String fullName;
        final String shortName;

        Kind(int priority, String fullName, String shortName) {
            this.priority = priority;
            this.fullName = fullName;
            this.shortName = shortName;
        }
    }

    private static final Map<Block, Kind> REGISTRY = buildRegistry();

    private static Map<Block, Kind> buildRegistry() {
        Map<Block, Kind> m = new IdentityHashMap<>();
        // Core targets
        m.put(Blocks.REDSTONE_BLOCK, Kind.REDSTONE_BLOCK);
        m.put(Blocks.CRAFTER, Kind.CRAFTER);
        m.put(Blocks.CRAFTING_TABLE, Kind.CRAFTING_TABLE);

        // Core active redstone components
        m.put(Blocks.OBSERVER, Kind.COMPONENT);
        m.put(Blocks.PISTON, Kind.COMPONENT);
        m.put(Blocks.STICKY_PISTON, Kind.COMPONENT);
        m.put(Blocks.MOVING_PISTON, Kind.COMPONENT);
        m.put(Blocks.PISTON_HEAD, Kind.COMPONENT);
        m.put(Blocks.REPEATER, Kind.COMPONENT);
        m.put(Blocks.COMPARATOR, Kind.COMPONENT);
        m.put(Blocks.DISPENSER, Kind.COMPONENT);
        m.put(Blocks.DROPPER, Kind.COMPONENT);
        m.put(Blocks.REDSTONE_TORCH, Kind.COMPONENT);
        m.put(Blocks.REDSTONE_WALL_TORCH, Kind.COMPONENT);
        m.put(Blocks.REDSTONE_LAMP, Kind.COMPONENT);
        m.put(Blocks.TARGET, Kind.COMPONENT);
        m.put(Blocks.LEVER, Kind.COMPONENT);
        m.put(Blocks.DAYLIGHT_DETECTOR, Kind.COMPONENT);
        m.put(Blocks.SCULK_SENSOR, Kind.COMPONENT);
        m.put(Blocks.CALIBRATED_SCULK_SENSOR, Kind.COMPONENT);
        m.put(Blocks.TRIPWIRE_HOOK, Kind.COMPONENT);
        m.put(Blocks.NOTE_BLOCK, Kind.COMPONENT);
        m.put(Blocks.TRAPPED_CHEST, Kind.COMPONENT);
        m.put(Blocks.IRON_DOOR, Kind.COMPONENT);
        m.put(Blocks.IRON_TRAPDOOR, Kind.COMPONENT);
        m.put(Blocks.COPPER_BULB, Kind.COMPONENT);
        m.put(Blocks.EXPOSED_COPPER_BULB, Kind.COMPONENT);
        m.put(Blocks.WEATHERED_COPPER_BULB, Kind.COMPONENT);
        m.put(Blocks.OXIDIZED_COPPER_BULB, Kind.COMPONENT);
        m.put(Blocks.WAXED_COPPER_BULB, Kind.COMPONENT);
        m.put(Blocks.WAXED_EXPOSED_COPPER_BULB, Kind.COMPONENT);
        m.put(Blocks.WAXED_WEATHERED_COPPER_BULB, Kind.COMPONENT);
        m.put(Blocks.WAXED_OXIDIZED_COPPER_BULB, Kind.COMPONENT);

        // Dust, hoppers, slime/honey, and rails (toggleable via Track Dust & Rails)
        m.put(Blocks.REDSTONE_WIRE, Kind.DUST_OR_UTIL);
        m.put(Blocks.HOPPER, Kind.DUST_OR_UTIL);
        m.put(Blocks.SLIME_BLOCK, Kind.DUST_OR_UTIL);
        m.put(Blocks.HONEY_BLOCK, Kind.DUST_OR_UTIL);
        m.put(Blocks.POWERED_RAIL, Kind.DUST_OR_UTIL);
        m.put(Blocks.DETECTOR_RAIL, Kind.DUST_OR_UTIL);
        m.put(Blocks.ACTIVATOR_RAIL, Kind.DUST_OR_UTIL);
        return m;
    }

    // Settings
    private final NumberSetting radius = add(new NumberSetting("Scan Radius", 48, 16, 96, 8));
    private final NumberSetting maxTargets = add(new NumberSetting("Max Targets", 160, 20, 320, 20));
    private final ColorSetting idleColor = add(new ColorSetting("Highlight Color", 0xFFFFFFFF));
    private final ColorSetting activeColor = add(new ColorSetting("Active Color", 0xFFFF2E3B));
    private final BoolSetting boxFill = add(new BoolSetting("Fill Box", true));
    private final NumberSetting fillOpacity = add(new NumberSetting("Fill Opacity", 0.24, 0.05, 0.65, 0.05));
    private final BoolSetting outline = add(new BoolSetting("Outline", true));
    private final NumberSetting lineWidth = add(new NumberSetting("Thickness", 2, 1, 4, 1));
    private final BoolSetting softGlow = add(new BoolSetting("Soft Glow", true));
    private final BoolSetting showTracers = add(new BoolSetting("Tracers", true));
    private final ModeSetting tracerOrigin = add(new ModeSetting("Tracer Origin", "Crosshair", "Crosshair", "Bottom", "Top"));
    private final NumberSetting maxTracers = add(new NumberSetting("Max Tracers", 6, 1, 20, 1));
    private final BoolSetting blinkActive = add(new BoolSetting("Blink Active", true));
    private final ModeSetting blinkMode = add(new ModeSetting("Blink Trigger", "Always Active", "Always Active", "State Change"));
    private final NumberSetting blinkSpeed = add(new NumberSetting("Blink Speed", 6.0, 1.0, 14.0, 0.5));
    private final NumberSetting activeHoldSec = add(new NumberSetting("Active Hold (s)", 4.0, 1.0, 15.0, 0.5));
    private final BoolSetting trackCrafting = add(new BoolSetting("Track Crafting", true));
    private final BoolSetting trackDust = add(new BoolSetting("Track Dust & Rails", true));
    private final BoolSetting showLabels = add(new BoolSetting("Labels", true));
    private final NumberSetting maxLabels = add(new NumberSetting("Max Labels", 8, 1, 20, 1));
    private final BoolSetting showHud = add(new BoolSetting("Show HUD", true));
    private final NumberSetting hudX = add(new NumberSetting("HUD X", 6, 0, 1200, 4));
    private final NumberSetting hudY = add(new NumberSetting("HUD Y", 210, 0, 800, 4));

    private record Entry(int x, int y, int z, long key, Kind kind, Block block, double dist, boolean active) {}

    private static final class Group {
        final List<Entry> blocks = new ArrayList<>();
        Kind leadKind = Kind.DUST_OR_UTIL;
        boolean hasRedstoneBlock;
        boolean hasCrafter;
        boolean hasCraftingTable;
        boolean active;
        int activeCount;
        double cx, cy, cz;
        int minY = Integer.MAX_VALUE;
        int maxY = Integer.MIN_VALUE;
        int anchorX, anchorY, anchorZ;
        double dist;
    }

    private static final class LabelNode {
        final int accent;
        final boolean active;
        final double anchorX, anchorY;
        final boolean hovered;
        int x, y, w, h;
        final String line1, line2, line3;

        LabelNode(int accent, boolean active, double anchorX, double anchorY, boolean hovered,
                  int x, int y, int w, int h, String line1, String line2, String line3) {
            this.accent = accent;
            this.active = active;
            this.anchorX = anchorX;
            this.anchorY = anchorY;
            this.hovered = hovered;
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
            this.line1 = line1;
            this.line2 = line2;
            this.line3 = line3;
        }
    }

    private final Map<Long, List<Entry>> chunkHits = new HashMap<>();
    private final Set<Long> scannedChunks = new HashSet<>();
    private final Set<Long> knownRedstoneBlocks = new HashSet<>();
    private final Map<Long, Boolean> lastPowerState = new HashMap<>();
    private final Map<Long, Long> activeUntilMs = new HashMap<>();

    private volatile List<Entry> cache = List.of();
    private volatile List<Group> groups = List.of();

    private List<int[]> spiralOffsets = new ArrayList<>();
    private int lastChunkRange = -1;
    private int scanCursor = 0;
    private int tickCounter = 0;
    private int lastRadius = -1;
    private int lastMaxTargets = -1;
    private boolean lastTrackCrafting = true;
    private boolean lastTrackDust = true;
    private int lastPX, lastPY, lastPZ;
    private boolean cacheDirty = true;
    private World lastWorld = null;

    public RedstoneTrackerModule() {
        super("Redstone Tracker",
                "Highlights redstone blocks, crafters, crafting tables, and redstone circuits with white fills/tracers and red activation blinking.",
                Category.BASE_FINDING, false);
    }

    @Override
    protected void onEnable() {
        resetState();
    }

    @Override
    protected void onDisable() {
        resetState();
    }

    private void resetState() {
        chunkHits.clear();
        scannedChunks.clear();
        knownRedstoneBlocks.clear();
        lastPowerState.clear();
        activeUntilMs.clear();
        cache = List.of();
        groups = List.of();
        scanCursor = 0;
        tickCounter = 0;
        cacheDirty = true;
        lastWorld = null;
    }

    @Override
    public void onTick(MinecraftClient mc) {
        if (!Gate.ok(mc) || mc.player == null || mc.world == null) {
            resetState();
            return;
        }

        if (mc.world != lastWorld) {
            resetState();
            lastWorld = mc.world;
        }

        int r = radius.intValue();
        int cap = maxTargets.intValue();
        boolean doCraft = trackCrafting.get();
        boolean doDust = trackDust.get();
        boolean alwaysActive = blinkMode.is("Always Active");
        long holdMs = Math.round(activeHoldSec.get() * 1000.0);
        long now = System.currentTimeMillis();

        if (doCraft != lastTrackCrafting || doDust != lastTrackDust) {
            lastTrackCrafting = doCraft;
            lastTrackDust = doDust;
            chunkHits.clear();
            scannedChunks.clear();
            knownRedstoneBlocks.clear();
            scanCursor = 0;
            cacheDirty = true;
        }

        int chunkRange = (r >> 4) + 1;
        ChunkPos playerChunk = mc.player.getChunkPos();
        if (chunkRange != lastChunkRange) {
            lastChunkRange = chunkRange;
            rebuildSpiral(chunkRange);
            scanCursor = 0;
        }

        // Drop chunks that fell outside range
        cacheDirty |= chunkHits.entrySet().removeIf(e -> {
            int cx = ChunkPos.getPackedX(e.getKey());
            int cz = ChunkPos.getPackedZ(e.getKey());
            boolean drop = Math.abs(cx - playerChunk.x) > chunkRange || Math.abs(cz - playerChunk.z) > chunkRange;
            if (drop) {
                scannedChunks.remove(e.getKey());
                for (Entry ent : e.getValue()) {
                    knownRedstoneBlocks.remove(ent.key);
                    lastPowerState.remove(ent.key);
                    activeUntilMs.remove(ent.key);
                }
            }
            return drop;
        });

        // Fast live tick verification catches 1-tick pulses, piston moves, and breaks immediately
        if (verifyLiveStates(mc.world, doCraft, doDust, alwaysActive, holdMs, now)) {
            cacheDirty = true;
        }

        // Prune expired activation timers
        activeUntilMs.entrySet().removeIf(e -> e.getValue() < now);

        // Budgeted spiral ChunkSection scan (keeps FPS rock solid even at radius 96)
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
            long cKey = ChunkPos.toLong(cx, cz);
            boolean wasScanned = scannedChunks.contains(cKey);
            List<Entry> found = scanChunk(chunk, mc.world.getBottomY(), minY, maxY, doCraft, doDust, wasScanned, alwaysActive, holdMs, now);
            scannedChunks.add(cKey);

            List<Entry> prev = chunkHits.put(cKey, found);
            if (prev == null || prev.size() != found.size() || !sameCoords(prev, found)) {
                cacheDirty = true;
            }
        }

        int px = mc.player.getBlockX();
        int py = mc.player.getBlockY();
        int pz = mc.player.getBlockZ();
        boolean moved = Math.abs(px - lastPX) + Math.abs(py - lastPY) + Math.abs(pz - lastPZ) >= 2;
        tickCounter++;

        if (cacheDirty || moved || r != lastRadius || cap != lastMaxTargets || tickCounter >= 4) {
            lastPX = px;
            lastPY = py;
            lastPZ = pz;
            lastRadius = r;
            lastMaxTargets = cap;
            tickCounter = 0;
            cacheDirty = false;
            rebuildCacheAndGroups(mc.player.getX(), mc.player.getY(), mc.player.getZ(), r, cap, now);
        }
    }

    private boolean verifyLiveStates(World world, boolean doCraft, boolean doDust,
                                     boolean alwaysActive, long holdMs, long now) {
        boolean changed = false;
        BlockPos.Mutable pos = new BlockPos.Mutable();
        BlockPos.Mutable nbPos = new BlockPos.Mutable();
        List<Entry> newlyPushed = null;

        for (Map.Entry<Long, List<Entry>> ce : chunkHits.entrySet()) {
            long cKey = ce.getKey();
            if (!world.isChunkLoaded(ChunkPos.getPackedX(cKey), ChunkPos.getPackedZ(cKey))) continue;
            List<Entry> list = ce.getValue();
            if (list.isEmpty()) continue;

            for (int i = list.size() - 1; i >= 0; i--) {
                Entry ent = list.get(i);
                pos.set(ent.x, ent.y, ent.z);
                BlockState state = world.getBlockState(pos);
                Block b = state.getBlock();
                Kind k = REGISTRY.get(b);

                if (k == null || !isKindEnabled(k, doCraft, doDust)) {
                    // If a redstone block vanished, check neighbors right away to catch piston pushes
                    if (ent.kind == Kind.REDSTONE_BLOCK) {
                        knownRedstoneBlocks.remove(ent.key);
                        for (int d = 0; d < 6; d++) {
                            int nx = ent.x + DX[d];
                            int ny = ent.y + DY[d];
                            int nz = ent.z + DZ[d];
                            nbPos.set(nx, ny, nz);
                            BlockState ns = world.getBlockState(nbPos);
                            Block nb = ns.getBlock();
                            Kind nk = REGISTRY.get(nb);
                            if (nk == Kind.REDSTONE_BLOCK || nb == Blocks.MOVING_PISTON) {
                                long nKey = BlockPos.asLong(nx, ny, nz);
                                activeUntilMs.put(nKey, now + holdMs);
                                if (nk == Kind.REDSTONE_BLOCK && knownRedstoneBlocks.add(nKey)) {
                                    if (newlyPushed == null) newlyPushed = new ArrayList<>();
                                    newlyPushed.add(new Entry(nx, ny, nz, nKey, nk, nb, 0, true));
                                }
                            }
                        }
                    }
                    lastPowerState.remove(ent.key);
                    activeUntilMs.remove(ent.key);
                    list.remove(i);
                    changed = true;
                    continue;
                }

                // Update block instance if piston extended/changed type in-place
                if (b != ent.block) {
                    list.set(i, new Entry(ent.x, ent.y, ent.z, ent.key, k, b, ent.dist, ent.active));
                    changed = true;
                }

                boolean powered = isBlockActive(b, state);
                Boolean prev = lastPowerState.put(ent.key, powered);
                boolean flipped = prev != null && prev != powered;

                if (flipped || (powered && alwaysActive) || b == Blocks.MOVING_PISTON) {
                    activeUntilMs.put(ent.key, now + holdMs);
                    if (flipped) changed = true;
                }

                // Redstone blocks blink when adjacent machinery triggers, moves, or runs live
                if (k == Kind.REDSTONE_BLOCK) {
                    for (int d = 0; d < 6; d++) {
                        int nx = ent.x + DX[d];
                        int ny = ent.y + DY[d];
                        int nz = ent.z + DZ[d];
                        nbPos.set(nx, ny, nz);
                        BlockState ns = world.getBlockState(nbPos);
                        Block nb = ns.getBlock();
                        if (nb == Blocks.MOVING_PISTON) {
                            activeUntilMs.put(ent.key, now + holdMs);
                            break;
                        }
                        Kind nk = REGISTRY.get(nb);
                        if (nk == Kind.COMPONENT || nk == Kind.CRAFTER || nb == Blocks.REDSTONE_WIRE) {
                            long nKey = BlockPos.asLong(nx, ny, nz);
                            boolean nActive = isBlockActive(nb, ns);
                            Boolean nPrev = lastPowerState.get(nKey);
                            boolean nFlipped = nPrev != null && nPrev != nActive;
                            if (nFlipped || (nActive && alwaysActive)) {
                                activeUntilMs.put(ent.key, now + holdMs);
                                break;
                            }
                        }
                    }
                }
            }
        }

        if (newlyPushed != null) {
            for (Entry np : newlyPushed) {
                long cKey = ChunkPos.toLong(np.x >> 4, np.z >> 4);
                List<Entry> list = chunkHits.computeIfAbsent(cKey, k -> new ArrayList<>());
                boolean exists = false;
                for (Entry existing : list) {
                    if (existing.key == np.key) {
                        exists = true;
                        break;
                    }
                }
                if (!exists) {
                    list.add(np);
                    changed = true;
                }
            }
        }

        return changed;
    }

    private List<Entry> scanChunk(WorldChunk chunk, int worldBottomY, int minY, int maxY,
                                  boolean doCraft, boolean doDust, boolean wasScanned,
                                  boolean alwaysActive, long holdMs, long now) {
        List<Entry> found = new ArrayList<>();
        ChunkSection[] sections = chunk.getSectionArray();
        int startX = chunk.getPos().getStartX();
        int startZ = chunk.getPos().getStartZ();

        for (int si = 0; si < sections.length; si++) {
            ChunkSection sec = sections[si];
            if (sec == null || sec.isEmpty()) continue;

            int baseY = worldBottomY + (si << 4);
            if (baseY + 15 < minY || baseY > maxY) continue;

            int ly0 = Math.max(0, minY - baseY);
            int ly1 = Math.min(15, maxY - baseY);

            for (int ly = ly0; ly <= ly1; ly++) {
                int y = baseY + ly;
                for (int lx = 0; lx < 16; lx++) {
                    for (int lz = 0; lz < 16; lz++) {
                        BlockState state = sec.getBlockState(lx, ly, lz);
                        if (state.isAir()) continue;
                        Block b = state.getBlock();
                        Kind kind = REGISTRY.get(b);
                        if (kind == null || !isKindEnabled(kind, doCraft, doDust)) continue;

                        int wx = startX + lx;
                        int wz = startZ + lz;
                        long key = BlockPos.asLong(wx, y, wz);

                        if (kind == Kind.REDSTONE_BLOCK) {
                            boolean isNew = knownRedstoneBlocks.add(key);
                            if (wasScanned && isNew) {
                                activeUntilMs.put(key, now + holdMs);
                            }
                        } else {
                            boolean powered = isBlockActive(b, state);
                            Boolean prev = lastPowerState.put(key, powered);
                            boolean flipped = prev != null && prev != powered;
                            if (flipped || (powered && alwaysActive) || b == Blocks.MOVING_PISTON) {
                                activeUntilMs.put(key, now + holdMs);
                            }
                        }

                        boolean act = activeUntilMs.getOrDefault(key, 0L) >= now;
                        found.add(new Entry(wx, y, wz, key, kind, b, 0.0, act));
                    }
                }
            }
        }
        return found;
    }

    private static boolean isKindEnabled(Kind kind, boolean doCraft, boolean doDust) {
        if (kind == Kind.CRAFTING_TABLE || kind == Kind.CRAFTER) return doCraft;
        if (kind == Kind.DUST_OR_UTIL) return doDust;
        return true;
    }

    private static boolean isBlockActive(Block b, BlockState state) {
        if (b == Blocks.MOVING_PISTON) return true;
        if (state.contains(Properties.EXTENDED) && state.get(Properties.EXTENDED)) return true;
        if (state.contains(Properties.TRIGGERED) && state.get(Properties.TRIGGERED)) return true;
        if (state.contains(Properties.POWERED) && state.get(Properties.POWERED)) return true;
        if (state.contains(Properties.LIT) && state.get(Properties.LIT)) return true;
        if (state.contains(Properties.POWER) && state.get(Properties.POWER) > 0) return true;
        return false;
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

    private static boolean sameCoords(List<Entry> a, List<Entry> b) {
        for (int i = 0; i < a.size(); i++) {
            Entry x = a.get(i), y = b.get(i);
            if (x.key != y.key || x.block != y.block) return false;
        }
        return true;
    }

    private void rebuildCacheAndGroups(double px, double py, double pz, int r, int cap, long now) {
        double rSq = (double) r * (double) r;
        List<Entry> all = new ArrayList<>();

        for (List<Entry> list : chunkHits.values()) {
            for (Entry e : list) {
                double dx = (e.x + 0.5) - px;
                double dy = (e.y + 0.5) - py;
                double dz = (e.z + 0.5) - pz;
                double dSq = dx * dx + dy * dy + dz * dz;
                if (dSq <= rSq) {
                    boolean act = activeUntilMs.getOrDefault(e.key, 0L) >= now;
                    all.add(new Entry(e.x, e.y, e.z, e.key, e.kind, e.block, Math.sqrt(dSq), act));
                }
            }
        }

        // Prioritize active blocks and key targets so Redstone Blocks & Crafters never get cut off by maxTargets
        all.sort(Comparator
                .comparing((Entry e) -> e.active).reversed()
                .thenComparing(Comparator.comparingInt((Entry e) -> e.kind.priority).reversed())
                .thenComparingDouble(Entry::dist));

        if (all.size() > cap) {
            all = new ArrayList<>(all.subList(0, cap));
        }
        cache = all;

        if (all.isEmpty()) {
            groups = List.of();
            return;
        }

        // Cluster nearby blocks (within 2 blocks) so tracers, badges, and HUD rows stay ultra-clean
        Map<Long, Entry> lookup = new HashMap<>(all.size() * 2);
        for (Entry e : all) {
            lookup.put(e.key, e);
        }

        Set<Long> visited = new HashSet<>(all.size() * 2);
        Deque<Entry> queue = new ArrayDeque<>();
        List<Group> built = new ArrayList<>();

        for (Entry seed : all) {
            if (!visited.add(seed.key)) continue;

            Group g = new Group();
            queue.clear();
            queue.add(seed);

            double sx = 0, sy = 0, sz = 0;
            Entry bestAnchor = seed;

            while (!queue.isEmpty()) {
                Entry cur = queue.poll();
                g.blocks.add(cur);
                sx += cur.x + 0.5;
                sy += cur.y + 0.5;
                sz += cur.z + 0.5;
                if (cur.y < g.minY) g.minY = cur.y;
                if (cur.y > g.maxY) g.maxY = cur.y;

                if (cur.kind == Kind.REDSTONE_BLOCK) g.hasRedstoneBlock = true;
                else if (cur.kind == Kind.CRAFTER) g.hasCrafter = true;
                else if (cur.kind == Kind.CRAFTING_TABLE) g.hasCraftingTable = true;

                if (cur.active) {
                    g.active = true;
                    g.activeCount++;
                }

                if (cur.kind.priority > g.leadKind.priority) {
                    g.leadKind = cur.kind;
                }
                if (cur.kind.priority > bestAnchor.kind.priority
                        || (cur.kind.priority == bestAnchor.kind.priority && cur.active && !bestAnchor.active)) {
                    bestAnchor = cur;
                }

                for (int dx = -2; dx <= 2; dx++) {
                    for (int dy = -2; dy <= 2; dy++) {
                        for (int dz = -2; dz <= 2; dz++) {
                            if (dx == 0 && dy == 0 && dz == 0) continue;
                            long nk = BlockPos.asLong(cur.x + dx, cur.y + dy, cur.z + dz);
                            if (visited.contains(nk)) continue;
                            Entry nb = lookup.get(nk);
                            if (nb != null) {
                                visited.add(nk);
                                queue.add(nb);
                            }
                        }
                    }
                }
            }

            int count = g.blocks.size();
            g.cx = sx / count;
            g.cy = sy / count;
            g.cz = sz / count;
            g.anchorX = bestAnchor.x;
            g.anchorY = bestAnchor.y;
            g.anchorZ = bestAnchor.z;
            double dx = g.cx - px, dy = g.cy - py, dz = g.cz - pz;
            g.dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
            built.add(g);
        }

        // Active first -> Redstone Block / Crafting -> closest
        built.sort(Comparator
                .comparing((Group g) -> g.active).reversed()
                .thenComparing(Comparator.comparingInt((Group g) -> g.leadKind.priority).reversed())
                .thenComparingDouble(g -> g.dist));

        groups = built;
    }

    @Override
    public void renderOverlay(DrawContext ctx, MinecraftClient mc, float tickDelta) {
        if (!Gate.ok(mc) || mc.player == null) return;

        long now = System.currentTimeMillis();
        boolean doBlink = blinkActive.get();
        double pulse = doBlink ? (0.5 + 0.5 * Math.sin(now * 0.001 * blinkSpeed.get() * Math.PI * 2.0)) : 1.0;

        int baseIdle = 0xFF000000 | (idleColor.rgb() & 0xFFFFFF);
        int baseActive = 0xFF000000 | (activeColor.rgb() & 0xFFFFFF);
        int blinkCol = Theme.lerp(baseIdle, baseActive, (float) pulse);

        List<Entry> list = cache;
        List<Group> currentGroups = groups;

        if (showHud.get()) {
            drawHud(ctx, mc, currentGroups, list.size(), blinkCol);
        }

        if (list.isEmpty()) return;

        Overlay3D o = Overlay3D.begin(ctx, mc, tickDelta);
        if (o == null) return;

        boolean doFill = boxFill.get();
        boolean doOutline = outline.get();
        boolean doGlow = softGlow.get();
        int thick = lineWidth.intValue();
        float baseFillA = fillOpacity.get().floatValue();
        double maxD = radius.get() * 1.15;

        // Draw 3D block fills & outlines back-to-front (white idle, smooth blinking red on active)
        if (doFill || doOutline) {
            for (int i = list.size() - 1; i >= 0; i--) {
                Entry e = list.get(i);
                float distFade = Math.max(0.30f, 1.0f - (float) Math.min(1.0, e.dist / maxD) * 0.60f);
                float closeFade = Math.min(1.0f, Math.max(0.45f, (float) ((e.dist - 0.5) / 1.5)));

                // Key targets (Redstone Blocks / Crafting Tables / Crafters) pop slightly stronger
                float kindBoost = e.kind == Kind.REDSTONE_BLOCK ? 1.15f
                        : (e.kind == Kind.DUST_OR_UTIL ? 0.68f : 0.95f);

                int col = e.active ? blinkCol : baseIdle;
                float fillA = Math.min(0.68f, (e.active ? (baseFillA + 0.16f * (float) pulse) : baseFillA)
                        * distFade * closeFade * kindBoost);
                float outA = Math.min(1.0f, (e.active ? (0.82f + 0.18f * (float) pulse) : 0.92f)
                        * distFade * (e.kind == Kind.DUST_OR_UTIL ? 0.72f : 1.0f));

                int fillCol = Theme.alpha(col, fillA);
                int outCol = Theme.alpha(col, outA);
                boolean glowHere = doGlow && (e.active || e.kind == Kind.REDSTONE_BLOCK || e.kind == Kind.CRAFTER || e.kind == Kind.CRAFTING_TABLE);
                o.blockEsp(e.x, e.y, e.z, doFill, doOutline, glowHere, 1.0f, fillCol, outCol, thick);
            }
        }

        // Clean tracers (white when idle, blinking red when active; prioritize active + redstone blocks)
        if (showTracers.get() && !currentGroups.isEmpty()) {
            String origin = tracerOrigin.get();
            int tCap = Math.min(currentGroups.size(), maxTracers.intValue());
            for (int i = tCap - 1; i >= 0; i--) {
                Group g = currentGroups.get(i);
                int col = g.active ? blinkCol : baseIdle;
                float alpha = g.active
                        ? (0.58f + 0.34f * (float) pulse)
                        : (g.hasRedstoneBlock ? 0.72f : 0.45f);
                o.tracer(origin, g.anchorX + 0.5, g.anchorY + 0.5, g.anchorZ + 0.5,
                        Theme.alpha(col, alpha), g.active ? Math.min(3, thick) : Math.max(1, thick - 1));
            }
        }

        // De-overlapped pill labels with crosshair expansion
        if (showLabels.get() && !currentGroups.isEmpty()) {
            drawLabels(o, ctx, mc, currentGroups, baseIdle, blinkCol, pulse);
        }
    }

    private void drawLabels(Overlay3D o, DrawContext ctx, MinecraftClient mc, List<Group> currentGroups,
                            int idleCol, int blinkCol, double pulse) {
        int cap = maxLabels.intValue();
        double centerX = o.w * 0.5;
        double centerY = o.h * 0.5;
        double playerY = mc.player.getY();
        List<LabelNode> nodes = new ArrayList<>();

        for (Group g : currentGroups) {
            if (nodes.size() >= cap) break;
            double[] p = o.project(g.cx, g.maxY + 1.35, g.cz);
            if (p == null || p[2] <= NEAR_Z || Double.isNaN(p[0]) || Double.isNaN(p[1])) continue;
            if (p[0] < -50 || p[0] > o.w + 50 || p[1] < -30 || p[1] > o.h + 30) continue;

            boolean hovered = Math.hypot(p[0] - centerX, p[1] - centerY) <= 38.0;
            int accent = g.active ? blinkCol : idleCol;
            String distStr = Math.round(g.dist) + "m";
            int count = g.blocks.size();
            String label = labelName(g);

            if (hovered) {
                String l1 = label + (count > 1 ? " ×" + count : "");
                String l2 = (g.active ? "ACTIVE (" + g.activeCount + ")" : "IDLE") + " · " + distStr;
                int dy = (int) Math.round(g.cy - playerY);
                String elev = dy > 1 ? ("▲ +" + dy + "m") : (dy < -1 ? ("▼ " + dy + "m") : "• level");
                String l3 = "XYZ " + g.anchorX + " " + g.anchorY + " " + g.anchorZ + "  " + elev;

                int w = Math.max(Gfx.width(l1), Math.max(Gfx.width(l2), Gfx.width(l3))) + 14;
                int h = 34;
                int bx = clampInt((int) Math.round(p[0] - w * 0.5), 4, Math.max(4, o.w - w - 4));
                int by = clampInt((int) Math.round(p[1] - h - 4), 4, Math.max(4, o.h - h - 4));
                nodes.add(new LabelNode(accent, g.active, p[0], p[1], true, bx, by, w, h, l1, l2, l3));
            } else {
                String status = g.active ? "● " : "";
                String l1 = status + label + (count > 1 ? " ×" + count : "") + " · " + distStr;
                int w = Gfx.width(l1) + 12;
                int h = 13;
                int bx = clampInt((int) Math.round(p[0] - w * 0.5), 4, Math.max(4, o.w - w - 4));
                int by = clampInt((int) Math.round(p[1] - h * 0.5), 4, Math.max(4, o.h - h - 4));
                nodes.add(new LabelNode(accent, g.active, p[0], p[1], false, bx, by, w, h, l1, "", ""));
            }
        }

        if (nodes.isEmpty()) return;

        // De-overlap vertical push pass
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

        for (int i = nodes.size() - 1; i >= 0; i--) {
            LabelNode n = nodes.get(i);
            float cx = n.x + n.w * 0.5f;
            float cy = n.y + n.h * 0.5f;

            if (Math.hypot(cx - n.anchorX, cy - n.anchorY) > (n.hovered ? 26 : 12)) {
                Gfx.smoothLine(ctx, n.anchorX, n.anchorY, cx, cy, Theme.alpha(n.accent, 0.45f), 1.0f);
                Gfx.rect(ctx, (int) Math.round(n.anchorX) - 1, (int) Math.round(n.anchorY) - 1, 2, 2,
                        Theme.alpha(n.accent, 0.90f));
            }

            float rimA = n.active ? (0.72f + 0.28f * (float) pulse) : (n.hovered ? 0.90f : 0.65f);
            Gfx.roundRect(ctx, n.x, n.y, n.w, n.h, 4, Theme.alpha(Theme.BG_MAIN, n.hovered ? 0.95f : 0.88f));
            Gfx.roundBorder(ctx, n.x, n.y, n.w, n.h, 4, Theme.alpha(n.accent, rimA));
            Gfx.rect(ctx, n.x + 2, n.y + 3, 2, n.h - 6, n.accent);

            if (n.hovered) {
                Gfx.text(ctx, n.line1, n.x + 7, n.y + 3, Theme.WHITE);
                Gfx.text(ctx, n.line2, n.x + 7, n.y + 13, n.active ? n.accent : Theme.SILVER);
                Gfx.text(ctx, n.line3, n.x + 7, n.y + 23, Theme.MUTED);
            } else {
                Gfx.text(ctx, n.line1, n.x + 7, n.y + 3, n.active ? n.accent : Theme.WHITE);
            }
        }
    }

    private void drawHud(DrawContext ctx, MinecraftClient mc, List<Group> currentGroups, int totalBlocks, int blinkCol) {
        int x = hudX.intValue();
        int y = hudY.intValue();
        int activeGroups = 0;
        for (Group g : currentGroups) {
            if (g.active) activeGroups++;
        }

        int rows = Math.min(5, currentGroups.size());
        String title = "REDSTONE";
        String meta = activeGroups > 0 ? (activeGroups + " ACTIVE") : (totalBlocks + " BLK");

        int minW = Gfx.width(title) + 18 + Gfx.width(meta);
        String[] lefts = new String[rows];
        String[] rights = new String[rows];
        boolean[] acts = new boolean[rows];

        double px = mc.player.getX();
        double pz = mc.player.getZ();

        for (int i = 0; i < rows; i++) {
            Group g = currentGroups.get(i);
            lefts[i] = labelName(g) + (g.blocks.size() > 1 ? " ×" + g.blocks.size() : "");
            rights[i] = (g.active ? "ON  " : "") + dirTo(g.cx - px, g.cz - pz) + " " + Math.round(g.dist) + "m";
            acts[i] = g.active;
            minW = Math.max(minW, Gfx.width(lefts[i]) + 18 + Gfx.width(rights[i]));
        }

        int w = Math.max(132, minW + 14);
        int h = 21 + (rows == 0 ? 12 : rows * 11 + 3);
        int cardAccent = activeGroups > 0 ? blinkCol : (0xFF000000 | (idleColor.rgb() & 0xFFFFFF));
        float bgAlpha = 0.84f + 0.12f * Theme.blend();

        Gfx.bubbleCard(ctx, x, y, w, h, 8, Theme.cardBg(bgAlpha), cardAccent);
        Gfx.text(ctx, title, x + 7, y + 5, Theme.WHITE);
        Gfx.textRight(ctx, meta, x + w - 7, y + 5, activeGroups > 0 ? blinkCol : Theme.MUTED);
        Gfx.rect(ctx, x + 6, y + 16, w - 12, 1, Theme.alpha(Theme.BORDER, 0.35f));

        if (rows == 0) {
            Gfx.text(ctx, "No redstone in " + radius.intValue() + "m", x + 7, y + 20, Theme.MUTED);
            return;
        }

        int ry = y + 20;
        for (int i = 0; i < rows; i++) {
            int barCol = acts[i] ? blinkCol : (0xFF000000 | (idleColor.rgb() & 0xFFFFFF));
            Gfx.rect(ctx, x + 6, ry + 1, 2, 8, barCol);
            Gfx.text(ctx, lefts[i], x + 11, ry, Theme.WHITE);
            Gfx.textRight(ctx, rights[i], x + w - 7, ry, acts[i] ? blinkCol : Theme.SILVER);
            ry += 11;
        }
    }

    private static String labelName(Group g) {
        if (g.hasRedstoneBlock) return "Redstone Blk";
        if (g.hasCrafter) return "Crafter";
        if (g.hasCraftingTable) return "Crafting Table";
        return g.leadKind.shortName;
    }

    private static String dirTo(double dx, double dz) {
        if (Math.hypot(dx, dz) < 1.0) return "•";
        double deg = Math.toDegrees(Math.atan2(dx, dz));
        if (deg >= -22.5 && deg < 22.5) return "S";
        if (deg >= 22.5 && deg < 67.5) return "SE";
        if (deg >= 67.5 && deg < 112.5) return "E";
        if (deg >= 112.5 && deg < 157.5) return "NE";
        if (deg >= 157.5 || deg < -157.5) return "N";
        if (deg >= -157.5 && deg < -112.5) return "NW";
        if (deg >= -112.5 && deg < -67.5) return "W";
        return "SW";
    }

    private static int clampInt(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
