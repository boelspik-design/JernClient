package com.jernclient.render;

import com.jernclient.module.AtmosphereModule;
import com.mojang.blaze3d.textures.GpuTexture;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.Framebuffer;
import net.minecraft.client.render.Camera;
import net.minecraft.client.texture.GlTexture;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Vector3f;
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
import java.util.Arrays;
import java.util.Comparator;
import java.util.Random;

/**
 * Hardware depth-tested 3D GLSL atmosphere renderer:
 * - Full-hemisphere aurora sky dome with swirling zenith vortex, seam-free curtains,
 *   3D cube-projected pinpoint starfield, and curved dotted/beaded shooting stars.
 * - Depth-tested, back-to-front sorted translucent 3D glass cubes with Fresnel faces
 *   and camera-facing additive glow billboard edges.
 * Runs at WorldRenderer.render TAIL against Minecraft's real main framebuffer attachments
 * with complete GL state save/restore.
 */
public final class AtmosphereRenderer {
    private static final int STAR_COUNT = 10;
    private static final int CUBE_COUNT = 20;

    private static final String SKY_VERT = """
            #version 150 core
            out vec2 vNdc;
            void main() {
                vec2 p = vec2((gl_VertexID == 1) ? 3.0 : -1.0, (gl_VertexID == 2) ? 3.0 : -1.0);
                gl_Position = vec4(p, 1.0, 1.0);
                vNdc = p;
            }
            """;

