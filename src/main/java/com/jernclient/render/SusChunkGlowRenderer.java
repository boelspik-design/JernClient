package com.jernclient.render;

import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import net.minecraft.client.gui.DrawContext;
import org.joml.Vector4f;

/**
 * Renders a smooth, perspective-locked rounded glowing chunk sheet via WorldProjection:
 * soft outer halo, crisp bright rim, concentric inner glow fade, and milky center wash.
 * Uses strictly disjoint horizontal scanline spans (zero alpha overlap seams) and precomputed arcs.
 */
public final class SusChunkGlowRenderer {
    private static final float NEAR_W = 0.05f;
    private static final float CLIP_MARGIN = 1.08f;

    // 8 segments per quarter-circle -> 36 vertices max per rounded rectangle (silky curves, fast clip)
    private static final int SEG_PER_CORNER = 8;
    private static final int MAX_VERTS = 64;
    private static final double[] ARC_COS = new double[SEG_PER_CORNER + 1];
    private static final double[] ARC_SIN = new double[SEG_PER_CORNER + 1];

    // Normalized ring profile (outer halo -> crisp rim at 0 -> inner glow fade -> milky core wash)
    private static final int RING_COUNT = 11;
    private static final int RIM_RING_IDX = 3;
    private static final float[] OUTER_FRAC = {-1.00f, -0.60f, -0.27f}; // multiplied by outerHaloWidth
    private static final float[] INNER_FRAC = {0.00f, 0.08f, 0.18f, 0.30f, 0.43f, 0.59f, 0.79f, 1.00f}; // * innerGlowWidth
    private static final float[] RING_ALPHA = {
            0.06f, 0.14f, 0.28f,                     // outer halo bands
            0.58f, 0.49f, 0.41f, 0.34f, 0.28f, 0.23f, 0.20f, // inner glow bands fading inward
            0.18f                                    // translucent frosted center wash
    };

    // Reusable render-thread scratch buffers (zero heap allocation per frame)
    private static final Vector4f[] RING_CLIP = new Vector4f[MAX_VERTS];
    private static final Vector4f[] TMP_CLIP_A = new Vector4f[MAX_VERTS];
    private static final Vector4f[] TMP_CLIP_B = new Vector4f[MAX_VERTS];
    private static final double[][] POLY_X = new double[RING_COUNT][MAX_VERTS];
    private static final double[][] POLY_Y = new double[RING_COUNT][MAX_VERTS];
    private static final int[] POLY_N = new int[RING_COUNT];
    private static final double[] RING_MIN_Y = new double[RING_COUNT];
    private static final double[] RING_MAX_Y = new double[RING_COUNT];
    private static final double[] ROW_L = new double[RING_COUNT];
    private static final double[] ROW_R = new double[RING_COUNT];
    private static final boolean[] ROW_HAS = new boolean[RING_COUNT];
    private static final int[] BAND_COLOR = new int[RING_COUNT];
    private static final double[] RIM_WX = new double[MAX_VERTS];
    private static final double[] RIM_WZ = new double[MAX_VERTS];

    static {
        for (int i = 0; i <= SEG_PER_CORNER; i++) {
            double a = (Math.PI * 0.5) * i / SEG_PER_CORNER;
            ARC_COS[i] = Math.cos(a);
            ARC_SIN[i] = Math.sin(a);
        }
        for (int i = 0; i < MAX_VERTS; i++) {
            RING_CLIP[i] = new Vector4f();
            TMP_CLIP_A[i] = new Vector4f();
            TMP_CLIP_B[i] = new Vector4f();
        }
    }

    private SusChunkGlowRenderer() {}

    /** Default pure-white glow matching the rounded frosted chunk overlay. */
    public static void drawChunk(DrawContext ctx, int sw, int sh, int chunkX, int chunkZ, double y) {
        double x0 = chunkX * 16.0;
        double z0 = chunkZ * 16.0;
        drawRoundedArea(ctx, sw, sh, x0, z0, x0 + 16.0, z0 + 16.0, y,
                0xFFFFFFFF, 2.6, 2.9, 0.60, 2.2f, 1.0f);
    }

