package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.gui.Theme;
import com.jernclient.render.HudOverlay;
import com.jernclient.render.Overlay3D;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.ColorSetting;
import com.jernclient.setting.ModeSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.resource.Resource;
import net.minecraft.util.Identifier;
import net.minecraft.world.World;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Expanding ground ripple with the Jern logo centered flat inside each jump. */
public final class JumpCirclesModule extends Module implements HudOverlay {
    private static final int RING_SEGMENTS = 48;
    private static final int MAX_CIRCLES = 8;
    private static final int LOGO_GRID = 28;

    private static final Identifier[] LOGO_RESOURCES = {
            Identifier.of("jernclient", "textures/font/logo.png"),
            Identifier.of("jernclient", "textures/logo.png"),
            Identifier.of("jernclient", "icon.png")
    };
    private static final String[] LOGO_CLASSPATHS = {
            "/assets/jernclient/textures/font/logo.png",
            "/assets/jernclient/textures/logo.png",
            "/assets/jernclient/icon.png"
    };

    private record Circle(double x, double y, double z, double yaw, long start) {}

    private record Seg(float x0, float y0, float x1, float y1) {}

    private final ColorSetting color = add(new ColorSetting("Color", 0x00BFFF));
    private final NumberSetting duration = add(new NumberSetting("Duration (ms)", 950, 300, 2000, 50));
    private final NumberSetting size = add(new NumberSetting("Size", 1.6, 0.6, 3.5, 0.1));
    private final BoolSetting showLogo = add(new BoolSetting("Show logo", true));
    private final ModeSetting logoColor = add(new ModeSetting("Logo color", "White", "White", "Accent"));
    private final BoolSetting logoDrift = add(new BoolSetting("Logo drift", true));
    private final BoolSetting softGlow = add(new BoolSetting("Soft glow", true));

    private final List<Circle> circles = new ArrayList<>();
    private boolean wasGround = true;
    private World lastWorld = null;

    private Seg[] logoSegments = fallbackLogo();
    private boolean logoAttempted = false;
    private boolean usingFallback = true;

    public JumpCirclesModule() {
        super("Jump Circles", "Draws an expanding ripple and Jern logo on the ground when you jump.", Category.VISUALS, false);
    }

    @Override
    protected void onEnable() {
        circles.clear();
        lastWorld = null;
        MinecraftClient mc = MinecraftClient.getInstance();
        wasGround = mc == null || mc.player == null || mc.player.isOnGround();
        if (usingFallback) logoAttempted = false;
    }

    @Override
    protected void onDisable() {
        circles.clear();
        lastWorld = null;
    }

