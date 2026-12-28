package com.jernclient.mixin;

import com.jernclient.gui.Gfx;
import com.jernclient.module.AtmosphereModule;
import com.jernclient.render.HotbarGlowRenderer;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.hud.InGameHud;
import net.minecraft.client.option.AttackIndicator;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Arm;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(InGameHud.class)
public abstract class HotbarMixin {
    @Shadow @Final private MinecraftClient client;

    @Shadow private PlayerEntity getCameraPlayer() { return null; }

    @Shadow private void renderHotbarItem(DrawContext context, int x, int y,
                                          RenderTickCounter tickCounter,
                                          PlayerEntity player, ItemStack stack, int seed) {}

    @Inject(method = "renderHotbar", at = @At("HEAD"), cancellable = true)
    private void jernclient$renderGlassHotbar(DrawContext ctx, RenderTickCounter tickCounter, CallbackInfo ci) {
        if (!AtmosphereModule.glassHotbarEnabled) return;
        PlayerEntity player = this.getCameraPlayer();
        if (player == null) return;

        ci.cancel();

        int sw = this.client.getWindow().getScaledWidth();
        int sh = this.client.getWindow().getScaledHeight();

        int slotSize = 20;
        int gap = 4;
        int totalW = 9 * slotSize + 8 * gap;
        int startX = (sw - totalW) / 2;
        int slotY = sh - 24;

        float op = AtmosphereModule.hotbarOpacity;
        int glowRgb = AtmosphereModule.accentRgb & 0xFFFFFF;
        int selected = player.getInventory().getSelectedSlot();

        int slotTop = withAlpha(mixRgb(0x28213A, glowRgb, 0.14f), 0.44f * op);
        int slotBot = withAlpha(0x0D0A16, 0.56f * op);
        int slotRimTop = withAlpha(mixRgb(0xFFFFFF, glowRgb, 0.18f), 0.42f * op);
        int slotRimBot = withAlpha(0xCFC4E6, 0.14f * op);

        int selTop = withAlpha(mixRgb(0x4D3D70, glowRgb, 0.36f), 0.68f * op);
        int selBot = withAlpha(mixRgb(0x1E1630, glowRgb, 0.18f), 0.72f * op);
        int selRimTop = withAlpha(mixRgb(glowRgb, 0xFFFFFF, 0.68f), 0.98f * op);
        int selRimBot = withAlpha(mixRgb(glowRgb, 0xFFFFFF, 0.20f), 0.64f * op);

        // Pass 1: unselected floating glass tiles
        for (int i = 0; i < 9; i++) {
            if (i == selected) continue;
            int sx = startX + i * (slotSize + gap);
            Gfx.roundGradient(ctx, sx, slotY, slotSize, slotSize, 5, slotTop, slotBot);
            Gfx.roundBorderGradient(ctx, sx, slotY, slotSize, slotSize, 5, slotRimTop, slotRimBot);
        }

        // Offhand floating glass tile
        ItemStack offhand = player.getOffHandStack();
        Arm offArm = player.getMainArm().getOpposite();
        int offX = (offArm == Arm.LEFT)
                ? (startX - gap - 4 - slotSize)
                : (startX + totalW + gap + 4);
        if (!offhand.isEmpty()) {
            Gfx.roundGradient(ctx, offX, slotY, slotSize, slotSize, 5, slotTop, slotBot);
            Gfx.roundBorderGradient(ctx, offX, slotY, slotSize, slotSize, 5, slotRimTop, slotRimBot);
        }

        // Pass 2: active slot last so its soft bloom feathers cleanly over adjacent edges
        if (selected >= 0 && selected < 9) {
            int sx = startX + selected * (slotSize + gap);
            Gfx.softRoundGlow(ctx, sx, slotY, slotSize, slotSize, 5, 5, glowRgb, 0.42f * op);
            Gfx.roundGradient(ctx, sx, slotY, slotSize, slotSize, 5, selTop, selBot);
            Gfx.roundBorderGradient(ctx, sx, slotY, slotSize, slotSize, 5, selRimTop, selRimBot);
        }

        // Pass 3: vanilla item icons, counts, cooldowns, and durability bars
        int seed = 1;
        for (int i = 0; i < 9; i++) {
            int sx = startX + i * (slotSize + gap);
            ItemStack stack = player.getInventory().getStack(i);
            this.renderHotbarItem(ctx, sx + 2, slotY + 2, tickCounter, player, stack, seed++);
        }
        if (!offhand.isEmpty()) {
            this.renderHotbarItem(ctx, offX + 2, slotY + 2, tickCounter, player, offhand, seed);
        }

        // Minimal glowing attack cooldown pill
        if (this.client.options.getAttackIndicator().getValue() == AttackIndicator.HOTBAR) {
            float progress = player.getAttackCooldownProgress(0.5f);
            if (progress < 1.0f) {
                int indW = 16;
                int indH = 3;
                int ix = (offArm == Arm.LEFT)
                        ? (startX + totalW + 7)
                        : (startX - 7 - indW);
                int iy = slotY + (slotSize - indH) / 2;
                Gfx.roundRect(ctx, ix, iy, indW, indH, 1, withAlpha(0x0E0A18, 0.58f));
                int fillW = Math.max(2, Math.round(indW * progress));
                Gfx.roundRect(ctx, ix, iy, fillW, indH, 1, selRimTop);
            }
        }
    }

    @Inject(method = "renderHotbar", at = @At("TAIL"))
    private void jernclient$renderExtraHotbarGlow(DrawContext ctx, RenderTickCounter tickCounter, CallbackInfo ci) {
        HotbarGlowRenderer.render(ctx, 1.0f);
    }

    private static int withAlpha(int rgb, float alpha) {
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