    /** Customizable call for single chunks or merged multi-chunk footprints. */
    public static void drawChunk(DrawContext ctx, int sw, int sh, int chunkX, int chunkZ,
                                 double y, int rgbColor, float intensity) {
        double x0 = chunkX * 16.0;
        double z0 = chunkZ * 16.0;
        drawRoundedArea(ctx, sw, sh, x0, z0, x0 + 16.0, z0 + 16.0, y,
                rgbColor, 2.6, 2.9, 0.60, 2.2f, intensity);
    }

    /**
     * Draws a glowing rounded horizontal sheet covering [x0..x1] x [z0..z1] at elevation y.
     *
     * @param cornerRadius   Corner radius in blocks on the main rim (e.g. 2.6 for a 16x16 chunk)
     * @param innerGlowWidth Width of the luminous inner gradient in blocks (e.g. 2.9)
     * @param outerHaloWidth Width of the faint outer bloom in blocks (e.g. 0.60)
     * @param rimWidth       Core white border thickness in GUI pixels (e.g. 2.2f)
     * @param intensity      Overall opacity multiplier 0..1
     */
    public static void drawRoundedArea(
            DrawContext ctx, int sw, int sh,
            double x0, double z0, double x1, double z1, double y,
            int rgbColor,
            double cornerRadius,
            double innerGlowWidth,
            double outerHaloWidth,
            float rimWidth,
            float intensity
    ) {
        if (!WorldProjection.isValid() || sw <= 0 || sh <= 0 || intensity <= 0.01f) return;

        double w = x1 - x0;
        double h = z1 - z0;
        if (w <= 0.1 || h <= 0.1) return;

        int baseColor = 0xFF000000 | (rgbColor & 0x00FFFFFF);
        double maxHalf = Math.min(w, h) * 0.48;
        double rBase = Math.max(0.0, Math.min(cornerRadius, maxHalf));
        double inW = Math.max(0.0, Math.min(innerGlowWidth, maxHalf));
        double outW = Math.max(0.0, outerHaloWidth);

        // Step 1: build, near-plane clip, and project every nested ring
        double globalMinY = Double.POSITIVE_INFINITY;
        double globalMaxY = Double.NEGATIVE_INFINITY;
        int rimVertCount = 0;

        for (int k = 0; k < RING_COUNT; k++) {
            double offset;
            if (k < RIM_RING_IDX) {
                offset = OUTER_FRAC[k] * outW; // negative = outward halo
            } else {
                offset = INNER_FRAC[k - RIM_RING_IDX] * inW; // positive = inward glow
            }

            double rx0 = x0 + offset;
            double rz0 = z0 + offset;
            double rx1 = x1 - offset;
            double rz1 = z1 - offset;
            double rw = rx1 - rx0;
            double rh = rz1 - rz0;
            if (rw <= 0.05 || rh <= 0.05) {
                POLY_N[k] = 0;
                continue;
            }

            // Exact parallel SDF offset keeps corners concentrically uniform
            double rk = Math.max(0.0, Math.min(rBase - offset, Math.min(rw, rh) * 0.5));
            int rawN = buildRoundedPoly(rx0, rz0, rx1, rz1, rk,
                    k == RIM_RING_IDX ? RIM_WX : null,
                    k == RIM_RING_IDX ? RIM_WZ : null,
                    y);
            if (k == RIM_RING_IDX) {
                rimVertCount = rawN;
            }

            int n = clipPolyNear(rawN, TMP_CLIP_A, false);
            if (n < 3) { POLY_N[k] = 0; continue; }
            n = clipPolyNear(n, TMP_CLIP_B, true);
            if (n < 3) { POLY_N[k] = 0; continue; }

            double minY = Double.POSITIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
            double minX = Double.POSITIVE_INFINITY, maxX = Double.NEGATIVE_INFINITY;
            boolean ok = true;
            for (int i = 0; i < n; i++) {
                Vector4f v = TMP_CLIP_B[i];
                if (v.w < NEAR_W) { ok = false; break; }
                float invW = 1.0f / v.w;
                double sx = (v.x * invW * 0.5 + 0.5) * sw;
                double sy = (0.5 - v.y * invW * 0.5) * sh;
                if (!Double.isFinite(sx) || !Double.isFinite(sy)) { ok = false; break; }
                POLY_X[k][i] = sx;
                POLY_Y[k][i] = sy;
                if (sx < minX) minX = sx;
                if (sx > maxX) maxX = sx;
                if (sy < minY) minY = sy;
                if (sy > maxY) maxY = sy;
            }

            if (!ok || maxX <= 0.0 || minX >= sw || maxY <= 0.0 || minY >= sh) {
                POLY_N[k] = 0;
                continue;
            }

            POLY_N[k] = n;
            RING_MIN_Y[k] = minY;
            RING_MAX_Y[k] = maxY;
            if (k == 0) {
                globalMinY = minY;
                globalMaxY = maxY;
            } else if (minY < globalMinY) {
                globalMinY = minY;
            }
            if (maxY > globalMaxY) {
                globalMaxY = maxY;
            }

            float bandAlpha = Math.min(0.95f, RING_ALPHA[k] * intensity);
            BAND_COLOR[k] = Theme.alpha(baseColor, bandAlpha);
        }

        if (globalMinY > globalMaxY || globalMaxY <= 0.0 || globalMinY >= sh) return;

        int yStart = Math.max(0, (int) Math.floor(globalMinY));
        int yEnd = Math.min(sh - 1, (int) Math.ceil(globalMaxY));
        int screenH = yEnd - yStart;
        if (screenH <= 0) return;

        // Distance-adaptive detail: tiny chunks skip intermediate glow bands automatically
        int stride = screenH < 28 ? 10 : (screenH < 80 ? 2 : 1);
        int rowStep = screenH > 180 ? 2 : 1;

        // Step 2: disjoint horizontal scanline fill across nested rings (zero overlap seams)
        for (int py = yStart; py <= yEnd; py += rowStep) {
            int pyEnd = Math.min(py + rowStep, yEnd + 1);
            double yc = py + rowStep * 0.5;

            int activeCount = 0;
            for (int k = 0; k < RING_COUNT; k++) {
                // Keep outer halo start (0), rim (RIM_RING_IDX), and core (last), stride interior rings when far
                boolean keep = (k == 0 || k == RIM_RING_IDX || k == RING_COUNT - 1) || (stride == 1)
                        || (stride == 2 && (k % 2 == 1));
                int n = POLY_N[k];
                if (!keep || n < 3 || yc < RING_MIN_Y[k] || yc > RING_MAX_Y[k]) {
                    ROW_HAS[k] = false;
                    continue;
                }

                double[] xs = POLY_X[k];
                double[] ys = POLY_Y[k];
                double xL = Double.POSITIVE_INFINITY, xR = Double.NEGATIVE_INFINITY;
                int prev = n - 1;
                for (int i = 0; i < n; i++) {
                    double yi = ys[prev], yj = ys[i];
                    if ((yi <= yc && yj > yc) || (yj <= yc && yi > yc)) {
                        double ix = xs[prev] + (yc - yi) * (xs[i] - xs[prev]) / (yj - yi);
                        if (ix < xL) xL = ix;
                        if (ix > xR) xR = ix;
                    }
                    prev = i;
                }
                if (xR > xL) {
                    ROW_HAS[k] = true;
                    ROW_L[k] = xL;
                    ROW_R[k] = xR;
                    activeCount++;
                } else {
                    ROW_HAS[k] = false;
                }
            }
            if (activeCount == 0) continue;

            // Paint strictly partitioned spans from outermost active ring inward using shared rounding
            int k = -1;
            for (int i = 0; i < RING_COUNT; i++) {
                if (ROW_HAS[i]) { k = i; break; }
            }
            if (k < 0) continue;

            double curL = ROW_L[k];
            double curR = ROW_R[k];

            while (k >= 0) {
                int next = -1;
                for (int j = k + 1; j < RING_COUNT; j++) {
                    if (ROW_HAS[j]) { next = j; break; }
                }

                int col = BAND_COLOR[k];
                if (next < 0) {
                    int ix0 = clampInt((int) Math.round(curL), 0, sw);
                    int ix1 = clampInt((int) Math.round(curR), 0, sw);
                    if (ix1 > ix0 && ((col >>> 24) & 0xFF) > 0) {
                        ctx.fill(ix0, py, ix1, pyEnd, col);
                    }
                    break;
                }

                double inL = Math.max(curL, Math.min(curR, ROW_L[next]));
                double inR = Math.max(inL, Math.min(curR, ROW_R[next]));

                int x0i = clampInt((int) Math.round(curL), 0, sw);
                int x1i = clampInt((int) Math.round(inL), x0i, sw);
                int x2i = clampInt((int) Math.round(inR), x1i, sw);
                int x3i = clampInt((int) Math.round(curR), x2i, sw);

                if (((col >>> 24) & 0xFF) > 0) {
                    if (x1i > x0i) ctx.fill(x0i, py, x1i, pyEnd, col);
                    if (x3i > x2i) ctx.fill(x2i, py, x3i, pyEnd, col);
                }

                curL = inL;
                curR = inR;
                k = next;
            }
        }

        // Step 3: crisp bright rim with a soft feather pass right underneath
        if (rimVertCount >= 4) {
            int haloRimCol = Theme.alpha(baseColor, Math.min(1.0f, 0.34f * intensity));
            int coreRimCol = Theme.alpha(baseColor, Math.min(1.0f, 0.98f * intensity));
            drawRim(ctx, sw, sh, y, rimVertCount, haloRimCol, rimWidth + 2.2f);
            drawRim(ctx, sw, sh, y, rimVertCount, coreRimCol, rimWidth);
        }
    }

