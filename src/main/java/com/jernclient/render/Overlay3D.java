package com.jernclient.render;

import com.jernclient.gui.Gfx;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.Vec3d;

/**
 * Draws 3D things (boxes, lines) as a 2D overlay by projecting world coordinates with the
 * camera's position, rotation and the FOV option. Uses only plain GUI drawing, so it does not
 * depend on the world renderer. Accuracy is approximate while the FOV is being changed by
 * sprinting or potion effects.
 */
public final class Overlay3D {
    private final DrawContext ctx;
    private final double cx, cy, cz;
    private final double fx, fy, fz, rx, rz, ux, uy, uz;
    private final double tanHalf, aspect;
    public final int w, h;

    private Overlay3D(DrawContext ctx, Vec3d pos, float yawDeg, float pitchDeg, double fovDeg, int w, int h) {
        this.ctx = ctx;
        this.cx = pos.x;
        this.cy = pos.y;
        this.cz = pos.z;
        double yaw = Math.toRadians(yawDeg), pitch = Math.toRadians(pitchDeg);
        fx = -Math.sin(yaw) * Math.cos(pitch);
        fy = -Math.sin(pitch);
        fz = Math.cos(yaw) * Math.cos(pitch);
        rx = -Math.cos(yaw);
        rz = -Math.sin(yaw);
        // up = right x forward
        ux = -rz * fy;
        uy = rz * fx - rx * fz;
        uz = rx * fy;
        this.tanHalf = Math.tan(Math.toRadians(fovDeg) / 2.0);
        this.aspect = w / (double) h;
        this.w = w;
        this.h = h;
    }

    public static Overlay3D begin(DrawContext ctx, MinecraftClient mc, float tickDelta) {
        Entity e = mc.getCameraEntity();
        if (e == null) return null;
        Vec3d pos = e.getCameraPosVec(tickDelta);
        return new Overlay3D(ctx, pos, e.getYaw(tickDelta), e.getPitch(tickDelta),
                mc.options.getFov().getValue(), mc.getWindow().getScaledWidth(), mc.getWindow().getScaledHeight());
    }

    /** @return {screenX, screenY, depth}; depth <= 0 means behind the camera */
    public double[] project(double x, double y, double z) {
        double dx = x - cx, dy = y - cy, dz = z - cz;
        double px = dx * rx + dz * rz;                 // right
        double py = dx * ux + dy * uy + dz * uz;       // up
        double pz = dx * fx + dy * fy + dz * fz;       // forward
        if (pz > 0.05) {
            double nx = px / (pz * tanHalf * aspect);
            double ny = py / (pz * tanHalf);
            return new double[] {(nx * 0.5 + 0.5) * w, (0.5 - ny * 0.5) * h, pz};
        }
        // behind: point in the same direction on screen but far outside, so tracers still point the right way
        double len = Math.max(1e-6, Math.hypot(px, py));
        return new double[] {w * 0.5 + px / len * w * 2, h * 0.5 - py / len * h * 2, pz};
    }

    public void line3(double x0, double y0, double z0, double x1, double y1, double z1, int color, int thick) {
        double[] a = project(x0, y0, z0), b = project(x1, y1, z1);
        if (a[2] <= 0.05 && b[2] <= 0.05) return;
        Gfx.line(ctx, a[0], a[1], b[0], b[1], color, thick, w, h);
    }

    /** Wireframe box around one block. */
    public void blockBox(int bx, int by, int bz, int color, int thick) {
        box(bx, by, bz, bx + 1, by + 1, bz + 1, color, thick);
    }

    public void box(double x0, double y0, double z0, double x1, double y1, double z1, int color, int thick) {
        double[][] c = {
            {x0, y0, z0}, {x1, y0, z0}, {x1, y0, z1}, {x0, y0, z1},
            {x0, y1, z0}, {x1, y1, z0}, {x1, y1, z1}, {x0, y1, z1}
        };
        double[][] p = new double[8][];
        boolean any = false;
        for (int i = 0; i < 8; i++) {
            p[i] = project(c[i][0], c[i][1], c[i][2]);
            if (p[i][2] > 0.05) any = true;
        }
        if (!any) return;
        int[][] edges = {{0,1},{1,2},{2,3},{3,0},{4,5},{5,6},{6,7},{7,4},{0,4},{1,5},{2,6},{3,7}};
        for (int[] e : edges) {
            if (p[e[0]][2] <= 0.05 || p[e[1]][2] <= 0.05) continue;
            Gfx.line(ctx, p[e[0]][0], p[e[0]][1], p[e[1]][0], p[e[1]][1], color, thick, w, h);
        }
    }

    /** Line from a screen origin ("Crosshair", "Bottom", "Top") to a world point. */
    public void tracer(String origin, double x, double y, double z, int color, int thick) {
        double[] p = project(x, y, z);
        double ox = w / 2.0, oy = "Bottom".equals(origin) ? h : ("Top".equals(origin) ? 0 : h / 2.0);
        Gfx.line(ctx, ox, oy, p[0], p[1], color, thick, w, h);
    }
}
