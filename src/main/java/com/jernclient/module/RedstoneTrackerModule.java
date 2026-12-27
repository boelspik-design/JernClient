package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import com.jernclient.render.Gate;
import com.jernclient.render.HudOverlay;
import com.jernclient.render.WorldProjection;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.ColorSetting;
import com.jernclient.setting.ModeSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.Camera;
import net.minecraft.state.property.Properties;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.WorldChunk;
import org.joml.Vector4f;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * High-precision Redstone Tracker locked directly to WorldRenderer's live matrices via WorldProjection.
 * Features palette-skipped chunk scanning, Smart idle-bracket/active-glow rendering, exact sub-block
 * bounds, merged same-type cages, tapered tracers, crosshair-safe pills, and hovered rig framing.
 */
public final class RedstoneTrackerModule extends Module implements HudOverlay {
    private static final float NEAR_W = 0.05f;
    private static final float CLIP_MARGIN = 1.06f;
    private static final long SCAN_BUDGET_NS = 2_200_000L;
    private static final long FULL_RESCAN_NEAR_MS = 1_200L;
    private static final long FULL_RESCAN_FAR_MS = 4_000L;
    private static final int MAX_FILL_RECTS = 3600;
    private static final int MAX_FILL_BOXES = 72;
    private static final double MAX_FILL_DIST_SQ = 38.0 * 38.0;
    private static final double PRIORITY_FILL_DIST_SQ = 18.0 * 18.0;
    private static final double FLAT_DUST_HEIGHT = 0.08;
    private static final double FLAT_LOGIC_HEIGHT = 0.14;
    private static final double DETECTOR_HEIGHT = 0.375;

    private static final int[] DX6 = {1, -1, 0, 0, 0, 0};
    private static final int[] DY6 = {0, 0, 1, -1, 0, 0};
    private static final int[] DZ6 = {0, 0, 0, 0, 1, -1};

    private static final int[][] EDGES = {
            {0, 1}, {1, 2}, {2, 3}, {3, 0},
            {4, 5}, {5, 6}, {6, 7}, {7, 4},
            {0, 4}, {1, 5}, {2, 6}, {3, 7}
    };
    private static final int[][] EDGE_FACES = {
            {0, 2}, {0, 5}, {0, 3}, {0, 4},
            {1, 2}, {1, 5}, {1, 3}, {1, 4},
            {2, 4}, {2, 5}, {3, 5}, {3, 4}
    };
    private static final int[][] FACES = {
            {0, 1, 2, 3}, // -Y bottom
            {4, 5, 6, 7}, // +Y top
            {0, 1, 5, 4}, // -Z north
            {3, 2, 6, 7}, // +Z south
            {0, 3, 7, 4}, // -X west
            {1, 2, 6, 5}  // +X east
    };
    private static final float[] FACE_SHADE = {0.72f, 1.08f, 0.90f, 0.88f, 0.94f, 0.82f};

    private enum Cat {
        REDSTONE_BLOCK(0, 6, 0xFFF2F5FA, "Redstone Blk"),
        PISTONS(1, 5, 0xFF8BE4FF, "Piston"),
        OBSERVERS(2, 5, 0xFF7CF0FF, "Observer"),
        CRAFTERS(3, 5, 0xFFFFB454, "Crafter"),
        LOGIC(4, 4, 0xFFFFD875, "Logic"),
        DISPENSERS(5, 4, 0xFFD0D8E5, "Dispenser"),
        TRIGGERS(6, 3, 0xFFB5C3D6, "Trigger"),
        TORCHES(7, 2, 0xFFFF9B6A, "Torch/Lamp"),
        DUST(8, 2, 0xFFD9DEE7, "Dust"),
        HOPPERS(9, 2, 0xFF9AA7B8, "Hopper"),
        RAILS_SLIME(10, 2, 0xFF9EE6B2, "Rail/Slime"),
        CRAFTING_TABLES(11, 1, 0xFFC7B89E, "Crafting Table");

        final int bit;
        final int priority;
        final int codedColor;
        final String label;

        Cat(int bit, int priority, int codedColor, String label) {
            this.bit = 1 << bit;
            this.priority = priority;
            this.codedColor = codedColor;
            this.label = label;
        }
    }

    private static final Map<Block, Cat> REGISTRY = buildRegistry();

    private static Map<Block, Cat> buildRegistry() {
        Map<Block, Cat> m = new IdentityHashMap<>(64);
        m.put(Blocks.REDSTONE_BLOCK, Cat.REDSTONE_BLOCK);

        m.put(Blocks.PISTON, Cat.PISTONS);
        m.put(Blocks.STICKY_PISTON, Cat.PISTONS);
        m.put(Blocks.MOVING_PISTON, Cat.PISTONS);
        m.put(Blocks.PISTON_HEAD, Cat.PISTONS);
        m.put(Blocks.OBSERVER, Cat.OBSERVERS);

        m.put(Blocks.CRAFTER, Cat.CRAFTERS);
        m.put(Blocks.CRAFTING_TABLE, Cat.CRAFTING_TABLES);

        m.put(Blocks.REPEATER, Cat.LOGIC);
        m.put(Blocks.COMPARATOR, Cat.LOGIC);

        m.put(Blocks.DISPENSER, Cat.DISPENSERS);
        m.put(Blocks.DROPPER, Cat.DISPENSERS);

        m.put(Blocks.REDSTONE_WIRE, Cat.DUST);
        m.put(Blocks.HOPPER, Cat.HOPPERS);

        m.put(Blocks.REDSTONE_TORCH, Cat.TORCHES);
        m.put(Blocks.REDSTONE_WALL_TORCH, Cat.TORCHES);
        m.put(Blocks.REDSTONE_LAMP, Cat.TORCHES);
        m.put(Blocks.COPPER_BULB, Cat.TORCHES);
        m.put(Blocks.EXPOSED_COPPER_BULB, Cat.TORCHES);
        m.put(Blocks.WEATHERED_COPPER_BULB, Cat.TORCHES);
        m.put(Blocks.OXIDIZED_COPPER_BULB, Cat.TORCHES);
        m.put(Blocks.WAXED_COPPER_BULB, Cat.TORCHES);
        m.put(Blocks.WAXED_EXPOSED_COPPER_BULB, Cat.TORCHES);
        m.put(Blocks.WAXED_WEATHERED_COPPER_BULB, Cat.TORCHES);
        m.put(Blocks.WAXED_OXIDIZED_COPPER_BULB, Cat.TORCHES);

        m.put(Blocks.TARGET, Cat.TRIGGERS);
        m.put(Blocks.LEVER, Cat.TRIGGERS);
        m.put(Blocks.DAYLIGHT_DETECTOR, Cat.TRIGGERS);
        m.put(Blocks.SCULK_SENSOR, Cat.TRIGGERS);
        m.put(Blocks.CALIBRATED_SCULK_SENSOR, Cat.TRIGGERS);
        m.put(Blocks.TRIPWIRE_HOOK, Cat.TRIGGERS);
        m.put(Blocks.NOTE_BLOCK, Cat.TRIGGERS);
        m.put(Blocks.TRAPPED_CHEST, Cat.TRIGGERS);
        m.put(Blocks.IRON_DOOR, Cat.TRIGGERS);
        m.put(Blocks.IRON_TRAPDOOR, Cat.TRIGGERS);

        m.put(Blocks.SLIME_BLOCK, Cat.RAILS_SLIME);
        m.put(Blocks.HONEY_BLOCK, Cat.RAILS_SLIME);
        m.put(Blocks.POWERED_RAIL, Cat.RAILS_SLIME);
        m.put(Blocks.DETECTOR_RAIL, Cat.RAILS_SLIME);
        m.put(Blocks.ACTIVATOR_RAIL, Cat.RAILS_SLIME);
        return m;
    }

    // Per-type tracking switches
    private final BoolSetting tRedstoneBlock = add(new BoolSetting("Redstone Blocks", true));
    private final BoolSetting tPistons = add(new BoolSetting("Pistons & Observers", true));
    private final BoolSetting tLogic = add(new BoolSetting("Repeaters & Comp", true));
    private final BoolSetting tCrafters = add(new BoolSetting("Crafters", true));
    private final BoolSetting tCraftingTables = add(new BoolSetting("Crafting Tables", false));
    private final BoolSetting tDispensers = add(new BoolSetting("Dispensers & Drop", true));
    private final BoolSetting tDust = add(new BoolSetting("Redstone Dust", true));
    private final BoolSetting tTorches = add(new BoolSetting("Torches & Lamps", true));
    private final BoolSetting tTriggers = add(new BoolSetting("Triggers & Sensors", true));
    private final BoolSetting tHoppers = add(new BoolSetting("Hoppers", false));
    private final BoolSetting tRailsSlime = add(new BoolSetting("Rails & Slime", false));

    // Scan & render limits
    private final NumberSetting chunkRange = add(new NumberSetting("Range (chunks)", 6, 2, 12, 1));
    private final NumberSetting maxBoxes = add(new NumberSetting("Max Render Boxes", 220, 20, 400, 20));
    private final BoolSetting mergeBlocks = add(new BoolSetting("Merge Blocks", true));
    private final NumberSetting nearFade = add(new NumberSetting("Near Fade (m)", 2.2, 0.0, 5.0, 0.1));

    // Visual styling
    private final ModeSetting renderStyle = add(new ModeSetting("Style", "Smart", "Smart", "Clean Box", "Glow Box", "Brackets", "Wireframe"));
    private final ModeSetting fillMode = add(new ModeSetting("Fill Mode", "Active Only", "Active Only", "Subtle", "Off"));
    private final NumberSetting fillOpacity = add(new NumberSetting("Fill Opacity", 0.15, 0.03, 0.45, 0.01));
    private final NumberSetting lineWidth = add(new NumberSetting("Line Width", 1.2, 0.8, 2.8, 0.1));
    private final BoolSetting dimBackEdges = add(new BoolSetting("Dim Back Edges", true));
    private final ModeSetting colorMode = add(new ModeSetting("Color Mode", "Clean White", "Clean White", "Type Coded"));
    private final ColorSetting idleColor = add(new ColorSetting("Idle Color", 0xFFFFFFFF));
    private final ColorSetting activeColor = add(new ColorSetting("Active Color", 0xFFFF2A38));

    // Activation pulse detection
    private final BoolSetting blinkActive = add(new BoolSetting("Blink Active", true));
    private final ModeSetting blinkMode = add(new ModeSetting("Blink Trigger", "Smart Live", "Smart Live", "State Change", "Always Active"));
    private final NumberSetting blinkSpeed = add(new NumberSetting("Blink Speed", 4.5, 1.0, 12.0, 0.5));
    private final NumberSetting activeHoldSec = add(new NumberSetting("Active Hold (s)", 3.5, 0.5, 12.0, 0.5));