    private static int buildRoundedPoly(
            double x0, double z0, double x1, double z1, double r,
            double[] saveWx, double[] saveWz, double y
    ) {
        if (r <= 0.01) {
            setVert(0, x1, y, z1, saveWx, saveWz);
            setVert(1, x0, y, z1, saveWx, saveWz);
            setVert(2, x0, y, z0, saveWx, saveWz);
            setVert(3, x1, y, z0, saveWx, saveWz);
            return 4;
        }

        double cx0 = x0 + r, cx1 = x1 - r, cz0 = z0 + r, cz1 = z1 - r;
        int n = 0;

        // Corner 0: (+X, +Z) 0 -> 90 deg
        for (int i = 0; i <= SEG_PER_CORNER; i++) {
            setVert(n++, cx1 + ARC_COS[i] * r, y, cz1 + ARC_SIN[i] * r, saveWx, saveWz);
        }
        // Corner 1: (-X, +Z) 90 -> 180 deg
        for (int i = 0; i <= SEG_PER_CORNER; i++) {
            setVert(n++, cx0 - ARC_SIN[i] * r, y, cz1 + ARC_COS[i] * r, saveWx, saveWz);
        }
        // Corner 2: (-X, -Z) 180 -> 270 deg
        for (int i = 0; i <= SEG_PER_CORNER; i++) {
            setVert(n++, cx0 - ARC_COS[i] * r, y, cz0 - ARC_SIN[i] * r, saveWx, saveWz);
        }
        // Corner 3: (+X, -Z) 270 -> 360 deg
        for (int i = 0; i <= SEG_PER_CORNER; i++) {
            setVert(n++, cx1 + ARC_SIN[i] * r, y, cz0 - ARC_COS[i] * r, saveWx, saveWz);
        }
        return n;
    }