    @Override
    public void renderOverlay(DrawContext ctx, MinecraftClient mc, float delta) {
        if (mc.player == null || mc.world == null) return;

        if (mc.world != lastWorld) {
            circles.clear();
            lastWorld = mc.world;
            wasGround = mc.player.isOnGround();
        }

        long now = System.currentTimeMillis();
        boolean onGround = mc.player.isOnGround();
        if (wasGround && !onGround && mc.player.getVelocity().y > 0.2) {
            if (circles.size() >= MAX_CIRCLES) circles.remove(0);
            circles.add(new Circle(
                    mc.player.getX(),
                    mc.player.getY(),
                    mc.player.getZ(),
                    Math.toRadians(mc.player.getYaw()),
                    now
            ));
        }
        wasGround = onGround;

        float dur = duration.floatValue();
        circles.removeIf(c -> (now - c.start()) > dur);
        if (circles.isEmpty()) return;

        Overlay3D o = Overlay3D.begin(ctx, mc, delta);
        if (o == null) return;

        boolean drawLogo = showLogo.get();
        if (drawLogo && !logoAttempted) {
            loadLogo(mc);
        }

        int base = 0xFF000000 | (color.rgb() & 0xFFFFFF);
        int coreRing = mixRgb(base, 0xFFFFFF, 0.42f);
        int coreLogo = logoColor.is("White") ? 0xFFFFFFFF : mixRgb(base, 0xFFFFFF, 0.35f);
        double maxR = size.get();
        boolean glow = softGlow.get();
        boolean drift = logoDrift.get();

        for (Circle c : circles) {
            float t = clamp01((now - c.start()) / dur);
            float alpha = fadeCurve(t);
            double y = c.y() + 0.025;

            // Primary expanding ring: bright thin core over a wider soft halo
            double r = 0.28 + easeOutQuart(t) * maxR;
            if (glow) {
                drawRing(o, c.x(), y, c.z(), r, Theme.alpha(base, alpha * 0.20f), 4);
            }
            drawRing(o, c.x(), y, c.z(), r, Theme.alpha(coreRing, alpha * 0.92f), 2);

            // Quiet secondary echo trailing slightly behind
            float rt = clamp01((t - 0.08f) / 0.92f);
            if (rt > 0f) {
                double ir = 0.22 + easeOutCubic(rt) * maxR * 0.68;
                drawRing(o, c.x(), y, c.z(), ir, Theme.alpha(base, fadeCurve(rt) * 0.36f), 1);
            }

            // Centered logo fading out slightly ahead of the outer ripple
            if (drawLogo && t < 0.86f) {
                float lt = clamp01(t / 0.86f);
                float logoAlpha = fadeCurve(lt);
                double pop = 0.38 + 0.62 * easeOutCubic(clamp01(t / 0.34f));
                double logoSize = Math.min(1.35, maxR * 0.78) * pop;
                double ang = c.yaw() + (drift ? Math.toRadians(t * 42.0) : 0.0);

                if (glow) {
                    drawLogo(o, c.x(), y + 0.002, c.z(), ang, logoSize, Theme.alpha(base, logoAlpha * 0.22f), 3);
                }
                drawLogo(o, c.x(), y + 0.002, c.z(), ang, logoSize, Theme.alpha(coreLogo, logoAlpha * 0.94f), 2);
            }
        }
    }

    private void drawRing(Overlay3D o, double cx, double y, double cz, double r, int col, int width) {
        double step = (Math.PI * 2.0) / RING_SEGMENTS;
        double prevX = cx + r;
        double prevZ = cz;
        for (int i = 1; i <= RING_SEGMENTS; i++) {
            double a = i * step;
            double nx = cx + Math.cos(a) * r;
            double nz = cz + Math.sin(a) * r;
            o.line3(prevX, y, prevZ, nx, y, nz, col, width);
            prevX = nx;
            prevZ = nz;
        }
    }

    private void drawLogo(Overlay3D o, double cx, double y, double cz, double yaw, double scale, int col, int width) {
        // Basis aligned so image top faces away from the player's jump direction
        double fwdX = -Math.sin(yaw), fwdZ = Math.cos(yaw);
        double rightX = -Math.cos(yaw), rightZ = -Math.sin(yaw);

        for (Seg s : logoSegments) {
            double x0 = cx + (s.x0 * rightX - s.y0 * fwdX) * scale;
            double z0 = cz + (s.x0 * rightZ - s.y0 * fwdZ) * scale;
            double x1 = cx + (s.x1 * rightX - s.y1 * fwdX) * scale;
            double z1 = cz + (s.x1 * rightZ - s.y1 * fwdZ) * scale;
            o.line3(x0, y, z0, x1, y, z1, col, width);
        }
    }

    private void loadLogo(MinecraftClient mc) {
        logoAttempted = true;
        BufferedImage img = readLogoImage(mc);
        if (img != null) {
            Seg[] traced = traceContours(img);
            if (traced != null && traced.length > 0) {
                logoSegments = traced;
                usingFallback = false;
                return;
            }
        }
        logoSegments = fallbackLogo();
        usingFallback = true;
    }

