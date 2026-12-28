package com.jernclient.mixin;

import com.jernclient.gui.Gfx;
import com.jernclient.module.AtmosphereModule;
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
        int gap = 3;
        int pad = 3;
        int totalW = 9 * slotSize + 8 * gap;
        int startX = (sw - totalW) / 2;
        int slotY = sh - 24;

        float op = AtmosphereModule.hotbarOpacity;
        int glowRgb = AtmosphereModule.accentRgb & 0xFFFFFF;
        int selected = player.getInventory().getSelectedSlot();

        // Subtle outer frosted glass bar backing
        int barBg = withAlpha(0x0D0A14, 0.28f * op);
        int barRim = withAlpha(0xE8E4F2, 0.16f * op);
        Gfx.roundRect(ctx, startX - pad, slotY - pad, totalW + pad * 2, slotSize + pad * 2, 7, barBg);
        Gfx.roundBorder(ctx, startX - pad, slotY - pad, totalW + pad * 2, slotSize + pad * 2, 7, barRim);

        // 9 individual rounded slots
        int slotBg = withAlpha(0x16141F, 0.48f * op);
        int slotRim = withAlpha(0xD8D4E6, 0.34f * op);
        int selGlow = withAlpha(glowRgb, 0.24f * op);
        int selBg = withAlpha(mixRgb(0x3A344B, glowRgb, 0.22f), 0.62f * op);
        int selRim = withAlpha(mixRgb(glowRgb, 0xFFFFFF, 0.45f), 0.92f * op);

        for (int i = 0; i < 9; i++) {
            int sx = startX + i * (slotSize + gap);
            if (i == selected) {
                Gfx.roundRect(ctx, sx - 1, slotY - 1, slotSize + 2, slotSize + 2, 6, selGlow);
                Gfx.roundRect(ctx, sx, slotY, slotSize, slotSize, 5, selBg);
                Gfx.roundBorder(ctx, sx, slotY, slotSize, slotSize, 5, selRim);
            } else {
                Gfx.roundRect(ctx, sx, slotY, slotSize, slotSize, 5, slotBg);
                Gfx.roundBorder(ctx, sx, slotY, slotSize, slotSize, 5, slotRim);
            }
        }

        // Offhand slot on the player's opposite side
        ItemStack offhand = player.getOffHandStack();
        Arm offArm = player.getMainArm().getOpposite();
        int offX = (offArm == Arm.LEFT)
                ? (startX - pad - gap - 3 - slotSize)
                : (startX + totalW + pad + gap + 3);
        if (!offhand.isEmpty()) {
            Gfx.roundRect(ctx, offX, slotY, slotSize, slotSize, 5, slotBg);
            Gfx.roundBorder(ctx, offX, slotY, slotSize, slotSize, 5, slotRim);
        }

        // Vanilla item rendering (counts, durability bars, cooldown overlays)
        int seed = 1;
        for (int i = 0; i < 9; i++) {
            int sx = startX + i * (slotSize + gap);
            ItemStack stack = player.getInventory().getStack(i);
            this.renderHotbarItem(ctx, sx + 2, slotY + 2, tickCounter, player, stack, seed++);
        }
        if (!offhand.isEmpty()) {
            this.renderHotbarItem(ctx, offX + 2, slotY + 2, tickCounter, player, offhand, seed);
        }

        // Minimal rounded hotbar attack cooldown bar
        if (this.client.options.getAttackIndicator().getValue() == AttackIndicator.HOTBAR) {
            float progress = player.getAttackCooldownProgress(0.5f);
            if (progress < 1.0f) {
                int indW = 16;
                int indH = 3;
                int ix = (offArm == Arm.LEFT)
                        ? (startX + totalW + pad + 6)
                        : (startX - pad - 6 - indW);
                int iy = slotY + (slotSize - indH) / 2;
                Gfx.roundRect(ctx, ix, iy, indW, indH, 1, withAlpha(0x16141F, 0.55f));
                int fillW = Math.max(2, Math.round(indW * progress));
                Gfx.roundRect(ctx, ix, iy, fillW, indH, 1, selRim);
            }
        }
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
