package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.gui.Gfx;
import com.jernclient.render.Gate;
import com.jernclient.render.HudOverlay;
import com.jernclient.render.WorldProjection;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.ColorSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import org.joml.Vector4f;

import java.util.Random;

/**
 * Purple aurora atmosphere (sky curtains, horizon glow, shooting stars, 3D wireframe glass cubes,
 * tinted world fog) and toggle for the frosted rounded glass hotbar.
 */
public class AtmosphereModule extends Module implements HudOverlay {
    // Shared state read by HotbarMixin and FogRendererMixin
    public static volatile boolean glassHotbarEnabled = false;
    public static volatile float hotbarOpacity = 1.0f;
    public static volatile boolean fogActive = false;
    public static volatile float fogStrength = 0.65f;
    public static volatile boolean nightOnlyFog = false;
    public static volatile int accentRgb = 0xB84DFF;

    private final BoolSetting glassHotbar = add(new BoolSetting("Glass Hotbar", true));
    private final NumberSetting hotbarOpSetting = add(new NumberSetting("Hotbar Opacity", 1.0, 0.4, 1.3, 0.05));
    private final BoolSetting purpleFog = add(new BoolSetting("Purple Fog", true));
    private final NumberSetting fogAmount = add(new NumberSetting("Fog Strength", 0.68, 0.0, 1.0, 0.02));
    private final BoolSetting auroraSky = add(new BoolSetting("Aurora Sky", true));
    private final NumberSetting auroraOpacity = add(new NumberSetting("Aurora Strength", 0.55, 0.1, 1.0, 0.05));
    private final BoolSetting shootingStars = add(new BoolSetting("Shooting Stars", true));
    private final BoolSetting glassCubes = add(new BoolSetting("Glass Cubes", true));
    private final BoolSetting nightOnly = add(new BoolSetting("Night Only", false));
    private final ColorSetting accent = add(new ColorSetting("Glow Color", 0xFFB84DFF));

    private final Vector4f tmpClip = new Vector4f();
    private final float[] segOut = new float[4];

    private static final int RIBBON_COUNT = 26;
    private static final int STAR_COUNT = 9;
    private static final int CUBE_COUNT = 12;

    private static final int[][] CUBE_EDGES = {
            {0, 1}, {1, 2}, {2, 3}, {3, 0},
            {4, 5}, {5, 6}, {6, 7}, {7, 4},
            {0, 4}, {1, 5}, {2, 6}, {3, 7}
    };

    private static final class ShootingStar {
        double u;
        double v;
        double du, dv;
        double life;
        double maxLife;
        double tailLen;
        double brightness;
    }

    private static final class GlassCube {
        double x, y, z;
        double size;
        double rx, ry, rz;
        double sx, sy, sz;
        double bobPhase;
        double bobAmp;
        double alpha;
    }

    private final ShootingStar[] stars = new ShootingStar[STAR_COUNT];
    private final GlassCube[] cubes = new GlassCube[CUBE_COUNT];
    private final Random rng = new Random(0xA0B0C0L);
    private boolean initialized = false;
    private long lastFrameNs = 0L;

    public AtmosphereModule() {
        super("Atmosphere",
                "Purple aurora horizon, shooting stars, floating glass cubes, and frosted hotbar.",
                Category.BASE_FINDING, false);
    }

    @Override
    protected void onEnable() {
        initialized = false;
        lastFrameNs = System.nanoTime();
        syncStaticState(true);
    }

    @Override
    protected void onDisable() {
        syncStaticState(false);
    }

    @Override
    public void onTick(MinecraftClient mc) {
        if (!Gate.ok(mc)) {
            syncStaticState(false);
            return;
        }
        syncStaticState(true);
    }

    private void syncStaticState(boolean active) {
        if (!active) {
            glassHotbarEnabled = false;
            fogActive = false;
            return;
        }
        glassHotbarEnabled = glassHotbar.get();
        hotbarOpacity = hotbarOpSetting.get().floatValue();
        fogActive = purpleFog.get();
        fogStrength = fogAmount.get().floatValue();
        nightOnlyFog = nightOnly.get();
        accentRgb = accent.rgb() & 0xFFFFFF;
    }

    public static float nightBlend(long timeOfDay) {
        long t = ((timeOfDay % 24000L) + 24000L) % 24000L;
        if (t >= 13500L && t <= 22500L) return 1.0f;
        if (t > 12000L && t < 13500L) return (t - 12000L) / 1500f;
        if (t > 22500L) return (24000L - t) / 1500f;
        return 0.0f;
    }

    private void ensureInit(double px, double py, double pz) {
        if (initialized) return;
        for (int i = 0; i < STAR_COUNT; i++) {
            stars[i] = new ShootingStar();
            respawnStar(stars[i], true);
        }
        for (int i = 0; i < CUBE_COUNT; i++) {
            cubes[i] = new GlassCube();
            respawnCube(cubes[i], px, py, pz);
        }
        initialized = true;
    }

