package com.jernclient.render;

import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.util.math.ChunkPos;
import org.joml.Vector4f;

import java.util.Set;

/**
 * Perspective-locked rounded glowing chunk sheet driven by WorldProjection.
 * Evaluates the exact rounded signed distance via a 3x3 plane homography and fills
 * run-length encoded horizontal spans so adjacent bands never overlap or seam.
 * Works seamlessly for single chunks, merged rectangles, and irregular L/T/blob clusters.
 */
public final class SusChunkGlowRenderer {
    private static final float NEAR_W = 0.05f;
    private static final double INV_NEAR_W = 1.0 / NEAR_W;
    private static final double MAX_HALF_CHUNK = 7.0;

    // 10 segments per quarter-circle -> silky anti-aliased corner curves up close
    private static final int ARC_SEG = 10;
    private static final double[] ARC_COS = new double[ARC_SEG + 1];
    private static final double[] ARC_SIN = new double[ARC_SEG + 1];

    // 21 smooth alpha buckets: 0..5 outer halo, 6..19 inner glow fade, 20 frosted core wash
    private static final int OUTER_BUCKETS = 6;
    private static final int INNER_BUCKETS = 14;
    private static final int CORE_BUCKET = OUTER_BUCKETS + INNER_BUCKETS;
    private static final int TOTAL_BUCKETS = CORE_BUCKET + 1;
    private static final float CENTER_ALPHA = 0.19f;
    private static final float OUTER_PEAK_ALPHA = 0.42f;
    private static final float INNER_PEAK_ALPHA = 0.64f;
    private static final float[] BUCKET_ALPHA = new float[TOTAL_BUCKETS];

    // Reusable per-frame scratch buffers (zero heap allocation in render path)
    private static final int[] BUCKET_ARGB = new int[TOTAL_BUCKETS];
    private static final Vector4f P0 = new Vector4f();
    private static final Vector4f P1 = new Vector4f();
    private static final Vector4f P2 = new Vector4f();
    private static final Vector4f[] CLIP_IN = new Vector4f[8];
    private static final Vector4f[] CLIP_A = new Vector4f[16];
    private static final Vector4f[] CLIP_B = new Vector4f[16];
    private static final double[] POLY_X = new double[16];
    private static final double[] POLY_Y = new double[16];
    private static final float[] SEG_OUT = new float[4];

    static {
        for (int i = 0; i <= ARC_SEG; i++) {
            double a = (Math.PI * 0.5) * i / ARC_SEG;
            ARC_COS[i] = Math.cos(a);
            ARC_SIN[i] = Math.sin(a);
        }
        for (int i = 0; i < OUTER_BUCKETS; i++) {
            float f = (i + 0.5f) / OUTER_BUCKETS;
            BUCKET_ALPHA[i] = OUTER_PEAK_ALPHA * f;
        }
        for (int i = 0; i < INNER_BUCKETS; i++) {
            float f = (i + 0.5f) / INNER_BUCKETS;
            BUCKET_ALPHA[OUTER_BUCKETS + i] = CENTER_ALPHA + (INNER_PEAK_ALPHA - CENTER_ALPHA) * f;
        }
        BUCKET_ALPHA[CORE_BUCKET] = CENTER_ALPHA;

        for (int i = 0; i < CLIP_IN.length; i++) CLIP_IN[i] = new Vector4f();
        for (int i = 0; i < CLIP_A.length; i++) {
            CLIP_A[i] = new Vector4f();
            CLIP_B[i] = new Vector4f();
        }
    }

    private SusChunkGlowRenderer() {}

    /** Renders a single chunk with default frosted white styling. */
    public static void drawChunk(DrawContext ctx, int sw, int sh, int chunkX, int chunkZ, double y) {
        double x0 = chunkX * 16.0;
        double z0 = chunkZ * 16.0;
        drawRoundedArea(ctx, sw, sh, x0, z0, x0 + 16.0, z0 + 16.0, y,
                0xFFFFFFFF, 2.6, 3.2, 0.65, 2.3f, 1.0f);
    }

