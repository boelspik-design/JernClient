package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import com.jernclient.render.Gate;
import com.jernclient.render.HudOverlay;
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
import net.minecraft.util.math.Vec3d;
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
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Clean, high-precision Redstone Tracker locked directly to Minecraft's rendered Camera.
 * Features instant 3x3 chunk scanning, per-block crisp depth-cued outlines, inset non-bleeding
 * face fills, optional same-block merging, observer/piston pulse tracking, and Freecam/F5 lock.
 */
public final class RedstoneTrackerModule extends Module implements HudOverlay {
    private static final double NEAR = 0.06;
    private static final long SCAN_BUDGET_NS = 2_200_000L;
    private static final long FULL_RESCAN_NEAR_MS = 1_200L;
    private static final long FULL_RESCAN_FAR_MS = 4_000L;
    private static final int MAX_FILL_RECTS = 3600;
    private static final int MAX_FILL_BOXES = 72;
    private static final double MAX_FILL_DIST_SQ = 38.0 * 38.0;
    private static final double PRIORITY_FILL_DIST_SQ = 18.0 * 18.0;
    private static final double FLAT_DUST_HEIGHT = 0.10;
    private static final double FLAT_LOGIC_HEIGHT = 0.16;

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
    private static final float[] FACE_SHADE = {0.82f, 1.00f, 0.92f, 0.92f, 0.87f, 0.87f};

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
    private final BoolSetting mergeBlocks = add(new BoolSetting("Merge Blocks", false));
    private final NumberSetting nearFade = add(new NumberSetting("Near Fade (m)", 0.5, 0.0, 3.0, 0.1));

    // Visual styling
    private final ModeSetting renderStyle = add(new ModeSetting("Style", "Clean Box", "Clean Box", "Glow Box", "Brackets", "Wireframe"));
    private final ModeSetting fillMode = add(new ModeSetting("Fill Mode", "Subtle", "Subtle", "Active Only", "Off"));
    private final NumberSetting fillOpacity = add(new NumberSetting("Fill Opacity", 0.13, 0.03, 0.45, 0.01));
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
        final double height;
        Block block;
        boolean powered;
        boolean liveActive;
        long activeUntilMs;
        long lastFlipMs;
        int recentFlips;
        int stamp;

        BlockNode(int x, int y, int z, long key, Cat cat, double height, Block block, boolean powered) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.key = key;
            this.cat = cat;
            this.height = height;
            this.block = block;
            this.powered = powered;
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
        final boolean active;
        double distSq;
        boolean allowFill;