    private static final String SKY_FRAG = """
            #version 150 core
            in vec2 vNdc;
            out vec4 fragColor;

            uniform mat4 uInvViewProj;
            uniform float uTime;
            uniform float uStrength;
            uniform float uNight;
            uniform vec3 uAccent;
            uniform float uAuroraOn;
            uniform float uStarsOn;
            uniform vec4 uStarHead[10];
            uniform vec4 uStarDir[10];
            uniform vec4 uStarCurve[10];

            float hash12(vec2 p) {
                vec3 p3 = fract(vec3(p.xyx) * 0.1031);
                p3 += dot(p3, p3.yzx + 33.33);
                return fract((p3.x + p3.y) * p3.z);
            }

            vec2 hash22(vec2 p) {
                vec3 p3 = fract(vec3(p.xyx) * vec3(0.1031, 0.1030, 0.0973));
                p3 += dot(p3, p3.yzx + 33.33);
                return fract((p3.xx + p3.yz) * p3.zy);
            }

            float hash13(vec3 p3) {
                p3 = fract(p3 * 0.1031);
                p3 += dot(p3, p3.zyx + 31.32);
                return fract((p3.x + p3.y) * p3.z);
            }

            float vnoise(vec3 x) {
                vec3 i = floor(x);
                vec3 f = fract(x);
                f = f * f * (3.0 - 2.0 * f);
                float n000 = hash13(i + vec3(0.0, 0.0, 0.0));
                float n100 = hash13(i + vec3(1.0, 0.0, 0.0));
                float n010 = hash13(i + vec3(0.0, 1.0, 0.0));
                float n110 = hash13(i + vec3(1.0, 1.0, 0.0));
                float n001 = hash13(i + vec3(0.0, 0.0, 1.0));
                float n101 = hash13(i + vec3(1.0, 0.0, 1.0));
                float n011 = hash13(i + vec3(0.0, 1.0, 1.0));
                float n111 = hash13(i + vec3(1.0, 1.0, 1.0));
                float nx00 = mix(n000, n100, f.x);
                float nx10 = mix(n010, n110, f.x);
                float nx01 = mix(n001, n101, f.x);
                float nx11 = mix(n011, n111, f.x);
                float nxy0 = mix(nx00, nx10, f.y);
                float nxy1 = mix(nx01, nx11, f.y);
                return mix(nxy0, nxy1, f.z);
            }

            float fbm(vec3 p) {
                float sum = 0.0;
                float amp = 0.52;
                for (int i = 0; i < 4; i++) {
                    sum += vnoise(p) * amp;
                    p = p * 2.03 + vec3(11.7, 5.3, 17.1);
                    amp *= 0.49;
                }
                return sum;
            }

            float starLayer(vec2 uv, float scale, float density, float time) {
                vec2 gv = uv * scale;
                vec2 id = floor(gv);
                vec2 f = fract(gv) - 0.5;
                vec2 rnd = hash22(id);
                if (rnd.x < density) return 0.0;
                vec2 off = (rnd - 0.5) * 0.62;
                float d = length(f - off);
                float size = 0.045 + 0.055 * fract(rnd.y * 17.3);
                float twinkle = 0.68 + 0.32 * sin(time * (1.2 + rnd.x * 2.4) + rnd.y * 41.0);
                return exp(-pow(d / size, 2.2)) * twinkle * (0.45 + 0.55 * fract(rnd.x * 29.7));
            }

            float cubeStarfield(vec3 dir, float time) {
                vec3 a = abs(dir);
                vec2 uv;
                float face;
                if (a.x >= a.y && a.x >= a.z) {
                    uv = dir.yz / max(a.x, 0.001);
                    face = dir.x > 0.0 ? 1.0 : 2.0;
                } else if (a.y >= a.x && a.y >= a.z) {
                    uv = dir.xz / max(a.y, 0.001);
                    face = dir.y > 0.0 ? 3.0 : 4.0;
                } else {
                    uv = dir.xy / max(a.z, 0.001);
                    face = dir.z > 0.0 ? 5.0 : 6.0;
                }
                vec2 off = vec2(face * 13.7, face * 7.3);
                float s1 = starLayer(uv + off, 54.0, 0.90, time);
                float s2 = starLayer(uv + off + 3.1, 28.0, 0.955, time * 0.85) * 1.35;
                return (s1 * 0.72 + s2) * smoothstep(-0.04, 0.16, dir.y);
            }

            void main() {
                vec4 pNear = uInvViewProj * vec4(vNdc, -1.0, 1.0);
                vec4 pFar  = uInvViewProj * vec4(vNdc,  1.0, 1.0);
                vec3 dir = normalize(pFar.xyz / pFar.w - pNear.xyz / pNear.w);

                float elev = clamp(dir.y, -1.0, 1.0);
                float up = max(elev, 0.0);
                float horiz = length(dir.xz);
                vec2 hDir = dir.xz / max(horiz, 0.0005);

                // Harmonized purple/orchid/white palette
                vec3 skyVoid    = vec3(0.012, 0.005, 0.024);
                vec3 deepViolet = uAccent * vec3(0.24, 0.10, 0.34);
                vec3 hotMagenta = mix(uAccent, vec3(1.0, 0.44, 0.90), 0.42);
                vec3 paleOrchid = mix(uAccent, vec3(1.0, 0.90, 1.0), 0.68);
                vec3 horizonCol = mix(uAccent, vec3(0.92, 0.62, 1.0), 0.36);

                // Base dark velvet night dome
                float baseHaze = exp(-up * 2.4);
                vec3 col = mix(skyVoid, deepViolet * 0.55, baseHaze * 0.72);

                // Subtle pinpoint 3D starfield behind the aurora
                float stars = cubeStarfield(dir, uTime);
                col += mix(vec3(0.82, 0.78, 1.0), vec3(1.0, 0.92, 1.0), stars) * stars * (0.45 + 0.55 * uNight);

                if (uAuroraOn > 0.5) {
                    // Seam-free 3D domain-warped radial curtains converging toward the zenith eye
                    vec3 warpPos = vec3(hDir * 2.5, up * 0.65 - uTime * 0.032);
                    float warp = fbm(warpPos);
                    vec3 curtainPos = vec3(hDir * 4.8 + (warp - 0.5) * 1.15, up * 0.38 - uTime * 0.045);
                    float curtains = fbm(curtainPos);
                    vec3 rayPos = vec3(hDir * 11.2 - (warp - 0.5) * 0.75, up * 0.25 + uTime * 0.055);
                    float fineRays = fbm(rayPos);

                    // Dark smoky circular vortex eye directly overhead
                    float eyeEdge = 0.56 + 0.18 * (warp - 0.5) + 0.08 * (curtains - 0.5);
                    float eyeOpen = smoothstep(eyeEdge - 0.22, eyeEdge + 0.18, horiz);

                    // Billowing smoky halo hugging the zenith eye rim
                    float rimPulse = exp(-pow((horiz - eyeEdge - 0.10) * 3.1, 2.0));
                    float rimCloud = smoothstep(0.24, 0.80, curtains * 0.85 + warp * 0.30);
                    vec3 ringGlow = mix(uAccent, paleOrchid, 0.38) * rimPulse * rimCloud * 0.92;

                    // Sweeping layered vertical aurora ribbons descending into the horizon
                    float ribbon = pow(max(smoothstep(0.24, 0.82, curtains), 0.0001), 1.55);
                    float streak = pow(max(smoothstep(0.46, 0.90, fineRays * 0.72 + curtains * 0.42), 0.0001), 2.35);
                    float brightFil = pow(max(smoothstep(0.62, 0.94, fineRays), 0.0001), 3.0);

                    float skyMask = smoothstep(-0.08, 0.16, elev) * eyeOpen;
                    float lowerBoost = exp(-up * 1.65);

                    vec3 auroraCol = uAccent * (ribbon * 0.65 * (0.45 + 0.75 * lowerBoost));
                    auroraCol += hotMagenta * (streak * 0.85 * (0.55 + 0.55 * lowerBoost));
                    auroraCol += paleOrchid * (brightFil * 0.72 * smoothstep(0.0, 0.28, up + 0.04));

                    // Faint secondary swirling smoke inside the outer edge of the zenith eye
                    float darkSmoke = smoothstep(0.35, 0.82, warp) * (1.0 - eyeOpen) * smoothstep(0.18, 0.62, horiz);
                    auroraCol += deepViolet * darkSmoke * 0.70;

                    col += (auroraCol * skyMask + ringGlow * smoothstep(0.06, 0.30, up)) * uStrength;

                    // Luminous glowing horizon mist band (blends seamlessly into FogRendererMixin)
                    float horizGlow = exp(-pow(abs(elev + 0.01) * 4.5, 1.42));
                    float coreBand = exp(-pow(elev * 12.5, 2.0));
                    col += uAccent * (horizGlow * 0.48 * uStrength);
                    col += horizonCol * (coreBand * 0.68 * uStrength);

                    // Below-horizon soft void grounding (visible only past ocean/terrain edge)
                    if (elev < 0.0) {
                        float downFade = exp(elev * 7.5);
                        col = mix(skyVoid * 0.85, col, downFade);
                    }
                }

                // 3D curved shooting stars with glowing white cores and dotted/beaded magenta trails
                if (uStarsOn > 0.5) {
                    vec3 trailTint = mix(uAccent, vec3(1.0, 0.52, 0.96), 0.48);
                    vec3 beadTint  = mix(uAccent, vec3(1.0, 0.92, 1.0), 0.72);
                    for (int i = 0; i < 10; i++) {
                        vec3 head = uStarHead[i].xyz;
                        float sAlpha = uStarHead[i].w;
                        if (sAlpha <= 0.005) continue;
                        float dDot = dot(dir, head);
                        if (dDot < 0.70) continue;

                        vec3 fwd = uStarDir[i].xyz;
                        float tailLen = uStarDir[i].w;
                        vec3 perp = uStarCurve[i].xyz;
                        float curveAmt = uStarCurve[i].w;

                        vec3 rel = dir - head * dDot;
                        float s = -dot(rel, fwd);
                        float p = dot(rel, perp);
                        if (s < -0.045 || s > tailLen + 0.02) continue;

                        float headD = sqrt(s * s + p * p);
                        float headCore = exp(-headD * headD * 280000.0);
                        float headBloom = exp(-headD * headD * 22000.0);
                        float headHalo = exp(-headD * headD * 2400.0);

                        vec3 mCol = vec3(1.0, 0.97, 1.0) * (headCore * 1.65)
                                  + trailTint * (headBloom * 0.72 + headHalo * 0.24);

                        if (s >= 0.0 && s <= tailLen) {
                            float along = clamp(s / tailLen, 0.0, 1.0);
                            float arcP = curveAmt * s * s;
                            float dArc = abs(p - arcP);
                            float tWidth = mix(0.0046, 0.0009, along);
                            float tailFade = pow(max(1.0 - along, 0.0001), 1.85);
                            float contTail = exp(-pow(dArc / tWidth, 2.0)) * tailFade;

                            float beadWave = fract(s * 86.0);
                            float bead = exp(-pow((beadWave - 0.5) * 4.3, 2.0));
                            float beadMask = smoothstep(0.012, 0.055, s) * pow(max(1.0 - along, 0.0001), 1.25);
                            float beadGlow = exp(-pow(dArc / mix(0.0048, 0.0018, along), 2.0)) * bead * beadMask;

                            mCol += trailTint * (contTail * 0.78);
                            mCol += beadTint * (beadGlow * 1.15);
                        }

                        col += mCol * sAlpha * uNight;
                    }
                }

                // Smooth filmic rolloff + subtle dither removes 8-bit dark gradient banding
                col = (col * uNight) / (1.0 + col * 0.32 * uNight);
                float dither = (hash12(gl_FragCoord.xy) - 0.5) * (1.0 / 255.0);
                fragColor = vec4(clamp(col + dither, 0.0, 1.0), 1.0);
            }
            """;

