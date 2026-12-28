package com.jernclient.render;

import com.jernclient.module.AuraModule;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.entity.player.PlayerEntity;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;

/**
 * Renders a rounded frosted pill hotbar with extra additive glow around
 * the selected slot and subtle edge luminescence.
 */
public final class HotbarGlowRenderer {
    private static float smoothSlotX = -1f;
    private static long lastNs = 0L;

    private HotbarGlowRenderer() {}

    public static void render(DrawContext context, float tickDelta) {
        if (!AuraModule.active || !AuraModule.hotbarGlowEnabled || context == null) return;
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc == null || mc.player == null || mc.options.hudHidden) return;

        PlayerEntity player = mc.player;
        int sw = context.getScaledWindowWidth();
        int sh = context.getScaledWindowHeight();

        // Standard 9-slot hotbar geometry (20px slots + 2px spacing = 182px wide, 22px tall)
        int slotCount = 9;
        int slotSpan = 20;
        int hotbarW = 182;
        int hotbarH = 22;
        int hbX = sw / 2 - hotbarW / 2;
        int hbY = sh - hotbarH - 1;

        int selectedSlot = player.getInventory().getSelectedSlot();
        float targetSlotX = hbX + 1 + selectedSlot * slotSpan;

        long now = System.nanoTime();
        float dt = lastNs == 0L ? 0.016f : (float) Math.min(0.08, Math.max(0.001, (now - lastNs) / 1e9));
        lastNs = now;

        if (smoothSlotX < 0f) {
            smoothSlotX = targetSlotX;
        } else {
            float blend = 1f - (float) Math.exp(-22f * dt);
            smoothSlotX += (targetSlotX - smoothSlotX) * blend;
        }

        int rgb = AuraModule.accentRgb;
        int r = (rgb >>> 16) & 0xFF;
        int g = (rgb >>> 8) & 0xFF;
        int b = rgb & 0xFF;
        float glowScale = AuraModule.hotbarBloom * AuraModule.intensity;

        // 1. Dark frosted pill container behind the hotbar
        int padX = 5;
        int padY = 4;
        int pillX0 = hbX - padX;
        int pillY0 = hbY - padY;
        int pillX1 = hbX + hotbarW + padX;
        int pillY1 = hbY + hotbarH + padY;

        fillRoundedRect(context, pillX0, pillY0, pillX1, pillY1, 7, 0x991C1A24);
        drawRoundedBorder(context, pillX0, pillY0, pillX1, pillY1, 7, 1, 0x55FFFFFF);

        // 2. Rounded individual slot cells
        for (int i = 0; i < slotCount; i++) {
            int sx0 = hbX + 1 + i * slotSpan;
            int sy0 = hbY + 1;
            int sx1 = sx0 + 20;
            int sy1 = sy0 + 20;
            fillRoundedRect(context, sx0, sy0, sx1, sy1, 4, 0x552A2636);
            drawRoundedBorder(context, sx0, sy0, sx1, sy1, 4, 1, 0x2EFFFFFF);
        }