        RenderBox(int bx0, int by0, int bz0, int bx1, int by1, int bz1, Cat cat, double height, boolean active) {
            this.x0 = bx0;
            this.y0 = by0;
            this.z0 = bz0;
            this.x1 = bx1;
            this.y1 = height < 1.0 ? (by0 + height) : by1;
            this.z1 = bz1;
            this.cat = cat;
            this.flat = height < 1.0;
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
        int minY = Integer.MAX_VALUE;
        int maxY = Integer.MIN_VALUE;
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

    /** Exact projection camera synced directly to Minecraft's rendered Camera (F5 + Freecam safe). */
    private static final class Cam {
        double cx, cy, cz;
        double fx, fy, fz, rx, rz, ux, uy, uz;
        double invTanHalf, invTanHalfAspect;
        int w, h;
        double halfW, halfH;
        int fillRectBudget;

        final double[] px8 = new double[8];
        final double[] py8 = new double[8];
        final double[] pz8 = new double[8];
        final double[] sx8 = new double[8];
        final double[] sy8 = new double[8];
        final double[] clipX = new double[8];
        final double[] clipY = new double[8];
        final double[] clipZ = new double[8];
        final double[] polyX = new double[8];
        final double[] polyY = new double[8];
        final boolean[] front = new boolean[6];

        boolean init(MinecraftClient mc) {
            Camera camera = mc.gameRenderer.getCamera();
            if (camera == null || !camera.isReady()) return false;

            Vec3d pos = camera.getCameraPos();
            if (!finite(pos.x) || !finite(pos.y) || !finite(pos.z)) return false;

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

            this.w = mc.getWindow().getScaledWidth();
            this.h = mc.getWindow().getScaledHeight();
            this.halfW = w * 0.5;
            this.halfH = h * 0.5;

            double fovDeg = Math.max(30.0, Math.min(130.0, mc.options.getFov().getValue()));
            double tanHalf = Math.tan(Math.toRadians(fovDeg) * 0.5);
            double aspect = w / (double) Math.max(1, h);
            this.invTanHalf = 1.0 / tanHalf;
            this.invTanHalfAspect = 1.0 / (tanHalf * aspect);
            this.fillRectBudget = MAX_FILL_RECTS;
            return true;
        }

        boolean projectTo(double x, double y, double z, double[] out) {
            double dx = x - cx, dy = y - cy, dz = z - cz;
            double pz = dx * fx + dy * fy + dz * fz;
            if (pz <= NEAR) return false;
            double px = dx * rx + dz * rz;
            double py = dx * ux + dy * uy + dz * uz;
            double sx = (px / pz * invTanHalfAspect * 0.5 + 0.5) * w;
            double sy = (0.5 - py / pz * invTanHalf * 0.5) * h;
            if (!finite(sx) || !finite(sy)) return false;
            out[0] = sx;
            out[1] = sy;
            out[2] = pz;
            return true;
        }

        void drawClipped2D(DrawContext ctx, double sx0, double sy0, double sx1, double sy1, int col, float thick) {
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
            if (Math.hypot(cx1 - cx0, cy1 - cy0) < 0.65) return;
            Gfx.smoothLine(ctx, cx0, cy0, cx1, cy1, col, thick);
        }

        void drawEdgeCam(DrawContext ctx, double ax, double ay, double az, double bx, double by, double bz, int col, float thick) {
            boolean aIn = az > NEAR, bIn = bz > NEAR;
            if (!aIn && !bIn) return;
            if (!aIn) {
                double t = (NEAR - az) / (bz - az);
                ax += (bx - ax) * t; ay += (by - ay) * t; az = NEAR;
            } else if (!bIn) {
                double t = (NEAR - bz) / (az - bz);
                bx += (ax - bx) * t; by += (ay - by) * t; bz = NEAR;
            }
            double sx0 = (ax / az * invTanHalfAspect * 0.5 + 0.5) * w;
            double sy0 = (0.5 - ay / az * invTanHalf * 0.5) * h;
            double sx1 = (bx / bz * invTanHalfAspect * 0.5 + 0.5) * w;
            double sy1 = (0.5 - by / bz * invTanHalf * 0.5) * h;
            drawClipped2D(ctx, sx0, sy0, sx1, sy1, col, thick);
        }

        void drawLineWorld(DrawContext ctx, double x0, double y0, double z0, double x1, double y1, double z1, int col, float thick) {
            double dx0 = x0 - cx, dy0 = y0 - cy, dz0 = z0 - cz;
            double dx1 = x1 - cx, dy1 = y1 - cy, dz1 = z1 - cz;
            drawEdgeCam(ctx,
                    dx0 * rx + dz0 * rz, dx0 * ux + dy0 * uy + dz0 * uz, dx0 * fx + dy0 * fy + dz0 * fz,
                    dx1 * rx + dz1 * rz, dx1 * ux + dy1 * uy + dz1 * uz, dx1 * fx + dy1 * fy + dz1 * fz,
                    col, thick);
        }

        void drawTracer(DrawContext ctx, String origin, double x, double y, double z,
                        int col, float thick, boolean hideBehind) {
            if (((col >>> 24) & 0xFF) < 3) return;
            double dx = x - cx, dy = y - cy, dz = z - cz;
            double pz = dx * fx + dy * fy + dz * fz;
            if (pz <= NEAR && hideBehind) return;

            double px = dx * rx + dz * rz;
            double py = dx * ux + dy * uy + dz * uz;
            double ox = halfW;
            double oy = "Bottom".equals(origin) ? (h - 2) : ("Top".equals(origin) ? 2 : halfH);
            double tx, ty;
            if (pz > NEAR) {
                tx = (px / pz * invTanHalfAspect * 0.5 + 0.5) * w;
                ty = (0.5 - py / pz * invTanHalf * 0.5) * h;
            } else {
                double len = Math.hypot(px, py);
                if (len < 1e-6) { tx = halfW; ty = h; }
                else {
                    double span = w + h;
                    tx = halfW + (px / len) * span;
                    ty = halfH - (py / len) * span;
                }
            }
            drawClipped2D(ctx, ox, oy, tx, ty, col, thick);
        }

        void drawBox(DrawContext ctx, RenderBox b, boolean doFill, boolean bracketsOnly, boolean glow,
                     boolean depthCue, int fillCol, int outCol, float thick) {
            double dx0 = b.x0 - cx, dy0 = b.y0 - cy, dz0 = b.z0 - cz;
            double dx1 = b.x1 - cx, dy1 = b.y1 - cy, dz1 = b.z1 - cz;

            boolean anyIn = false, allIn = true;
            double minX = Double.POSITIVE_INFINITY, maxX = Double.NEGATIVE_INFINITY;
            double minY = Double.POSITIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;

            for (int i = 0; i < 8; i++) {
                double dx = (i == 1 || i == 2 || i == 5 || i == 6) ? dx1 : dx0;
                double dy = (i >= 4) ? dy1 : dy0;
                double dz = (i == 2 || i == 3 || i == 6 || i == 7) ? dz1 : dz0;
                double px = dx * rx + dz * rz;
                double py = dx * ux + dy * uy + dz * uz;
                double pz = dx * fx + dy * fy + dz * fz;
                px8[i] = px; py8[i] = py; pz8[i] = pz;
                if (pz > NEAR) {
                    anyIn = true;
                    double sx = (px / pz * invTanHalfAspect * 0.5 + 0.5) * w;
                    double sy = (0.5 - py / pz * invTanHalf * 0.5) * h;
                    sx8[i] = sx; sy8[i] = sy;
                    if (sx < minX) minX = sx;
                    if (sx > maxX) maxX = sx;
                    if (sy < minY) minY = sy;
                    if (sy > maxY) maxY = sy;
                } else {
                    allIn = false;
                }
            }

            if (!anyIn) return;
            if (allIn && (maxX < -2 || minX > w + 2 || maxY < -2 || minY > h + 2)) return;

            if (allIn && (maxX - minX) < 3.0 && (maxY - minY) < 3.0) {
                int ix = Math.max(0, (int) Math.floor(minX));
                int iy = Math.max(0, (int) Math.floor(minY));
                if (ix < w && iy < h) {
                    int iw = Math.max(2, Math.min(w, (int) Math.ceil(maxX)) - ix);
                    int ih = Math.max(2, Math.min(h, (int) Math.ceil(maxY)) - iy);
                    Gfx.rect(ctx, ix, iy, Math.min(iw, w - ix), Math.min(ih, h - iy), outCol);
                }
                return;
            }

            front[0] = dy0 > 0.0;
            front[1] = dy1 < 0.0;
            front[2] = dz0 > 0.0;
            front[3] = dz1 < 0.0;
            front[4] = dx0 > 0.0;
            front[5] = dx1 < 0.0;

            if (doFill && fillRectBudget > 0 && ((fillCol >>> 24) & 0xFF) >= 3) {
                for (int f = 0; f < 6; f++) {
                    if (front[f] && fillRectBudget > 0) {
                        fillClippedFaceInset(ctx, FACES[f], Theme.alpha(fillCol, FACE_SHADE[f]));
                    }
                }
            }

            if (((outCol >>> 24) & 0xFF) < 3) return;
            if (bracketsOnly) {
                double lx = Math.min(0.28, (b.x1 - b.x0) * 0.28);
                double ly = Math.min(0.28, (b.y1 - b.y0) * 0.34);
                double lz = Math.min(0.28, (b.z1 - b.z0) * 0.28);
                for (int c = 0; c < 8; c++) {
                    double bx = (c == 1 || c == 2 || c == 5 || c == 6) ? b.x1 : b.x0;
                    double by = (c >= 4) ? b.y1 : b.y0;
                    double bz = (c == 2 || c == 3 || c == 6 || c == 7) ? b.z1 : b.z0;
                    double sx = (c == 1 || c == 2 || c == 5 || c == 6) ? -lx : lx;
                    double sy = (c >= 4) ? -ly : ly;
                    double sz = (c == 2 || c == 3 || c == 6 || c == 7) ? -lz : lz;
                    drawLineWorld(ctx, bx, by, bz, bx + sx, by, bz, outCol, thick);
                    drawLineWorld(ctx, bx, by, bz, bx, by + sy, bz, outCol, thick);
                    drawLineWorld(ctx, bx, by, bz, bx, by, bz + sz, outCol, thick);
                }
                return;
            }

            int backCol = Theme.alpha(outCol, 0.34f);
            int innerCol = Theme.alpha(outCol, 0.78f);
            int glowCol = glow ? Theme.alpha(outCol, 0.22f) : 0;
            float backThick = Math.max(0.7f, thick * 0.78f);
            float innerThick = Math.max(0.8f, thick * 0.90f);

            // Pass 0: back edges, Pass 1: inner front creases, Pass 2: crisp outer silhouette (+ optional glow)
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
            if (pz8[a] > NEAR && pz8[k] > NEAR) {
                drawClipped2D(ctx, sx8[a], sy8[a], sx8[k], sy8[k], col, thick);
            } else {
                drawEdgeCam(ctx, px8[a], py8[a], pz8[a], px8[k], py8[k], pz8[k], col, thick);
            }
        }

        /** Near-plane clipped fill strictly inset via ceil/floor so stair-steps never bleed outside crisp edges. */
        private void fillClippedFaceInset(DrawContext ctx, int[] face, int color) {
            int n = 0;
            int prev = face[3];
            double pxP = px8[prev], pyP = py8[prev], pzP = pz8[prev];
            boolean prevIn = pzP >= NEAR;
            for (int i = 0; i < 4; i++) {
                int cur = face[i];
                double pxC = px8[cur], pyC = py8[cur], pzC = pz8[cur];
                boolean curIn = pzC >= NEAR;
                if (curIn) {
                    if (!prevIn) {
                        double t = (NEAR - pzP) / (pzC - pzP);
                        clipX[n] = pxP + (pxC - pxP) * t;
                        clipY[n] = pyP + (pyC - pyP) * t;
                        clipZ[n] = NEAR;
                        n++;
                    }
                    clipX[n] = pxC; clipY[n] = pyC; clipZ[n] = pzC;
                    n++;
                } else if (prevIn) {
                    double t = (NEAR - pzP) / (pzC - pzP);
                    clipX[n] = pxP + (pxC - pxP) * t;
                    clipY[n] = pyP + (pyC - pyP) * t;
                    clipZ[n] = NEAR;
                    n++;
                }
                prev = cur; pxP = pxC; pyP = pyC; pzP = pzC; prevIn = curIn;
            }
            if (n < 3) return;

            double minX = Double.POSITIVE_INFINITY, maxX = Double.NEGATIVE_INFINITY;
            double minY = Double.POSITIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
            for (int i = 0; i < n; i++) {
                double sx = (clipX[i] / clipZ[i] * invTanHalfAspect * 0.5 + 0.5) * w;
                double sy = (0.5 - clipY[i] / clipZ[i] * invTanHalf * 0.5) * h;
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
    private final double[] projTmp = new double[3];
    private final BlockPos.Mutable posTmp = new BlockPos.Mutable();
    private final BlockPos.Mutable nbTmp = new BlockPos.Mutable();

    private final Map<Long, ChunkRecord> chunks = new HashMap<>();
    private final List<int[]> spiralOffsets = new ArrayList<>();
    private final List<BlockNode> newPushedTmp = new ArrayList<>();

    private List<RenderBox> renderBoxes = new ArrayList<>();
    private List<Contraption> contraptions = new ArrayList<>();

    private World lastWorld = null;
    private int lastToggleMask = -1;
    private int lastChunkRange = -1;
    private int lastBlinkMode = -1;
    private boolean lastMergeMode = false;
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
                "Multi-chunk redstone scanner with F5/Freecam-locked outlines, instant 3x3 tracking, and crimson pulse alerts.",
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

        // Always warm up the player's immediate 3x3 chunks immediately on toggle/enable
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
                if (discoverBlockEntities(mc.world.getChunk(cx, cz), rec, mask, bMode, holdMs, now)) {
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
            rebuildRenderLists(rx, ry, rz, mc.player.getX(), mc.player.getY(), mc.player.getZ(), now);
            clustersDirty = false;
        }
    }

    private boolean discoverBlockEntities(WorldChunk chunk, ChunkRecord rec, int mask, int bMode, long holdMs, long now) {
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
                BlockNode n = new BlockNode(bp.getX(), bp.getY(), bp.getZ(), key, cat, boxHeight(b), b, pwr);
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

        for (int si = 0; si < sections.length; si++) {
            ChunkSection sec = sections[si];
            if (sec == null || sec.isEmpty()) continue;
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
                            BlockNode n = new BlockNode(wx, y, wz, key, cat, boxHeight(b), b, pwr);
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
                                        nb == Blocks.REDSTONE_BLOCK ? Cat.REDSTONE_BLOCK : Cat.PISTONS, 1.0, nb, true);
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

    private static double boxHeight(Block b) {
        if (b == Blocks.REDSTONE_WIRE || b == Blocks.POWERED_RAIL
                || b == Blocks.DETECTOR_RAIL || b == Blocks.ACTIVATOR_RAIL) {
            return FLAT_DUST_HEIGHT;
        }
        if (b == Blocks.REPEATER || b == Blocks.COMPARATOR) {
            return FLAT_LOGIC_HEIGHT;
        }
        return 1.0;
    }

    /** Per-block exact outlines by default; optional merging strictly groups identical Block types only. */
    private static void rebuildChunkMesh(ChunkRecord rec, boolean doMerge) {
        rec.boxes.clear();
        if (rec.nodes.isEmpty()) return;

        if (!doMerge) {
            for (BlockNode n : rec.nodes) {
                rec.boxes.add(new RenderBox(n.x, n.y, n.z, n.x + 1, n.y + 1, n.z + 1, n.cat, n.height, n.liveActive));
            }
            return;
        }

        Map<Block, List<BlockNode>> byBlock = new IdentityHashMap<>();
        for (BlockNode n : rec.nodes) {
            byBlock.computeIfAbsent(n.block, k -> new ArrayList<>()).add(n);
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

    private static void mergeGroup(List<BlockNode> bucket, List<RenderBox> out) {
        if (bucket.isEmpty()) return;
        if (bucket.size() == 1) {
            BlockNode n = bucket.get(0);
            out.add(new RenderBox(n.x, n.y, n.z, n.x + 1, n.y + 1, n.z + 1, n.cat, n.height, n.liveActive));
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

            if (seed.height >= 1.0) {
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
            out.add(new RenderBox(x0, y0, z0, x1, y1, z1, seed.cat, seed.height, seed.liveActive));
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

    private void rebuildRenderLists(double camX, double camY, double camZ,
                                    double playerX, double playerY, double playerZ, long now) {
        List<RenderBox> allBoxes = new ArrayList<>();
        for (ChunkRecord rec : chunks.values()) {
            for (RenderBox b : rec.boxes) {
                b.distSq = aabbDistSq(camX, camY, camZ, b);
                b.allowFill = false;
                allBoxes.add(b);
            }
        }

        // Prioritize closest & active blocks first so distant clutter never hides nearby observers
        allBoxes.sort(Comparator
                .comparing((RenderBox b) -> b.distSq <= PRIORITY_FILL_DIST_SQ).reversed()
                .thenComparing((RenderBox b) -> b.active).reversed()
                .thenComparing(Comparator.comparingInt((RenderBox b) -> b.cat.priority).reversed())
                .thenComparingDouble(b -> b.distSq));

        int boxCap = maxBoxes.intValue();
        if (allBoxes.size() > boxCap) {
            allBoxes = new ArrayList<>(allBoxes.subList(0, boxCap));
        }

        // Assign fill slots nearest/active first BEFORE sorting back-to-front for drawing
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
        clusterBucket(redstoneNodes, false, 3, playerX, playerY, playerZ, now, built);
        clusterBucket(tableNodes, true, 2, playerX, playerY, playerZ, now, built);

        built.sort(Comparator
                .comparing((Contraption c) -> !c.tableOnly).reversed()
                .thenComparing((Contraption c) -> c.active).reversed()
                .thenComparing((Contraption c) -> c.clock).reversed()
                .thenComparing(Comparator.comparingInt((Contraption c) -> c.leadCat.priority).reversed())
                .thenComparingDouble(c -> c.dist));
        contraptions = built;
    }

    private static void clusterBucket(List<BlockNode> nodes, boolean tableOnly, int reach,
                                      double px, double py, double pz, long now, List<Contraption> out) {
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
                if (cur.y < c.minY) c.minY = cur.y;
                if (cur.y > c.maxY) c.maxY = cur.y;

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
            double dx = c.cx - px, dy = c.cy - py, dz = c.cz - pz;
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

        if (showHud.get()) {
            drawHud(ctx, mc, pulseCol, baseIdle);
        }
        if (renderBoxes.isEmpty() || !cam.init(mc)) return;

        lastCamValid = true;
        lastCamX = cam.cx;
        lastCamY = cam.cy;
        lastCamZ = cam.cz;

        boolean bracketsOnly = renderStyle.is("Brackets");
        boolean glow = renderStyle.is("Glow Box");
        boolean wireOnly = renderStyle.is("Wireframe");
        boolean depthCue = dimBackEdges.get();
        String fMode = fillMode.get();
        boolean fillAll = !wireOnly && fMode.equals("Subtle");
        boolean fillActOnly = !wireOnly && fMode.equals("Active Only");
        boolean coded = colorMode.is("Type Coded");
        float baseFillA = fillOpacity.get().floatValue();
        float lineW = lineWidth.get().floatValue();
        double maxD = chunkRange.get() * 16.0 + 16.0;
        double fadeEnd = nearFade.get();

        // Tracers behind boxes so diagonal lines stay subtle and never slash through close targets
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
                if (cd < 5.0) continue;

                float tFade = cd < 9.0 ? (float) ((cd - 5.0) / 4.0) : 1.0f;
                int col = c.active ? pulseCol : (coded ? c.leadCat.codedColor : baseIdle);
                float alpha = (c.active ? (0.38f + 0.25f * pulse) : 0.24f) * tFade;
                cam.drawTracer(ctx, origin, ax, ay, az, Theme.alpha(col, alpha),
                        c.active ? 1.25f : 0.85f, hideBehind);
                drawn++;
            }
        }

        // Crisp 3D boxes: fill fades when camera touches the block; outlines ALWAYS stay readable
        for (RenderBox b : renderBoxes) {
            double camDistSq = aabbDistSq(cam.cx, cam.cy, cam.cz, b);
            double camDist = Math.sqrt(camDistSq);

            float fillProx = 1.0f;
            float outProx = 1.0f;
            if (fadeEnd > 0.01 && camDist < fadeEnd) {
                float u = (float) Math.max(0.0, camDist / fadeEnd);
                fillProx = u * u;
                outProx = 0.45f + 0.55f * u;
            }

            float distFade = Math.max(0.32f, 1.0f - (float) Math.min(1.0, camDist / maxD) * 0.60f);
            int boxCol = b.active ? pulseCol : (coded ? b.cat.codedColor : baseIdle);
            boolean doFill = b.allowFill && (fillAll || (fillActOnly && b.active));

            float kindAlpha = b.cat == Cat.REDSTONE_BLOCK ? 1.0f
                    : (b.cat == Cat.CRAFTING_TABLES ? 0.52f : (b.flat ? 0.78f : 0.94f));
            float fillA = b.active
                    ? Math.min(0.34f, (baseFillA + 0.12f * pulse) * distFade * fillProx)
                    : (baseFillA * distFade * fillProx * kindAlpha);
            float outA = b.active
                    ? Math.min(1.0f, (0.80f + 0.20f * pulse) * Math.max(0.55f, distFade) * outProx)
                    : Math.min(0.95f, 0.88f * distFade * kindAlpha * outProx);

            if (outA < 0.03f && fillA < 0.02f) continue;

            int fillCol = Theme.alpha(boxCol, fillA);
            int outCol = Theme.alpha(boxCol, outA);
            float thick = b.active ? (lineW + 0.30f) : (b.cat == Cat.CRAFTING_TABLES ? Math.max(0.8f, lineW * 0.85f) : lineW);
            cam.drawBox(ctx, b, doFill, bracketsOnly, glow, depthCue, fillCol, outCol, thick);
        }

        if (showLabels.get() && !contraptions.isEmpty()) {
            drawLabels(ctx, mc, baseIdle, pulseCol, coded, pulse, now);
        }
    }

    private void drawLabels(DrawContext ctx, MinecraftClient mc, int baseIdle, int pulseCol,
                            boolean coded, float pulse, long now) {
        int cap = maxLabels.intValue();
        double centerX = cam.w * 0.5;
        double centerY = cam.h * 0.5;
        double playerY = mc.player.getY();
        List<LabelNode> nodes = new ArrayList<>();

        for (Contraption c : contraptions) {
            if (nodes.size() >= cap) break;
            if (!cam.projectTo(c.cx, c.maxY + 1.15, c.cz, projTmp)) continue;
            if (projTmp[2] < 1.8) continue;
            if (projTmp[0] < -48 || projTmp[0] > cam.w + 48 || projTmp[1] < -24 || projTmp[1] > cam.h + 24) continue;

            boolean hovered = Math.hypot(projTmp[0] - centerX, projTmp[1] - centerY) <= 34.0;
            int accent = c.active ? pulseCol : (coded ? c.leadCat.codedColor : baseIdle);
            String distStr = Math.round(c.dist) + "m";

            if (hovered) {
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
                int bx = clamp((int) Math.round(projTmp[0] - w * 0.5), 4, Math.max(4, cam.w - w - 4));
                int by = clamp((int) Math.round(projTmp[1] - h - 4), 4, Math.max(4, cam.h - h - 4));
                nodes.add(new LabelNode(accent, c.active, projTmp[0], projTmp[1], true, bx, by, w, h, l1, l2, l3));
            } else {
                String l1 = c.title + (c.totalBlocks > 1 ? " ×" + c.totalBlocks : "") + " · " + distStr;
                int w = Gfx.width(l1) + 14;
                int h = 13;
                int bx = clamp((int) Math.round(projTmp[0] - w * 0.5), 4, Math.max(4, cam.w - w - 4));
                int by = clamp((int) Math.round(projTmp[1] - h * 0.5), 4, Math.max(4, cam.h - h - 4));
                nodes.add(new LabelNode(accent, c.active, projTmp[0], projTmp[1], false, bx, by, w, h, l1, "", ""));
            }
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
            if (Math.hypot(cx - n.anchorX, cy - n.anchorY) > (n.hovered ? 26 : 16)) {
                Gfx.smoothLine(ctx, n.anchorX, n.anchorY, cx, cy, Theme.alpha(n.accent, 0.30f), 0.85f);
                Gfx.rect(ctx, (int) Math.round(n.anchorX) - 1, (int) Math.round(n.anchorY) - 1, 2, 2,
                        Theme.alpha(n.accent, 0.80f));
            }

            float rimA = n.active ? (0.62f + 0.28f * pulse) : (n.hovered ? 0.80f : 0.42f);
            Gfx.roundRect(ctx, n.x, n.y, n.w, n.h, 4, Theme.alpha(Theme.BG_MAIN, n.hovered ? 0.94f : 0.82f));
            Gfx.roundBorder(ctx, n.x, n.y, n.w, n.h, 4, Theme.alpha(n.accent, rimA));
            Gfx.rect(ctx, n.x + 3, n.y + (n.hovered ? 5 : 4), 2, n.hovered ? 6 : 5, n.accent);

            if (n.hovered) {
                Gfx.text(ctx, n.line1, n.x + 8, n.y + 3, Theme.WHITE);
                Gfx.text(ctx, n.line2, n.x + 8, n.y + 13, n.active ? n.accent : Theme.SILVER);
                Gfx.text(ctx, n.line3, n.x + 8, n.y + 23, Theme.MUTED);
            } else {
                Gfx.text(ctx, n.line1, n.x + 8, n.y + 3, n.active ? Theme.WHITE : Theme.SILVER);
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
        if (clockCount > 0) {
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

        int minW = Gfx.width(title) + 20 + Gfx.width(meta);
        String[] lefts = new String[rows];
        String[] rights = new String[rows];
        boolean[] acts = new boolean[rows];

        double px = mc.player.getX();
        double pz = mc.player.getZ();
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
        Gfx.text(ctx, title, x + 7, y + 5, Theme.WHITE);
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
            Gfx.rect(ctx, x + 6, ry + 1, 2, 7, pip);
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
}
