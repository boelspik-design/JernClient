package com.jernclient.render;

import net.minecraft.client.render.Camera;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Vector4f;

/**
 * Exact frame-locked world->screen projection captured straight from WorldRenderer.render.
 * Eliminates radial FOV drift and near-plane inverted lines without guessing options.getFov().
 */
public final class WorldProjection {
    private static final float NEAR_W = 0.05f;
    private static final float CLIP_MARGIN = 1.15f;

    private static final Matrix4f VIEW = new Matrix4f();
    private static final Matrix4f PROJ = new Matrix4f();
    private static final Matrix4f BASIC_PROJ = new Matrix4f();
    private static final Matrix4f VP = new Matrix4f();

    private static double camX, camY, camZ;
    private static boolean valid = false;

    /** Flip true only if you want view-bobbing excluded from overlay projection. */
    public static boolean useBasicProjection = false;

    private static final Vector4f V0 = new Vector4f();
    private static final Vector4f V1 = new Vector4f();

    private WorldProjection() {}

    public static void capture(
            Camera camera,
            Matrix4f positionMatrix,
            Matrix4f projectionMatrix,
            Matrix4f basicProjectionMatrix
    ) {
        if (camera == null || positionMatrix == null || projectionMatrix == null) {
            valid = false;
            return;
        }
        Vec3d pos = camera.getCameraPos();
        camX = pos.x;
        camY = pos.y;
        camZ = pos.z;

        VIEW.set(positionMatrix);
        PROJ.set(projectionMatrix);
        if (basicProjectionMatrix != null) {
            BASIC_PROJ.set(basicProjectionMatrix);
        } else {
            BASIC_PROJ.set(projectionMatrix);
        }

        Matrix4f activeProj = (useBasicProjection ? BASIC_PROJ : PROJ);
        VP.set(activeProj).mul(VIEW);
        valid = true;
    }

    public static boolean isValid() {
        return valid;
    }

    public static double camX() { return camX; }
    public static double camY() { return camY; }
    public static double camZ() { return camZ; }

    public static double distSqToCam(double wx, double wy, double wz) {
        double dx = wx - camX, dy = wy - camY, dz = wz - camZ;
        return dx * dx + dy * dy + dz * dz;
    }

    /** Transforms a world point to clip space (x, y, z, w). */
    public static void toClip(double wx, double wy, double wz, Vector4f out) {
        out.set((float) (wx - camX), (float) (wy - camY), (float) (wz - camZ), 1.0f);
        VP.transform(out);
    }

    public static boolean projectPoint(double wx, double wy, double wz, int sw, int sh, float[] outXY) {
        if (!valid) return false;
        toClip(wx, wy, wz, V0);
        if (V0.w < NEAR_W || (V0.z + V0.w) < 0f) return false;
        float invW = 1.0f / V0.w;
        float nx = V0.x * invW;
        float ny = V0.y * invW;
        if (!Float.isFinite(nx) || !Float.isFinite(ny)) return false;
        outXY[0] = (nx * 0.5f + 0.5f) * sw;
        outXY[1] = (0.5f - ny * 0.5f) * sh;
        return true;
    }

    public static boolean clipSegment(
            double x0, double y0, double z0,
            double x1, double y1, double z1,
            int sw, int sh,
            float[] out
    ) {
        if (!valid) return false;
        toClip(x0, y0, z0, V0);
        toClip(x1, y1, z1, V1);

        float[] range = {0f, 1f};
        if (!clipPlane(V0.w - NEAR_W, V1.w - NEAR_W, range)) return false;
        if (!clipPlane(V0.z + V0.w, V1.z + V1.w, range)) return false;
        if (!clipPlane(V0.x + CLIP_MARGIN * V0.w, V1.x + CLIP_MARGIN * V1.w, range)) return false;
        if (!clipPlane(CLIP_MARGIN * V0.w - V0.x, CLIP_MARGIN * V1.w - V1.x, range)) return false;
        if (!clipPlane(V0.y + CLIP_MARGIN * V0.w, V1.y + CLIP_MARGIN * V1.w, range)) return false;
        if (!clipPlane(CLIP_MARGIN * V0.w - V0.y, CLIP_MARGIN * V1.w - V1.y, range)) return false;

        float t0 = range[0], t1 = range[1];
        float ax = V0.x + (V1.x - V0.x) * t0;
        float ay = V0.y + (V1.y - V0.y) * t0;
        float aw = V0.w + (V1.w - V0.w) * t0;
        float bx = V0.x + (V1.x - V0.x) * t1;
        float by = V0.y + (V1.y - V0.y) * t1;
        float bw = V0.w + (V1.w - V0.w) * t1;
        if (aw < NEAR_W || bw < NEAR_W) return false;

        float invAw = 1.0f / aw, invBw = 1.0f / bw;
        out[0] = (ax * invAw * 0.5f + 0.5f) * sw;
        out[1] = (0.5f - ay * invAw * 0.5f) * sh;
        out[2] = (bx * invBw * 0.5f + 0.5f) * sw;
        out[3] = (0.5f - by * invBw * 0.5f) * sh;
        return Float.isFinite(out[0]) && Float.isFinite(out[1]) && Float.isFinite(out[2]) && Float.isFinite(out[3]);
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

    public static int clipQuadToScreen(
            double[] wx, double[] wy, double[] wz,
            int sw, int sh,
            float[] outX, float[] outY,
            Vector4f[] clipIn, Vector4f[] clipOut
    ) {
        if (!valid) return 0;
        for (int i = 0; i < 4; i++) {
            toClip(wx[i], wy[i], wz[i], clipIn[i]);
        }

        int outCount = 0;
        Vector4f prev = clipIn[3];
        float prevD = prev.w - NEAR_W;
        boolean prevIn = prevD >= 0f;

        for (int i = 0; i < 4; i++) {
            Vector4f curr = clipIn[i];
            float currD = curr.w - NEAR_W;
            boolean currIn = currD >= 0f;

            if (currIn) {
                if (!prevIn) {
                    float t = prevD / (prevD - currD);
                    lerpClip(prev, curr, t, clipOut[outCount++]);
                }
                clipOut[outCount++].set(curr);
            } else if (prevIn) {
                float t = prevD / (prevD - currD);
                lerpClip(prev, curr, t, clipOut[outCount++]);
            }
            prev = curr;
            prevD = currD;
            prevIn = currIn;
        }

        if (outCount < 3) return 0;
        for (int i = 0; i < outCount; i++) {
            float invW = 1.0f / clipOut[i].w;
            outX[i] = (clipOut[i].x * invW * 0.5f + 0.5f) * sw;
            outY[i] = (0.5f - clipOut[i].y * invW * 0.5f) * sh;
        }
        return outCount;
    }

    private static void lerpClip(Vector4f a, Vector4f b, float t, Vector4f out) {
        out.set(
                a.x + (b.x - a.x) * t,
                a.y + (b.y - a.y) * t,
                a.z + (b.z - a.z) * t,
                a.w + (b.w - a.w) * t
        );
    }
}
