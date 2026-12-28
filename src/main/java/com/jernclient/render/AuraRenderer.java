package com.jernclient.render;

import com.jernclient.module.AuraModule;
import com.mojang.blaze3d.textures.GpuTexture;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.Framebuffer;
import net.minecraft.client.render.Camera;
import net.minecraft.client.texture.GlTexture;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Arm;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;

/**
 * Depth-tested 3D GLSL player aura renderer:
 * - Layered whole-character glow in third-person
 * - Steady glowing ground ring at the player's feet
 * - Slow-drifting orbital beads around the player
 * - Fading translucent ground block trail tiles
 * - Glowing 3D outlines around the player and held items (first & third person)
 */
public final class AuraRenderer {
    private static final int MAX_TRAIL = 36;
    private static final int ORB_COUNT = 14;
    private static final int BOX_LINE_QUADS = 12;
    private static final int MAX_OUTLINE_QUADS = BOX_LINE_QUADS * 3; // self + mainhand + offhand
    private static final int MAX_QUADS = Math.max(2 + 1 + ORB_COUNT + MAX_TRAIL, MAX_OUTLINE_QUADS);
    private static final int FLOATS_PER_VERT = 6; // x, y, z, u, v, alpha
    private static final int VERTS_PER_QUAD = 6;

    private static final String AURA_VERT = """
            #version 150 core
            in vec3 aPos;
            in vec2 aUv;
            in float aAlpha;

            uniform mat4 uViewProj;

            out vec2 vUv;
            out float vAlpha;

            void main() {
                vUv = aUv;
                vAlpha = aAlpha;
                gl_Position = uViewProj * vec4(aPos, 1.0);
            }
            """;

    private static final String AURA_FRAG = """
            #version 150 core
            in vec2 vUv;
            in float vAlpha;

            uniform vec3 uAccent;
            uniform float uRingRadius;
            uniform int uMode; // 0 = orb/character glow, 1 = ground ring, 2 = ground tile, 4 = outline segment

            out vec4 fragColor;

            void main() {
                vec2 p = vUv * 2.0 - 1.0;
                float d = length(p);
                vec3 col;
                float a;

                if (uMode == 0) {
                    float core = exp(-d * d * 8.5);
                    float glow = exp(-d * d * 2.1) * 0.62;
                    col = mix(uAccent, vec3(1.0, 0.96, 1.0), core * 0.85) * (core + glow);
                    a = (core + glow) * vAlpha;
                } else if (uMode == 1) {
                    float rTarget = clamp(uRingRadius, 0.45, 0.72);
                    float ring = exp(-pow((d - rTarget) * 14.0, 2.0));
                    float halo = exp(-pow((d - rTarget) * 4.8, 2.0)) * 0.42;
                    vec3 tint = mix(uAccent, vec3(1.0, 0.78, 1.0), 0.35);
                    col = mix(tint, vec3(1.0, 0.98, 1.0), ring * 0.82) * (ring + halo);
                    a = (ring + halo) * vAlpha;
                } else if (uMode == 2) {
                    float edge = max(abs(p.x), abs(p.y));
                    float border = smoothstep(0.82, 0.98, edge);
                    float fill = 0.08 * (1.0 - edge * 0.25);
                    vec3 tint = mix(uAccent, vec3(1.0, 0.90, 1.0), border * 0.55);
                    col = tint;
                    a = (fill + border * 0.62) * vAlpha;
                } else {
                    float band = exp(-p.y * p.y * 4.5);
                    float core = exp(-p.y * p.y * 18.0);
                    vec3 tint = mix(uAccent, vec3(1.0, 0.72, 1.0), 0.40);
                    col = mix(tint, vec3(1.0, 0.97, 1.0), core * 0.85) * (band * 0.55 + core * 0.95);
                    a = (band * 0.45 + core * 0.85) * vAlpha;
                }

                if (a <= 0.004) discard;
                fragColor = vec4(col, clamp(a, 0.0, 1.0));
            }
            """;