    private static final String CUBE_FACE_VERT = """
            #version 150 core
            in vec3 aPos;
            in vec3 aNormal;
            in vec2 aUv;

            uniform mat4 uModel;
            uniform mat4 uViewProj;

            out vec3 vWorldPos;
            out vec3 vNormal;
            out vec2 vUv;

            void main() {
                vec4 wp = uModel * vec4(aPos, 1.0);
                vWorldPos = wp.xyz;
                vNormal = normalize(mat3(uModel) * aNormal);
                vUv = aUv;
                gl_Position = uViewProj * wp;
            }
            """;

    private static final String CUBE_FACE_FRAG = """
            #version 150 core
            in vec3 vWorldPos;
            in vec3 vNormal;
            in vec2 vUv;

            uniform vec3 uAccent;
            uniform float uAlpha;

            out vec4 fragColor;

            void main() {
                vec3 N = normalize(vNormal);
                vec3 V = normalize(-vWorldPos);
                float fres = pow(max(1.0 - abs(dot(N, V)), 0.0001), 1.85);
                float edge = max(abs(vUv.x - 0.5), abs(vUv.y - 0.5)) * 2.0;
                float rim = pow(max(edge, 0.0001), 3.4);
                float sheen = smoothstep(0.18, 0.56, sin((vUv.x + vUv.y) * 3.14159 - 0.35)) * 0.24;

                float a = (0.065 + 0.22 * fres + 0.26 * rim + sheen * 0.40) * uAlpha;
                vec3 rimColor = mix(uAccent, vec3(1.0, 0.92, 1.0), 0.72);
                vec3 col = mix(uAccent * 0.85, rimColor, clamp(rim * 0.78 + fres * 0.48 + sheen, 0.0, 1.0));
                fragColor = vec4(col, clamp(a, 0.0, 0.70));
            }
            """;

