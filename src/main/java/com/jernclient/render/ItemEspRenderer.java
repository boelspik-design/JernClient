package com.jernclient.render;

import com.jernclient.module.ItemEspModule;
import com.mojang.blaze3d.textures.GpuTexture;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.Framebuffer;
import net.minecraft.client.texture.GlTexture;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;

/**
 * Screen-space two-layer silhouette outline renderer for Item ESP:
 * bright inner stroke (default cyan #38B5FA) + crisp black outer border (#050508),
 * drawn over glass and walls using standard alpha blending.
 */
public final class ItemEspRenderer {
    private static final String OUTLINE_VERT = """
            #version 150 core
            void main() {
                vec2 pos = vec2((gl_VertexID == 1) ? 3.0 : -1.0, (gl_VertexID == 2) ? 3.0 : -1.0);
                gl_Position = vec4(pos, 0.0, 1.0);
            }
            """;

    private static final String OUTLINE_FRAG = """
            #version 150 core
            uniform sampler2D uMask;
            uniform vec3 uInnerColor;
            uniform vec3 uOuterColor;
            uniform float uInnerWidth;
            uniform float uOuterWidth;
            uniform float uFillAlpha;
            uniform int uUseKeyColor;
            uniform vec3 uKeyColor;

            out vec4 fragColor;

            bool isMask(ivec2 px, ivec2 maxPx) {
                vec4 s = texelFetch(uMask, clamp(px, ivec2(0), maxPx), 0);
                if (s.a < 0.2) return false;
                if (uUseKeyColor == 1) {
                    return distance(s.rgb, uKeyColor) < 0.08;
                }
                return true;
            }

            void main() {
                ivec2 maxPx = textureSize(uMask, 0) - ivec2(1);
                ivec2 p = ivec2(gl_FragCoord.xy);

                if (isMask(p, maxPx)) {
                    if (uFillAlpha <= 0.001) discard;
                    fragColor = vec4(uInnerColor, clamp(uFillAlpha, 0.0, 1.0));
                    return;
                }

                float rInner = max(0.0, uInnerWidth);
                float rOuter = rInner + max(0.0, uOuterWidth);
                if (rOuter <= 0.01) discard;

                const int MAX_R = 7;
                int maxStep = clamp(int(ceil(rOuter + 0.6)), 1, MAX_R);
                float limit = rOuter + 0.6;
                float limit2 = limit * limit;
                float minDist2 = 1e6;

                for (int dy = -MAX_R; dy <= MAX_R; dy++) {
                    if (abs(dy) > maxStep) continue;
                    for (int dx = -MAX_R; dx <= MAX_R; dx++) {
                        if (abs(dx) > maxStep) continue;
                        float d2 = float(dx * dx + dy * dy);
                        if (d2 > limit2 || d2 >= minDist2) continue;
                        if (isMask(p + ivec2(dx, dy), maxPx)) {
                            minDist2 = d2;
                        }
                    }
                }

                if (minDist2 > limit2) discard;

                float minDist = sqrt(minDist2);
                vec3 col = uInnerColor;
                if (uOuterWidth > 0.01) {
                    float blackMix = smoothstep(rInner, rInner + 0.45, minDist);
                    col = mix(uInnerColor, uOuterColor, blackMix);
                }

                float alpha = 1.0 - smoothstep(rOuter, rOuter + 0.55, minDist);
                if (alpha <= 0.01) discard;

                fragColor = vec4(col, alpha);
            }
            """;

    private static final IntBuffer VP_BUF = BufferUtils.createIntBuffer(4);
    private static final ByteBuffer CM_BUF = BufferUtils.createByteBuffer(4);

    private static boolean glInit = false;
    private static boolean glFailed = false;

    private static int customFbo = 0;
    private static int lastColorId = -1;

    private static int prog = 0;
    private static int vao = 0;
    private static int uMask = 0;
    private static int uInnerColor = 0;
    private static int uOuterColor = 0;
    private static int uInnerWidth = 0;
    private static int uOuterWidth = 0;
    private static int uFillAlpha = 0;
    private static int uUseKeyColor = 0;
    private static int uKeyColor = 0;

    private ItemEspRenderer() {}

    /** Composites using every opaque pixel in maskTexId (for a dedicated item-only mask). */
    public static void compositeFromMask(int maskTexId) {
        compositeInternal(maskTexId, false, 0);
    }

    /** Composites only pixels matching keyRgb (for isolating items inside a shared outline buffer). */
    public static void compositeFromKeyedMask(int maskTexId, int keyRgb) {
        compositeInternal(maskTexId, true, keyRgb);
    }

    private static void compositeInternal(int maskTexId, boolean useKeyColor, int keyRgb) {
        ItemEspModule mod = ItemEspModule.instance;
        if (mod == null || !mod.enabled() || glFailed || maskTexId <= 0) return;

        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc == null || mc.world == null || mc.player == null) return;

        Framebuffer fb = mc.getFramebuffer();
        if (fb == null || fb.textureWidth <= 0 || fb.textureHeight <= 0) return;
        GpuTexture colorGpu = fb.getColorAttachment();
        if (!(colorGpu instanceof GlTexture colorGl)) return;

        int colorId = colorGl.getGlId();
        if (colorId == 0) return;