    // Tracers, labels & HUD
    private final BoolSetting showTracers = add(new BoolSetting("Tracers", true));
    private final ModeSetting tracerOrigin = add(new ModeSetting("Tracer Origin", "Bottom", "Bottom", "Crosshair", "Top"));
    private final BoolSetting hideBehindTracers = add(new BoolSetting("Hide Behind Tracers", true));
    private final BoolSetting activeTracersOnly = add(new BoolSetting("Active Tracers Only", false));
    private final NumberSetting maxTracers = add(new NumberSetting("Max Tracers", 3, 1, 12, 1));
    private final BoolSetting showLabels = add(new BoolSetting("Labels", true));
    private final NumberSetting maxLabels = add(new NumberSetting("Max Labels", 5, 1, 16, 1));
    private final BoolSetting showHud = add(new BoolSetting("Show HUD", true));
    private final NumberSetting hudX = add(new NumberSetting("HUD X", 6, 0, 1200, 4));
    private final NumberSetting hudY = add(new NumberSetting("HUD Y", 112, 0, 800, 4));

    private static final class BlockNode {
        final int x, y, z;
        final long key;
        final Cat cat;
        double ox0, oy0, oz0, ox1, oy1, oz1;
        boolean fullFootprint;
        boolean fullHeight;
        Block block;
        boolean powered;
        boolean liveActive;
        long activeUntilMs;
        long lastFlipMs;
        int recentFlips;
        int stamp;

        BlockNode(int x, int y, int z, long key, Cat cat, Block block, BlockState st, boolean powered) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.key = key;
            this.cat = cat;
            this.block = block;
            this.powered = powered;
            updateShape(block, st);
        }