    private void respawnStar(ShootingStar s, boolean stagger) {
        s.u = rng.nextDouble();
        s.v = 0.08 + rng.nextDouble() * 0.56;
        double dir = rng.nextBoolean() ? 1.0 : -1.0;
        s.du = dir * (0.045 + rng.nextDouble() * 0.045);
        s.dv = -(0.075 + rng.nextDouble() * 0.075);
        s.maxLife = 1.6 + rng.nextDouble() * 2.2;
        s.life = stagger ? rng.nextDouble() * s.maxLife : 0.0;
        s.tailLen = 24.0 + rng.nextDouble() * 34.0;
        s.brightness = 0.65 + rng.nextDouble() * 0.35;
    }

    private void respawnCube(GlassCube c, double px, double py, double pz) {
        double ang = rng.nextDouble() * Math.PI * 2.0;
        double dist = 10.0 + rng.nextDouble() * 18.0;
        c.x = px + Math.cos(ang) * dist;
        c.y = py + 2.5 + rng.nextDouble() * 12.0;
        c.z = pz + Math.sin(ang) * dist;
        c.size = 0.75 + rng.nextDouble() * 1.35;
        c.rx = rng.nextDouble() * Math.PI * 2.0;
        c.ry = rng.nextDouble() * Math.PI * 2.0;
        c.rz = rng.nextDouble() * Math.PI * 2.0;
        c.sx = (rng.nextDouble() - 0.5) * 0.38;
        c.sy = (rng.nextDouble() - 0.5) * 0.45;
        c.sz = (rng.nextDouble() - 0.5) * 0.28;
        c.bobPhase = rng.nextDouble() * Math.PI * 2.0;
        c.bobAmp = 0.45 + rng.nextDouble() * 0.85;
        c.alpha = 0.26 + rng.nextDouble() * 0.26;
    }

    @Override
    public void renderOverlay(DrawContext ctx, MinecraftClient mc, float tickDelta) {
        if (!Gate.ok(mc) || mc.player == null || mc.world == null) return;

        long nowNs = System.nanoTime();
        double dt = lastFrameNs == 0L ? 0.016 : Math.min(0.08, Math.max(0.001, (nowNs - lastFrameNs) / 1e9));
        lastFrameNs = nowNs;
        double time = nowNs / 1e9;

        float night = nightOnly.get() ? nightBlend(mc.world.getTimeOfDay()) : 1.0f;
        if (night <= 0.01f) return;

        int sw = mc.getWindow().getScaledWidth();
        int sh = mc.getWindow().getScaledHeight();
        if (sw <= 0 || sh <= 0) return;

        double px = mc.player.getX();
        double py = mc.player.getEyeY();
        double pz = mc.player.getZ();
        ensureInit(px, py, pz);

        int rgb = accent.rgb() & 0xFFFFFF;
        float strength = auroraOpacity.get().floatValue() * night;
        double horizonY = resolveHorizonY(mc, sh, px, py, pz);
        double yawWrap = ((mc.player.getYaw() % 360.0) + 360.0) % 360.0 / 360.0;

        if (auroraSky.get()) {
            drawAuroraHorizon(ctx, sw, sh, horizonY, yawWrap, time, rgb, strength);
        }

        if (shootingStars.get()) {
            drawShootingStars(ctx, sw, sh, horizonY, yawWrap, dt, rgb, night * (0.45f + 0.55f * strength));
        }

        if (glassCubes.get() && WorldProjection.isValid()) {
            drawGlassCubes(ctx, sw, sh, px, py, pz, dt, time, rgb, night);
        }
    }

    private double resolveHorizonY(MinecraftClient mc, int sh, double px, double py, double pz) {
        if (WorldProjection.isValid()) {
            double yawRad = Math.toRadians(mc.player.getYaw());
            double fx = -Math.sin(yawRad);
            double fz = Math.cos(yawRad);
            WorldProjection.toClip(px + fx * 64.0, py, pz + fz * 64.0, tmpClip);
            if (tmpClip.w > 0.25f) {
                double sy = (0.5 - (tmpClip.y / tmpClip.w) * 0.5) * sh;
                if (!Double.isNaN(sy) && !Double.isInfinite(sy)) {
                    return Math.max(-sh * 0.2, Math.min(sh * 1.15, sy));
                }
            }
        }
        return sh * 0.5 + (mc.player.getPitch() / 55.0) * sh * 0.5;
    }