    private static final class TrailTile {
        final int x, y, z;
        float life;
        final float maxLife = 3.2f;

        TrailTile(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.life = maxLife;
        }
    }

    private static final Deque<TrailTile> TRAIL = new ArrayDeque<>();
    private static BlockPos lastBlockPos = null;

    private static final Matrix4f VIEW_PROJ = new Matrix4f();
    private static final FloatBuffer MAT_BUF = BufferUtils.createFloatBuffer(16);
    private static final FloatBuffer VERTS = BufferUtils.createFloatBuffer(MAX_QUADS * VERTS_PER_QUAD * FLOATS_PER_VERT);
    private static final IntBuffer VP_BUF = BufferUtils.createIntBuffer(4);
    private static final FloatBuffer DR_BUF = BufferUtils.createFloatBuffer(2);
    private static final ByteBuffer CM_BUF = BufferUtils.createByteBuffer(4);

    private static boolean glInit = false;
    private static boolean glFailed = false;
    private static long startNs = 0L;
    private static long lastNs = 0L;

    private static int customFbo = 0;
    private static int lastColorId = -1;
    private static int lastDepthId = -1;

    private static int prog = 0;
    private static int vao = 0;
    private static int vbo = 0;
    private static int uViewProj = 0;
    private static int uAccent = 0;
    private static int uRingRadius = 0;
    private static int uMode = 0;

    private AuraRenderer() {}

    public static void renderWorld3D(Camera camera, Matrix4f positionMatrix, Matrix4f projectionMatrix) {
        if (!AuraModule.active || glFailed || camera == null || positionMatrix == null || projectionMatrix == null) {
            return;
        }
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc == null || mc.world == null || mc.player == null) return;

        Framebuffer fb = mc.getFramebuffer();
        if (fb == null || fb.textureWidth <= 0 || fb.textureHeight <= 0) return;
        GpuTexture colorGpu = fb.getColorAttachment();
        GpuTexture depthGpu = fb.getDepthAttachment();
        if (!(colorGpu instanceof GlTexture colorGl) || !(depthGpu instanceof GlTexture depthGl)) return;

        int colorId = colorGl.getGlId();
        int depthId = depthGl.getGlId();
        if (colorId == 0 || depthId == 0) return;

        long nowNs = System.nanoTime();
        if (startNs == 0L) startNs = nowNs;
        float dt = lastNs == 0L ? 0.016f : (float) Math.min(0.08, Math.max(0.001, (nowNs - lastNs) / 1e9));
        lastNs = nowNs;
        float time = (float) (((nowNs - startNs) / 1e9) % 10000.0);

        PlayerEntity player = mc.player;
        Vec3d pPos = new Vec3d(player.getX(), player.getY(), player.getZ());
        Vec3d camPos = camera.getCameraPos();

        BlockPos bp = BlockPos.ofFloored(pPos.x, pPos.y - 0.05, pPos.z);
        if (AuraModule.blockTrailEnabled && (lastBlockPos == null || !bp.equals(lastBlockPos))) {
            lastBlockPos = bp;
            TRAIL.addLast(new TrailTile(bp.getX(), bp.getY() + 1, bp.getZ()));
            while (TRAIL.size() > MAX_TRAIL) TRAIL.removeFirst();
        }
        Iterator<TrailTile> it = TRAIL.iterator();
        while (it.hasNext()) {
            TrailTile t = it.next();
            t.life -= dt;
            if (t.life <= 0f) it.remove();
        }

        float rx = positionMatrix.m00(), ry = positionMatrix.m10(), rz = positionMatrix.m20();
        float ux = positionMatrix.m01(), uy = positionMatrix.m11(), uz = positionMatrix.m21();

