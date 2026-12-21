package com.jernclient.render;

import com.jernclient.gui.Gfx;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.Vec3d;

/**
 * Draws 3D boxes and lines as a 2D overlay using camera-space projection with proper near-plane
 * clipping (prevents flipping/spinning when flying close or through boxes) and zero per-box
 * array allocations.
 */
public final class Overlay3D {
    private static final double NEAR = 0.08;
    private static final int[][] EDGES = {
            {0, 1}, {1, 2}, {2, 3}, {3, 0},
            {4, 5}, {5, 6}, {6, 7}, {7, 4},
            {0, 4}, {1, 5}, {2, 6}, {3, 7}
    };

    private final DrawContext ctx;
    private final double cx, cy, cz;
    private final double fx, fy, fz, rx, rz, ux, uy, uz;
    private final double invTanHalf, invTanHalfAspect;
    public final int w, h;
    private final double halfW, halfH;

    // Reusable scratch buffers (zero allocations per box)
    private final double[] px8 = new double[8];
    private final double[] py8 = new double[8];
    private final double[] pz8 = new double[8];
    private final double[] sx8 = new double[8];
    private final double[] sy8 = new double[8];

    private Overlay3D(DrawContext ctx, Vec3d pos, float yawDeg, float pitchDeg, double fovDeg, int w, int h) {
        this.ctx = ctx;
        this.cx = pos.x;
        this.cy = pos.y;
        this.cz = pos.z;

        double yaw = Math.toRadians(yawDeg);
        double pitch = Math.toRadians(pitchDeg);
        fx = -Math.sin(yaw) * Math.cos(pitch);
        fy = -Math.sin(pitch);
        fz = Math.cos(yaw) * Math.cos(pitch);
        rx = -Math.cos(yaw);
        rz = -Math.sin(yaw);
        // up = right x forward
        ux = -rz * fy;
        uy = rz * fx - rx * fz;
        uz = rx * fy;

        double tanHalf = Math.tan(Math.toRadians(fovDeg) * 0.5);
        double aspect = w / (double) h;
        this.invTanHalf = 1.0 / tanHalf;
        this.invTanHalfAspect = 1.0 / (tanHalf * aspect);
        this.w = w;
        this.h = h;
        this.halfW = w * 0.5;
        this.halfH = h * 0.5;
    }

    public static Overlay3D begin(DrawContext ctx, MinecraftClient mc, float tickDelta) {
        Entity e = mc.getCameraEntity();
        if (e == null) return null;
        Vec3d pos = e.getCameraPosVec(tickDelta);
        return new Overlay3D(
                ctx,
                pos,
                e.getYaw(tickDelta),
                e.getPitch(tickDelta),
                mc.options.getFov().getValue(),
                mc.getWindow().getScaledWidth(),
                mc.getWindow().getScaledHeight()
        );
    }

    /** @return {screenX, screenY, depth}; depth <= 0 means behind the camera */
    public double[] project(double x, double y, double z) {
        double dx = x - cx, dy = y - cy, dz = z - cz;
        double px = dx * rx + dz * rz;
        double py = dx * ux + dy * uy + dz * uz;
        double pz = dx * fx + dy * fy + dz * fz;
        if (pz > NEAR) {
            double sx = (px / pz * invTanHalfAspect * 0.5 + 0.5) * w;
            double sy = (0.5 - py / pz * invTanHalf * 0.5) * h;
            return new double[] {sx, sy, pz};
        }
        double len = Math.max(1e-6, Math.hypot(px, py));
        return new double[] {halfW + (px / len) * w * 1.5, halfH - (py / len) * h * 1.5, pz};
    }

    /** Draws a line in camera space with exact near-plane clipping. */
    private void drawClippedEdge(double ax, double ay, double az, double bx, double by, double bz, int color, int thick) {
        boolean aIn = az > NEAR;
        boolean bIn = bz > NEAR;
        if (!aIn && !bIn) return;

        if (!aIn) {
            double t = (NEAR - az) / (bz - az);
            ax = ax + (bx - ax) * t;
            ay = ay + (by - ay) * t;
            az = NEAR;
        } else if (!bIn) {
            double t = (NEAR - bz) / (az - bz);
            bx = bx + (ax - bx) * t;
            by = by + (ay - by) * t;
            bz = NEAR;
        }

        double sx0 = (ax / az * invTanHalfAspect * 0.5 + 0.5) * w;
        double sy0 = (0.5 - ay / az * invTanHalf * 0.5) * h;
        double sx1 = (bx / bz * invTanHalfAspect * 0.5 + 0.5) * w;
        double sy1 = (0.5 - by / bz * invTanHalf * 0.5) * h;

        // Fast screen-bounds reject
        if ((sx0 < -2 && sx1 < -2) || (sx0 > w + 2 && sx1 > w + 2)
                || (sy0 < -2 && sy1 < -2) || (sy0 > h + 2 && sy1 > h + 2)) {
            return;
        }

        Gfx.line(ctx, sx0, sy0, sx1, sy1, color, thick, w, h);
    }