    private void drawAuroraHorizon(DrawContext ctx, int sw, int sh, double horizonY,
                                   double yawWrap, double time, int rgb, float strength) {
        int hy = (int) Math.round(horizonY);
        int softRgb = mixRgb(rgb, 0xE6B0FF, 0.25f);
        int pinkRgb = mixRgb(rgb, 0xFF7BE8, 0.30f);

        int upperH = Math.max(40, (int) Math.round(sh * 0.42));
        int lowerH = Math.max(24, (int) Math.round(sh * 0.20));
        if (hy > 0) {
            ctx.fillGradient(0, Math.max(0, hy - upperH), sw, Math.min(sh, hy + 2),
                    argb(0x000000, 0f), argb(rgb, 0.32f * strength));
        }
        if (hy < sh) {
            ctx.fillGradient(0, Math.max(0, hy), sw, Math.min(sh, hy + lowerH),
                    argb(softRgb, 0.26f * strength), argb(rgb, 0f));
        }

        int bandH = Math.max(10, (int) Math.round(sh * 0.06));
        ctx.fillGradient(0, Math.max(0, hy - bandH), sw, Math.min(sh, hy + 3),
                argb(pinkRgb, 0.0f), argb(pinkRgb, 0.24f * strength));

        for (int i = 0; i < RIBBON_COUNT; i++) {
            double baseU = (i / (double) RIBBON_COUNT) + 0.012 * Math.sin(time * 0.35 + i * 1.7);
            double rel = wrapDelta(baseU, yawWrap);
            if (Math.abs(rel) > 0.34) continue;

            double screenX = sw * (0.5 + rel / 0.56);
            int ribbonW = Math.max(8, (int) Math.round(sw * (0.022 + 0.016 * (0.5 + 0.5 * Math.sin(i * 2.3 + time * 0.4)))));
            double wave = 0.5 + 0.5 * Math.sin(time * 0.72 + i * 1.35);
            double wave2 = 0.5 + 0.5 * Math.cos(time * 0.41 + i * 0.9);
            int rHeight = (int) Math.round(sh * (0.28 + 0.42 * wave * (0.65 + 0.35 * wave2)));

            int rx0 = (int) Math.round(screenX - ribbonW * 0.5);
            int rx1 = rx0 + ribbonW;
            if (rx1 < 0 || rx0 > sw) continue;

            int botY = Math.min(sh, hy + 6);
            int topY = Math.max(0, hy - rHeight);
            if (botY <= topY) continue;

            float edgeFade = (float) Math.max(0.0, 1.0 - Math.pow(Math.abs(rel) / 0.34, 2.0));
            float colAlpha = (float) (0.07 + 0.14 * wave) * strength * edgeFade;
            int colRgb = (i % 3 == 0) ? pinkRgb : ((i % 2 == 0) ? softRgb : rgb);

            ctx.fillGradient(rx0, topY, rx1, botY, argb(colRgb, 0f), argb(colRgb, colAlpha));

            if (i % 2 == 0) {
                int cx = rx0 + ribbonW / 2;
                int midY = Math.max(topY, (topY + botY) / 2);
                ctx.fillGradient(cx, topY, cx + 1, midY, argb(0xFFFFFF, 0f), argb(0xFFFFFF, colAlpha * 0.55f));
                ctx.fillGradient(cx, midY, cx + 1, botY, argb(0xFFFFFF, colAlpha * 0.55f), argb(colRgb, 0f));
            }
        }
    }

    private void drawShootingStars(DrawContext ctx, int sw, int sh, double horizonY,
                                   double yawWrap, double dt, int rgb, float alphaScale) {
        int trailRgb = mixRgb(rgb, 0xFF9AF5, 0.4f);
        double skySpan = Math.max(60.0, horizonY);

        for (ShootingStar s : stars) {
            s.life += dt;
            s.u = (s.u + s.du * dt + 1.0) % 1.0;
            s.v += s.dv * dt;
            if (s.life >= s.maxLife || s.v <= 0.01) {
                respawnStar(s, false);
                continue;
            }

            double rel = wrapDelta(s.u, yawWrap);
            if (Math.abs(rel) > 0.36) continue;

            double hx = sw * (0.5 + rel / 0.56);
            double hy = horizonY - s.v * skySpan * 1.15;
            if (hx < -50 || hx > sw + 50 || hy < -30 || hy > horizonY + 10) continue;

            double lifeT = s.life / s.maxLife;
            float fade = (float) Math.sin(Math.min(1.0, lifeT) * Math.PI);
            float a = fade * (float) s.brightness * alphaScale;
            if (a < 0.03f) continue;

            double vx = s.du * (sw / 0.56);
            double vy = -s.dv * skySpan * 1.15;
            double vLen = Math.hypot(vx, vy);
            if (vLen < 1e-4) continue;
            double nx = -vx / vLen;
            double ny = -vy / vLen;

            int segs = 6;
            for (int k = 0; k < segs; k++) {
                double t0 = k / (double) segs;
                double t1 = (k + 1) / (double) segs;
                double x0 = hx + nx * s.tailLen * t0;
                double y0 = hy + ny * s.tailLen * t0;
                double x1 = hx + nx * s.tailLen * t1;
                double y1 = hy + ny * s.tailLen * t1;
                float segA = a * (float) Math.pow(1.0 - t0, 1.8) * 0.72f;
                Gfx.smoothLine(ctx, x0, y0, x1, y1, argb(trailRgb, segA), k == 0 ? 1.8f : 1.1f);
            }

            int ix = (int) Math.round(hx);
            int iy = (int) Math.round(hy);
            Gfx.roundRect(ctx, ix - 2, iy - 2, 5, 5, 2, argb(trailRgb, a * 0.40f));
            Gfx.rect(ctx, ix - 1, iy - 1, 2, 2, argb(0xFFFFFF, Math.min(1f, a * 1.15f)));
        }
    }