    /** Renders a merged set of chunks (rectangles take the fast SDF box path; irregular shapes merge seamlessly). */
    public static void drawCluster(
            DrawContext ctx, int sw, int sh,
            Set<ChunkPos> chunks, double y,
            int rgbColor, double cornerRadius, double innerGlowWidth,
            double outerHaloWidth, float rimWidth, float intensity
    ) {
        if (!WorldProjection.isValid() || chunks == null || chunks.isEmpty()
                || sw <= 0 || sh <= 0 || intensity <= 0.01f) {
            return;
        }

        int minCx = Integer.MAX_VALUE, maxCx = Integer.MIN_VALUE;
        int minCz = Integer.MAX_VALUE, maxCz = Integer.MIN_VALUE;
        for (ChunkPos cp : chunks) {
            if (cp.x < minCx) minCx = cp.x;
            if (cp.x > maxCx) maxCx = cp.x;
            if (cp.z < minCz) minCz = cp.z;
            if (cp.z > maxCz) maxCz = cp.z;
        }

        int gw = maxCx - minCx + 1;
        int gh = maxCz - minCz + 1;
        double minX = minCx * 16.0;
        double minZ = minCz * 16.0;
        double maxX = (maxCx + 1) * 16.0;
        double maxZ = (maxCz + 1) * 16.0;

        // Fast exact path for single chunks and full rectangular merged zones
        if (chunks.size() == gw * gh) {
            drawRoundedArea(ctx, sw, sh, minX, minZ, maxX, maxZ, y,
                    rgbColor, cornerRadius, innerGlowWidth, outerHaloWidth, rimWidth, intensity);
            return;
        }

        // General irregular cluster (L-shape, T-shape, etc.)
        boolean[] occ = new boolean[gw * gh];
        for (ChunkPos cp : chunks) {
            occ[(cp.z - minCz) * gw + (cp.x - minCx)] = true;
        }

        double r = Math.max(0.0, Math.min(cornerRadius, 5.0));
        double inW = Math.max(0.25, Math.min(innerGlowWidth, MAX_HALF_CHUNK));
        double outW = Math.max(0.0, Math.min(outerHaloWidth, 2.0));

        renderHomographySheet(ctx, sw, sh, minX, minZ, maxX, maxZ, y,
                rgbColor, r, inW, outW, intensity, occ, gw, gh, false);

        // Crisp rim with soft feather underneath strictly along exposed outer perimeter + rounded corners
        int baseColor = 0xFF000000 | (rgbColor & 0x00FFFFFF);
        int featherCol = Theme.alpha(baseColor, Math.min(1.0f, 0.36f * intensity));
        int coreCol = Theme.alpha(baseColor, Math.min(1.0f, 0.98f * intensity));

        drawClusterRimPass(ctx, sw, sh, chunks, y, r, featherCol, rimWidth + 2.4f);
        drawClusterRimPass(ctx, sw, sh, chunks, y, r, coreCol, rimWidth);
    }

    /** Renders a glowing rounded rectangular sheet covering [x0..x1] x [z0..z1] at elevation y. */
    public static void drawRoundedArea(
            DrawContext ctx, int sw, int sh,
            double x0, double z0, double x1, double z1, double y,
            int rgbColor, double cornerRadius, double innerGlowWidth,
            double outerHaloWidth, float rimWidth, float intensity
    ) {
        if (!WorldProjection.isValid() || sw <= 0 || sh <= 0 || intensity <= 0.01f) return;
        double w = x1 - x0;
        double h = z1 - z0;
        if (w <= 0.1 || h <= 0.1) return;

        double maxHalf = Math.min(w, h) * 0.48;
        double r = Math.max(0.0, Math.min(cornerRadius, maxHalf));
        double inW = Math.max(0.25, Math.min(innerGlowWidth, maxHalf));
        double outW = Math.max(0.0, Math.min(outerHaloWidth, 2.0));

        renderHomographySheet(ctx, sw, sh, x0, z0, x1, z1, y,
                rgbColor, r, inW, outW, intensity, null, 0, 0, true);

        int baseColor = 0xFF000000 | (rgbColor & 0x00FFFFFF);
        int featherCol = Theme.alpha(baseColor, Math.min(1.0f, 0.36f * intensity));
        int coreCol = Theme.alpha(baseColor, Math.min(1.0f, 0.98f * intensity));

        drawRectRimPass(ctx, sw, sh, x0, z0, x1, z1, y, r, featherCol, rimWidth + 2.4f);
        drawRectRimPass(ctx, sw, sh, x0, z0, x1, z1, y, r, coreCol, rimWidth);
    }

