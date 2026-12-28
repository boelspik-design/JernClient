package com.jernclient.render;

import com.jernclient.module.AuraModule;
import com.mojang.blaze3d.textures.GpuTexture;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.Framebuffer;
import net.minecraft.client.render.Camera;
import net.minecraft.client.texture.GlTexture;
import net.minecraft.entity.player.PlayerEntity;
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
 * - Dual-layer body halo billboard around the player
 * - Expanding flat shockwave ring at the player's feet
 * - Curved ribbon arcs + glowing beads spiraling upward around the player
 * - Fading translucent block-top trail tiles
 */
public final class AuraRenderer {
    private static final int MAX_TRAIL = 32;
    private static final int RIBBON_COUNT = 3;
    private static final int RIBBON_SEGS = 22;
    private static final int RIBBON_BEADS = 14;
    private static final int MAX_QUADS = 2 + 1 + (RIBBON_COUNT * (RIBBON_SEGS + RIBBON_BEADS)) + MAX_TRAIL;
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
            uniform int uMode; // 0 = halo/bead, 1 = expanding ring, 2 = ground tile, 3 = ribbon arc

            out vec4 fragColor;

            void main() {
                vec2 p = vUv * 2.0 - 1.0;
                float d = length(p);
                vec3 col;
                float a;

                if (uMode == 0) {
                    float core = exp(-d * d * 9.0);
                    float glow = exp(-d * d * 2.4) * 0.62;
                    col = mix(uAccent, vec3(1.0, 0.94, 1.0), core * 0.88) * (core + glow);
                    a = (core + glow) * vAlpha;
                } else if (uMode == 1) {
                    float rTarget = clamp(uRingRadius, 0.22, 0.90);
                    float ring = exp(-pow((d - rTarget) * 12.0, 2.0));
                    float halo = exp(-pow((d - rTarget) * 4.2, 2.0)) * 0.52;
                    vec3 tint = mix(uAccent, vec3(1.0, 0.52, 0.96), 0.35);
                    col = mix(tint, vec3(1.0, 0.97, 1.0), ring * 0.86) * (ring + halo);
                    a = (ring + halo) * vAlpha;
                } else if (uMode == 2) {
                    float edge = max(abs(p.x), abs(p.y));
                    float border = smoothstep(0.78, 0.97, edge);
                    float fill = 0.16 * (1.0 - edge * 0.3);
                    vec3 tint = mix(uAccent, vec3(1.0, 0.86, 1.0), border * 0.65);
                    col = tint;
                    a = (fill + border * 0.72) * vAlpha;
                } else {
                    float crossFade = exp(-p.y * p.y * 5.5);
                    vec3 tint = mix(uAccent, vec3(1.0, 0.62, 0.98), 0.45);
                    col = mix(tint, vec3(1.0, 0.92, 1.0), crossFade * 0.55);
                    a = crossFade * vAlpha;
                }

                if (a <= 0.004) discard;
                fragColor = vec4(col, clamp(a, 0.0, 1.0));
            }
            """;

    private static final class TrailTile {
        final int x, y, z;
        float life;
        final float maxLife = 2.8f;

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
                    float a = (t.life / t.maxLife) * 0.62f * inten;
                    float x0 = (float) (t.x - camPos.x);
                    float y0 = (float) (t.y - camPos.y + 0.02);
                    float z0 = (float) (t.z - camPos.z);
                    pushFlatQuad(x0 + 0.5f, y0, z0 + 0.5f, 0.49f, a);
                }
                flushMode(2);
            }

            // 2. Expanding ground shockwave ring at player's feet
            if (AuraModule.groundRingEnabled) {
                VERTS.clear();
                float wave = (time * 0.95f) % 1.0f;
                float ringRadius = 0.25f + wave * 0.58f;
                float ringFade = (1.0f - wave * wave) * 0.92f * inten;
                float gx = (float) (pPos.x - camPos.x);
                float gy = (float) (pPos.y - camPos.y + 0.04);
                float gz = (float) (pPos.z - camPos.z);
                GL20.glUniform1f(uRingRadius, ringRadius);
                pushFlatQuad(gx, gy, gz, 1.25f * rad, ringFade);
                flushMode(1);
            }

            // 3. Body halo + curved ribbon arcs + beads (third-person)
            boolean thirdPerson = !mc.options.getPerspective().isFirstPerson();
            if (thirdPerson) {
                float cx = (float) (pPos.x - camPos.x);
                float cy = (float) (pPos.y + 0.98 - camPos.y);
                float cz = (float) (pPos.z - camPos.z);

                if (AuraModule.spiralRibbonsEnabled) {
                    VERTS.clear();
                    for (int rIdx = 0; rIdx < RIBBON_COUNT; rIdx++) {
                        float baseAngle = rIdx * ((float) (Math.PI * 2.0) / RIBBON_COUNT);
                        for (int s = 0; s < RIBBON_SEGS; s++) {
                            float f0 = s / (float) RIBBON_SEGS;
                            float f1 = (s + 1) / (float) RIBBON_SEGS;
                            float p0 = ((time * 0.68f + f0 + rIdx * 0.33f) % 1.0f);
                            float p1 = ((time * 0.68f + f1 + rIdx * 0.33f) % 1.0f);
                            float a0 = baseAngle + p0 * 6.28318f * 1.25f + time * 0.95f;
                            float a1 = baseAngle + p1 * 6.28318f * 1.25f + time * 0.95f;
                            float r0 = (0.52f + 0.20f * (float) Math.sin(p0 * Math.PI)) * rad;
                            float r1 = (0.52f + 0.20f * (float) Math.sin(p1 * Math.PI)) * rad;

                            float x0 = cx + (float) Math.cos(a0) * r0;
                            float z0 = cz + (float) Math.sin(a0) * r0;
                            float y0 = (float) (pPos.y - camPos.y) + p0 * 2.35f;

                            float x1 = cx + (float) Math.cos(a1) * r1;
                            float z1 = cz + (float) Math.sin(a1) * r1;
                            float y1 = (float) (pPos.y - camPos.y) + p1 * 2.35f;

                            float fade = (float) Math.sin(p0 * Math.PI);
                            pushRibbonSeg(x0, y0, z0, x1, y1, z1, rx, ry, rz, ux, uy, uz, 0.045f * rad, fade * 0.55f * inten);
                        }
                    }
                    flushMode(3);
                }

                VERTS.clear();
                if (AuraModule.bodyHaloEnabled) {
                    float breath = 1.0f + 0.07f * (float) Math.sin(time * 2.5);
                    pushBillboard(cx, cy, cz, rx, ry, rz, ux, uy, uz, 1.25f * rad * breath, 0.44f * inten);
                    pushBillboard(cx, cy, cz, rx, ry, rz, ux, uy, uz, 0.72f * rad, 0.34f * inten);
                }
                if (AuraModule.spiralRibbonsEnabled) {
                    for (int rIdx = 0; rIdx < RIBBON_COUNT; rIdx++) {
                        float baseAngle = rIdx * ((float) (Math.PI * 2.0) / RIBBON_COUNT);
                        for (int b = 0; b < RIBBON_BEADS; b++) {
                            float frac = b / (float) (RIBBON_BEADS - 1);
                            float phase = ((time * 0.68f + frac + rIdx * 0.33f) % 1.0f);
                            float angle = baseAngle + phase * 6.28318f * 1.25f + time * 0.95f;
                            float rDist = (0.52f + 0.20f * (float) Math.sin(phase * Math.PI)) * rad;
                            float bx = cx + (float) Math.cos(angle) * rDist;
                            float bz = cz + (float) Math.sin(angle) * rDist;
                            float by = (float) (pPos.y - camPos.y) + phase * 2.35f;
                            float fade = (float) Math.sin(phase * Math.PI);
                            float size = (0.06f + 0.08f * fade) * rad;
                            pushBillboard(bx, by, bz, rx, ry, rz, ux, uy, uz, size, fade * 0.88f * inten);
                        }
                    }
                }
                flushMode(0);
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

    private static void pushRibbonSeg(float x0, float y0, float z0,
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