    private static void setVert(int idx, double wx, double wy, double wz, double[] saveWx, double[] saveWz) {
        WorldProjection.toClip(wx, wy, wz, RING_CLIP[idx]);
        if (saveWx != null) {
            saveWx[idx] = wx;
            saveWz[idx] = wz;
        }
    }

    private static int clipPolyNear(int inCount, Vector4f[] out, boolean checkZPlane) {
        Vector4f[] src = checkZPlane ? TMP_CLIP_A : RING_CLIP;
        int outCount = 0;
        Vector4f prev = src[inCount - 1];
        float prevD = checkZPlane ? (prev.z + prev.w) : (prev.w - NEAR_W);
        boolean prevIn = prevD >= 0f;

        for (int i = 0; i < inCount; i++) {
            Vector4f cur = src[i];
            float curD = checkZPlane ? (cur.z + cur.w) : (cur.w - NEAR_W);
            boolean curIn = curD >= 0f;

            if (curIn) {
                if (!prevIn) {
                    if (outCount >= MAX_VERTS) return outCount;
                    float t = prevD / (prevD - curD);
                    lerpVec(prev, cur, t, out[outCount++]);
                }
                if (outCount >= MAX_VERTS) return outCount;
                out[outCount++].set(cur);
            } else if (prevIn) {
                if (outCount >= MAX_VERTS) return outCount;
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

    private static void drawRim(DrawContext ctx, int sw, int sh, double y, int count, int color, float thick) {
        if (((color >>> 24) & 0xFF) < 3) return;
        Vector4f a = TMP_CLIP_A[0];
        Vector4f b = TMP_CLIP_A[1];
        float[] range = new float[2];

        for (int i = 0; i < count; i++) {
            int j = (i + 1) % count;
            WorldProjection.toClip(RIM_WX[i], y, RIM_WZ[i], a);
            WorldProjection.toClip(RIM_WX[j], y, RIM_WZ[j], b);

            range[0] = 0f;
            range[1] = 1f;
            if (!clipPlane(a.w - NEAR_W, b.w - NEAR_W, range)) continue;
            if (!clipPlane(a.z + a.w, b.z + b.w, range)) continue;
            if (!clipPlane(a.x + CLIP_MARGIN * a.w, b.x + CLIP_MARGIN * b.w, range)) continue;
            if (!clipPlane(CLIP_MARGIN * a.w - a.x, CLIP_MARGIN * b.w - b.x, range)) continue;
            if (!clipPlane(a.y + CLIP_MARGIN * a.w, b.y + CLIP_MARGIN * b.w, range)) continue;
            if (!clipPlane(CLIP_MARGIN * a.w - a.y, CLIP_MARGIN * b.w - b.y, range)) continue;

            float t0 = range[0], t1 = range[1];
            float aw = a.w + (b.w - a.w) * t0;
            float bw = a.w + (b.w - a.w) * t1;
            if (aw < NEAR_W || bw < NEAR_W) continue;

            double sx0 = ((a.x + (b.x - a.x) * t0) / aw * 0.5 + 0.5) * sw;
            double sy0 = (0.5 - (a.y + (b.y - a.y) * t0) / aw * 0.5) * sh;
            double sx1 = ((a.x + (b.x - a.x) * t1) / bw * 0.5 + 0.5) * sw;
            double sy1 = (0.5 - (a.y + (b.y - a.y) * t1) / bw * 0.5) * sh;
            if (!Double.isFinite(sx0) || !Double.isFinite(sy0) || !Double.isFinite(sx1) || !Double.isFinite(sy1)) continue;
            if (Math.hypot(sx1 - sx0, sy1 - sy0) < 0.4) continue;
            Gfx.smoothLine(ctx, sx0, sy0, sx1, sy1, color, thick);
        }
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

    private static int clampInt(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