    private static final String CUBE_EDGE_VERT = """
            #version 150 core
            in vec3 aPosA;
            in vec3 aPosB;
            in vec2 aCorner;

            uniform mat4 uModel;
            uniform mat4 uViewProj;
            uniform float uHalfWidth;

            out float vAcross;

            void main() {
                vec3 wpA = (uModel * vec4(aPosA, 1.0)).xyz;
                vec3 wpB = (uModel * vec4(aPosB, 1.0)).xyz;
                vec3 eVec = wpB - wpA;
                float eLen = max(length(eVec), 0.0001);
                vec3 edgeDir = eVec / eLen;

                vec3 wp = mix(wpA, wpB, aCorner.x);
                vec3 viewDir = normalize(-wp);
                vec3 side = cross(edgeDir, viewDir);
                float sLen = length(side);
                side = (sLen > 0.0001) ? (side / sLen) : vec3(0.0, 1.0, 0.0);

                // Small miter overlap eliminates notches at cube corners
                wp += edgeDir * ((aCorner.x * 2.0 - 1.0) * uHalfWidth * 0.42);
                wp += side * (aCorner.y * uHalfWidth);

                vAcross = aCorner.y;
                gl_Position = uViewProj * vec4(wp, 1.0);
            }
            """;

    private static final String CUBE_EDGE_FRAG = """
            #version 150 core
            in float vAcross;

            uniform vec3 uAccent;
            uniform float uAlpha;

            out vec4 fragColor;

            void main() {
                float d = abs(vAcross);
                float halo = exp(-d * d * 3.2) * 0.48;
                float core = exp(-d * d * 28.0) * 1.15;
                vec3 col = uAccent * halo + mix(uAccent, vec3(1.0, 0.96, 1.0), 0.80) * core;
                fragColor = vec4(col * uAlpha, clamp((halo + core) * uAlpha, 0.0, 1.0));
            }
            """;

    private static final class SkyStar {
        final Vector3f head = new Vector3f();
        final Vector3f vel = new Vector3f();
        final Vector3f perp = new Vector3f();
        float speed;
        float tailLen;
        float curveAmt;
        float life;
        float maxLife;
        float brightness;
    }

    private static final class GlassCube {
        double x, y, z;
        float size;
        float rx, ry, rz;
        float sx, sy, sz;
        float bobPhase;
        float bobAmp;
        float alpha;
        double distSq;
    }

    private static final SkyStar[] STARS = new SkyStar[STAR_COUNT];
    private static final GlassCube[] CUBES = new GlassCube[CUBE_COUNT];
    private static final GlassCube[] SORTED_CUBES = new GlassCube[CUBE_COUNT];
    private static final Random RNG = new Random(0x7E4A11CL);

    // Reusable scratch matrices & buffers (zero per-frame heap allocation)
    private static final Matrix4f VIEW_PROJ = new Matrix4f();
    private static final Matrix4f INV_VIEW_PROJ = new Matrix4f();
    private static final Matrix4f MODEL_MAT = new Matrix4f();
    private static final FloatBuffer MAT_BUF = BufferUtils.createFloatBuffer(16);
    private static final FloatBuffer STAR_HEAD_BUF = BufferUtils.createFloatBuffer(STAR_COUNT * 4);
    private static final FloatBuffer STAR_DIR_BUF = BufferUtils.createFloatBuffer(STAR_COUNT * 4);
    private static final FloatBuffer STAR_CURVE_BUF = BufferUtils.createFloatBuffer(STAR_COUNT * 4);
    private static final IntBuffer VP_BUF = BufferUtils.createIntBuffer(4);
    private static final FloatBuffer DR_BUF = BufferUtils.createFloatBuffer(2);
    private static final ByteBuffer CM_BUF = BufferUtils.createByteBuffer(4);
    private static final Vector3f TMP_UP = new Vector3f(0f, 1f, 0f);
    private static final Vector3f TMP_EAST = new Vector3f();
    private static final Vector3f TMP_NORTH = new Vector3f();

    private static boolean glInit = false;
    private static boolean glFailed = false;
    private static boolean simInit = false;
    private static long startNs = 0L;
    private static long lastNs = 0L;

    private static int customFbo = 0;
    private static int lastColorId = -1;
    private static int lastDepthId = -1;

    private static int skyProg = 0;
    private static int skyVao = 0;
    private static int uSkyInvVP, uSkyTime, uSkyStrength, uSkyNight, uSkyAccent, uSkyAuroraOn, uSkyStarsOn;
    private static int uSkyStarHead, uSkyStarDir, uSkyStarCurve;

    private static int faceProg = 0;
    private static int faceVao = 0;
    private static int faceVbo = 0;
    private static int uFaceModel, uFaceVP, uFaceAccent, uFaceAlpha;

    private static int edgeProg = 0;
    private static int edgeVao = 0;
    private static int edgeVbo = 0;
    private static int uEdgeModel, uEdgeVP, uEdgeAccent, uEdgeAlpha, uEdgeHalfW;

    private AtmosphereRenderer() {}

    public static void renderWorld3D(Camera camera, Matrix4f positionMatrix, Matrix4f projectionMatrix) {
        if (!AtmosphereModule.active || glFailed || camera == null || positionMatrix == null || projectionMatrix == null) {
            return;
        }
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc == null || mc.world == null || mc.player == null) return;

        float night = AtmosphereModule.nightFactor;
        if (night <= 0.005f) return;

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

        Vec3d camPos = camera.getCameraPos();
        if (!simInit) {
            initSim(camPos.x, camPos.y, camPos.z);
            simInit = true;
        }
        stepSim(dt, camPos.x, camPos.y, camPos.z);

