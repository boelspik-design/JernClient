package com.jernclient.render;

import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.option.Perspective;
import net.minecraft.entity.Entity;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import net.minecraft.world.World;

/**
 * Draws true 3D shaded faces, clipped wireframe boxes, glow halos, clamped labels,
 * and smooth tracers as a 2D overlay with F5 pullback and zero per-box allocations.
 */
public final class Overlay3D {
    private static final double NEAR = 0.1;
    private static final double[] CLIP_OFF = {-0.1, 0.1};
    private static final int[][] EDGES = {
            {0, 1}, {1, 2}, {2, 3}, {3, 0},
            {4, 5}, {5, 6}, {6, 7}, {7, 4},
            {0, 4}, {1, 5}, {2, 6}, {3, 7}
    };
    private static final int[][] FACES = {
            {0, 1, 2, 3}, // 0: -Y (bottom)
            {4, 5, 6, 7}, // 1: +Y (top)
            {0, 1, 5, 4}, // 2: -Z (north)
            {3, 2, 6, 7}, // 3: +Z (south)
            {0, 3, 7, 4}, // 4: -X (west)
            {1, 2, 6, 5}  // 5: +X (east)
    };
    private static final float[] FACE_SHADE = {0.72f, 1.00f, 0.88f, 0.88f, 0.80f, 0.80f};

    private final DrawContext ctx;
    private final double cx, cy, cz;
    private final double fx, fy, fz, rx, rz, ux, uy, uz;
    private final double invTanHalf, invTanHalfAspect;
    public final int w, h;
    private final double halfW, halfH;

    private final double[] px8 = new double[8];
    private final double[] py8 = new double[8];
    private final double[] pz8 = new double[8];
    private final double[] sx8 = new double[8];
    private final double[] sy8 = new double[8];

    // Reusable buffers for near-plane polygon clipping & scanline face fill
    private final double[] clipX = new double[8];
    private final double[] clipY = new double[8];
    private final double[] clipZ = new double[8];
    private final double[] polyX = new double[8];
    private final double[] polyY = new double[8];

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
        ux = -rz * fy;
        uy = rz * fx - rx * fz;
        uz = rx * fy;

        double tanHalf = Math.tan(Math.toRadians(fovDeg) * 0.5);
        double aspect = w / (double) Math.max(1, h);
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

        Perspective perspective = mc.options.getPerspective();
        float yaw = e.getYaw(tickDelta);
        float pitch = e.getPitch(tickDelta);
        boolean thirdPerson = (e == mc.player) && !perspective.isFirstPerson();
        if (thirdPerson && perspective.isFrontView()) {
            yaw += 180.0f;
            pitch = -pitch;
        }

        Vec3d pos = e.getCameraPosVec(tickDelta);
        if (thirdPerson && mc.world != null) {
            double yRad = Math.toRadians(yaw);
            double pRad = Math.toRadians(pitch);
            double fwdX = -Math.sin(yRad) * Math.cos(pRad);
            double fwdY = -Math.sin(pRad);
            double fwdZ = Math.cos(yRad) * Math.cos(pRad);
            pos = clipThirdPersonPos(mc.world, e, pos, fwdX, fwdY, fwdZ);
        }