    public void line3(double x0, double y0, double z0, double x1, double y1, double z1, int color, int thick) {
        double dx0 = x0 - cx, dy0 = y0 - cy, dz0 = z0 - cz;
        double dx1 = x1 - cx, dy1 = y1 - cy, dz1 = z1 - cz;
        drawClippedEdge(
                dx0 * rx + dz0 * rz, dx0 * ux + dy0 * uy + dz0 * uz, dx0 * fx + dy0 * fy + dz0 * fz,
                dx1 * rx + dz1 * rz, dx1 * ux + dy1 * uy + dz1 * uz, dx1 * fx + dy1 * fy + dz1 * fz,
                color, thick
        );
    }

    /** Wireframe box around one block. */
    public void blockBox(int bx, int by, int bz, int color, int thick) {
        box(bx, by, bz, bx + 1, by + 1, bz + 1, color, thick);
    }

    public void box(double x0, double y0, double z0, double x1, double y1, double z1, int color, int thick) {
        double dx0 = x0 - cx, dy0 = y0 - cy, dz0 = z0 - cz;
        double dx1 = x1 - cx, dy1 = y1 - cy, dz1 = z1 - cz;

        // Transform all 8 corners into camera space without allocating any arrays
        boolean anyIn = false;
        boolean allIn = true;
        double minX = Double.POSITIVE_INFINITY, maxX = Double.NEGATIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;

        for (int i = 0; i < 8; i++) {
            double dx = (i == 1 || i == 2 || i == 5 || i == 6) ? dx1 : dx0;
            double dy = (i >= 4) ? dy1 : dy0;
            double dz = (i == 2 || i == 3 || i == 6 || i == 7) ? dz1 : dz0;

            double px = dx * rx + dz * rz;
            double py = dx * ux + dy * uy + dz * uz;
            double pz = dx * fx + dy * fy + dz * fz;

            px8[i] = px;
            py8[i] = py;
            pz8[i] = pz;

            if (pz > NEAR) {
                anyIn = true;
                double sx = (px / pz * invTanHalfAspect * 0.5 + 0.5) * w;
                double sy = (0.5 - py / pz * invTanHalf * 0.5) * h;
                sx8[i] = sx;
                sy8[i] = sy;
                if (sx < minX) minX = sx;
                if (sx > maxX) maxX = sx;
                if (sy < minY) minY = sy;
                if (sy > maxY) maxY = sy;
            } else {
                allIn = false;
            }
        }

        if (!anyIn) return;
        // If all corners are in front of the camera and outside the screen, skip the whole box
        if (allIn && (maxX < -2 || minX > w + 2 || maxY < -2 || minY > h + 2)) return;

        for (int[] e : EDGES) {
            int a = e[0], b = e[1];
            if (pz8[a] > NEAR && pz8[b] > NEAR) {
                double sx0 = sx8[a], sy0 = sy8[a], sx1 = sx8[b], sy1 = sy8[b];
                if ((sx0 < -2 && sx1 < -2) || (sx0 > w + 2 && sx1 > w + 2)
                        || (sy0 < -2 && sy1 < -2) || (sy0 > h + 2 && sy1 > h + 2)) {
                    continue;
                }
                Gfx.line(ctx, sx0, sy0, sx1, sy1, color, thick, w, h);
            } else {
                drawClippedEdge(px8[a], py8[a], pz8[a], px8[b], py8[b], pz8[b], color, thick);
            }
        }
    }

    /** Line from a screen origin ("Crosshair", "Bottom", "Top") to a world point. */
    public void tracer(String origin, double x, double y, double z, int color, int thick) {
        double[] p = project(x, y, z);
        double ox = halfW;
        double oy = "Bottom".equals(origin) ? h : ("Top".equals(origin) ? 0 : halfH);
        Gfx.line(ctx, ox, oy, p[0], p[1], color, thick, w, h);
    }
}