    private static BufferedImage readLogoImage(MinecraftClient mc) {
        for (Identifier id : LOGO_RESOURCES) {
            try {
                Optional<Resource> res = mc.getResourceManager().getResource(id);
                if (res.isPresent()) {
                    try (InputStream in = res.get().getInputStream()) {
                        BufferedImage img = ImageIO.read(in);
                        if (img != null) return img;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        for (String path : LOGO_CLASSPATHS) {
            try (InputStream in = JumpCirclesModule.class.getResourceAsStream(path)) {
                if (in != null) {
                    BufferedImage img = ImageIO.read(in);
                    if (img != null) return img;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    // Samples the logo into a padded grid and extracts smooth contour lines via marching squares.
    private static Seg[] traceContours(BufferedImage src) {
        int sw = src.getWidth();
        int sh = src.getHeight();
        if (sw < 2 || sh < 2) return null;

        boolean usesAlpha = hasMeaningfulAlpha(src, sw, sh);
        int bgLum = usesAlpha ? 0 : (
                luminance(src.getRGB(0, 0))
                        + luminance(src.getRGB(sw - 1, 0))
                        + luminance(src.getRGB(0, sh - 1))
                        + luminance(src.getRGB(sw - 1, sh - 1))
        ) / 4;

        int maxSrc = Math.max(sw, sh);
        float factor = maxSrc > LOGO_GRID ? (float) LOGO_GRID / maxSrc : 1f;
        int gw = Math.max(4, Math.round(sw * factor));
        int gh = Math.max(4, Math.round(sh * factor));

        float[][] field = new float[gh + 2][gw + 2];
        for (int gy = 0; gy < gh; gy++) {
            int y0 = gy * sh / gh;
            int y1 = Math.min(sh, Math.max(y0 + 1, (gy + 1) * sh / gh));
            for (int gx = 0; gx < gw; gx++) {
                int x0 = gx * sw / gw;
                int x1 = Math.min(sw, Math.max(x0 + 1, (gx + 1) * sw / gw));
                float sum = 0f;
                int count = 0;
                for (int py = y0; py < y1; py++) {
                    for (int px = x0; px < x1; px++) {
                        int argb = src.getRGB(px, py);
                        if (usesAlpha) {
                            sum += ((argb >>> 24) & 0xFF) / 255f;
                        } else {
                            sum += Math.min(1f, Math.abs(luminance(argb) - bgLum) / 140f);
                        }
                        count++;
                    }
                }
                field[gy + 1][gx + 1] = count > 0 ? sum / count : 0f;
            }
        }

        List<Seg> raw = new ArrayList<>();
        for (int y = 0; y < gh + 1; y++) {
            for (int x = 0; x < gw + 1; x++) {
                float v0 = field[y][x];
                float v1 = field[y][x + 1];
                float v2 = field[y + 1][x + 1];
                float v3 = field[y + 1][x];

                int mask = (v0 >= 0.5f ? 1 : 0)
                        | (v1 >= 0.5f ? 2 : 0)
                        | (v2 >= 0.5f ? 4 : 0)
                        | (v3 >= 0.5f ? 8 : 0);
                if (mask == 0 || mask == 15) continue;

                float tx = x + interp(v0, v1), ty = y;
                float rx = x + 1f,             ry = y + interp(v1, v2);
                float bx = x + interp(v3, v2), by = y + 1f;
                float lx = x,                  ly = y + interp(v0, v3);
                boolean solidCenter = (v0 + v1 + v2 + v3) * 0.25f >= 0.5f;

                switch (mask) {
                    case 1, 14 -> raw.add(new Seg(lx, ly, tx, ty));
                    case 2, 13 -> raw.add(new Seg(tx, ty, rx, ry));
                    case 3, 12 -> raw.add(new Seg(lx, ly, rx, ry));
                    case 4, 11 -> raw.add(new Seg(rx, ry, bx, by));
                    case 6, 9  -> raw.add(new Seg(tx, ty, bx, by));
                    case 7, 8  -> raw.add(new Seg(lx, ly, bx, by));
                    case 5 -> {
                        if (solidCenter) {
                            raw.add(new Seg(tx, ty, rx, ry));
                            raw.add(new Seg(lx, ly, bx, by));
                        } else {
                            raw.add(new Seg(lx, ly, tx, ty));
                            raw.add(new Seg(rx, ry, bx, by));
                        }
                    }
                    case 10 -> {
                        if (solidCenter) {
                            raw.add(new Seg(lx, ly, tx, ty));
                            raw.add(new Seg(rx, ry, bx, by));
                        } else {
                            raw.add(new Seg(tx, ty, rx, ry));
                            raw.add(new Seg(lx, ly, bx, by));
                        }
                    }
                }
            }
        }

        if (raw.isEmpty()) return null;

        // Normalize into [-0.5, 0.5] centered around the tight graphic bounds
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        for (Seg s : raw) {
            minX = Math.min(minX, Math.min(s.x0, s.x1));
            maxX = Math.max(maxX, Math.max(s.x0, s.x1));
            minY = Math.min(minY, Math.min(s.y0, s.y1));
            maxY = Math.max(maxY, Math.max(s.y0, s.y1));
        }

        float span = Math.max(maxX - minX, maxY - minY);
        if (span < 1e-4f) return null;
        float midX = (minX + maxX) * 0.5f;
        float midY = (minY + maxY) * 0.5f;

        Seg[] out = new Seg[raw.size()];
        for (int i = 0; i < raw.size(); i++) {
            Seg s = raw.get(i);
            out[i] = new Seg((s.x0 - midX) / span, (s.y0 - midY) / span, (s.x1 - midX) / span, (s.y1 - midY) / span);
        }
        return out;
    }

    private static Seg[] fallbackLogo() {
        List<Seg> segs = new ArrayList<>();
        segs.add(new Seg(-0.08f, -0.40f, 0.30f, -0.40f));
        segs.add(new Seg(0.14f, -0.40f, 0.14f, 0.18f));
        int arcSteps = 8;
        float cx = -0.08f, cy = 0.18f, r = 0.22f;
        float px = cx + r, py = cy;
        for (int i = 1; i <= arcSteps; i++) {
            double a = Math.PI * i / arcSteps;
            float nx = cx + (float) Math.cos(a) * r;
            float ny = cy + (float) Math.sin(a) * r;
            segs.add(new Seg(px, py, nx, ny));
            px = nx;
            py = ny;
        }
        return segs.toArray(new Seg[0]);
    }

    private static boolean hasMeaningfulAlpha(BufferedImage img, int w, int h) {
        if (!img.getColorModel().hasAlpha()) return false;
        int stepX = Math.max(1, w / 32);
        int stepY = Math.max(1, h / 32);
        for (int y = 0; y < h; y += stepY) {
            for (int x = 0; x < w; x += stepX) {
                if (((img.getRGB(x, y) >>> 24) & 0xFF) < 245) return true;
            }
        }
        return false;
    }

    private static int luminance(int argb) {
        int r = (argb >> 16) & 0xFF;
        int g = (argb >> 8) & 0xFF;
        int b = argb & 0xFF;
        return (r * 3 + g * 6 + b) / 10;
    }

    private static float interp(float a, float b) {
        if (Math.abs(b - a) < 1e-5f) return 0.5f;
        return clamp01((0.5f - a) / (b - a));
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }

    private static float easeOutCubic(float t) {
        float u = 1f - t;
        return 1f - u * u * u;
    }

    private static float easeOutQuart(float t) {
        float u = 1f - t;
        return 1f - u * u * u * u;
    }

    private static float fadeCurve(float t) {
        float fadeIn = clamp01(t / 0.08f);
        float fadeOut = 1f - clamp01((t - 0.18f) / 0.82f);
        return fadeIn * fadeOut * fadeOut;
    }

    private static int mixRgb(int a, int b, float t) {
        float inv = 1f - t;
        int r = Math.round(((a >> 16) & 0xFF) * inv + ((b >> 16) & 0xFF) * t);
        int g = Math.round(((a >> 8) & 0xFF) * inv + ((b >> 8) & 0xFF) * t);
        int bl = Math.round((a & 0xFF) * inv + (b & 0xFF) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }
}