    private static void renderHomographySheet(
            DrawContext ctx, int sw, int sh,
            double minX, double minZ, double maxX, double maxZ, double y,
            int rgbColor, double r, double inW, double outW, float intensity,
            boolean[] occ, int gw, int gh, boolean isRect
    ) {
        double pad = outW + 0.10;
        double padMinX = minX - pad, padMinZ = minZ - pad;
        double padMaxX = maxX + pad, padMaxZ = maxZ + pad;

        // Clip padded outer quad against near planes to get tight screen scan bounds
        WorldProjection.toClip(padMinX, y, padMinZ, CLIP_IN[0]);
        WorldProjection.toClip(padMaxX, y, padMinZ, CLIP_IN[1]);
        WorldProjection.toClip(padMaxX, y, padMaxZ, CLIP_IN[2]);
        WorldProjection.toClip(padMinX, y, padMaxZ, CLIP_IN[3]);

        int n = clipPolyPlane(CLIP_IN, 4, CLIP_A, false);
        if (n < 3) return;
        n = clipPolyPlane(CLIP_A, n, CLIP_B, true);
        if (n < 3) return;

        double minSY = Double.POSITIVE_INFINITY, maxSY = Double.NEGATIVE_INFINITY;
        double minSX = Double.POSITIVE_INFINITY, maxSX = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < n; i++) {
            Vector4f v = CLIP_B[i];
            if (v.w < NEAR_W) return;
            float invW = 1.0f / v.w;
            double sx = (v.x * invW * 0.5 + 0.5) * sw;
            double sy = (0.5 - v.y * invW * 0.5) * sh;
            if (!Double.isFinite(sx) || !Double.isFinite(sy)) return;
            POLY_X[i] = sx;
            POLY_Y[i] = sy;
            if (sx < minSX) minSX = sx;
            if (sx > maxSX) maxSX = sx;
            if (sy < minSY) minSY = sy;
            if (sy > maxSY) maxSY = sy;
        }
        if (maxSX <= 0.0 || minSX >= sw || maxSY <= 0.0 || minSY >= sh) return;

        // Build 3x3 homography from cluster-center local (u, v) on y=renderY -> (clipX, clipY, clipW)
        double ox = (minX + maxX) * 0.5;
        double oz = (minZ + maxZ) * 0.5;
        WorldProjection.toClip(ox, y, oz, P0);
        WorldProjection.toClip(ox + 1.0, y, oz, P1);
        WorldProjection.toClip(ox, y, oz + 1.0, P2);

        double m00 = P1.x - P0.x, m01 = P2.x - P0.x, m02 = P0.x;
        double m10 = P1.y - P0.y, m11 = P2.y - P0.y, m12 = P0.y;
        double m20 = P1.w - P0.w, m21 = P2.w - P0.w, m22 = P0.w;

        double a00 = m11 * m22 - m12 * m21;
        double a01 = m12 * m20 - m10 * m22;
        double a02 = m10 * m21 - m11 * m20;
        double det = m00 * a00 + m01 * a01 + m02 * a02;
        if (!Double.isFinite(det) || Math.abs(det) < 1e-8) return;

        double a10 = m02 * m21 - m01 * m22;
        double a11 = m00 * m22 - m02 * m20;
        double a12 = m01 * m20 - m00 * m21;
        double a20 = m01 * m12 - m02 * m11;
        double a21 = m02 * m10 - m00 * m12;
        double a22 = m00 * m11 - m01 * m10;

        double invDet = 1.0 / det;
        double i00 = a00 * invDet, i01 = a10 * invDet, i02 = a20 * invDet;
        double i10 = a01 * invDet, i11 = a11 * invDet, i12 = a21 * invDet;
        double i20 = a02 * invDet, i21 = a12 * invDet, i22 = a22 * invDet;

        // Precompute ARGB buckets once per cluster
        int baseColor = 0xFF000000 | (rgbColor & 0x00FFFFFF);
        for (int b = 0; b < TOTAL_BUCKETS; b++) {
            float a = Math.min(0.92f, BUCKET_ALPHA[b] * intensity);
            BUCKET_ARGB[b] = Theme.alpha(baseColor, a);
        }

        int yStart = clampInt((int) Math.floor(minSY), 0, sh - 1);
        int yEnd = clampInt((int) Math.ceil(maxSY), 0, sh - 1);
        double boxW = Math.min(sw, maxSX) - Math.max(0.0, minSX);
        double boxH = yEnd - yStart + 1.0;
        double area = boxW * boxH;
        if (area <= 1.0) return;