        return new Overlay3D(
                ctx, pos, yaw, pitch,
                mc.options.getFov().getValue(),
                mc.getWindow().getScaledWidth(),
                mc.getWindow().getScaledHeight()
        );
    }

    /** Matches vanilla F5 4-block camera pullback with ±0.1 block wall-collision raycasts. */
    private static Vec3d clipThirdPersonPos(World world, Entity e, Vec3d eye, double fx, double fy, double fz) {
        double hitDist = 4.0;
        for (int i = 0; i < 8; i++) {
            double ox = CLIP_OFF[i & 1];
            double oy = CLIP_OFF[(i >> 1) & 1];
            double oz = CLIP_OFF[(i >> 2) & 1];
            Vec3d start = new Vec3d(eye.x + ox, eye.y + oy, eye.z + oz);
            Vec3d end = new Vec3d(start.x - fx * hitDist, start.y - fy * hitDist, start.z - fz * hitDist);
            HitResult hr = world.raycast(new RaycastContext(
                    start, end, RaycastContext.ShapeType.VISUAL, RaycastContext.FluidHandling.NONE, e
            ));
            if (hr.getType() != HitResult.Type.MISS) {
                double d = hr.getPos().distanceTo(start);
                if (d < hitDist) hitDist = d;
            }
        }
        return new Vec3d(eye.x - fx * hitDist, eye.y - fy * hitDist, eye.z - fz * hitDist);
    }

    /** @return {screenX, screenY, depth}; depth <= NEAR means behind or on the camera plane */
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

    /** Zero-allocation Liang-Barsky 2D screen clip before calling Gfx.smoothLine. */
    private void clipAndDraw2D(double sx0, double sy0, double sx1, double sy1, int color, float thick) {
        if (((color >>> 24) & 0xFF) < 2) return;
        if (!finite(sx0) || !finite(sy0) || !finite(sx1) || !finite(sy1)) return;

        double pad = Math.max(2.0, thick);
        double minX = -pad, maxX = w + pad;
        double minY = -pad, maxY = h + pad;

        double dx = sx1 - sx0;
        double dy = sy1 - sy0;
        double t0 = 0.0, t1 = 1.0;

        if (Math.abs(dx) < 1e-9) {
            if (sx0 < minX || sx0 > maxX) return;
        } else {
            double r0 = (minX - sx0) / dx;
            double r1 = (maxX - sx0) / dx;
            if (dx > 0.0) {
                if (r0 > t0) t0 = r0;
                if (r1 < t1) t1 = r1;
            } else {
                if (r1 > t0) t0 = r1;
                if (r0 < t1) t1 = r0;
            }
            if (t0 > t1) return;
        }

        if (Math.abs(dy) < 1e-9) {
            if (sy0 < minY || sy0 > maxY) return;
        } else {
            double r0 = (minY - sy0) / dy;
            double r1 = (maxY - sy0) / dy;
            if (dy > 0.0) {
                if (r0 > t0) t0 = r0;
                if (r1 < t1) t1 = r1;
            } else {
                if (r1 > t0) t0 = r1;
                if (r0 < t1) t1 = r0;
            }
            if (t0 > t1) return;
        }

        double cx0 = sx0 + dx * t0;
        double cy0 = sy0 + dy * t0;
        double cx1 = sx0 + dx * t1;
        double cy1 = sy0 + dy * t1;
        if (!finite(cx0) || !finite(cy0) || !finite(cx1) || !finite(cy1)) return;
        if (Math.hypot(cx1 - cx0, cy1 - cy0) < 0.75) return;

        Gfx.smoothLine(ctx, cx0, cy0, cx1, cy1, color, thick);
    }

    private void drawClippedEdge(double ax, double ay, double az, double bx, double by, double bz, int color, float thick) {
        if (((color >>> 24) & 0xFF) < 2) return;
        boolean aIn = az > NEAR;
        boolean bIn = bz > NEAR;
        if (!aIn && !bIn) return;

        if (!aIn) {
            double t = (NEAR - az) / (bz - az);
            ax += (bx - ax) * t;
            ay += (by - ay) * t;
            az = NEAR;
        } else if (!bIn) {
            double t = (NEAR - bz) / (az - bz);
            bx += (ax - bx) * t;
            by += (ay - by) * t;
            bz = NEAR;
        }

        double sx0 = (ax / az * invTanHalfAspect * 0.5 + 0.5) * w;
        double sy0 = (0.5 - ay / az * invTanHalf * 0.5) * h;
        double sx1 = (bx / bz * invTanHalfAspect * 0.5 + 0.5) * w;
        double sy1 = (0.5 - by / bz * invTanHalf * 0.5) * h;
        clipAndDraw2D(sx0, sy0, sx1, sy1, color, thick);
    }

    /** Clips a 4-vertex cube face to the camera near plane and fills the exact projected 3D quad. */
    private void fillClippedFace(int[] face, int color) {
        if (((color >>> 24) & 0xFF) < 2) return;

        int n = 0;
        int prev = face[3];
        double pxP = px8[prev], pyP = py8[prev], pzP = pz8[prev];
        boolean prevIn = pzP >= NEAR;

        for (int i = 0; i < 4; i++) {
            int curr = face[i];
            double pxC = px8[curr], pyC = py8[curr], pzC = pz8[curr];
            boolean currIn = pzC >= NEAR;

            if (currIn) {
                if (!prevIn) {
                    double t = (NEAR - pzP) / (pzC - pzP);
                    clipX[n] = pxP + (pxC - pxP) * t;
                    clipY[n] = pyP + (pyC - pyP) * t;
                    clipZ[n] = NEAR;
                    n++;
                }
                clipX[n] = pxC;
                clipY[n] = pyC;
                clipZ[n] = pzC;
                n++;
            } else if (prevIn) {
                double t = (NEAR - pzP) / (pzC - pzP);
                clipX[n] = pxP + (pxC - pxP) * t;
                clipY[n] = pyP + (pyC - pyP) * t;
                clipZ[n] = NEAR;
                n++;
            }

            prev = curr;
            pxP = pxC;
            pyP = pyC;
            pzP = pzC;
            prevIn = currIn;
        }

        if (n < 3) return;

        double minX = Double.POSITIVE_INFINITY, maxX = Double.NEGATIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < n; i++) {
            double sx = (clipX[i] / clipZ[i] * invTanHalfAspect * 0.5 + 0.5) * w;
            double sy = (0.5 - clipY[i] / clipZ[i] * invTanHalf * 0.5) * h;
            if (!finite(sx) || !finite(sy)) return;
            polyX[i] = sx;
            polyY[i] = sy;
            if (sx < minX) minX = sx;
            if (sx > maxX) maxX = sx;
            if (sy < minY) minY = sy;
            if (sy > maxY) maxY = sy;
        }

        if (maxX <= 0.0 || minX >= w || maxY <= 0.0 || minY >= h) return;

        // Fast path for tiny distant cubes
        if ((maxX - minX) < 3.0 && (maxY - minY) < 3.0) {
            int fx0 = Math.max(0, (int) Math.floor(minX));
            int fy0 = Math.max(0, (int) Math.floor(minY));
            int fw = Math.min(w, (int) Math.ceil(maxX)) - fx0;
            int fh = Math.min(h, (int) Math.ceil(maxY)) - fy0;
            if (fw > 0 && fh > 0) Gfx.rect(ctx, fx0, fy0, fw, fh, color);
            return;
        }

        // Exact half-open scanline fill (zero seams and zero double-blended overlaps between faces)
        int yStart = Math.max(0, (int) Math.ceil(minY - 0.5));
        int yEnd = Math.min(h - 1, (int) Math.floor(maxY - 0.5));
        for (int y = yStart; y <= yEnd; y++) {
            double yc = y + 0.5;
            double xL = Double.POSITIVE_INFINITY;
            double xR = Double.NEGATIVE_INFINITY;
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
                int ix0 = Math.max(0, (int) Math.ceil(xL - 0.5));
                int ix1 = Math.min(w, (int) Math.ceil(xR - 0.5));
                if (ix1 > ix0) {
                    Gfx.rect(ctx, ix0, y, ix1 - ix0, 1, color);
                }
            }
        }
    }

    public void line3(double x0, double y0, double z0, double x1, double y1, double z1, int color, int thick) {
        line3(x0, y0, z0, x1, y1, z1, color, (float) thick);
    }

    public void line3(double x0, double y0, double z0, double x1, double y1, double z1, int color, float thick) {
        double dx0 = x0 - cx, dy0 = y0 - cy, dz0 = z0 - cz;
        double dx1 = x1 - cx, dy1 = y1 - cy, dz1 = z1 - cz;
        drawClippedEdge(
                dx0 * rx + dz0 * rz, dx0 * ux + dy0 * uy + dz0 * uz, dx0 * fx + dy0 * fy + dz0 * fz,
                dx1 * rx + dz1 * rz, dx1 * ux + dy1 * uy + dz1 * uz, dx1 * fx + dy1 * fy + dz1 * fz,
                color, thick
        );
    }

    public void blockBox(int bx, int by, int bz, int color, int thick) {
        drawBoxInternal(bx, by, bz, bx + 1, by + 1, bz + 1, false, true, false, 0, color, thick);
    }

    public void blockEsp(int bx, int by, int bz, boolean fill, boolean outline, int fillColor, int outlineColor, int thick) {
        blockEsp(bx, by, bz, fill, outline, false, 1.0f, fillColor, outlineColor, thick);
    }

    /** Full ESP box: true perspective 3D shaded faces + optional glow halo + clipped outline in one pass. */
    public void blockEsp(int bx, int by, int bz, boolean fill, boolean outline, boolean glow, float size,
                         int fillColor, int outlineColor, int thick) {
        double pad = (1.0 - size) * 0.5;
        drawBoxInternal(
                bx + pad, by + pad, bz + pad,
                bx + pad + size, by + pad + size, bz + pad + size,
                fill, outline, glow, fillColor, outlineColor, thick
        );
    }

    public void box(double x0, double y0, double z0, double x1, double y1, double z1, int color, int thick) {
        drawBoxInternal(
                Math.min(x0, x1), Math.min(y0, y1), Math.min(z0, z1),
                Math.max(x0, x1), Math.max(y0, y1), Math.max(z0, z1),
                false, true, false, 0, color, thick
        );
    }

    private void drawBoxInternal(double x0, double y0, double z0, double x1, double y1, double z1,
                                 boolean fill, boolean outline, boolean glow,
                                 int fillColor, int outlineColor, int thick) {
        double dx0 = x0 - cx, dy0 = y0 - cy, dz0 = z0 - cz;
        double dx1 = x1 - cx, dy1 = y1 - cy, dz1 = z1 - cz;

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
        if (allIn && (maxX < -2 || minX > w + 2 || maxY < -2 || minY > h + 2)) return;

        // Draw only front-facing 3D cube faces (works even when partially behind the near plane)
        if (fill && ((fillColor >>> 24) & 0xFF) >= 2) {
            boolean[] front = {
                    dy0 > 0.0, // -Y bottom
                    dy1 < 0.0, // +Y top
                    dz0 > 0.0, // -Z north
                    dz1 < 0.0, // +Z south
                    dx0 > 0.0, // -X west
                    dx1 < 0.0  // +X east
            };
            for (int f = 0; f < 6; f++) {
                if (front[f]) {
                    fillClippedFace(FACES[f], Theme.alpha(fillColor, FACE_SHADE[f]));
                }
            }
        }

        if (outline && ((outlineColor >>> 24) & 0xFF) >= 2) {
            int haloColor = glow ? Theme.alpha(outlineColor, ((outlineColor >>> 24) / 255f) * 0.16f) : 0;
            float glowThick = Math.max(thick + 2, thick * 2.5f);

            for (int[] e : EDGES) {
                int a = e[0], b = e[1];
                if (pz8[a] > NEAR && pz8[b] > NEAR) {
                    if (glow) clipAndDraw2D(sx8[a], sy8[a], sx8[b], sy8[b], haloColor, glowThick);
                    clipAndDraw2D(sx8[a], sy8[a], sx8[b], sy8[b], outlineColor, thick);
                } else {
                    if (glow) drawClippedEdge(px8[a], py8[a], pz8[a], px8[b], py8[b], pz8[b], haloColor, glowThick);
                    drawClippedEdge(px8[a], py8[a], pz8[a], px8[b], py8[b], pz8[b], outlineColor, thick);
                }
            }
        }
    }

    /** Crisp floating label clamped cleanly inside the viewport so edges never slice off text. */
    public void label(String text, double x, double y, double z, int textColor, float alpha) {
        if (alpha <= 0.04f || text == null || text.isEmpty()) return;
        double[] p = project(x, y, z);
        if (p[2] <= NEAR || !finite(p[0]) || !finite(p[1])) return;
        if (p[0] < -4 || p[0] > w + 4 || p[1] < -4 || p[1] > h + 4) return;

        int tw = Gfx.width(text);
        int maxLx = Math.max(4, w - tw - 4);
        int maxLy = Math.max(4, h - 12);
        int lx = Math.max(4, Math.min(maxLx, (int) Math.round(p[0]) - tw / 2));
        int ly = Math.max(4, Math.min(maxLy, (int) Math.round(p[1]) - 10));

        float b = Theme.blend();
        Gfx.roundRect(ctx, lx - 3, ly - 2, tw + 6, 11, 3, Theme.alpha(Theme.BG_SECOND, (0.72f + 0.18f * b) * alpha));
        if (b > 0.02f) {
            Gfx.roundBorder(ctx, lx - 3, ly - 2, tw + 6, 11, 3, Theme.alpha(Theme.BORDER, 0.45f * alpha * b));
        }
        Gfx.text(ctx, text, lx, ly, Theme.alpha(textColor, alpha));
    }

    /** Clipped screen-space tracer that points safely toward the screen edge even when behind you. */
    public void tracer(String origin, double x, double y, double z, int color, int thick) {
        if (((color >>> 24) & 0xFF) < 2) return;
        double dx = x - cx, dy = y - cy, dz = z - cz;
        double px = dx * rx + dz * rz;
        double py = dx * ux + dy * uy + dz * uz;
        double pz = dx * fx + dy * fy + dz * fz;

        double ox = halfW;
        double oy = "Bottom".equals(origin) ? h : ("Top".equals(origin) ? 0 : halfH);

        double tx, ty;
        if (pz > NEAR) {
            tx = (px / pz * invTanHalfAspect * 0.5 + 0.5) * w;
            ty = (0.5 - py / pz * invTanHalf * 0.5) * h;
        } else {
            double len = Math.hypot(px, py);
            if (len < 1e-6) {
                tx = halfW;
                ty = h;
            } else {
                double span = w + h;
                tx = halfW + (px / len) * span;
                ty = halfH - (py / len) * span;
            }
        }
        clipAndDraw2D(ox, oy, tx, ty, color, thick);
    }

    private static boolean finite(double v) {
        return !Double.isNaN(v) && !Double.isInfinite(v);
    }
}