    private void drawGlassCubes(DrawContext ctx, int sw, int sh, double px, double py, double pz,
                                double dt, double time, int rgb, float alphaScale) {
        int rimRgb = mixRgb(0xFFFFFF, rgb, 0.25f);
        double[][] verts = new double[8][3];

        for (GlassCube c : cubes) {
            double distSq = (c.x - px) * (c.x - px) + (c.z - pz) * (c.z - pz);
            if (distSq > 32.0 * 32.0 || Math.abs(c.y - py) > 26.0) {
                respawnCube(c, px, py, pz);
            }

            c.rx += c.sx * dt;
            c.ry += c.sy * dt;
            c.rz += c.sz * dt;
            double cy = c.y + Math.sin(time * 0.65 + c.bobPhase) * c.bobAmp;
            double h = c.size * 0.5;

            double cx = Math.cos(c.rx), sx = Math.sin(c.rx);
            double cyr = Math.cos(c.ry), syr = Math.sin(c.ry);
            double cz = Math.cos(c.rz), sz = Math.sin(c.rz);

            for (int v = 0; v < 8; v++) {
                double lx = ((v & 1) == 0 ? -h : h);
                double ly = ((v & 2) == 0 ? -h : h);
                double lz = ((v & 4) == 0 ? -h : h);
                if ((v & 3) == 2) { lx = h; ly = h; }
                else if ((v & 3) == 3) { lx = -h; ly = h; }

                double y1 = ly * cx - lz * sx;
                double z1 = ly * sx + lz * cx;
                double x2 = lx * cyr + z1 * syr;
                double z2 = -lx * syr + z1 * cyr;
                double x3 = x2 * cz - y1 * sz;
                double y3 = x2 * sz + y1 * cz;

                verts[v][0] = c.x + x3;
                verts[v][1] = cy + y3;
                verts[v][2] = c.z + z2;
            }

            float dist = (float) Math.sqrt(distSq);
            float distFade = 1f - Math.max(0f, Math.min(1f, (dist - 14f) / 18f));
            float a = (float) c.alpha * alphaScale * (0.35f + 0.65f * distFade);
            if (a < 0.03f) continue;

            int glowCol = argb(rgb, a * 0.30f);
            int edgeCol = argb(rimRgb, a * 0.90f);

            for (int[] e : CUBE_EDGES) {
                double[] a0 = verts[e[0]];
                double[] b0 = verts[e[1]];
                if (!WorldProjection.clipSegment(a0[0], a0[1], a0[2], b0[0], b0[1], b0[2], sw, sh, segOut)) continue;
                Gfx.smoothLine(ctx, segOut[0], segOut[1], segOut[2], segOut[3], glowCol, 2.8f);
                Gfx.smoothLine(ctx, segOut[0], segOut[1], segOut[2], segOut[3], edgeCol, 1.0f);
            }
        }
    }

    private static double wrapDelta(double u, double ref) {
        double d = u - ref;
        if (d > 0.5) d -= 1.0;
        if (d < -0.5) d += 1.0;
        return d;
    }

    private static int argb(int rgb, float alpha) {
        int a = Math.max(0, Math.min(255, Math.round(alpha * 255f)));
        return (a << 24) | (rgb & 0xFFFFFF);
    }

    private static int mixRgb(int a, int b, float t) {
        int ar = (a >>> 16) & 0xFF, ag = (a >>> 8) & 0xFF, ab = a & 0xFF;
        int br = (b >>> 16) & 0xFF, bg = (b >>> 8) & 0xFF, bb = b & 0xFF;
        int r = Math.round(ar + (br - ar) * t);
        int g = Math.round(ag + (bg - ag) * t);
        int bl = Math.round(ab + (bb - ab) * t);
        return (r << 16) | (g << 8) | bl;
    }
}