        // Adaptive stepping keeps giant close-up chunks smooth and blazing fast
        int stepX = area > 200_000.0 ? 2 : 1;
        int stepY = area > 40_000.0 ? 2 : 1;

        double invSw2 = 2.0 / sw;
        double invSh2 = 2.0 / sh;
        double dnx = stepX * invSw2;
        double duStep = i00 * dnx;
        double dvStep = i10 * dnx;
        double dwStep = i20 * dnx;

        double halfW = (maxX - minX) * 0.5;
        double halfH = (maxZ - minZ) * 0.5;
        double coreX = halfW - r;
        double coreZ = halfH - r;
        double invOutW = outW > 1e-4 ? (1.0 / outW) : 0.0;
        double invInW = 1.0 / inW;

        for (int py = yStart; py <= yEnd; py += stepY) {
            int pyEnd = Math.min(py + stepY, yEnd + 1);
            double yc = py + stepY * 0.5;

            // Clip row to the projected outer polygon (cuts ~50% empty corner work on angled views)
            double rowL = Double.POSITIVE_INFINITY, rowR = Double.NEGATIVE_INFINITY;
            int prev = n - 1;
            for (int i = 0; i < n; i++) {
                double yi = POLY_Y[prev], yj = POLY_Y[i];
                if ((yi <= yc && yj > yc) || (yj <= yc && yi > yc)) {
                    double ix = POLY_X[prev] + (yc - yi) * (POLY_X[i] - POLY_X[prev]) / (yj - yi);
                    if (ix < rowL) rowL = ix;
                    if (ix > rowR) rowR = ix;
                }
                prev = i;
            }
            if (rowR <= rowL) continue;

            int sx0 = clampInt((int) Math.floor(rowL) - 1, 0, sw);
            int sx1 = clampInt((int) Math.ceil(rowR) + 1, 0, sw);
            if (sx1 <= sx0) continue;

            double nx0 = (sx0 + stepX * 0.5) * invSw2 - 1.0;
            double ny = 1.0 - yc * invSh2;
            double u = i00 * nx0 + i01 * ny + i02;
            double v = i10 * nx0 + i11 * ny + i12;
            double w = i20 * nx0 + i21 * ny + i22;

            int runBucket = -1;
            int runStart = sx0;

            for (int sx = sx0; sx < sx1; sx += stepX) {
                int bucket = -1;
                if (w > 0.0 && w <= INV_NEAR_W) {
                    double invW = 1.0 / w;
                    double lxC = u * invW;
                    double lzC = v * invW;
                    double wx = ox + lxC;
                    double wz = oz + lzC;

                    if (wx >= padMinX && wx <= padMaxX && wz >= padMinZ && wz <= padMaxZ) {
                        double sd;
                        if (isRect) {
                            double qx = Math.abs(lxC) - coreX;
                            double qz = Math.abs(lzC) - coreZ;
                            sd = Math.hypot(qx > 0.0 ? qx : 0.0, qz > 0.0 ? qz : 0.0)
                                    + Math.min(qx > qz ? qx : qz, 0.0) - r;
                        } else {
                            sd = clusterSdf(occ, gw, gh, minX, minZ, wx, wz, r);
                        }

                        if (sd <= -inW) {
                            bucket = CORE_BUCKET;
                        } else if (sd <= 0.0) {
                            double t = 1.0 + sd * invInW; // 0 at inner wash edge -> 1 at rim
                            int idx = (int) (t * t * INNER_BUCKETS);
                            bucket = OUTER_BUCKETS + (idx >= INNER_BUCKETS ? INNER_BUCKETS - 1 : (idx < 0 ? 0 : idx));
                        } else if (outW > 1e-4 && sd <= outW) {
                            double t = 1.0 - sd * invOutW; // 0 at outer edge -> 1 at rim
                            int idx = (int) (t * t * OUTER_BUCKETS);
                            bucket = idx >= OUTER_BUCKETS ? OUTER_BUCKETS - 1 : (idx < 0 ? 0 : idx);
                        }
                    }
                }

                if (bucket != runBucket) {
                    if (runBucket >= 0) {
                        int col = BUCKET_ARGB[runBucket];
                        if (((col >>> 24) & 0xFF) > 0) {
                            ctx.fill(runStart, py, sx, pyEnd, col);
                        }
                    }
                    runBucket = bucket;
                    runStart = sx;
                }

                u += duStep;
                v += dvStep;
                w += dwStep;
            }

            if (runBucket >= 0) {
                int col = BUCKET_ARGB[runBucket];
                if (((col >>> 24) & 0xFF) > 0) {
                    ctx.fill(runStart, py, sx1, pyEnd, col);
                }
            }
        }
    }

    /** Exact O(1) rounded signed distance to an arbitrary grid union of 16x16 chunks. */
    private static double clusterSdf(
            boolean[] occ, int gw, int gh,
            double minX, double minZ, double wx, double wz, double r
    ) {
        int gx = (int) Math.floor((wx - minX) / 16.0);
        int gz = (int) Math.floor((wz - minZ) / 16.0);
        double lx = wx - (minX + gx * 16.0);
        double lz = wz - (minZ + gz * 16.0);

        boolean nOcc = isOcc(occ, gw, gh, gx, gz - 1);
        boolean sOcc = isOcc(occ, gw, gh, gx, gz + 1);
        boolean wOcc = isOcc(occ, gw, gh, gx - 1, gz);
        boolean eOcc = isOcc(occ, gw, gh, gx + 1, gz);

        if (isOcc(occ, gw, gh, gx, gz)) {
            boolean expN = !nOcc, expS = !sOcc, expW = !wOcc, expE = !eOcc;

            // Convex outer corners override the two straight edges inside [0..r] x [0..r]
            if (expN && expW && lx < r && lz < r) return Math.hypot(r - lx, r - lz) - r;
            if (expN && expE && lx > 16.0 - r && lz < r) return Math.hypot(lx - (16.0 - r), r - lz) - r;
            if (expS && expW && lx < r && lz > 16.0 - r) return Math.hypot(r - lx, lz - (16.0 - r)) - r;
            if (expS && expE && lx > 16.0 - r && lz > 16.0 - r) return Math.hypot(lx - (16.0 - r), lz - (16.0 - r)) - r;

            double dIn = 99.0;
            if (expN && lz < dIn) dIn = lz;
            if (expS && 16.0 - lz < dIn) dIn = 16.0 - lz;
            if (expW && lx < dIn) dIn = lx;
            if (expE && 16.0 - lx < dIn) dIn = 16.0 - lx;

            // Concave inner corners spill inward smoothly around empty diagonal chunks
            if (nOcc && wOcc && !isOcc(occ, gw, gh, gx - 1, gz - 1)) {
                double d = Math.hypot(lx, lz);
                if (d < dIn) dIn = d;
            }
            if (nOcc && eOcc && !isOcc(occ, gw, gh, gx + 1, gz - 1)) {
                double d = Math.hypot(16.0 - lx, lz);
                if (d < dIn) dIn = d;
            }
            if (sOcc && wOcc && !isOcc(occ, gw, gh, gx - 1, gz + 1)) {
                double d = Math.hypot(lx, 16.0 - lz);
                if (d < dIn) dIn = d;
            }
            if (sOcc && eOcc && !isOcc(occ, gw, gh, gx + 1, gz + 1)) {
                double d = Math.hypot(16.0 - lx, 16.0 - lz);
                if (d < dIn) dIn = d;
            }
            return -dIn;
        }

        // Empty outside cell: measure shortest distance to adjacent occupied edge or rounded corner
        double dOut = 99.0;
        if (nOcc) {
            double d;
            if (lx < r && !isOcc(occ, gw, gh, gx - 1, gz - 1)) d = Math.hypot(r - lx, lz + r) - r;
            else if (lx > 16.0 - r && !isOcc(occ, gw, gh, gx + 1, gz - 1)) d = Math.hypot(lx - (16.0 - r), lz + r) - r;
            else d = lz;
            if (d < dOut) dOut = d;
        }
        if (sOcc) {
            double d;
            if (lx < r && !isOcc(occ, gw, gh, gx - 1, gz + 1)) d = Math.hypot(r - lx, (16.0 - lz) + r) - r;
            else if (lx > 16.0 - r && !isOcc(occ, gw, gh, gx + 1, gz + 1)) d = Math.hypot(lx - (16.0 - r), (16.0 - lz) + r) - r;
            else d = 16.0 - lz;
            if (d < dOut) dOut = d;
        }
        if (wOcc) {
            double d;
            if (lz < r && !isOcc(occ, gw, gh, gx - 1, gz - 1)) d = Math.hypot(lx + r, r - lz) - r;
            else if (lz > 16.0 - r && !isOcc(occ, gw, gh, gx - 1, gz + 1)) d = Math.hypot(lx + r, lz - (16.0 - r)) - r;
            else d = lx;
            if (d < dOut) dOut = d;
        }
        if (eOcc) {
            double d;
            if (lz < r && !isOcc(occ, gw, gh, gx + 1, gz - 1)) d = Math.hypot((16.0 - lx) + r, r - lz) - r;
            else if (lz > 16.0 - r && !isOcc(occ, gw, gh, gx + 1, gz + 1)) d = Math.hypot((16.0 - lx) + r, lz - (16.0 - r)) - r;
            else d = 16.0 - lx;
            if (d < dOut) dOut = d;
        }

        if (!nOcc && !wOcc && isOcc(occ, gw, gh, gx - 1, gz - 1)) {
            double d = Math.hypot(lx + r, lz + r) - r;
            if (d < dOut) dOut = d;
        }
        if (!nOcc && !eOcc && isOcc(occ, gw, gh, gx + 1, gz - 1)) {
            double d = Math.hypot((16.0 - lx) + r, lz + r) - r;
            if (d < dOut) dOut = d;
        }
        if (!sOcc && !wOcc && isOcc(occ, gw, gh, gx - 1, gz + 1)) {
            double d = Math.hypot(lx + r, (16.0 - lz) + r) - r;
            if (d < dOut) dOut = d;
        }
        if (!sOcc && !eOcc && isOcc(occ, gw, gh, gx + 1, gz + 1)) {
            double d = Math.hypot((16.0 - lx) + r, (16.0 - lz) + r) - r;
            if (d < dOut) dOut = d;
        }
        return dOut;
    }

    private static boolean isOcc(boolean[] occ, int gw, int gh, int gx, int gz) {
        return gx >= 0 && gx < gw && gz >= 0 && gz < gh && occ[gz * gw + gx];
    }

    private static void drawRectRimPass(
            DrawContext ctx, int sw, int sh,
            double x0, double z0, double x1, double z1, double y, double r,
            int col, float thick
    ) {
        if (((col >>> 24) & 0xFF) < 3) return;
        drawSeg(ctx, sw, sh, x0 + r, y, z0, x1 - r, y, z0, col, thick);
        drawSeg(ctx, sw, sh, x1, y, z0 + r, x1, y, z1 - r, col, thick);
        drawSeg(ctx, sw, sh, x1 - r, y, z1, x0 + r, y, z1, col, thick);
        drawSeg(ctx, sw, sh, x0, y, z1 - r, x0, y, z0 + r, col, thick);

        if (r > 0.05) {
            drawArcNW(ctx, sw, sh, x0 + r, z0 + r, y, r, col, thick);
            drawArcNE(ctx, sw, sh, x1 - r, z0 + r, y, r, col, thick);
            drawArcSE(ctx, sw, sh, x1 - r, z1 - r, y, r, col, thick);
            drawArcSW(ctx, sw, sh, x0 + r, z1 - r, y, r, col, thick);
        }
    }

    private static void drawClusterRimPass(
            DrawContext ctx, int sw, int sh,
            Set<ChunkPos> chunks, double y, double r,
            int col, float thick
    ) {
        if (((col >>> 24) & 0xFF) < 3) return;
        for (ChunkPos cp : chunks) {
            double x0 = cp.x * 16.0;
            double z0 = cp.z * 16.0;
            double x1 = x0 + 16.0;
            double z1 = z0 + 16.0;

            boolean expN = !chunks.contains(new ChunkPos(cp.x, cp.z - 1));
            boolean expS = !chunks.contains(new ChunkPos(cp.x, cp.z + 1));
            boolean expW = !chunks.contains(new ChunkPos(cp.x - 1, cp.z));
            boolean expE = !chunks.contains(new ChunkPos(cp.x + 1, cp.z));

            if (expN) drawSeg(ctx, sw, sh, x0 + (expW ? r : 0.0), y, z0, x1 - (expE ? r : 0.0), y, z0, col, thick);
            if (expS) drawSeg(ctx, sw, sh, x0 + (expW ? r : 0.0), y, z1, x1 - (expE ? r : 0.0), y, z1, col, thick);
            if (expW) drawSeg(ctx, sw, sh, x0, y, z0 + (expN ? r : 0.0), x0, y, z1 - (expS ? r : 0.0), col, thick);
            if (expE) drawSeg(ctx, sw, sh, x1, y, z0 + (expN ? r : 0.0), x1, y, z1 - (expS ? r : 0.0), col, thick);

            if (r > 0.05) {
                if (expN && expW) drawArcNW(ctx, sw, sh, x0 + r, z0 + r, y, r, col, thick);
                if (expN && expE) drawArcNE(ctx, sw, sh, x1 - r, z0 + r, y, r, col, thick);
                if (expS && expE) drawArcSE(ctx, sw, sh, x1 - r, z1 - r, y, r, col, thick);
                if (expS && expW) drawArcSW(ctx, sw, sh, x0 + r, z1 - r, y, r, col, thick);
            }
        }
    }

    private static void drawArcNW(DrawContext ctx, int sw, int sh, double cx, double cz, double y, double r, int col, float thick) {
        double px = cx - r, pz = cz;
        for (int i = 1; i <= ARC_SEG; i++) {
            double qx = cx - r * ARC_COS[i], qz = cz - r * ARC_SIN[i];
            drawSeg(ctx, sw, sh, px, y, pz, qx, y, qz, col, thick);
            px = qx; pz = qz;
        }
    }

    private static void drawArcNE(DrawContext ctx, int sw, int sh, double cx, double cz, double y, double r, int col, float thick) {
        double px = cx, pz = cz - r;
        for (int i = 1; i <= ARC_SEG; i++) {
            double qx = cx + r * ARC_SIN[i], qz = cz - r * ARC_COS[i];
            drawSeg(ctx, sw, sh, px, y, pz, qx, y, qz, col, thick);
            px = qx; pz = qz;
        }
    }

    private static void drawArcSE(DrawContext ctx, int sw, int sh, double cx, double cz, double y, double r, int col, float thick) {
        double px = cx + r, pz = cz;
        for (int i = 1; i <= ARC_SEG; i++) {
            double qx = cx + r * ARC_COS[i], qz = cz + r * ARC_SIN[i];
            drawSeg(ctx, sw, sh, px, y, pz, qx, y, qz, col, thick);
            px = qx; pz = qz;
        }
    }

    private static void drawArcSW(DrawContext ctx, int sw, int sh, double cx, double cz, double y, double r, int col, float thick) {
        double px = cx, pz = cz + r;
        for (int i = 1; i <= ARC_SEG; i++) {
            double qx = cx - r * ARC_SIN[i], qz = cz + r * ARC_COS[i];
            drawSeg(ctx, sw, sh, px, y, pz, qx, y, qz, col, thick);
            px = qx; pz = qz;
        }
    }

    private static void drawSeg(DrawContext ctx, int sw, int sh,
                                double x0, double y0, double z0,
                                double x1, double y1, double z1,
                                int col, float thick) {
        if (!WorldProjection.clipSegment(x0, y0, z0, x1, y1, z1, sw, sh, SEG_OUT)) return;
        if (Math.hypot(SEG_OUT[2] - SEG_OUT[0], SEG_OUT[3] - SEG_OUT[1]) < 0.35) return;
        Gfx.smoothLine(ctx, SEG_OUT[0], SEG_OUT[1], SEG_OUT[2], SEG_OUT[3], col, thick);
    }

    private static int clipPolyPlane(Vector4f[] src, int inCount, Vector4f[] out, boolean checkZ) {
        int outCount = 0;
        Vector4f prev = src[inCount - 1];
        float prevD = checkZ ? (prev.z + prev.w) : (prev.w - NEAR_W);
        boolean prevIn = prevD >= 0f;

        for (int i = 0; i < inCount; i++) {
            Vector4f cur = src[i];
            float curD = checkZ ? (cur.z + cur.w) : (cur.w - NEAR_W);
            boolean curIn = curD >= 0f;

            if (curIn) {
                if (!prevIn && outCount < out.length) {
                    float t = prevD / (prevD - curD);
                    lerpVec(prev, cur, t, out[outCount++]);
                }
                if (outCount < out.length) out[outCount++].set(cur);
            } else if (prevIn && outCount < out.length) {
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

    private static int clampInt(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