        // Save ALL GL state before touching anything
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
        boolean prevPolyOff = GL11.glIsEnabled(GL11.GL_POLYGON_OFFSET_FILL);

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
                    if (GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER) != GL30.GL_FRAMEBUFFER_COMPLETE) {
                        return;
                    }
                }
                lastColorId = colorId;
                lastDepthId = depthId;
            }

            GL11.glViewport(0, 0, fb.textureWidth, fb.textureHeight);
            GL11.glDepthRange(0.0, 1.0);
            GL11.glColorMask(true, true, true, true);
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glDisable(GL11.GL_POLYGON_OFFSET_FILL);
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glDepthMask(false);

            VIEW_PROJ.set(projectionMatrix).mul(positionMatrix);
            INV_VIEW_PROJ.set(VIEW_PROJ).invert();

            int rgb = AtmosphereModule.accentRgb;
            float ar = ((rgb >>> 16) & 0xFF) / 255f;
            float ag = ((rgb >>> 8) & 0xFF) / 255f;
            float ab = (rgb & 0xFF) / 255f;

            // 1. 3D Aurora Sky Dome + Zenith Vortex + Starfield + Curved Beaded Meteors (ONLY sky pixels: depth == 1.0)
            if (AtmosphereModule.auroraEnabled || AtmosphereModule.starsEnabled) {
                GL11.glDisable(GL11.GL_BLEND);
                GL11.glDepthFunc(GL11.GL_LEQUAL);
                GL20.glUseProgram(skyProg);
                GL30.glBindVertexArray(skyVao);

                MAT_BUF.clear();
                INV_VIEW_PROJ.get(MAT_BUF);
                GL20.glUniformMatrix4fv(uSkyInvVP, false, MAT_BUF);
                GL20.glUniform1f(uSkyTime, time);
                GL20.glUniform1f(uSkyStrength, AtmosphereModule.skyStrength);
                GL20.glUniform1f(uSkyNight, night);
                GL20.glUniform3f(uSkyAccent, ar, ag, ab);
                GL20.glUniform1f(uSkyAuroraOn, AtmosphereModule.auroraEnabled ? 1f : 0f);
                GL20.glUniform1f(uSkyStarsOn, AtmosphereModule.starsEnabled ? 1f : 0f);

                uploadStars();
                GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
            }

            // 2. Depth-tested 3D Floating Translucent Glass Cubes (properly occluded by trees/terrain/water!)
            if (AtmosphereModule.cubesEnabled) {
                float cubeAlphaScale = AtmosphereModule.cubeOpacity * night;
                if (cubeAlphaScale > 0.01f) {
                    GL11.glEnable(GL11.GL_BLEND);
                    GL11.glDepthFunc(GL11.GL_LESS);

                    Arrays.sort(SORTED_CUBES, Comparator.comparingDouble((GlassCube c) -> c.distSq).reversed());
                    MAT_BUF.clear();
                    VIEW_PROJ.get(MAT_BUF);

                    // Pass A: Frosted Fresnel translucent glass faces (back-to-front alpha blend)
                    GL20.glBlendEquationSeparate(GL14.GL_FUNC_ADD, GL14.GL_FUNC_ADD);
                    GL14.glBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                            GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
                    GL20.glUseProgram(faceProg);
                    GL30.glBindVertexArray(faceVao);
                    GL20.glUniformMatrix4fv(uFaceVP, false, MAT_BUF);
                    GL20.glUniform3f(uFaceAccent, ar, ag, ab);

                    for (GlassCube c : SORTED_CUBES) {
                        float distFade = computeCubeFade(c.distSq);
                        float a = c.alpha * cubeAlphaScale * distFade;
                        if (a < 0.01f) continue;

                        buildCubeModel(c, camPos, time);
                        MAT_BUF.clear();
                        MODEL_MAT.get(MAT_BUF);
                        GL20.glUniformMatrix4fv(uFaceModel, false, MAT_BUF);
                        GL20.glUniform1f(uFaceAlpha, a);
                        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 36);
                    }

                    // Pass B: Luminous camera-facing billboard edges (additive bloom halo + crisp core)
                    GL14.glBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE,
                            GL11.GL_ZERO, GL11.GL_ONE);
                    GL20.glUseProgram(edgeProg);
                    GL30.glBindVertexArray(edgeVao);
                    MAT_BUF.clear();
                    VIEW_PROJ.get(MAT_BUF);
                    GL20.glUniformMatrix4fv(uEdgeVP, false, MAT_BUF);
                    GL20.glUniform3f(uEdgeAccent, ar, ag, ab);

                    for (GlassCube c : SORTED_CUBES) {
                        float distFade = computeCubeFade(c.distSq);
                        float a = Math.min(1.0f, c.alpha * 1.45f) * cubeAlphaScale * distFade;
                        if (a < 0.01f) continue;

                        buildCubeModel(c, camPos, time);
                        MAT_BUF.clear();
                        MODEL_MAT.get(MAT_BUF);
                        GL20.glUniformMatrix4fv(uEdgeModel, false, MAT_BUF);
                        GL20.glUniform1f(uEdgeAlpha, a);
                        GL20.glUniform1f(uEdgeHalfW, Math.max(0.030f, c.size * 0.042f));
                        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 72);
                    }
                }
            }
        } catch (Throwable t) {
            glFailed = true;
            System.err.println("[JernClient] AtmosphereRenderer disabled after GL error: " + t.getMessage());
            t.printStackTrace();
        } finally {
            // Restore ALL GL state identically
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
            if (prevPolyOff) GL11.glEnable(GL11.GL_POLYGON_OFFSET_FILL); else GL11.glDisable(GL11.GL_POLYGON_OFFSET_FILL);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
        }
    }

    private static void buildCubeModel(GlassCube c, Vec3d camPos, float time) {
        double cy = c.y + Math.sin(time * 0.62 + c.bobPhase) * c.bobAmp;
        MODEL_MAT.identity()
                .translate((float) (c.x - camPos.x), (float) (cy - camPos.y), (float) (c.z - camPos.z))
                .rotateX(c.rx)
                .rotateY(c.ry)
                .rotateZ(c.rz)
                .scale(c.size);
    }

    private static float computeCubeFade(double distSq) {
        float dist = (float) Math.sqrt(distSq);
        float nearFade = Math.max(0f, Math.min(1f, (dist - 3.5f) / 4.0f));
        float farFade = 1f - Math.max(0f, Math.min(1f, (dist - 19f) / 14f));
        return nearFade * farFade;
    }

    private static void uploadStars() {
        STAR_HEAD_BUF.clear();
        STAR_DIR_BUF.clear();
        STAR_CURVE_BUF.clear();
        for (int i = 0; i < STAR_COUNT; i++) {
            SkyStar s = STARS[i];
            float t = Math.max(0f, Math.min(1f, s.life / s.maxLife));
            float fade = (float) Math.sin(t * Math.PI);
            float alpha = fade * fade * s.brightness;
            STAR_HEAD_BUF.put(s.head.x).put(s.head.y).put(s.head.z).put(alpha);
            STAR_DIR_BUF.put(s.vel.x).put(s.vel.y).put(s.vel.z).put(s.tailLen);
            STAR_CURVE_BUF.put(s.perp.x).put(s.perp.y).put(s.perp.z).put(s.curveAmt);
        }
        STAR_HEAD_BUF.flip();
        STAR_DIR_BUF.flip();
        STAR_CURVE_BUF.flip();
        GL20.glUniform4fv(uSkyStarHead, STAR_HEAD_BUF);
        GL20.glUniform4fv(uSkyStarDir, STAR_DIR_BUF);
        GL20.glUniform4fv(uSkyStarCurve, STAR_CURVE_BUF);
    }

    private static void initSim(double px, double py, double pz) {
        for (int i = 0; i < STAR_COUNT; i++) {
            STARS[i] = new SkyStar();
            respawnStar(STARS[i], true);
        }
        for (int i = 0; i < CUBE_COUNT; i++) {
            CUBES[i] = new GlassCube();
            respawnCube(CUBES[i], px, py, pz);
            SORTED_CUBES[i] = CUBES[i];
        }
    }

    private static void stepSim(float dt, double px, double py, double pz) {
        for (SkyStar s : STARS) {
            s.life += dt;
            if (s.life >= s.maxLife || s.head.y < 0.04f) {
                respawnStar(s, false);
                continue;
            }
            float step = s.speed * dt;
            s.head.fma(step, s.vel).normalize();
            // Keep vel tangent to unit sphere
            float d = s.vel.dot(s.head);
            s.vel.fma(-d, s.head).normalize();
            s.perp.set(s.head).cross(s.vel).normalize();
        }

        for (GlassCube c : CUBES) {
            double dx = c.x - px;
            double dz = c.z - pz;
            double dy = c.y - py;
            c.distSq = dx * dx + dy * dy + dz * dz;
            if (dx * dx + dz * dz > 33.0 * 33.0 || Math.abs(dy) > 22.0) {
                respawnCube(c, px, py, pz);
                dx = c.x - px;
                dz = c.z - pz;
                dy = c.y - py;
                c.distSq = dx * dx + dy * dy + dz * dz;
            }
            c.rx += c.sx * dt;
            c.ry += c.sy * dt;
            c.rz += c.sz * dt;
        }
    }

    private static void respawnStar(SkyStar s, boolean stagger) {
        double az = RNG.nextDouble() * Math.PI * 2.0;
        double el = 0.24 + RNG.nextDouble() * 0.56;
        float ce = (float) Math.cos(el);
        s.head.set((float) (ce * Math.cos(az)), (float) Math.sin(el), (float) (ce * Math.sin(az))).normalize();

        TMP_EAST.set(TMP_UP).cross(s.head).normalize();
        TMP_NORTH.set(s.head).cross(TMP_EAST).normalize();

        float dirSign = RNG.nextBoolean() ? 1f : -1f;
        float eAmt = dirSign * (0.68f + RNG.nextFloat() * 0.45f);
        float nAmt = -(0.35f + RNG.nextFloat() * 0.35f);
        s.vel.set(TMP_EAST).mul(eAmt).fma(nAmt, TMP_NORTH).normalize();
        s.perp.set(s.head).cross(s.vel).normalize();

        s.speed = 0.13f + RNG.nextFloat() * 0.16f;
        s.tailLen = 0.20f + RNG.nextFloat() * 0.20f;
        s.curveAmt = (RNG.nextBoolean() ? 1f : -1f) * (0.65f + RNG.nextFloat() * 1.15f);
        s.maxLife = 1.9f + RNG.nextFloat() * 2.6f;
        s.life = stagger ? RNG.nextFloat() * s.maxLife : 0f;
        s.brightness = 0.65f + RNG.nextFloat() * 0.35f;
    }

    private static void respawnCube(GlassCube c, double px, double py, double pz) {
        double ang = RNG.nextDouble() * Math.PI * 2.0;
        double dist = 9.0 + RNG.nextDouble() * 20.0;
        c.x = px + Math.cos(ang) * dist;
        c.y = py + 1.2 + RNG.nextDouble() * 12.0;
        c.z = pz + Math.sin(ang) * dist;
        c.size = 0.68f + RNG.nextFloat() * 1.25f;
        c.rx = RNG.nextFloat() * (float) (Math.PI * 2.0);
        c.ry = RNG.nextFloat() * (float) (Math.PI * 2.0);
        c.rz = RNG.nextFloat() * (float) (Math.PI * 2.0);
        c.sx = (RNG.nextFloat() - 0.5f) * 0.36f;
        c.sy = (RNG.nextFloat() - 0.5f) * 0.44f;
        c.sz = (RNG.nextFloat() - 0.5f) * 0.26f;
        c.bobPhase = RNG.nextFloat() * (float) (Math.PI * 2.0);
        c.bobAmp = 0.40f + RNG.nextFloat() * 0.75f;
        c.alpha = 0.52f + RNG.nextFloat() * 0.38f;
    }

    private static void initGL() {
        customFbo = GL30.glGenFramebuffers();

        // Sky dome program (attribute-less fullscreen triangle via gl_VertexID)
        skyProg = linkProgram(SKY_VERT, SKY_FRAG, null);
        skyVao = GL30.glGenVertexArrays();
        uSkyInvVP = GL20.glGetUniformLocation(skyProg, "uInvViewProj");
        uSkyTime = GL20.glGetUniformLocation(skyProg, "uTime");
        uSkyStrength = GL20.glGetUniformLocation(skyProg, "uStrength");
        uSkyNight = GL20.glGetUniformLocation(skyProg, "uNight");
        uSkyAccent = GL20.glGetUniformLocation(skyProg, "uAccent");
        uSkyAuroraOn = GL20.glGetUniformLocation(skyProg, "uAuroraOn");
        uSkyStarsOn = GL20.glGetUniformLocation(skyProg, "uStarsOn");
        uSkyStarHead = GL20.glGetUniformLocation(skyProg, "uStarHead[0]");
        uSkyStarDir = GL20.glGetUniformLocation(skyProg, "uStarDir[0]");
        uSkyStarCurve = GL20.glGetUniformLocation(skyProg, "uStarCurve[0]");

        // Cube translucent faces program + static VBO (36 verts * 8 floats)
        faceProg = linkProgram(CUBE_FACE_VERT, CUBE_FACE_FRAG, new String[]{"aPos", "aNormal", "aUv"});
        uFaceModel = GL20.glGetUniformLocation(faceProg, "uModel");
        uFaceVP = GL20.glGetUniformLocation(faceProg, "uViewProj");
        uFaceAccent = GL20.glGetUniformLocation(faceProg, "uAccent");
        uFaceAlpha = GL20.glGetUniformLocation(faceProg, "uAlpha");

        float[] faceVerts = buildCubeFaces();
        faceVao = GL30.glGenVertexArrays();
        faceVbo = GL15.glGenBuffers();
        GL30.glBindVertexArray(faceVao);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, faceVbo);
        FloatBuffer fb = BufferUtils.createFloatBuffer(faceVerts.length);
        fb.put(faceVerts).flip();
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, fb, GL15.GL_STATIC_DRAW);
        GL20.glEnableVertexAttribArray(0);
        GL20.glVertexAttribPointer(0, 3, GL11.GL_FLOAT, false, 8 * Float.BYTES, 0L);
        GL20.glEnableVertexAttribArray(1);
        GL20.glVertexAttribPointer(1, 3, GL11.GL_FLOAT, false, 8 * Float.BYTES, 3L * Float.BYTES);
        GL20.glEnableVertexAttribArray(2);
        GL20.glVertexAttribPointer(2, 2, GL11.GL_FLOAT, false, 8 * Float.BYTES, 6L * Float.BYTES);

        // Cube glowing billboard edges program + static VBO (72 verts * 8 floats)
        edgeProg = linkProgram(CUBE_EDGE_VERT, CUBE_EDGE_FRAG, new String[]{"aPosA", "aPosB", "aCorner"});
        uEdgeModel = GL20.glGetUniformLocation(edgeProg, "uModel");
        uEdgeVP = GL20.glGetUniformLocation(edgeProg, "uViewProj");
        uEdgeAccent = GL20.glGetUniformLocation(edgeProg, "uAccent");
        uEdgeAlpha = GL20.glGetUniformLocation(edgeProg, "uAlpha");
        uEdgeHalfW = GL20.glGetUniformLocation(edgeProg, "uHalfWidth");

        float[] edgeVerts = buildCubeEdges();
        edgeVao = GL30.glGenVertexArrays();
        edgeVbo = GL15.glGenBuffers();
        GL30.glBindVertexArray(edgeVao);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, edgeVbo);
        FloatBuffer eb = BufferUtils.createFloatBuffer(edgeVerts.length);
        eb.put(edgeVerts).flip();
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, eb, GL15.GL_STATIC_DRAW);
        GL20.glEnableVertexAttribArray(0);
        GL20.glVertexAttribPointer(0, 3, GL11.GL_FLOAT, false, 8 * Float.BYTES, 0L);
        GL20.glEnableVertexAttribArray(1);
        GL20.glVertexAttribPointer(1, 3, GL11.GL_FLOAT, false, 8 * Float.BYTES, 3L * Float.BYTES);
        GL20.glEnableVertexAttribArray(2);
        GL20.glVertexAttribPointer(2, 2, GL11.GL_FLOAT, false, 8 * Float.BYTES, 6L * Float.BYTES);
    }

    private static float[] buildCubeFaces() {
        float h = 0.5f;
        float[] out = new float[6 * 6 * 8];
        int[] p = {0};
        // +Z
        addQuad(out, p, -h, -h, h,   h, -h, h,   h, h, h,  -h, h, h,   0, 0, 1);
        // -Z
        addQuad(out, p,  h, -h, -h, -h, -h, -h, -h, h, -h,  h, h, -h,  0, 0, -1);
        // +X
        addQuad(out, p,  h, -h, h,   h, -h, -h,  h, h, -h,  h, h, h,   1, 0, 0);
        // -X
        addQuad(out, p, -h, -h, -h, -h, -h, h,  -h, h, h,  -h, h, -h, -1, 0, 0);
        // +Y
        addQuad(out, p, -h, h, h,    h, h, h,    h, h, -h, -h, h, -h,  0, 1, 0);
        // -Y
        addQuad(out, p, -h, -h, -h,  h, -h, -h,  h, -h, h, -h, -h, h,  0, -1, 0);
        return out;
    }

    private static void addQuad(float[] out, int[] idx,
                                float x0, float y0, float z0,
                                float x1, float y1, float z1,
                                float x2, float y2, float z2,
                                float x3, float y3, float z3,
                                float nx, float ny, float nz) {
        putFaceVert(out, idx, x0, y0, z0, nx, ny, nz, 0f, 0f);
        putFaceVert(out, idx, x1, y1, z1, nx, ny, nz, 1f, 0f);
        putFaceVert(out, idx, x2, y2, z2, nx, ny, nz, 1f, 1f);
        putFaceVert(out, idx, x0, y0, z0, nx, ny, nz, 0f, 0f);
        putFaceVert(out, idx, x2, y2, z2, nx, ny, nz, 1f, 1f);
        putFaceVert(out, idx, x3, y3, z3, nx, ny, nz, 0f, 1f);
    }

    private static void putFaceVert(float[] out, int[] idx, float x, float y, float z,
                                    float nx, float ny, float nz, float u, float v) {
        int i = idx[0];
        out[i] = x; out[i + 1] = y; out[i + 2] = z;
        out[i + 3] = nx; out[i + 4] = ny; out[i + 5] = nz;
        out[i + 6] = u; out[i + 7] = v;
        idx[0] = i + 8;
    }

    private static float[] buildCubeEdges() {
        float h = 0.5f;
        float[][] c = {
                {-h, -h, -h}, { h, -h, -h}, { h,  h, -h}, {-h,  h, -h},
                {-h, -h,  h}, { h, -h,  h}, { h,  h,  h}, {-h,  h,  h}
        };
        int[][] e = {
                {0, 1}, {1, 2}, {2, 3}, {3, 0},
                {4, 5}, {5, 6}, {6, 7}, {7, 4},
                {0, 4}, {1, 5}, {2, 6}, {3, 7}
        };
        float[] out = new float[12 * 6 * 8];
        int i = 0;
        for (int[] pair : e) {
            float[] a = c[pair[0]];
            float[] b = c[pair[1]];
            float[] cx = {0f, 1f, 1f, 0f, 1f, 0f};
            float[] cy = {-1f, -1f, 1f, -1f, 1f, 1f};
            for (int k = 0; k < 6; k++) {
                out[i] = a[0]; out[i + 1] = a[1]; out[i + 2] = a[2];
                out[i + 3] = b[0]; out[i + 4] = b[1]; out[i + 5] = b[2];
                out[i + 6] = cx[k]; out[i + 7] = cy[k];
                i += 8;
            }
        }
        return out;
    }

    private static int linkProgram(String vertSrc, String fragSrc, String[] attribs) {
        int vs = compileShader(GL20.GL_VERTEX_SHADER, vertSrc);
        int fs = compileShader(GL20.GL_FRAGMENT_SHADER, fragSrc);
        int prog = GL20.glCreateProgram();
        GL20.glAttachShader(prog, vs);
        GL20.glAttachShader(prog, fs);
        if (attribs != null) {
            for (int i = 0; i < attribs.length; i++) {
                GL20.glBindAttribLocation(prog, i, attribs[i]);
            }
        }
        GL20.glLinkProgram(prog);
        if (GL20.glGetProgrami(prog, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetProgramInfoLog(prog);
            throw new IllegalStateException("Shader link failed: " + log);
        }
        GL20.glDeleteShader(vs);
        GL20.glDeleteShader(fs);
        return prog;
    }

    private static int compileShader(int type, String src) {
        int id = GL20.glCreateShader(type);
        GL20.glShaderSource(id, src);
        GL20.glCompileShader(id);
        if (GL20.glGetShaderi(id, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetShaderInfoLog(id);
            throw new IllegalStateException("Shader compile failed: " + log);
        }
        return id;
    }
}