        int prevDrawFbo = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        int prevReadFbo = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int prevProg = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int prevVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        int prevActiveTex = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        int prevTex0 = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);

        VP_BUF.clear();
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, VP_BUF);
        int vpX = VP_BUF.get(0), vpY = VP_BUF.get(1), vpW = VP_BUF.get(2), vpH = VP_BUF.get(3);
        CM_BUF.clear();
        GL11.glGetBooleanv(GL11.GL_COLOR_WRITEMASK, CM_BUF);
        boolean cmR = CM_BUF.get(0) != 0, cmG = CM_BUF.get(1) != 0, cmB = CM_BUF.get(2) != 0, cmA = CM_BUF.get(3) != 0;

        boolean prevDepthTest = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        boolean prevDepthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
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
            if (colorId != lastColorId) {
                GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, colorId, 0);
                lastColorId = colorId;
            }
            if (GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER) != GL30.GL_FRAMEBUFFER_COMPLETE) {
                lastColorId = -1;
                return;
            }

            GL11.glViewport(0, 0, fb.textureWidth, fb.textureHeight);
            GL11.glColorMask(true, true, true, true);
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glDepthMask(false);
            GL11.glEnable(GL11.GL_BLEND);
            GL20.glBlendEquationSeparate(GL14.GL_FUNC_ADD, GL14.GL_FUNC_ADD);
            // Normal alpha blend so the black outer border shows clearly (additive cannot draw black)
            GL14.glBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ZERO, GL11.GL_ONE);

            GL20.glUseProgram(prog);
            GL30.glBindVertexArray(vao);

            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, maskTexId);
            GL20.glUniform1i(uMask, 0);

            int inRgb = mod.innerColorRgb();
            int outRgb = mod.outerColorRgb();
            GL20.glUniform3f(uInnerColor, ((inRgb >>> 16) & 0xFF) / 255f, ((inRgb >>> 8) & 0xFF) / 255f, (inRgb & 0xFF) / 255f);
            GL20.glUniform3f(uOuterColor, ((outRgb >>> 16) & 0xFF) / 255f, ((outRgb >>> 8) & 0xFF) / 255f, (outRgb & 0xFF) / 255f);
            GL20.glUniform1f(uInnerWidth, mod.innerWidth());
            GL20.glUniform1f(uOuterWidth, mod.outerWidth());
            GL20.glUniform1f(uFillAlpha, mod.fillAlpha());
            GL20.glUniform1i(uUseKeyColor, useKeyColor ? 1 : 0);
            GL20.glUniform3f(uKeyColor, ((keyRgb >>> 16) & 0xFF) / 255f, ((keyRgb >>> 8) & 0xFF) / 255f, (keyRgb & 0xFF) / 255f);

            GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
        } catch (Throwable t) {
            glFailed = true;
            System.err.println("[JernClient] ItemEspRenderer disabled after GL error: " + t.getMessage());
            t.printStackTrace();
        } finally {
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, prevDrawFbo);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, prevReadFbo);
            GL20.glUseProgram(prevProg);
            GL30.glBindVertexArray(prevVao);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex0);
            GL13.glActiveTexture(prevActiveTex);
            GL11.glViewport(vpX, vpY, vpW, vpH);
            GL11.glColorMask(cmR, cmG, cmB, cmA);
            GL11.glDepthMask(prevDepthMask);
            if (prevDepthTest) GL11.glEnable(GL11.GL_DEPTH_TEST); else GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL20.glBlendEquationSeparate(prevEqRgb, prevEqAlpha);
            GL14.glBlendFuncSeparate(prevSrcRgb, prevDstRgb, prevSrcAlpha, prevDstAlpha);
            if (prevBlend) GL11.glEnable(GL11.GL_BLEND); else GL11.glDisable(GL11.GL_BLEND);
            if (prevCull) GL11.glEnable(GL11.GL_CULL_FACE); else GL11.glDisable(GL11.GL_CULL_FACE);
            if (prevScissor) GL11.glEnable(GL11.GL_SCISSOR_TEST); else GL11.glDisable(GL11.GL_SCISSOR_TEST);
        }
    }

    private static void initGL() {
        customFbo = GL30.glGenFramebuffers();
        int vs = compile(GL20.GL_VERTEX_SHADER, OUTLINE_VERT);
        int fs = compile(GL20.GL_FRAGMENT_SHADER, OUTLINE_FRAG);
        prog = GL20.glCreateProgram();
        GL20.glAttachShader(prog, vs);
        GL20.glAttachShader(prog, fs);
        GL20.glLinkProgram(prog);
        if (GL20.glGetProgrami(prog, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            throw new IllegalStateException("ItemESP shader link failed: " + GL20.glGetProgramInfoLog(prog));
        }
        GL20.glDeleteShader(vs);
        GL20.glDeleteShader(fs);

        uMask = GL20.glGetUniformLocation(prog, "uMask");
        uInnerColor = GL20.glGetUniformLocation(prog, "uInnerColor");
        uOuterColor = GL20.glGetUniformLocation(prog, "uOuterColor");
        uInnerWidth = GL20.glGetUniformLocation(prog, "uInnerWidth");
        uOuterWidth = GL20.glGetUniformLocation(prog, "uOuterWidth");
        uFillAlpha = GL20.glGetUniformLocation(prog, "uFillAlpha");
        uUseKeyColor = GL20.glGetUniformLocation(prog, "uUseKeyColor");
        uKeyColor = GL20.glGetUniformLocation(prog, "uKeyColor");

        vao = GL30.glGenVertexArrays();
    }

    private static int compile(int type, String src) {
        int id = GL20.glCreateShader(type);
        GL20.glShaderSource(id, src);
        GL20.glCompileShader(id);
        if (GL20.glGetShaderi(id, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            throw new IllegalStateException("ItemESP shader compile failed: " + GL20.glGetShaderInfoLog(id));
        }
        return id;
    }
}