        int prevDrawFbo = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        int prevReadFbo = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int prevProg = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int prevVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        int prevArrayBuf = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        VP_BUF.clear();
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, VP_BUF);
        int vpX = VP_BUF.get(0), vpY = VP_BUF.get(1), vpW = VP_BUF.get(2), vpH = VP_BUF.get(3);
        DR_BUF.clear();
        GL11.glGetFloatv(GL11.GL_DEPTH_RANGE, DR_BUF);
        float drNear = DR_BUF.get(0), drFar = DR_BUF.get(1);
        CM_BUF.clear();
        GL11.glGetBooleanv(GL11.GL_COLOR_WRITEMASK, CM_BUF);
        boolean cmR = CM_BUF.get(0) != 0, cmG = CM_BUF.get(1) != 0, cmB = CM_BUF.get(2) != 0, cmA = CM_BUF.get(3) != 0;
        boolean prevDepthTest = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        boolean prevDepthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        int prevDepthFunc = GL11.glGetInteger(GL11.GL_DEPTH_FUNC);
        boolean prevBlend = GL11.glIsEnabled(GL11.GL_BLEND);
        int prevSrcRgb = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB);
        int prevDstRgb = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
        int prevSrcAlpha = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA);
        int prevDstAlpha = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);
        int prevEqRgb = GL11.glGetInteger(GL20.GL_BLEND_EQUATION_RGB);
        int prevEqAlpha = GL11.glGetInteger(GL20.GL_BLEND_EQUATION_ALPHA);
        boolean prevCull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        boolean prevScissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);

        try {
            if (!glInit) {
                initGL();
                glInit = true;
            }
            if (glFailed) return;

            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, customFbo);
            if (colorId != lastColorId || depthId != lastDepthId) {
                GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, colorId, 0);
                GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT, GL11.GL_TEXTURE_2D, depthId, 0);
                if (GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER) != GL30.GL_FRAMEBUFFER_COMPLETE) {
                    GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT, GL11.GL_TEXTURE_2D, 0, 0);
                    GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_STENCIL_ATTACHMENT, GL11.GL_TEXTURE_2D, depthId, 0);
                    if (GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER) != GL30.GL_FRAMEBUFFER_COMPLETE) return;
                }
                lastColorId = colorId;
                lastDepthId = depthId;
            }

            GL11.glViewport(0, 0, fb.textureWidth, fb.textureHeight);
            GL11.glDepthRange(0.0, 1.0);
            GL11.glColorMask(true, true, true, true);
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glDepthFunc(GL11.GL_LEQUAL);
            GL11.glDepthMask(false);
            GL11.glEnable(GL11.GL_BLEND);
            GL20.glBlendEquationSeparate(GL14.GL_FUNC_ADD, GL14.GL_FUNC_ADD);
            GL14.glBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ZERO, GL11.GL_ONE);

            VIEW_PROJ.set(projectionMatrix).mul(positionMatrix);
            MAT_BUF.clear();
            VIEW_PROJ.get(MAT_BUF);

            int rgb = AuraModule.accentRgb;
            float ar = ((rgb >>> 16) & 0xFF) / 255f;
            float ag = ((rgb >>> 8) & 0xFF) / 255f;
            float ab = (rgb & 0xFF) / 255f;
            float inten = AuraModule.intensity;
            float rad = AuraModule.radius;

            GL20.glUseProgram(prog);
            GL30.glBindVertexArray(vao);
            GL20.glUniformMatrix4fv(uViewProj, false, MAT_BUF);
            GL20.glUniform3f(uAccent, ar, ag, ab);

            // 1. Ground block trail tiles
            if (AuraModule.blockTrailEnabled && !TRAIL.isEmpty()) {
                VERTS.clear();
                for (TrailTile t : TRAIL) {
                    float a = (t.life / t.maxLife) * 0.52f * inten;
                    float x0 = (float) (t.x - camPos.x);
                    float y0 = (float) (t.y - camPos.y + 0.02);
                    float z0 = (float) (t.z - camPos.z);
                    pushFlatQuad(x0 + 0.5f, y0, z0 + 0.5f, 0.5f, a);
                }
                flushMode(2);
            }

            // 2. Gentle pulsing ground ring at player's feet
            if (AuraModule.groundRingEnabled) {
                VERTS.clear();
                float gentlePulse = 0.58f + 0.05f * (float) Math.sin(time * 1.4);
                float gx = (float) (pPos.x - camPos.x);
                float gy = (float) (pPos.y - camPos.y + 0.04);
                float gz = (float) (pPos.z - camPos.z);
                GL20.glUniform1f(uRingRadius, gentlePulse);
                pushFlatQuad(gx, gy, gz, 1.35f * rad, 0.85f * inten);
                flushMode(1);
            }

            boolean thirdPerson = !mc.options.getPerspective().isFirstPerson();

            // 3. Whole-character glow + slow-drifting orbital beads (third-person)
            if (thirdPerson) {
                float cx = (float) (pPos.x - camPos.x);
                float cy = (float) (pPos.y + player.getHeight() * 0.52 - camPos.y);
                float cz = (float) (pPos.z - camPos.z);

                VERTS.clear();
                if (AuraModule.bodyHaloEnabled) {
                    float breath = 1.0f + 0.04f * (float) Math.sin(time * 1.4);
                    // Broad soft glow across full character height
                    pushBillboard(cx, cy, cz, rx, ry, rz, ux, uy, uz, 1.35f * rad * breath, 0.36f * inten);
                    // Closer luminous glow across torso, shoulders, and head
                    pushBillboard(cx, cy, cz, rx, ry, rz, ux, uy, uz, 0.85f * rad, 0.28f * inten);
                }

                if (AuraModule.spiralRibbonsEnabled) {
                    for (int i = 0; i < ORB_COUNT; i++) {
                        float baseAngle = (i / (float) ORB_COUNT) * ((float) (Math.PI * 2.0));
                        float dirSign = (i % 2 == 0) ? 1f : -0.75f;
                        float angle = baseAngle + time * 0.28f * dirSign;
                        float orbitR = (0.68f + 0.10f * (float) Math.sin(time * 0.8 + i)) * rad;
                        float bx = cx + (float) Math.cos(angle) * orbitR;
                        float bz = cz + (float) Math.sin(angle) * orbitR;
                        float heightFrac = (i % 5) / 4f;
                        float bob = 0.08f * (float) Math.sin(time * 1.1 + i * 1.3);
                        float by = (float) (pPos.y - camPos.y) + 0.22f + heightFrac * 1.45f + bob;
                        float orbSize = (0.075f + 0.025f * (float) Math.cos(time * 1.0 + i)) * rad;
                        pushBillboard(bx, by, bz, rx, ry, rz, ux, uy, uz, orbSize, 0.78f * inten);
                    }
                }
                flushMode(0);
            }

            // 4. Glowing outlines on yourself and held items (visible in first-person and third-person)
            boolean drawSelf = AuraModule.selfOutlineEnabled;
            ItemStack mainHand = player.getMainHandStack();
            ItemStack offHand = player.getOffHandStack();
            boolean drawMain = AuraModule.heldItemOutlineEnabled && mainHand != null && !mainHand.isEmpty();
            boolean drawOff = AuraModule.heldItemOutlineEnabled && offHand != null && !offHand.isEmpty();

            if (drawSelf || drawMain || drawOff) {
                VERTS.clear();
                float pulse = 0.82f + 0.18f * (float) Math.sin(time * 2.2);

                if (drawSelf) {
                    float halfW = player.getWidth() * 0.53f;
                    float h = player.getHeight() * 1.02f;
                    float x0 = (float) (pPos.x - camPos.x) - halfW;
                    float y0 = (float) (pPos.y - camPos.y) - 0.02f;
                    float z0 = (float) (pPos.z - camPos.z) - halfW;
                    float x1 = (float) (pPos.x - camPos.x) + halfW;
                    float y1 = (float) (pPos.y - camPos.y) + h;
                    float z1 = (float) (pPos.z - camPos.z) + halfW;
                    float selfAlpha = (thirdPerson ? 0.78f : 0.45f) * inten * pulse;
                    pushBoxOutline(x0, y0, z0, x1, y1, z1, rx, ry, rz, ux, uy, uz, 0.018f, selfAlpha);
                }

                if (drawMain || drawOff) {
                    Vec3d look = player.getRotationVec(1.0f).normalize();
                    Vec3d right = look.crossProduct(new Vec3d(0.0, 1.0, 0.0));
                    if (right.lengthSquared() < 1e-5) {
                        right = new Vec3d(1.0, 0.0, 0.0);
                    } else {
                        right = right.normalize();
                    }
                    Vec3d up = right.crossProduct(look).normalize();
                    Arm mainArm = player.getMainArm();
                    double forwardDist = thirdPerson ? 0.52 : 0.38;

                    if (drawMain) {
                        double side = (mainArm == Arm.RIGHT) ? 0.34 : -0.34;
                        Vec3d itemCenter = pPos.add(0.0, player.getStandingEyeHeight() - 0.22, 0.0)
                                .add(look.multiply(forwardDist))
                                .add(right.multiply(side))
                                .add(up.multiply(-0.07));
                        pushItemOutline(itemCenter, camPos, rx, ry, rz, ux, uy, uz, 0.14f, 0.88f * inten * pulse);
                    }

                    if (drawOff) {
                        double side = (mainArm == Arm.RIGHT) ? -0.34 : 0.34;
                        Vec3d itemCenter = pPos.add(0.0, player.getStandingEyeHeight() - 0.24, 0.0)
                                .add(look.multiply(forwardDist))
                                .add(right.multiply(side))
                                .add(up.multiply(-0.08));
                        pushItemOutline(itemCenter, camPos, rx, ry, rz, ux, uy, uz, 0.12f, 0.72f * inten * pulse);
                    }
                }

                flushMode(4);
            }
        } catch (Throwable t) {
            glFailed = true;
            System.err.println("[JernClient] AuraRenderer disabled after GL error: " + t.getMessage());
            t.printStackTrace();
        } finally {
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, prevDrawFbo);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, prevReadFbo);
            GL20.glUseProgram(prevProg);
            GL30.glBindVertexArray(prevVao);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, prevArrayBuf);
            GL11.glViewport(vpX, vpY, vpW, vpH);
            GL11.glDepthRange(drNear, drFar);
            GL11.glColorMask(cmR, cmG, cmB, cmA);
            GL11.glDepthMask(prevDepthMask);
            GL11.glDepthFunc(prevDepthFunc);
            if (prevDepthTest) GL11.glEnable(GL11.GL_DEPTH_TEST); else GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL20.glBlendEquationSeparate(prevEqRgb, prevEqAlpha);
            GL14.glBlendFuncSeparate(prevSrcRgb, prevDstRgb, prevSrcAlpha, prevDstAlpha);
            if (prevBlend) GL11.glEnable(GL11.GL_BLEND); else GL11.glDisable(GL11.GL_BLEND);
            if (prevCull) GL11.glEnable(GL11.GL_CULL_FACE); else GL11.glDisable(GL11.GL_CULL_FACE);
            if (prevScissor) GL11.glEnable(GL11.GL_SCISSOR_TEST); else GL11.glDisable(GL11.GL_SCISSOR_TEST);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
        }
    }

    private static void pushItemOutline(Vec3d center, Vec3d camPos,
                                        float rx, float ry, float rz,
                                        float ux, float uy, float uz,
                                        float half, float a) {
        float cx = (float) (center.x - camPos.x);
        float cy = (float) (center.y - camPos.y);
        float cz = (float) (center.z - camPos.z);
        pushBoxOutline(cx - half, cy - half, cz - half,
                cx + half, cy + half, cz + half,
                rx, ry, rz, ux, uy, uz, 0.012f, a);
    }

    private static void pushBoxOutline(float x0, float y0, float z0,
                                       float x1, float y1, float z1,
                                       float rx, float ry, float rz,
                                       float ux, float uy, float uz,
                                       float halfW, float a) {
        // Bottom 4 edges
        pushLineQuad(x0, y0, z0, x1, y0, z0, rx, ry, rz, ux, uy, uz, halfW, a);
        pushLineQuad(x1, y0, z0, x1, y0, z1, rx, ry, rz, ux, uy, uz, halfW, a);
        pushLineQuad(x1, y0, z1, x0, y0, z1, rx, ry, rz, ux, uy, uz, halfW, a);
        pushLineQuad(x0, y0, z1, x0, y0, z0, rx, ry, rz, ux, uy, uz, halfW, a);

        // Top 4 edges
        pushLineQuad(x0, y1, z0, x1, y1, z0, rx, ry, rz, ux, uy, uz, halfW, a);
        pushLineQuad(x1, y1, z0, x1, y1, z1, rx, ry, rz, ux, uy, uz, halfW, a);
        pushLineQuad(x1, y1, z1, x0, y1, z1, rx, ry, rz, ux, uy, uz, halfW, a);
        pushLineQuad(x0, y1, z1, x0, y1, z0, rx, ry, rz, ux, uy, uz, halfW, a);

        // 4 vertical pillars
        pushLineQuad(x0, y0, z0, x0, y1, z0, rx, ry, rz, ux, uy, uz, halfW, a);
        pushLineQuad(x1, y0, z0, x1, y1, z0, rx, ry, rz, ux, uy, uz, halfW, a);
        pushLineQuad(x1, y0, z1, x1, y1, z1, rx, ry, rz, ux, uy, uz, halfW, a);
        pushLineQuad(x0, y0, z1, x0, y1, z1, rx, ry, rz, ux, uy, uz, halfW, a);
    }

    private static void pushLineQuad(float x0, float y0, float z0,
                                     float x1, float y1, float z1,
                                     float rx, float ry, float rz,
                                     float ux, float uy, float uz,
                                     float halfW, float a) {
        float dx = x1 - x0, dy = y1 - y0, dz = z1 - z0;
        float camDot = dx * (rx * ux + rz * uz) + dy * (ry * uy);
        float sideX = (camDot >= 0f) ? rx : ux;
        float sideY = (camDot >= 0f) ? ry : uy;
        float sideZ = (camDot >= 0f) ? rz : uz;

        float ax0 = x0 - sideX * halfW, ay0 = y0 - sideY * halfW, az0 = z0 - sideZ * halfW;
        float bx0 = x0 + sideX * halfW, by0 = y0 + sideY * halfW, bz0 = z0 + sideZ * halfW;
        float bx1 = x1 + sideX * halfW, by1 = y1 + sideY * halfW, bz1 = z1 + sideZ * halfW;
        float ax1 = x1 - sideX * halfW, ay1 = y1 - sideY * halfW, az1 = z1 - sideZ * halfW;

        putVert(ax0, ay0, az0, 0f, -1f, a);
        putVert(bx0, by0, bz0, 0f,  1f, a);
        putVert(bx1, by1, bz1, 1f,  1f, a);
        putVert(ax0, ay0, az0, 0f, -1f, a);
        putVert(bx1, by1, bz1, 1f,  1f, a);
        putVert(ax1, ay1, az1, 1f, -1f, a);
    }

    private static void flushMode(int mode) {
        int floats = VERTS.position();
        if (floats <= 0) return;
        VERTS.flip();
        GL20.glUniform1i(uMode, mode);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
        GL15.glBufferSubData(GL15.GL_ARRAY_BUFFER, 0L, VERTS);
        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, floats / FLOATS_PER_VERT);
    }

    private static void pushFlatQuad(float cx, float y, float cz, float half, float a) {
        putVert(cx - half, y, cz - half, 0f, 0f, a);
        putVert(cx + half, y, cz - half, 1f, 0f, a);
        putVert(cx + half, y, cz + half, 1f, 1f, a);
        putVert(cx - half, y, cz - half, 0f, 0f, a);
        putVert(cx + half, y, cz + half, 1f, 1f, a);
        putVert(cx - half, y, cz + half, 0f, 1f, a);
    }

    private static void pushBillboard(float cx, float cy, float cz,
                                      float rx, float ry, float rz,
                                      float ux, float uy, float uz,
                                      float half, float a) {
        float x0 = cx - rx * half - ux * half, y0 = cy - ry * half - uy * half, z0 = cz - rz * half - uz * half;
        float x1 = cx + rx * half - ux * half, y1 = cy + ry * half - uy * half, z1 = cz + rz * half - uz * half;
        float x2 = cx + rx * half + ux * half, y2 = cy + ry * half + uy * half, z2 = cz + rz * half + uz * half;
        float x3 = cx - rx * half + ux * half, y3 = cy - ry * half + uy * half, z3 = cz - rz * half + uz * half;
        putVert(x0, y0, z0, 0f, 0f, a);
        putVert(x1, y1, z1, 1f, 0f, a);
        putVert(x2, y2, z2, 1f, 1f, a);
        putVert(x0, y0, z0, 0f, 0f, a);
        putVert(x2, y2, z2, 1f, 1f, a);
        putVert(x3, y3, z3, 0f, 1f, a);
    }

    private static void putVert(float x, float y, float z, float u, float v, float a) {
        VERTS.put(x).put(y).put(z).put(u).put(v).put(a);
    }

    private static void initGL() {
        customFbo = GL30.glGenFramebuffers();
        int vs = compile(GL20.GL_VERTEX_SHADER, AURA_VERT);
        int fs = compile(GL20.GL_FRAGMENT_SHADER, AURA_FRAG);
        prog = GL20.glCreateProgram();
        GL20.glAttachShader(prog, vs);
        GL20.glAttachShader(prog, fs);
        GL20.glBindAttribLocation(prog, 0, "aPos");
        GL20.glBindAttribLocation(prog, 1, "aUv");
        GL20.glBindAttribLocation(prog, 2, "aAlpha");
        GL20.glLinkProgram(prog);
        if (GL20.glGetProgrami(prog, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            throw new IllegalStateException("Aura shader link failed: " + GL20.glGetProgramInfoLog(prog));
        }
        GL20.glDeleteShader(vs);
        GL20.glDeleteShader(fs);

        uViewProj = GL20.glGetUniformLocation(prog, "uViewProj");
        uAccent = GL20.glGetUniformLocation(prog, "uAccent");
        uRingRadius = GL20.glGetUniformLocation(prog, "uRingRadius");
        uMode = GL20.glGetUniformLocation(prog, "uMode");

        vao = GL30.glGenVertexArrays();
        vbo = GL15.glGenBuffers();
        GL30.glBindVertexArray(vao);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, (long) VERTS.capacity() * Float.BYTES, GL15.GL_DYNAMIC_DRAW);
        GL20.glEnableVertexAttribArray(0);
        GL20.glVertexAttribPointer(0, 3, GL11.GL_FLOAT, false, FLOATS_PER_VERT * Float.BYTES, 0L);
        GL20.glEnableVertexAttribArray(1);
        GL20.glVertexAttribPointer(1, 2, GL11.GL_FLOAT, false, FLOATS_PER_VERT * Float.BYTES, 3L * Float.BYTES);
        GL20.glEnableVertexAttribArray(2);
        GL20.glVertexAttribPointer(2, 1, GL11.GL_FLOAT, false, FLOATS_PER_VERT * Float.BYTES, 5L * Float.BYTES);
    }

    private static int compile(int type, String src) {
        int id = GL20.glCreateShader(type);
        GL20.glShaderSource(id, src);
        GL20.glCompileShader(id);
        if (GL20.glGetShaderi(id, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            throw new IllegalStateException("Aura shader compile failed: " + GL20.glGetShaderInfoLog(id));
        }
        return id;
    }
}