        // 3. Extra additive glow bloom around selected slot & pill
        boolean prevBlend = GL11.glIsEnabled(GL11.GL_BLEND);
        int prevSrcRgb = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB);
        int prevDstRgb = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
        int prevSrcAlpha = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA);
        int prevDstAlpha = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);

        try {
            GL11.glEnable(GL11.GL_BLEND);
            GL14.glBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ZERO, GL11.GL_ONE);

            // Outer ambient glow around the pill
            int outerPillAlpha = clampAlpha((int) (34 * glowScale));
            drawRoundedBorder(context, pillX0 - 2, pillY0 - 2, pillX1 + 2, pillY1 + 2, 8, 2, argb(outerPillAlpha, r, g, b));

            // Multi-layer bloom around the sliding selected slot
            int sfx0 = Math.round(smoothSlotX);
            int sfy0 = hbY + 1;
            int sfx1 = sfx0 + 20;
            int sfy1 = sfy0 + 20;

            int wideBloomAlpha = clampAlpha((int) (65 * glowScale));
            int midBloomAlpha = clampAlpha((int) (115 * glowScale));
            int innerGlowAlpha = clampAlpha((int) (175 * glowScale));
            int coreBorderAlpha = clampAlpha((int) (245 * Math.min(1.4f, glowScale)));

            fillRoundedRect(context, sfx0 - 5, sfy0 - 5, sfx1 + 5, sfy1 + 5, 8, argb(wideBloomAlpha, r, g, b));
            fillRoundedRect(context, sfx0 - 3, sfy0 - 3, sfx1 + 3, sfy1 + 3, 6, argb(midBloomAlpha, r, g, b));
            fillRoundedRect(context, sfx0 - 1, sfy0 - 1, sfx1 + 1, sfy1 + 1, 5, argb(innerGlowAlpha, r, g, b));

            // Crisp glowing border + bright lavender-white inner highlight
            drawRoundedBorder(context, sfx0 - 1, sfy0 - 1, sfx1 + 1, sfy1 + 1, 5, 2, argb(coreBorderAlpha, r, g, b));
            int mixR = Math.min(255, r + 95);
            int mixG = Math.min(255, g + 95);
            int mixB = Math.min(255, b + 95);
            drawRoundedBorder(context, sfx0, sfy0, sfx1, sfy1, 4, 1, argb(coreBorderAlpha, mixR, mixG, mixB));
        } finally {
            GL14.glBlendFuncSeparate(prevSrcRgb, prevDstRgb, prevSrcAlpha, prevDstAlpha);
            if (!prevBlend) GL11.glDisable(GL11.GL_BLEND);
        }
    }

    private static void fillRoundedRect(DrawContext ctx, int x0, int y0, int x1, int y1, int rad, int argb) {
        if (x1 <= x0 || y1 <= y0) return;
        int r = Math.min(rad, Math.min((x1 - x0) / 2, (y1 - y0) / 2));
        if (r <= 0) {
            ctx.fill(x0, y0, x1, y1, argb);
            return;
        }
        // Center + left/right bands
        ctx.fill(x0 + r, y0, x1 - r, y1, argb);
        ctx.fill(x0, y0 + r, x0 + r, y1 - r, argb);
        ctx.fill(x1 - r, y0 + r, x1, y1 - r, argb);

        // Stepped rounded corners
        for (int dy = 0; dy < r; dy++) {
            double ny = (r - dy - 0.5) / r;
            int dx = (int) Math.ceil(r * Math.sqrt(Math.max(0.0, 1.0 - ny * ny)));
            int topY = y0 + dy;
            int botY = y1 - 1 - dy;
            ctx.fill(x0 + r - dx, topY, x0 + r, topY + 1, argb);
            ctx.fill(x1 - r, topY, x1 - r + dx, topY + 1, argb);
            if (botY > topY) {
                ctx.fill(x0 + r - dx, botY, x0 + r, botY + 1, argb);
                ctx.fill(x1 - r, botY, x1 - r + dx, botY + 1, argb);
            }
        }
    }

    private static void drawRoundedBorder(DrawContext ctx, int x0, int y0, int x1, int y1, int rad, int thickness, int argb) {
        for (int t = 0; t < thickness; t++) {
            int ix0 = x0 + t, iy0 = y0 + t, ix1 = x1 - t, iy1 = y1 - t;
            if (ix1 <= ix0 || iy1 <= iy0) break;
            int r = Math.max(1, Math.min(rad - t, Math.min((ix1 - ix0) / 2, (iy1 - iy0) / 2)));

            // Straight top/bottom/left/right edge segments between corners
            ctx.fill(ix0 + r, iy0, ix1 - r, iy0 + 1, argb);
            ctx.fill(ix0 + r, iy1 - 1, ix1 - r, iy1, argb);
            ctx.fill(ix0, iy0 + r, ix0 + 1, iy1 - r, argb);
            ctx.fill(ix1 - 1, iy0 + r, ix1, iy1 - r, argb);

            // Corner perimeter steps
            int prevDx = r;
            for (int dy = 0; dy < r; dy++) {
                double ny = (r - dy - 0.5) / r;
                int dx = (int) Math.ceil(r * Math.sqrt(Math.max(0.0, 1.0 - ny * ny)));
                int topY = iy0 + dy;
                int botY = iy1 - 1 - dy;
                int span = Math.max(1, prevDx - dx + 1);

                ctx.fill(ix0 + r - dx - span + 1, topY, ix0 + r - dx + 1, topY + 1, argb);
                ctx.fill(ix1 - r + dx - 1, topY, ix1 - r + dx + span - 1, topY + 1, argb);
                if (botY > topY) {
                    ctx.fill(ix0 + r - dx - span + 1, botY, ix0 + r - dx + 1, botY + 1, argb);
                    ctx.fill(ix1 - r + dx - 1, botY, ix1 - r + dx + span - 1, botY + 1, argb);
                }
                prevDx = dx;
            }
        }
    }

    private static int clampAlpha(int v) {
        return Math.max(0, Math.min(255, v));
    }

    private static int argb(int a, int r, int g, int b) {
        return ((a & 0xFF) << 24) | ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF);
    }
}