        void updateShape(Block b, BlockState st) {
            if (b == Blocks.REDSTONE_WIRE || b == Blocks.POWERED_RAIL
                    || b == Blocks.DETECTOR_RAIL || b == Blocks.ACTIVATOR_RAIL) {
                ox0 = 0.0; oy0 = 0.0; oz0 = 0.0;
                ox1 = 1.0; oy1 = FLAT_DUST_HEIGHT; oz1 = 1.0;
                fullFootprint = true;
                fullHeight = false;
            } else if (b == Blocks.REPEATER || b == Blocks.COMPARATOR) {
                ox0 = 0.0; oy0 = 0.0; oz0 = 0.0;
                ox1 = 1.0; oy1 = FLAT_LOGIC_HEIGHT; oz1 = 1.0;
                fullFootprint = true;
                fullHeight = false;
            } else if (b == Blocks.DAYLIGHT_DETECTOR) {
                ox0 = 0.0; oy0 = 0.0; oz0 = 0.0;
                ox1 = 1.0; oy1 = DETECTOR_HEIGHT; oz1 = 1.0;
                fullFootprint = true;
                fullHeight = false;
            } else if (b == Blocks.REDSTONE_TORCH) {
                ox0 = 0.36; oy0 = 0.0; oz0 = 0.36;
                ox1 = 0.64; oy1 = 0.66; oz1 = 0.64;
                fullFootprint = false;
                fullHeight = false;
            } else if (b == Blocks.REDSTONE_WALL_TORCH && st != null && st.contains(Properties.HORIZONTAL_FACING)) {
                Direction d = st.get(Properties.HORIZONTAL_FACING);
                switch (d) {
                    case NORTH -> { ox0 = 0.34; oy0 = 0.19; oz0 = 0.66; ox1 = 0.66; oy1 = 0.81; oz1 = 1.00; }
                    case SOUTH -> { ox0 = 0.34; oy0 = 0.19; oz0 = 0.00; ox1 = 0.66; oy1 = 0.81; oz1 = 0.34; }
                    case WEST  -> { ox0 = 0.66; oy0 = 0.19; oz0 = 0.34; ox1 = 1.00; oy1 = 0.81; oz1 = 0.66; }
                    case EAST  -> { ox0 = 0.00; oy0 = 0.19; oz0 = 0.34; ox1 = 0.34; oy1 = 0.81; oz1 = 0.66; }
                    default    -> { ox0 = 0.32; oy0 = 0.19; oz0 = 0.32; ox1 = 0.68; oy1 = 0.81; oz1 = 0.68; }
                }
                fullFootprint = false;
                fullHeight = false;
            } else {
                ox0 = 0.0; oy0 = 0.0; oz0 = 0.0;
                ox1 = 1.0; oy1 = 1.0; oz1 = 1.0;
                fullFootprint = true;
                fullHeight = true;
            }
        }
    }

    private static final class ChunkRecord {
        final long chunkKey;
        final int cx, cz;
        final Map<Long, BlockNode> nodeMap = new HashMap<>();
        final List<BlockNode> nodes = new ArrayList<>();
        final List<RenderBox> boxes = new ArrayList<>();
        boolean fullScanned;
        boolean dirtyMesh = true;
        long lastFullScanMs;

        ChunkRecord(long chunkKey, int cx, int cz) {
            this.chunkKey = chunkKey;
            this.cx = cx;
            this.cz = cz;
        }
    }

    private static final class RenderBox {
        final double x0, y0, z0, x1, y1, z1;
        final Cat cat;
        final boolean flat;
        final boolean narrow;
        final boolean active;
        double distSq;
        boolean allowFill;

        RenderBox(double x0, double y0, double z0, double x1, double y1, double z1,
                  Cat cat, boolean flat, boolean narrow, boolean active) {
            this.x0 = x0; this.y0 = y0; this.z0 = z0;
            this.x1 = x1; this.y1 = y1; this.z1 = z1;
            this.cat = cat;
            this.flat = flat;
            this.narrow = narrow;
            this.active = active;
        }
    }

    private static final class Contraption {
        final boolean tableOnly;
        int totalBlocks;
        int rbCount, pistonCount, observerCount, crafterCount, logicCount, dispenserCount, dustCount, tableCount, hopperCount, otherCount;
        int activeCount;
        boolean active;
        boolean clock;
        long lastFlipMs;
        double cx, cy, cz;
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        int anchorX, anchorY, anchorZ;
        Cat leadCat = Cat.CRAFTING_TABLES;
        double dist;
        String title = "";
        String breakdown = "";

        Contraption(boolean tableOnly) {
            this.tableOnly = tableOnly;
        }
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

    /**
     * Exact homogeneous clip-space projector backed by WorldProjection (live WorldRenderer matrices).
     * Automatically falls back to Camera yaw/pitch + options.getFov() only if the mixin is absent.
     */
    private static final class Cam {
        boolean usingMatrix;
        double cx, cy, cz;
        // Fallback basis (used solely when !WorldProjection.isValid())
        double fx, fy, fz, rx, rz, ux, uy, uz;
        double invTanHalf, invTanHalfAspect;

        int w, h;
        double halfW, halfH;
        int fillRectBudget;

        final Vector4f[] clip8 = new Vector4f[8];
        final Vector4f[] clipA = new Vector4f[8];
        final Vector4f[] clipB = new Vector4f[8];
        final Vector4f tmpV0 = new Vector4f();
        final double[] sx8 = new double[8];
        final double[] sy8 = new double[8];
        final double[] polyX = new double[8];
        final double[] polyY = new double[8];
        final boolean[] front = new boolean[6];

        Cam() {
            for (int i = 0; i < 8; i++) {
                clip8[i] = new Vector4f();
                clipA[i] = new Vector4f();
                clipB[i] = new Vector4f();
            }
        }

        boolean init(MinecraftClient mc) {
            this.w = mc.getWindow().getScaledWidth();
            this.h = mc.getWindow().getScaledHeight();
            if (w <= 0 || h <= 0) return false;
            this.halfW = w * 0.5;
            this.halfH = h * 0.5;
            this.fillRectBudget = MAX_FILL_RECTS;

            if (WorldProjection.isValid()) {
                this.usingMatrix = true;
                this.cx = WorldProjection.camX();
                this.cy = WorldProjection.camY();
                this.cz = WorldProjection.camZ();
                return finite(cx) && finite(cy) && finite(cz);
            }

            // Fallback when WorldRendererMatrixMixin isn't registered yet
            Camera camera = mc.gameRenderer.getCamera();
            if (camera == null || !camera.isReady()) return false;
            Vec3d pos = camera.getCameraPos();
            if (!finite(pos.x) || !finite(pos.y) || !finite(pos.z)) return false;

            this.usingMatrix = false;
            this.cx = pos.x;
            this.cy = pos.y;
            this.cz = pos.z;

            double yaw = Math.toRadians(camera.getYaw());
            double pitch = Math.toRadians(camera.getPitch());
            this.fx = -Math.sin(yaw) * Math.cos(pitch);
            this.fy = -Math.sin(pitch);
            this.fz = Math.cos(yaw) * Math.cos(pitch);
            this.rx = -Math.cos(yaw);
            this.rz = -Math.sin(yaw);
            this.ux = -rz * fy;
            this.uy = rz * fx - rx * fz;
            this.uz = rx * fy;

            double fovDeg = Math.max(30.0, Math.min(130.0, mc.options.getFov().getValue()));
            double tanHalf = Math.tan(Math.toRadians(fovDeg) * 0.5);
            double aspect = w / (double) Math.max(1, h);
            this.invTanHalf = 1.0 / tanHalf;
            this.invTanHalfAspect = 1.0 / (tanHalf * aspect);
            return true;
        }

        void toClip(double wx, double wy, double wz, Vector4f out) {
            if (usingMatrix) {
                WorldProjection.toClip(wx, wy, wz, out);
                return;
            }
            double dx = wx - cx, dy = wy - cy, dz = wz - cz;
            double pz = dx * fx + dy * fy + dz * fz;
            double px = dx * rx + dz * rz;
            double py = dx * ux + dy * uy + dz * uz;
            out.set(
                    (float) (px * invTanHalfAspect),
                    (float) (py * invTanHalf),
                    (float) (pz - 2.0 * NEAR_W),
                    (float) pz
            );
        }

        boolean projectTo(double wx, double wy, double wz, double[] out) {
            toClip(wx, wy, wz, tmpV0);
            if (tmpV0.w < NEAR_W || (tmpV0.z + tmpV0.w) < 0f) return false;
            float invW = 1.0f / tmpV0.w;
            double sx = (tmpV0.x * invW * 0.5 + 0.5) * w;
            double sy = (0.5 - tmpV0.y * invW * 0.5) * h;
            if (!finite(sx) || !finite(sy)) return false;
            out[0] = sx;
            out[1] = sy;
            out[2] = tmpV0.w;
            return true;
        }

        private void drawClipped2D(DrawContext ctx, double sx0, double sy0, double sx1, double sy1, int col, float thick) {
            if (((col >>> 24) & 0xFF) < 3) return;
            if (!finite(sx0) || !finite(sy0) || !finite(sx1) || !finite(sy1)) return;
            double pad = Math.max(2.0, thick + 1.0);
            double minX = -pad, maxX = w + pad, minY = -pad, maxY = h + pad;
            double dx = sx1 - sx0, dy = sy1 - sy0;
            double t0 = 0.0, t1 = 1.0;

            if (Math.abs(dx) < 1e-9) {
                if (sx0 < minX || sx0 > maxX) return;
            } else {
                double r0 = (minX - sx0) / dx, r1 = (maxX - sx0) / dx;
                if (dx > 0.0) { if (r0 > t0) t0 = r0; if (r1 < t1) t1 = r1; }
                else { if (r1 > t0) t0 = r1; if (r0 < t1) t1 = r0; }
                if (t0 > t1) return;
            }
            if (Math.abs(dy) < 1e-9) {
                if (sy0 < minY || sy0 > maxY) return;
            } else {
                double r0 = (minY - sy0) / dy, r1 = (maxY - sy0) / dy;
                if (dy > 0.0) { if (r0 > t0) t0 = r0; if (r1 < t1) t1 = r1; }
                else { if (r1 > t0) t0 = r1; if (r0 < t1) t1 = r0; }
                if (t0 > t1) return;
            }
            double cx0 = sx0 + dx * t0, cy0 = sy0 + dy * t0;
            double cx1 = sx0 + dx * t1, cy1 = sy0 + dy * t1;
            if (Math.hypot(cx1 - cx0, cy1 - cy0) < 0.6) return;
            Gfx.smoothLine(ctx, cx0, cy0, cx1, cy1, col, thick);
        }

        private static boolean clipPlane(float d0, float d1, float[] range) {
            if (d0 < 0f && d1 < 0f) return false;
            if (d0 < 0f) {
                float t = d0 / (d0 - d1);
                if (t > range[0]) range[0] = t;
            } else if (d1 < 0f) {
                float t = d0 / (d0 - d1);
                if (t < range[1]) range[1] = t;
            }
            return range[0] <= range[1];
        }

        private void drawClippedSegment(DrawContext ctx, Vector4f a, Vector4f b, int col, float thick) {
            if (((col >>> 24) & 0xFF) < 3) return;
            float[] range = {0f, 1f};
            if (!clipPlane(a.w - NEAR_W, b.w - NEAR_W, range)) return;
            if (!clipPlane(a.z + a.w, b.z + b.w, range)) return;
            if (!clipPlane(a.x + CLIP_MARGIN * a.w, b.x + CLIP_MARGIN * b.w, range)) return;
            if (!clipPlane(CLIP_MARGIN * a.w - a.x, CLIP_MARGIN * b.w - b.x, range)) return;
            if (!clipPlane(a.y + CLIP_MARGIN * a.w, b.y + CLIP_MARGIN * b.w, range)) return;
            if (!clipPlane(CLIP_MARGIN * a.w - a.y, CLIP_MARGIN * b.w - b.y, range)) return;

            float t0 = range[0], t1 = range[1];
            float aw = a.w + (b.w - a.w) * t0;
            float bw = a.w + (b.w - a.w) * t1;
            if (aw < NEAR_W || bw < NEAR_W) return;

            float ax = a.x + (b.x - a.x) * t0;
            float ay = a.y + (b.y - a.y) * t0;
            float bx = a.x + (b.x - a.x) * t1;
            float by = a.y + (b.y - a.y) * t1;

            double sx0 = (ax / aw * 0.5 + 0.5) * w;
            double sy0 = (0.5 - ay / aw * 0.5) * h;
            double sx1 = (bx / bw * 0.5 + 0.5) * w;
            double sy1 = (0.5 - by / bw * 0.5) * h;
            if (!finite(sx0) || !finite(sy0) || !finite(sx1) || !finite(sy1)) return;
            if (Math.hypot(sx1 - sx0, sy1 - sy0) < 0.6) return;
            Gfx.smoothLine(ctx, sx0, sy0, sx1, sy1, col, thick);
        }

        private void drawLineWorld(DrawContext ctx, double x0, double y0, double z0,
                                   double x1, double y1, double z1, int col, float thick) {
            toClip(x0, y0, z0, clipA[0]);
            toClip(x1, y1, z1, clipA[1]);
            drawClippedSegment(ctx, clipA[0], clipA[1], col, thick);
        }

        void drawTracer(DrawContext ctx, String origin, double wx, double wy, double wz,
                        int col, float alphaBase, float thick, boolean hideBehind, boolean showDot) {
            if (alphaBase < 0.02f) return;
            toClip(wx, wy, wz, tmpV0);
            boolean behind = tmpV0.w < NEAR_W || (tmpV0.z + tmpV0.w) < 0f;
            if (behind && hideBehind) return;

            double ox = halfW;
            double oy = "Bottom".equals(origin) ? (h - 2.0) : ("Top".equals(origin) ? 2.0 : halfH);
            double tx, ty;
            boolean onScreen = false;
            if (!behind) {
                float invW = 1.0f / tmpV0.w;
                tx = (tmpV0.x * invW * 0.5 + 0.5) * w;
                ty = (0.5 - tmpV0.y * invW * 0.5) * h;
                onScreen = tx >= 6 && tx <= w - 6 && ty >= 6 && ty <= h - 6;
            } else {
                double len = Math.hypot(tmpV0.x, tmpV0.y);
                if (len < 1e-4) { tx = halfW; ty = h + 64.0; }
                else {
                    double span = w + h;
                    tx = halfW + (tmpV0.x / len) * span;
                    ty = halfH + (tmpV0.y / len) * span;
                }
            }
            if (!finite(tx) || !finite(ty)) return;

            // Tapered 6-segment ramp fades softly out of the origin edge instead of stabbing the HUD
            final int steps = 6;
            double dx = tx - ox, dy = ty - oy;
            for (int i = 0; i < steps; i++) {
                float t0 = i / (float) steps;
                float t1 = (i + 1) / (float) steps;
                float segA = alphaBase * (0.08f + 0.92f * (t1 * t1));
                int sc = Theme.alpha(col, segA);
                float st = thick * (0.65f + 0.35f * t1);
                drawClipped2D(ctx, ox + dx * t0, oy + dy * t0, ox + dx * t1, oy + dy * t1, sc, st);
            }
            if (showDot && onScreen) {
                int ix = (int) Math.round(tx);
                int iy = (int) Math.round(ty);
                Gfx.rect(ctx, ix - 2, iy - 2, 4, 4, Theme.alpha(0xFF000000, alphaBase * 0.55f));
                Gfx.rect(ctx, ix - 1, iy - 1, 2, 2, Theme.alpha(col, Math.min(1.0f, alphaBase * 1.4f)));
            }
        }

        void drawBox(DrawContext ctx, RenderBox b, boolean doFill, boolean bracketsOnly, boolean glow,
                     boolean depthCue, int fillCol, int outCol, float thick) {
            double pad = b.narrow ? 0.0 : 0.003;
            double x0 = b.x0 - pad, y0 = b.y0 - pad, z0 = b.z0 - pad;
            double x1 = b.x1 + pad, y1 = b.y1 + pad, z1 = b.z1 + pad;

            int allOut = 0x3F;
            boolean anyIn = false, allIn = true;
            double minX = Double.POSITIVE_INFINITY, maxX = Double.NEGATIVE_INFINITY;
            double minY = Double.POSITIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;

            for (int i = 0; i < 8; i++) {
                double bx = (i == 1 || i == 2 || i == 5 || i == 6) ? x1 : x0;
                double by = (i >= 4) ? y1 : y0;
                double bz = (i == 2 || i == 3 || i == 6 || i == 7) ? z1 : z0;
                Vector4f v = clip8[i];
                toClip(bx, by, bz, v);

                int m = 0;
                if (v.w < NEAR_W) m |= 1;
                if (v.z + v.w < 0f) m |= 2;
                if (v.x < -CLIP_MARGIN * v.w) m |= 4;
                if (v.x > CLIP_MARGIN * v.w) m |= 8;
                if (v.y < -CLIP_MARGIN * v.w) m |= 16;
                if (v.y > CLIP_MARGIN * v.w) m |= 32;
                allOut &= m;

                if (v.w >= NEAR_W && (v.z + v.w) >= 0f) {
                    anyIn = true;
                    float invW = 1.0f / v.w;
                    double sx = (v.x * invW * 0.5 + 0.5) * w;
                    double sy = (0.5 - v.y * invW * 0.5) * h;
                    sx8[i] = sx; sy8[i] = sy;
                    if (sx < minX) minX = sx;
                    if (sx > maxX) maxX = sx;
                    if (sy < minY) minY = sy;
                    if (sy > maxY) maxY = sy;
                } else {
                    allIn = false;
                }
            }

            if (allOut != 0 || !anyIn) return;
            if (allIn && (maxX < -2 || minX > w + 2 || maxY < -2 || minY > h + 2)) return;

            int outA = (outCol >>> 24) & 0xFF;
            if (allIn && (maxX - minX) < 3.0 && (maxY - minY) < 3.0) {
                if (outA < 3) return;
                int ix = Math.max(0, (int) Math.floor(minX));
                int iy = Math.max(0, (int) Math.floor(minY));
                if (ix < w && iy < h) {
                    int iw = Math.max(2, Math.min(w, (int) Math.ceil(maxX)) - ix);
                    int ih = Math.max(2, Math.min(h, (int) Math.ceil(maxY)) - iy);
                    Gfx.rect(ctx, ix, iy, Math.min(iw, w - ix), Math.min(ih, h - iy), outCol);
                }
                return;
            }

            front[0] = (y0 - cy) > 0.0;
            front[1] = (y1 - cy) < 0.0;
            front[2] = (z0 - cz) > 0.0;
            front[3] = (z1 - cz) < 0.0;
            front[4] = (x0 - cx) > 0.0;
            front[5] = (x1 - cx) < 0.0;

            if (doFill && fillRectBudget > 0 && ((fillCol >>> 24) & 0xFF) >= 3) {
                for (int f = 0; f < 6; f++) {
                    if (b.flat && f == 0) continue;
                    if (front[f] && fillRectBudget > 0) {
                        fillClippedFaceInset(ctx, FACES[f], Theme.alpha(fillCol, FACE_SHADE[f]));
                    }
                }
            }

            if (outA < 3) return;

            if (bracketsOnly) {
                double spanX = x1 - x0, spanY = y1 - y0, spanZ = z1 - z0;
                double lx = clampD(spanX * 0.24, b.narrow ? 0.07 : 0.16, Math.min(0.85, spanX * 0.42));
                double ly = clampD(spanY * 0.28, b.flat ? 0.04 : (b.narrow ? 0.10 : 0.16), Math.min(0.85, spanY * 0.44));
                double lz = clampD(spanZ * 0.24, b.narrow ? 0.07 : 0.16, Math.min(0.85, spanZ * 0.42));
                for (int c = 0; c < 8; c++) {
                    double bx = (c == 1 || c == 2 || c == 5 || c == 6) ? x1 : x0;
                    double by = (c >= 4) ? y1 : y0;
                    double bz = (c == 2 || c == 3 || c == 6 || c == 7) ? z1 : z0;
                    double sx = (c == 1 || c == 2 || c == 5 || c == 6) ? -lx : lx;
                    double sy = (c >= 4) ? -ly : ly;
                    double sz = (c == 2 || c == 3 || c == 6 || c == 7) ? -lz : lz;
                    drawLineWorld(ctx, bx, by, bz, bx + sx, by, bz, outCol, thick);
                    drawLineWorld(ctx, bx, by, bz, bx, by + sy, bz, outCol, thick);
                    drawLineWorld(ctx, bx, by, bz, bx, by, bz + sz, outCol, thick);
                }
                return;
            }

            int backCol = Theme.alpha(outCol, 0.30f);
            int innerCol = Theme.alpha(outCol, 0.72f);
            int glowCol = glow ? Theme.alpha(outCol, 0.19f) : 0;
            float backThick = Math.max(0.7f, thick * 0.78f);
            float innerThick = Math.max(0.8f, thick * 0.90f);

            // Pass 0: back creases, Pass 1: inner front creases, Pass 2: crisp outer silhouette (+ optional glow)
            for (int pass = 0; pass < 3; pass++) {
                for (int i = 0; i < 12; i++) {
                    boolean f0 = front[EDGE_FACES[i][0]];
                    boolean f1 = front[EDGE_FACES[i][1]];
                    int edgePass = depthCue ? ((f0 != f1) ? 2 : (f0 ? 1 : 0)) : 2;
                    if (edgePass != pass) continue;

                    int a = EDGES[i][0], k = EDGES[i][1];
                    int col = (pass == 0) ? backCol : (pass == 1 ? innerCol : outCol);
                    float et = (pass == 0) ? backThick : (pass == 1 ? innerThick : thick);

                    if (glow && pass == 2) {
                        drawBoxEdge(ctx, a, k, glowCol, thick + 1.8f);
                    }
                    drawBoxEdge(ctx, a, k, col, et);
                }
            }
        }

        private void drawBoxEdge(DrawContext ctx, int a, int k, int col, float thick) {
            Vector4f va = clip8[a], vk = clip8[k];
            if (va.w >= NEAR_W && (va.z + va.w) >= 0f && vk.w >= NEAR_W && (vk.z + vk.w) >= 0f) {
                drawClipped2D(ctx, sx8[a], sy8[a], sx8[k], sy8[k], col, thick);
            } else {
                drawClippedSegment(ctx, va, vk, col, thick);
            }
        }

        private static int clipPolyNear(Vector4f[] in, int inCount, Vector4f[] out, boolean checkZPlane) {
            if (inCount < 3) return 0;
            int outCount = 0;
            Vector4f prev = in[inCount - 1];
            float prevD = checkZPlane ? (prev.z + prev.w) : (prev.w - NEAR_W);
            boolean prevIn = prevD >= 0f;

            for (int i = 0; i < inCount; i++) {
                Vector4f cur = in[i];
                float curD = checkZPlane ? (cur.z + cur.w) : (cur.w - NEAR_W);
                boolean curIn = curD >= 0f;

                if (curIn) {
                    if (!prevIn) {
                        float t = prevD / (prevD - curD);
                        lerpVec(prev, cur, t, out[outCount++]);
                    }
                    out[outCount++].set(cur);
                } else if (prevIn) {
                    float t = prevD / (prevD - curD);
                    lerpVec(prev, cur, t, out[outCount++]);
                }
                prev = cur;
                prevD = curD;
                prevIn = curIn;
            }
            return outCount;
        }

        private static void lerpVec(Vector4f a, Vector4f b, float t, Vector4f out) {
            out.set(
                    a.x + (b.x - a.x) * t,
                    a.y + (b.y - a.y) * t,
                    a.z + (b.z - a.z) * t,
                    a.w + (b.w - a.w) * t
            );
        }

        /** Near-plane clipped scanline fill strictly inset via ceil/floor with vertical rectangle run-merging. */
        private void fillClippedFaceInset(DrawContext ctx, int[] face, int color) {
            for (int i = 0; i < 4; i++) clipA[i].set(clip8[face[i]]);
            int n = clipPolyNear(clipA, 4, clipB, false);
            if (n < 3) return;
            n = clipPolyNear(clipB, n, clipA, true);
            if (n < 3) return;

            double minX = Double.POSITIVE_INFINITY, maxX = Double.NEGATIVE_INFINITY;
            double minY = Double.POSITIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
            for (int i = 0; i < n; i++) {
                Vector4f v = clipA[i];
                if (v.w < NEAR_W) return;
                float invW = 1.0f / v.w;
                double sx = (v.x * invW * 0.5 + 0.5) * w;
                double sy = (0.5 - v.y * invW * 0.5) * h;
                if (!finite(sx) || !finite(sy)) return;
                polyX[i] = sx; polyY[i] = sy;
                if (sx < minX) minX = sx;
                if (sx > maxX) maxX = sx;
                if (sy < minY) minY = sy;
                if (sy > maxY) maxY = sy;
            }
            if (maxX <= 0.0 || minX >= w || maxY <= 0.0 || minY >= h) return;

            int yStart = Math.max(0, (int) Math.ceil(minY));
            int yEnd = Math.min(h - 1, (int) Math.floor(maxY));
            if (yStart > yEnd) return;

            int runX = 0, runY = 0, runW = 0, runH = 0;
            for (int y = yStart; y <= yEnd; y++) {
                double yc = y + 0.5;
                double xL = Double.POSITIVE_INFINITY, xR = Double.NEGATIVE_INFINITY;
                int j = n - 1;
                for (int i = 0; i < n; i++) {
                    double yi = polyY[i], yj = polyY[j];
                    if ((yi <= yc && yj > yc) || (yj <= yc && yi > yc)) {
                        double xi = polyX[i] + (yc - yi) / (yj - yi) * (polyX[j] - polyX[i]);
                        if (xi < xL) xL = xi;
                        if (xi > xR) xR = xi;
                    }
                    j = i;
                }
                if (xR > xL) {
                    int ix0 = Math.max(0, (int) Math.ceil(xL));
                    int ix1 = Math.min(w, (int) Math.floor(xR));
                    int rw = ix1 - ix0;
                    if (rw > 0) {
                        if (runH > 0 && y == runY + runH && ix0 == runX && rw == runW) {
                            runH++;
                        } else {
                            if (runH > 0) {
                                Gfx.rect(ctx, runX, runY, runW, runH, color);
                                fillRectBudget--;
                                if (fillRectBudget <= 0) return;
                            }
                            runX = ix0; runY = y; runW = rw; runH = 1;
                        }
                    }
                }
            }
            if (runH > 0 && fillRectBudget > 0) {
                Gfx.rect(ctx, runX, runY, runW, runH, color);
                fillRectBudget--;
            }
        }
    }

    private final Cam cam = new Cam();
    private final double[] projCenterTmp = new double[3];
    private final double[] projTopTmp = new double[3];
    private final BlockPos.Mutable posTmp = new BlockPos.Mutable();
    private final BlockPos.Mutable nbTmp = new BlockPos.Mutable();

    private final Map<Long, ChunkRecord> chunks = new HashMap<>();
    private final List<int[]> spiralOffsets = new ArrayList<>();
    private final List<BlockNode> newPushedTmp = new ArrayList<>();

    private List<RenderBox> renderBoxes = new ArrayList<>();
    private List<Contraption> contraptions = new ArrayList<>();

    private World lastWorld = null;
    private int lastToggleMask = -1;
    private Predicate<BlockState> scanPredicate = st -> false;
    private int lastChunkRange = -1;
    private int lastBlinkMode = -1;
    private boolean lastMergeMode = true;
    private int scanCursor = 0;
    private int scanStamp = 0;
    private int tickCounter = 0;
    private int scannedCount = 0;
    private int loadedInRange = 0;
    private boolean clustersDirty = true;

    private boolean lastCamValid = false;
    private double lastCamX, lastCamY, lastCamZ;

    public RedstoneTrackerModule() {
        super("Redstone Tracker",
                "Matrix-locked redstone tracker with palette-skipped scanning, Smart idle brackets, active pulse glow, and tapered tracers.",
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
        chunks.clear();
        renderBoxes.clear();
        contraptions.clear();
        scanCursor = 0;
        scanStamp = 0;
        tickCounter = 0;
        scannedCount = 0;
        loadedInRange = 0;
        clustersDirty = true;
        lastWorld = null;
        lastToggleMask = -1;
        scanPredicate = st -> false;
        lastBlinkMode = -1;
        lastMergeMode = mergeBlocks.get();
        lastCamValid = false;
    }

    private int currentToggleMask() {
        int m = 0;
        if (tRedstoneBlock.get()) m |= Cat.REDSTONE_BLOCK.bit;
        if (tPistons.get()) m |= Cat.PISTONS.bit | Cat.OBSERVERS.bit;
        if (tLogic.get()) m |= Cat.LOGIC.bit;
        if (tCrafters.get()) m |= Cat.CRAFTERS.bit;
        if (tCraftingTables.get()) m |= Cat.CRAFTING_TABLES.bit;
        if (tDispensers.get()) m |= Cat.DISPENSERS.bit;
        if (tDust.get()) m |= Cat.DUST.bit;
        if (tTorches.get()) m |= Cat.TORCHES.bit;
        if (tTriggers.get()) m |= Cat.TRIGGERS.bit;
        if (tHoppers.get()) m |= Cat.HOPPERS.bit;
        if (tRailsSlime.get()) m |= Cat.RAILS_SLIME.bit;
        return m;
    }

    private int currentBlinkModeId() {
        if (blinkMode.is("Always Active")) return 2;
        if (blinkMode.is("State Change")) return 1;
        return 0;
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

        int mask = currentToggleMask();
        int range = chunkRange.intValue();
        int bMode = currentBlinkModeId();
        boolean doMerge = mergeBlocks.get();
        long holdMs = Math.round(activeHoldSec.get() * 1000.0);
        long now = System.currentTimeMillis();
        ChunkPos pc = mc.player.getChunkPos();
        boolean immediateWarmup = false;

        if (mask != lastToggleMask) {
            lastToggleMask = mask;
            final int fm = mask;
            scanPredicate = st -> {
                if (st.isAir()) return false;
                Cat c = REGISTRY.get(st.getBlock());
                return c != null && (fm & c.bit) != 0;
            };
            chunks.clear();
            renderBoxes.clear();
            contraptions.clear();
            scanCursor = 0;
            clustersDirty = true;
            immediateWarmup = true;
        }
        if (bMode != lastBlinkMode) {
            lastBlinkMode = bMode;
            for (ChunkRecord rec : chunks.values()) rec.dirtyMesh = true;
            clustersDirty = true;
        }
        if (doMerge != lastMergeMode) {
            lastMergeMode = doMerge;
            for (ChunkRecord rec : chunks.values()) rec.dirtyMesh = true;
            clustersDirty = true;
        }
        if (range != lastChunkRange) {
            lastChunkRange = range;
            rebuildSpiral(range);
            scanCursor = 0;
        }
        if (mask == 0) {
            renderBoxes.clear();
            contraptions.clear();
            return;
        }

        boolean changed = chunks.entrySet().removeIf(e -> {
            ChunkRecord r = e.getValue();
            return Math.abs(r.cx - pc.x) > range || Math.abs(r.cz - pc.z) > range
                    || !mc.world.isChunkLoaded(r.cx, r.cz);
        });

        // Warm up immediate 3x3 chunks immediately on toggle/enable
        if (immediateWarmup) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    int cx = pc.x + dx;
                    int cz = pc.z + dz;
                    if (!mc.world.isChunkLoaded(cx, cz)) continue;
                    long ck = ChunkPos.toLong(cx, cz);
                    ChunkRecord rec = new ChunkRecord(ck, cx, cz);
                    chunks.put(ck, rec);
                    scanChunkFull(mc.world, mc.world.getChunk(cx, cz), rec, mask, bMode, holdMs, now);
                    rec.fullScanned = true;
                    rec.lastFullScanMs = now;
                    rec.dirtyMesh = true;
                    changed = true;
                }
            }
        }

        int loaded = 0;
        int fullDone = 0;
        for (int[] off : spiralOffsets) {
            int cx = pc.x + off[0];
            int cz = pc.z + off[1];
            if (!mc.world.isChunkLoaded(cx, cz)) continue;
            loaded++;
            long ck = ChunkPos.toLong(cx, cz);
            ChunkRecord rec = chunks.get(ck);
            if (rec == null) {
                rec = new ChunkRecord(ck, cx, cz);
                chunks.put(ck, rec);
                if (discoverBlockEntities(mc.world.getChunk(cx, cz), rec, mask, bMode, now)) {
                    rec.dirtyMesh = true;
                    changed = true;
                }
            }
            if (rec.fullScanned) fullDone++;
        }
        loadedInRange = loaded;
        scannedCount = fullDone;

        // Every tick for immediate 3x3 (catches 2-tick observer pulses), 2 ticks near, 6 ticks outer
        tickCounter++;
        boolean verifyNear = (tickCounter % 2 == 0);
        boolean verifyFar = (tickCounter % 6 == 0);
        for (ChunkRecord rec : chunks.values()) {
            int cDist = Math.max(Math.abs(rec.cx - pc.x), Math.abs(rec.cz - pc.z));
            if (cDist <= 1 || (cDist <= 3 && verifyNear) || verifyFar) {
                if (verifyChunkNodes(mc.world, rec, mask, bMode, holdMs, now)) {
                    rec.dirtyMesh = true;
                    changed = true;
                }
            }
        }

        // Budgeted spiral full-height scan across loaded chunks
        long deadline = System.nanoTime() + SCAN_BUDGET_NS;
        int total = spiralOffsets.size();
        int checked = 0;
        while (checked < total && System.nanoTime() < deadline) {
            int[] off = spiralOffsets.get(scanCursor);
            scanCursor = (scanCursor + 1) % total;
            checked++;

            int cx = pc.x + off[0];
            int cz = pc.z + off[1];
            if (!mc.world.isChunkLoaded(cx, cz)) continue;

            long ck = ChunkPos.toLong(cx, cz);
            ChunkRecord rec = chunks.get(ck);
            if (rec == null) {
                rec = new ChunkRecord(ck, cx, cz);
                chunks.put(ck, rec);
            }
            int cDist = Math.max(Math.abs(off[0]), Math.abs(off[1]));
            long interval = cDist <= 2 ? FULL_RESCAN_NEAR_MS : FULL_RESCAN_FAR_MS;
            if (rec.fullScanned && (now - rec.lastFullScanMs) < interval) continue;

            if (scanChunkFull(mc.world, mc.world.getChunk(cx, cz), rec, mask, bMode, holdMs, now)) {
                rec.dirtyMesh = true;
                changed = true;
            }
            rec.fullScanned = true;
            rec.lastFullScanMs = now;
        }

        for (ChunkRecord rec : chunks.values()) {
            if (rec.dirtyMesh) {
                rebuildChunkMesh(rec, doMerge);
                rec.dirtyMesh = false;
                changed = true;
            }
        }

        if (changed || clustersDirty || tickCounter % 4 == 0) {
            double rx = lastCamValid ? lastCamX : mc.player.getX();
            double ry = lastCamValid ? lastCamY : mc.player.getY();
            double rz = lastCamValid ? lastCamZ : mc.player.getZ();
            rebuildRenderLists(rx, ry, rz, now);
            clustersDirty = false;
        }
    }

    private boolean discoverBlockEntities(WorldChunk chunk, ChunkRecord rec, int mask, int bMode, long now) {
        boolean changed = false;
        for (Map.Entry<BlockPos, BlockEntity> e : chunk.getBlockEntities().entrySet()) {
            BlockPos bp = e.getKey();
            BlockState st = e.getValue().getCachedState();
            Block b = st.getBlock();
            Cat cat = REGISTRY.get(b);
            if (cat == null || (mask & cat.bit) == 0) continue;

            long key = BlockPos.asLong(bp.getX(), bp.getY(), bp.getZ());
            if (!rec.nodeMap.containsKey(key)) {
                boolean pwr = isBlockPowered(b, st);
                BlockNode n = new BlockNode(bp.getX(), bp.getY(), bp.getZ(), key, cat, b, st, pwr);
                n.liveActive = computeLiveActive(n, bMode, now);
                rec.nodeMap.put(key, n);
                rec.nodes.add(n);
                changed = true;
            }
        }
        return changed;
    }

    private boolean scanChunkFull(World world, WorldChunk chunk, ChunkRecord rec, int mask, int bMode, long holdMs, long now) {
        boolean changed = false;
        boolean wasScanned = rec.fullScanned;
        int stamp = ++scanStamp;
        int bottomY = world.getBottomY();
        int topY = world.getTopYInclusive();
        int startX = chunk.getPos().getStartX();
        int startZ = chunk.getPos().getStartZ();
        ChunkSection[] sections = chunk.getSectionArray();
        Predicate<BlockState> pred = scanPredicate;

        for (int si = 0; si < sections.length; si++) {
            ChunkSection sec = sections[si];
            // Palette-level fast skip: avoids 4,096 lookups per empty/stone/sky section
            if (sec == null || sec.isEmpty() || !sec.hasAny(pred)) continue;
            int baseY = bottomY + (si << 4);
            if (baseY > topY) break;

            for (int ly = 0; ly < 16; ly++) {
                int y = baseY + ly;
                if (y > topY) break;
                for (int lx = 0; lx < 16; lx++) {
                    for (int lz = 0; lz < 16; lz++) {
                        BlockState st = sec.getBlockState(lx, ly, lz);
                        if (st.isAir()) continue;
                        Block b = st.getBlock();
                        Cat cat = REGISTRY.get(b);
                        if (cat == null || (mask & cat.bit) == 0) continue;

                        int wx = startX + lx;
                        int wz = startZ + lz;
                        long key = BlockPos.asLong(wx, y, wz);
                        BlockNode existing = rec.nodeMap.get(key);
                        boolean pwr = isBlockPowered(b, st);

                        if (existing == null) {
                            BlockNode n = new BlockNode(wx, y, wz, key, cat, b, st, pwr);
                            if (wasScanned && (cat == Cat.REDSTONE_BLOCK || b == Blocks.MOVING_PISTON)) {
                                triggerPulse(n, holdMs, now);
                            }
                            n.liveActive = computeLiveActive(n, bMode, now);
                            n.stamp = stamp;
                            rec.nodeMap.put(key, n);
                            rec.nodes.add(n);
                            changed = true;
                        } else {
                            existing.stamp = stamp;
                            if (existing.block != b || existing.powered != pwr) {
                                existing.block = b;
                                existing.powered = pwr;
                                existing.updateShape(b, st);
                                triggerPulse(existing, holdMs, now);
                                changed = true;
                            }
                            boolean la = computeLiveActive(existing, bMode, now);
                            if (la != existing.liveActive) {
                                existing.liveActive = la;
                                changed = true;
                            }
                        }
                    }
                }
            }
        }

        for (int i = rec.nodes.size() - 1; i >= 0; i--) {
            BlockNode n = rec.nodes.get(i);
            if (n.stamp != stamp) {
                rec.nodeMap.remove(n.key);
                rec.nodes.remove(i);
                changed = true;
            }
        }
        return changed;
    }

    private boolean verifyChunkNodes(World world, ChunkRecord rec, int mask, int bMode, long holdMs, long now) {
        if (rec.nodes.isEmpty()) return false;
        boolean changed = false;
        newPushedTmp.clear();

        for (int i = rec.nodes.size() - 1; i >= 0; i--) {
            BlockNode n = rec.nodes.get(i);
            posTmp.set(n.x, n.y, n.z);
            BlockState st = world.getBlockState(posTmp);
            Block b = st.getBlock();
            Cat cat = REGISTRY.get(b);

            if (cat == null || (mask & cat.bit) == 0) {
                if (n.cat == Cat.REDSTONE_BLOCK) {
                    for (int d = 0; d < 6; d++) {
                        int nx = n.x + DX6[d], ny = n.y + DY6[d], nz = n.z + DZ6[d];
                        nbTmp.set(nx, ny, nz);
                        BlockState ns = world.getBlockState(nbTmp);
                        Block nb = ns.getBlock();
                        if (nb == Blocks.REDSTONE_BLOCK || nb == Blocks.MOVING_PISTON) {
                            long nk = BlockPos.asLong(nx, ny, nz);
                            BlockNode dest = findNodeGlobal(nk);
                            if (dest != null) {
                                triggerPulse(dest, holdMs, now);
                            } else {
                                BlockNode nn = new BlockNode(nx, ny, nz, nk,
                                        nb == Blocks.REDSTONE_BLOCK ? Cat.REDSTONE_BLOCK : Cat.PISTONS, nb, ns, true);
                                triggerPulse(nn, holdMs, now);
                                nn.liveActive = true;
                                newPushedTmp.add(nn);
                            }
                        }
                    }
                }
                rec.nodeMap.remove(n.key);
                rec.nodes.remove(i);
                changed = true;
                continue;
            }

            boolean pwr = isBlockPowered(b, st);
            if (b != n.block || pwr != n.powered) {
                n.block = b;
                n.powered = pwr;
                n.updateShape(b, st);
                triggerPulse(n, holdMs, now);
                changed = true;
            } else if (b == Blocks.MOVING_PISTON) {
                triggerPulse(n, holdMs, now);
            }

            if (n.cat == Cat.REDSTONE_BLOCK) {
                for (int d = 0; d < 6; d++) {
                    int nx = n.x + DX6[d], ny = n.y + DY6[d], nz = n.z + DZ6[d];
                    BlockNode nb = findNodeGlobal(BlockPos.asLong(nx, ny, nz));
                    if (nb != null && nb.cat != Cat.CRAFTING_TABLES && nb.cat != Cat.REDSTONE_BLOCK) {
                        if (nb.block == Blocks.MOVING_PISTON || (now - nb.lastFlipMs) < 350L) {
                            n.activeUntilMs = Math.max(n.activeUntilMs, now + holdMs);
                            if (n.lastFlipMs == 0L || (now - n.lastFlipMs) > 400L) {
                                n.recentFlips = (now - n.lastFlipMs > 10_000L) ? 1 : Math.min(99, n.recentFlips + 1);
                                n.lastFlipMs = now;
                            }
                            break;
                        }
                    }
                }
            }

            boolean la = computeLiveActive(n, bMode, now);
            if (la != n.liveActive) {
                n.liveActive = la;
                changed = true;
            }
        }

        for (BlockNode nn : newPushedTmp) {
            long ck = ChunkPos.toLong(nn.x >> 4, nn.z >> 4);
            ChunkRecord dst = chunks.get(ck);
            if (dst != null && !dst.nodeMap.containsKey(nn.key)) {
                dst.nodeMap.put(nn.key, nn);
                dst.nodes.add(nn);
                dst.dirtyMesh = true;
                changed = true;
            }
        }
        return changed;
    }

    private BlockNode findNodeGlobal(long blockKey) {
        int bx = BlockPos.unpackLongX(blockKey);
        int bz = BlockPos.unpackLongZ(blockKey);
        ChunkRecord rec = chunks.get(ChunkPos.toLong(bx >> 4, bz >> 4));
        return rec == null ? null : rec.nodeMap.get(blockKey);
    }

    private static void triggerPulse(BlockNode n, long holdMs, long now) {
        n.activeUntilMs = now + holdMs;
        n.recentFlips = (n.lastFlipMs == 0L || (now - n.lastFlipMs) > 10_000L) ? 1 : Math.min(99, n.recentFlips + 1);
        n.lastFlipMs = now;
    }

    private static boolean computeLiveActive(BlockNode n, int bMode, long now) {
        if (n.activeUntilMs >= now) return true;
        if (bMode == 2) return n.powered;
        if (bMode == 1) return false;
        return n.powered && (n.cat == Cat.PISTONS || n.cat == Cat.OBSERVERS
                || n.cat == Cat.LOGIC || n.cat == Cat.CRAFTERS || n.cat == Cat.DISPENSERS);
    }

    private static boolean isBlockPowered(Block b, BlockState st) {
        if (b == Blocks.MOVING_PISTON) return true;
        if (st.contains(Properties.EXTENDED) && st.get(Properties.EXTENDED)) return true;
        if (st.contains(Properties.TRIGGERED) && st.get(Properties.TRIGGERED)) return true;
        if (st.contains(Properties.POWERED) && st.get(Properties.POWERED)) return true;
        if (st.contains(Properties.LIT) && st.get(Properties.LIT)) return true;
        if (st.contains(Properties.POWER) && st.get(Properties.POWER) > 0) return true;
        return false;
    }

    /** Exact sub-block outlines; merges contiguous identical full-footprint blocks to kill cage clutter. */
    private static void rebuildChunkMesh(ChunkRecord rec, boolean doMerge) {
        rec.boxes.clear();
        if (rec.nodes.isEmpty()) return;

        if (!doMerge) {
            for (BlockNode n : rec.nodes) {
                rec.boxes.add(boxFromNode(n));
            }
            return;
        }

        Map<Block, List<BlockNode>> byBlock = new IdentityHashMap<>();
        for (BlockNode n : rec.nodes) {
            if (!n.fullFootprint) {
                rec.boxes.add(boxFromNode(n));
            } else {
                byBlock.computeIfAbsent(n.block, k -> new ArrayList<>()).add(n);
            }
        }

        for (List<BlockNode> sameType : byBlock.values()) {
            List<BlockNode> activeList = new ArrayList<>();
            List<BlockNode> idleList = new ArrayList<>();
            for (BlockNode n : sameType) {
                if (n.liveActive) activeList.add(n);
                else idleList.add(n);
            }
            mergeGroup(activeList, rec.boxes);
            mergeGroup(idleList, rec.boxes);
        }
    }

    private static RenderBox boxFromNode(BlockNode n) {
        return new RenderBox(
                n.x + n.ox0, n.y + n.oy0, n.z + n.oz0,
                n.x + n.ox1, n.y + n.oy1, n.z + n.oz1,
                n.cat, !n.fullHeight && n.fullFootprint, !n.fullFootprint, n.liveActive
        );
    }

    private static void mergeGroup(List<BlockNode> bucket, List<RenderBox> out) {
        if (bucket.isEmpty()) return;
        if (bucket.size() == 1) {
            out.add(boxFromNode(bucket.get(0)));
            return;
        }

        bucket.sort(Comparator.comparingInt((BlockNode n) -> n.y)
                .thenComparingInt(n -> n.z)
                .thenComparingInt(n -> n.x));

        Set<Long> unvisited = new HashSet<>(bucket.size() * 2);
        for (BlockNode n : bucket) unvisited.add(n.key);

        for (BlockNode seed : bucket) {
            if (!unvisited.contains(seed.key)) continue;
            int x0 = seed.x, y0 = seed.y, z0 = seed.z;
            int x1 = x0 + 1, y1 = y0 + 1, z1 = z0 + 1;

            while (unvisited.contains(BlockPos.asLong(x1, y0, z0))) x1++;

            expandZ:
            while (true) {
                for (int x = x0; x < x1; x++) {
                    if (!unvisited.contains(BlockPos.asLong(x, y0, z1))) break expandZ;
                }
                z1++;
            }

            if (seed.fullHeight) {
                expandY:
                while (true) {
                    for (int z = z0; z < z1; z++) {
                        for (int x = x0; x < x1; x++) {
                            if (!unvisited.contains(BlockPos.asLong(x, y1, z))) break expandY;
                        }
                    }
                    y1++;
                }
            }

            for (int y = y0; y < y1; y++) {
                for (int z = z0; z < z1; z++) {
                    for (int x = x0; x < x1; x++) {
                        unvisited.remove(BlockPos.asLong(x, y, z));
                    }
                }
            }
            double topY = seed.fullHeight ? y1 : (y0 + seed.oy1);
            out.add(new RenderBox(x0, y0, z0, x1, topY, z1, seed.cat, !seed.fullHeight, false, seed.liveActive));
        }
    }

    private void rebuildSpiral(int range) {
        spiralOffsets.clear();
        for (int dx = -range; dx <= range; dx++) {
            for (int dz = -range; dz <= range; dz++) {
                spiralOffsets.add(new int[]{dx, dz});
            }
        }
        spiralOffsets.sort(Comparator.comparingInt(a -> a[0] * a[0] + a[1] * a[1]));
    }

    private void rebuildRenderLists(double refX, double refY, double refZ, long now) {
        List<RenderBox> allBoxes = new ArrayList<>();
        for (ChunkRecord rec : chunks.values()) {
            for (RenderBox b : rec.boxes) {
                b.distSq = aabbDistSq(refX, refY, refZ, b);
                b.allowFill = false;
                allBoxes.add(b);
            }
        }

        // Prioritize closest & active blocks so distant clutter never crowds out nearby rigs
        allBoxes.sort(Comparator
                .comparing((RenderBox b) -> b.distSq <= PRIORITY_FILL_DIST_SQ).reversed()
                .thenComparing((RenderBox b) -> b.active).reversed()
                .thenComparing(Comparator.comparingInt((RenderBox b) -> b.cat.priority).reversed())
                .thenComparingDouble(b -> b.distSq));

        int boxCap = maxBoxes.intValue();
        if (allBoxes.size() > boxCap) {
            allBoxes = new ArrayList<>(allBoxes.subList(0, boxCap));
        }

        int fillSlots = 0;
        for (RenderBox b : allBoxes) {
            if (b.distSq <= MAX_FILL_DIST_SQ && (fillSlots < MAX_FILL_BOXES || b.active)) {
                b.allowFill = true;
                fillSlots++;
            }
        }

        allBoxes.sort(Comparator
                .comparing((RenderBox b) -> b.active)
                .thenComparing(Comparator.comparingDouble((RenderBox b) -> b.distSq).reversed()));
        renderBoxes = allBoxes;

        List<BlockNode> redstoneNodes = new ArrayList<>();
        List<BlockNode> tableNodes = new ArrayList<>();
        for (ChunkRecord rec : chunks.values()) {
            for (BlockNode n : rec.nodes) {
                if (n.cat == Cat.CRAFTING_TABLES) tableNodes.add(n);
                else redstoneNodes.add(n);
            }
        }

        List<Contraption> built = new ArrayList<>();
        clusterBucket(redstoneNodes, false, 3, refX, refY, refZ, now, built);
        clusterBucket(tableNodes, true, 2, refX, refY, refZ, now, built);

        built.sort(Comparator
                .comparing((Contraption c) -> !c.tableOnly).reversed()
                .thenComparing((Contraption c) -> c.active).reversed()
                .thenComparing((Contraption c) -> c.clock).reversed()
                .thenComparing(Comparator.comparingInt((Contraption c) -> c.leadCat.priority).reversed())
                .thenComparingDouble(c -> c.dist));
        contraptions = built;
    }

    private static void clusterBucket(List<BlockNode> nodes, boolean tableOnly, int reach,
                                      double rx, double ry, double rz, long now, List<Contraption> out) {
        if (nodes.isEmpty()) return;
        Map<Long, BlockNode> map = new HashMap<>(nodes.size() * 2);
        for (BlockNode n : nodes) map.put(n.key, n);

        Set<Long> visited = new HashSet<>(nodes.size() * 2);
        Deque<BlockNode> q = new ArrayDeque<>();

        for (BlockNode seed : nodes) {
            if (!visited.add(seed.key)) continue;
            Contraption c = new Contraption(tableOnly);
            q.clear();
            q.add(seed);

            double sx = 0, sy = 0, sz = 0;
            BlockNode anchor = seed;

            while (!q.isEmpty()) {
                BlockNode cur = q.poll();
                c.totalBlocks++;
                sx += cur.x + 0.5;
                sy += cur.y + 0.5;
                sz += cur.z + 0.5;
                if (cur.x < c.minX) c.minX = cur.x;
                if (cur.y < c.minY) c.minY = cur.y;
                if (cur.z < c.minZ) c.minZ = cur.z;
                if (cur.x > c.maxX) c.maxX = cur.x;
                if (cur.y > c.maxY) c.maxY = cur.y;
                if (cur.z > c.maxZ) c.maxZ = cur.z;

                switch (cur.cat) {
                    case REDSTONE_BLOCK -> c.rbCount++;
                    case OBSERVERS -> c.observerCount++;
                    case PISTONS -> c.pistonCount++;
                    case CRAFTERS -> c.crafterCount++;
                    case LOGIC -> c.logicCount++;
                    case DISPENSERS -> c.dispenserCount++;
                    case DUST -> c.dustCount++;
                    case HOPPERS -> c.hopperCount++;
                    case CRAFTING_TABLES -> c.tableCount++;
                    default -> c.otherCount++;
                }

                if (cur.liveActive) {
                    c.active = true;
                    c.activeCount++;
                }
                if (cur.lastFlipMs > c.lastFlipMs) c.lastFlipMs = cur.lastFlipMs;
                if (cur.recentFlips >= 2 && (now - cur.lastFlipMs) < 8_000L) c.clock = true;
                if (cur.cat.priority > c.leadCat.priority || c.totalBlocks == 1) c.leadCat = cur.cat;
                if (cur.cat.priority > anchor.cat.priority
                        || (cur.cat.priority == anchor.cat.priority && cur.liveActive && !anchor.liveActive)) {
                    anchor = cur;
                }

                for (int dx = -reach; dx <= reach; dx++) {
                    for (int dy = -reach; dy <= reach; dy++) {
                        for (int dz = -reach; dz <= reach; dz++) {
                            if (dx == 0 && dy == 0 && dz == 0) continue;
                            long nk = BlockPos.asLong(cur.x + dx, cur.y + dy, cur.z + dz);
                            if (visited.contains(nk)) continue;
                            BlockNode nb = map.get(nk);
                            if (nb != null) {
                                visited.add(nk);
                                q.add(nb);
                            }
                        }
                    }
                }
            }

            c.cx = sx / c.totalBlocks;
            c.cy = sy / c.totalBlocks;
            c.cz = sz / c.totalBlocks;
            c.anchorX = anchor.x;
            c.anchorY = anchor.y;
            c.anchorZ = anchor.z;
            double dx = c.cx - rx, dy = c.cy - ry, dz = c.cz - rz;
            c.dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
            c.title = classifyContraption(c);
            c.breakdown = formatBreakdown(c);
            out.add(c);
        }
    }

    private static String classifyContraption(Contraption c) {
        if (c.tableOnly) return "Crafting Table";
        if (c.crafterCount > 0) return "Auto-Crafter";
        if (c.rbCount > 0 && (c.pistonCount > 0 || c.observerCount > 0)) return "Piston Rig";
        if (c.rbCount > 0) return "Redstone Blk";
        if (c.hopperCount >= 2 && c.logicCount > 0) return "Item Sorter";
        if (c.pistonCount > 0 && c.observerCount > 0) return c.clock ? "Piston Clock" : "Observer Farm";
        if (c.pistonCount > 0) return "Piston";
        if (c.observerCount > 0) return c.clock ? "Observer Clk" : "Observer";
        if (c.logicCount > 0) return "Logic Circuit";
        if (c.dispenserCount > 0) return "Dispenser";
        if (c.dustCount > 0) return "Redstone Dust";
        return c.leadCat.label;
    }

    private static String formatBreakdown(Contraption c) {
        StringBuilder sb = new StringBuilder();
        append(sb, "RB", c.rbCount);
        append(sb, "CRT", c.crafterCount);
        append(sb, "PST", c.pistonCount);
        append(sb, "OBS", c.observerCount);
        append(sb, "LOG", c.logicCount);
        append(sb, "DSP", c.dispenserCount);
        append(sb, "DST", c.dustCount);
        append(sb, "HOP", c.hopperCount);
        append(sb, "TBL", c.tableCount);
        if (sb.length() == 0) return c.totalBlocks + " blk";
        return sb.toString();
    }

    private static void append(StringBuilder sb, String tag, int count) {
        if (count <= 0 || sb.length() >= 24) return;
        if (sb.length() > 0) sb.append(" · ");
        sb.append(tag).append('×').append(count);
    }

    @Override
    public void renderOverlay(DrawContext ctx, MinecraftClient mc, float tickDelta) {
        if (!Gate.ok(mc) || mc.player == null) return;

        long now = System.currentTimeMillis();
        double rawPulse = blinkActive.get()
                ? (0.5 - 0.5 * Math.cos(now * 0.001 * blinkSpeed.get() * Math.PI * 2.0))
                : 1.0;
        float pulse = (float) (rawPulse * rawPulse * (3.0 - 2.0 * rawPulse));

        int baseIdle = 0xFF000000 | (idleColor.rgb() & 0xFFFFFF);
        int baseActive = 0xFF000000 | (activeColor.rgb() & 0xFFFFFF);
        int pulseCol = Theme.lerp(baseIdle, baseActive, 0.25f + 0.75f * pulse);

        boolean haveCam = !renderBoxes.isEmpty() && cam.init(mc);
        if (haveCam) {
            lastCamValid = true;
            lastCamX = cam.cx;
            lastCamY = cam.cy;
            lastCamZ = cam.cz;
        }

        if (showHud.get()) {
            drawHud(ctx, mc, pulseCol, baseIdle);
        }
        if (!haveCam) return;

        String style = renderStyle.get();
        boolean smartStyle = "Smart".equals(style);
        boolean bracketsStyle = "Brackets".equals(style);
        boolean glowStyle = "Glow Box".equals(style);
        boolean wireOnly = "Wireframe".equals(style);
        boolean depthCue = dimBackEdges.get();
        String fMode = fillMode.get();
        boolean fillAll = !wireOnly && "Subtle".equals(fMode);
        boolean fillActOnly = !wireOnly && "Active Only".equals(fMode);
        boolean coded = colorMode.is("Type Coded");
        float baseFillA = fillOpacity.get().floatValue();
        float lineW = lineWidth.get().floatValue();
        double maxD = chunkRange.get() * 16.0 + 16.0;
        double fadeEnd = nearFade.get();

        // Tapered tracers behind boxes
        if (showTracers.get() && !contraptions.isEmpty()) {
            String origin = tracerOrigin.get();
            boolean hideBehind = hideBehindTracers.get();
            boolean actOnly = activeTracersOnly.get();
            int tCap = maxTracers.intValue();
            int drawn = 0;

            for (Contraption c : contraptions) {
                if (drawn >= tCap) break;
                if (c.tableOnly && drawn > 0) continue;
                if (actOnly && !c.active) continue;

                double ax = c.anchorX + 0.5;
                double ay = c.anchorY + 0.5;
                double az = c.anchorZ + 0.5;
                double cd = Math.sqrt(distSq(cam.cx, cam.cy, cam.cz, ax, ay, az));
                if (cd < 5.5) continue;

                float tFade = cd < 10.5 ? (float) ((cd - 5.5) / 5.0) : 1.0f;
                tFade = tFade * tFade * (3f - 2f * tFade);
                int col = c.active ? pulseCol : (coded ? c.leadCat.codedColor : baseIdle);
                float alpha = (c.active ? (0.42f + 0.24f * pulse) : 0.26f) * tFade;
                cam.drawTracer(ctx, origin, ax, ay, az, col, alpha,
                        c.active ? 1.25f : 0.90f, hideBehind, c.active || c.leadCat.priority >= 5);
                drawn++;
            }
        }

        // World-locked boxes with Smart idle brackets / active glow & smooth proximity fade
        for (RenderBox b : renderBoxes) {
            double camDist = Math.sqrt(aabbDistSq(cam.cx, cam.cy, cam.cz, b));

            float fillProx = 1.0f;
            float outProx = 1.0f;
            if (fadeEnd > 0.05 && camDist < fadeEnd) {
                float u = (float) Math.max(0.0, camDist / fadeEnd);
                float sm = u * u * (3f - 2f * u);
                fillProx = sm * sm;
                outProx = 0.24f + 0.76f * sm;
            }

            float distFade = Math.max(0.30f, 1.0f - (float) Math.min(1.0, camDist / maxD) * 0.58f);
            int boxCol = b.active ? pulseCol : (coded ? b.cat.codedColor : baseIdle);

            boolean bracketsOnly = bracketsStyle || (smartStyle && !b.active);
            boolean glow = glowStyle || (smartStyle && b.active);
            boolean doFill = b.allowFill && (fillAll || (fillActOnly && b.active));

            float kindAlpha = b.active ? 1.0f
                    : (b.cat == Cat.REDSTONE_BLOCK ? 0.95f
                    : (b.cat == Cat.CRAFTING_TABLES ? 0.48f
                    : (b.cat == Cat.TORCHES || b.cat == Cat.DUST ? 0.68f : 0.88f)));

            float fillA = b.active
                    ? Math.min(0.32f, (baseFillA + 0.11f * pulse) * distFade * fillProx)
                    : (baseFillA * distFade * fillProx * kindAlpha * 0.80f);
            float outA = b.active
                    ? Math.min(1.0f, (0.82f + 0.18f * pulse) * Math.max(0.55f, distFade) * outProx)
                    : Math.min(0.92f, 0.84f * distFade * kindAlpha * outProx);

            if (outA < 0.03f && fillA < 0.02f) continue;

            float thick = b.active ? (lineW + 0.30f)
                    : ((b.cat == Cat.TORCHES || b.cat == Cat.DUST || b.cat == Cat.CRAFTING_TABLES)
                        ? Math.max(0.75f, lineW * 0.85f) : lineW);

            cam.drawBox(ctx, b, doFill, bracketsOnly, glow, depthCue,
                    Theme.alpha(boxCol, fillA), Theme.alpha(boxCol, outA), thick);
        }

        if (showLabels.get() && !contraptions.isEmpty()) {
            drawLabels(ctx, mc, baseIdle, pulseCol, coded, pulse, now);
        }
    }

    private void drawLabels(DrawContext ctx, MinecraftClient mc, int baseIdle, int pulseCol,
                            boolean coded, float pulse, long now) {
        int cap = maxLabels.intValue();
        double centerX = cam.halfW;
        double centerY = cam.halfH;
        double playerY = mc.player.getY();
        List<LabelNode> nodes = new ArrayList<>();
        Contraption hoveredContraption = null;
        int hoveredAccent = baseIdle;

        for (Contraption c : contraptions) {
            if (nodes.size() >= cap) break;
            if (!cam.projectTo(c.cx, c.maxY + 0.65, c.cz, projTopTmp)) continue;
            double camDist = Math.sqrt(distSq(cam.cx, cam.cy, cam.cz, c.cx, c.cy, c.cz));

            boolean hasCenter = cam.projectTo(c.cx, c.cy, c.cz, projCenterTmp);
            double dTop = Math.hypot(projTopTmp[0] - centerX, projTopTmp[1] - centerY);
            double dCenter = hasCenter ? Math.hypot(projCenterTmp[0] - centerX, projCenterTmp[1] - centerY) : 999.0;
            boolean hovered = camDist <= 64.0 && Math.min(dTop, dCenter) <= 32.0;

            // Suppress floating close-range clutter (e.g. idle lamps at your feet) unless hovered or active
            if (camDist < 4.5 && !c.active && !hovered) continue;
            if (c.tableOnly && camDist > 20.0 && !hovered) continue;
            if (projTopTmp[0] < -48 || projTopTmp[0] > cam.w + 48 || projTopTmp[1] < -24 || projTopTmp[1] > cam.h + 24) continue;

            int accent = c.active ? pulseCol : (coded ? c.leadCat.codedColor : baseIdle);
            String distStr = Math.round(camDist) + "m";

            if (hovered && hoveredContraption == null) {
                hoveredContraption = c;
                hoveredAccent = accent;
                String status = c.clock ? "CLOCK" : (c.active ? "ACTIVE (" + c.activeCount + ")" : "IDLE");
                if (c.lastFlipMs > 0L && !c.active) {
                    status += " · " + formatAge(now - c.lastFlipMs);
                }
                String l1 = c.title + (c.totalBlocks > 1 ? " ×" + c.totalBlocks : "") + "  " + distStr;
                String l2 = status + " · " + c.breakdown;
                int dy = (int) Math.round(c.cy - playerY);
                String elev = dy > 1 ? ("▲ +" + dy + "m") : (dy < -1 ? ("▼ " + dy + "m") : "• level");
                String l3 = "XYZ " + c.anchorX + " " + c.anchorY + " " + c.anchorZ + "  " + elev;

                int w = Math.max(Gfx.width(l1), Math.max(Gfx.width(l2), Gfx.width(l3))) + 15;
                int h = 34;
                int bx = clamp((int) Math.round(projTopTmp[0] - w * 0.5), 4, Math.max(4, cam.w - w - 4));
                int by = clamp((int) Math.round(projTopTmp[1] - h - 10), 4, Math.max(4, cam.h - h - 4));
                if (bx < centerX + 16 && bx + w > centerX - 16 && by < centerY + 12 && by + h > centerY - 12) {
                    by = clamp((int) Math.round(centerY - 18 - h), 4, Math.max(4, cam.h - h - 4));
                }
                nodes.add(new LabelNode(accent, c.active, projTopTmp[0], projTopTmp[1], true, bx, by, w, h, l1, l2, l3));
            } else {
                String l1 = c.title + (c.totalBlocks > 1 ? " ×" + c.totalBlocks : "") + " · " + distStr;
                int w = Gfx.width(l1) + 18;
                int h = 13;
                int bx = clamp((int) Math.round(projTopTmp[0] - w * 0.5), 4, Math.max(4, cam.w - w - 4));
                int by = clamp((int) Math.round(projTopTmp[1] - h - 4), 4, Math.max(4, cam.h - h - 4));
                if (bx < centerX + 30 && bx + w > centerX - 30 && by < centerY + 14 && by + h > centerY - 14) {
                    by = clamp((int) Math.round(centerY - 16 - h), 4, Math.max(4, cam.h - h - 4));
                }
                nodes.add(new LabelNode(accent, c.active, projTopTmp[0], projTopTmp[1], false, bx, by, w, h, l1, "", ""));
            }
        }

        // Frame the hovered contraption's full bounds with sleek outer corner brackets
        if (hoveredContraption != null && hoveredContraption.totalBlocks > 1) {
            RenderBox frame = new RenderBox(
                    hoveredContraption.minX - 0.05, hoveredContraption.minY - 0.05, hoveredContraption.minZ - 0.05,
                    hoveredContraption.maxX + 1.05, hoveredContraption.maxY + 1.05, hoveredContraption.maxZ + 1.05,
                    hoveredContraption.leadCat, false, false, hoveredContraption.active
            );
            cam.drawBox(ctx, frame, false, true, false, false, 0, Theme.alpha(hoveredAccent, 0.72f), 1.35f);
        }

        if (nodes.isEmpty()) return;

        for (int iter = 0; iter < 5; iter++) {
            for (int i = 0; i < nodes.size(); i++) {
                LabelNode a = nodes.get(i);
                for (int j = i + 1; j < nodes.size(); j++) {
                    LabelNode b = nodes.get(j);
                    int ox = Math.min(a.x + a.w + 4, b.x + b.w + 4) - Math.max(a.x, b.x);
                    int oy = Math.min(a.y + a.h + 3, b.y + b.h + 3) - Math.max(a.y, b.y);
                    if (ox > 0 && oy > 0) {
                        int push = (oy + 1) / 2;
                        if (b.y >= a.y) {
                            b.y = clamp(b.y + push, 4, Math.max(4, cam.h - b.h - 4));
                            a.y = clamp(a.y - (oy - push), 4, Math.max(4, cam.h - a.h - 4));
                        } else {
                            a.y = clamp(a.y + push, 4, Math.max(4, cam.h - a.h - 4));
                            b.y = clamp(b.y - (oy - push), 4, Math.max(4, cam.h - b.h - 4));
                        }
                    }
                }
            }
        }

        for (int i = nodes.size() - 1; i >= 0; i--) {
            LabelNode n = nodes.get(i);
            float cx = n.x + n.w * 0.5f;
            float cy = n.y + n.h * 0.5f;
            if (Math.hypot(cx - n.anchorX, cy - n.anchorY) > (n.hovered ? 28 : 18)) {
                Gfx.smoothLine(ctx, n.anchorX, n.anchorY, cx, cy, Theme.alpha(n.accent, 0.28f), 0.85f);
                Gfx.rect(ctx, (int) Math.round(n.anchorX) - 1, (int) Math.round(n.anchorY) - 1, 2, 2,
                        Theme.alpha(n.accent, 0.78f));
            }

            float rimA = n.active ? (0.60f + 0.28f * pulse) : (n.hovered ? 0.78f : 0.36f);
            Gfx.roundRect(ctx, n.x, n.y, n.w, n.h, 4, Theme.alpha(0xFF0B0E14, n.hovered ? 0.92f : 0.80f));
            Gfx.roundBorder(ctx, n.x, n.y, n.w, n.h, 4, Theme.alpha(n.accent, rimA));

            if (n.hovered) {
                Gfx.roundRect(ctx, n.x + 4, n.y + 5, 2, 6, 1, n.accent);
                Gfx.text(ctx, n.line1, n.x + 9, n.y + 3, Theme.WHITE);
                Gfx.text(ctx, n.line2, n.x + 9, n.y + 13, n.active ? n.accent : Theme.SILVER);
                Gfx.text(ctx, n.line3, n.x + 9, n.y + 23, Theme.MUTED);
            } else {
                Gfx.roundRect(ctx, n.x + 4, n.y + 4, 4, 4, 2, n.accent);
                Gfx.text(ctx, n.line1, n.x + 11, n.y + 3, n.active ? Theme.WHITE : Theme.SILVER);
            }
        }
    }

    private void drawHud(DrawContext ctx, MinecraftClient mc, int pulseCol, int baseIdle) {
        int x = hudX.intValue();
        int y = hudY.intValue();
        int activeCount = 0;
        int clockCount = 0;
        for (Contraption c : contraptions) {
            if (c.active) activeCount++;
            if (c.clock) clockCount++;
        }

        int rows = Math.min(5, contraptions.size());
        String title = "REDSTONE";
        String meta;
        int metaCol;
        if (!WorldProjection.isValid()) {
            meta = "~FOV";
            metaCol = 0xFFFFB454;
        } else if (clockCount > 0) {
            meta = clockCount + " CLOCK";
            metaCol = pulseCol;
        } else if (activeCount > 0) {
            meta = activeCount + " ACTIVE";
            metaCol = pulseCol;
        } else if (scannedCount < loadedInRange) {
            meta = scannedCount + "/" + loadedInRange + " CH";
            metaCol = Theme.MUTED;
        } else {
            meta = loadedInRange + " CH";
            metaCol = Theme.MUTED;
        }

        int minW = Gfx.width(title) + 28 + Gfx.width(meta);
        String[] lefts = new String[rows];
        String[] rights = new String[rows];
        boolean[] acts = new boolean[rows];

        double px = lastCamValid ? lastCamX : mc.player.getX();
        double pz = lastCamValid ? lastCamZ : mc.player.getZ();
        for (int i = 0; i < rows; i++) {
            Contraption c = contraptions.get(i);
            lefts[i] = c.title + (c.totalBlocks > 1 ? " ×" + c.totalBlocks : "");
            String tag = c.clock ? "CLK " : (c.active ? "ON " : "");
            rights[i] = tag + dirTo(c.cx - px, c.cz - pz) + " " + Math.round(c.dist) + "m";
            acts[i] = c.active;
            minW = Math.max(minW, Gfx.width(lefts[i]) + 18 + Gfx.width(rights[i]));
        }

        int w = Math.max(138, minW + 14);
        int h = 21 + (rows == 0 ? 12 : rows * 11 + 3);
        int accent = activeCount > 0 ? pulseCol : (Theme.isCleen() ? Theme.ELECTRIC : baseIdle);
        float bgAlpha = 0.85f + 0.10f * Theme.blend();

        Gfx.bubbleCard(ctx, x, y, w, h, 8, Theme.cardBg(bgAlpha), accent);
        Gfx.roundRect(ctx, x + 7, y + 6, 4, 4, 2, activeCount > 0 ? pulseCol : accent);
        Gfx.text(ctx, title, x + 14, y + 5, Theme.WHITE);
        Gfx.textRight(ctx, meta, x + w - 7, y + 5, metaCol);
        Gfx.rect(ctx, x + 6, y + 16, w - 12, 1, Theme.alpha(Theme.BORDER, 0.35f));

        if (rows == 0) {
            String empty = currentToggleMask() == 0
                    ? "All switches OFF"
                    : (scannedCount < loadedInRange
                        ? "Scanning " + scannedCount + "/" + loadedInRange + " ch..."
                        : "Clear · " + loadedInRange + " ch");
            Gfx.text(ctx, empty, x + 7, y + 20, Theme.MUTED);
            return;
        }

        int ry = y + 20;
        for (int i = 0; i < rows; i++) {
            int pip = acts[i] ? pulseCol : Theme.alpha(baseIdle, 0.72f);
            Gfx.roundRect(ctx, x + 6, ry + 2, 2, 6, 1, pip);
            Gfx.text(ctx, lefts[i], x + 11, ry, Theme.WHITE);
            Gfx.textRight(ctx, rights[i], x + w - 7, ry, acts[i] ? pulseCol : Theme.SILVER);
            ry += 11;
        }
    }

    private static double aabbDistSq(double px, double py, double pz, RenderBox b) {
        double dx = px < b.x0 ? (b.x0 - px) : (px > b.x1 ? (px - b.x1) : 0.0);
        double dy = py < b.y0 ? (b.y0 - py) : (py > b.y1 ? (py - b.y1) : 0.0);
        double dz = pz < b.z0 ? (b.z0 - pz) : (pz > b.z1 ? (pz - b.z1) : 0.0);
        return dx * dx + dy * dy + dz * dz;
    }

    private static double distSq(double ax, double ay, double az, double bx, double by, double bz) {
        double dx = ax - bx, dy = ay - by, dz = az - bz;
        return dx * dx + dy * dy + dz * dz;
    }

    private static String formatAge(long ms) {
        if (ms < 1000L) return "now";
        if (ms < 60_000L) return String.format(Locale.US, "%.1fs ago", ms / 1000.0);
        return (ms / 60_000L) + "m ago";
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

    private static boolean finite(double v) {
        return !Double.isNaN(v) && !Double.isInfinite(v);
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static double clampD(double v, double lo, double hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
