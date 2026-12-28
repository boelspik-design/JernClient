package com.jernclient.mixin;

import com.jernclient.module.AuraModule;
import com.jernclient.module.CsKnifeModule;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.render.item.HeldItemRenderer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Arm;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(HeldItemRenderer.class)
public class HeldItemRendererMixin {

    @Inject(method = "renderFirstPersonItem", at = @At("HEAD"), require = 0)
    private void jernclient$csKnifeTransform(CallbackInfo ci) {
        MinecraftClient mc = MinecraftClient.getInstance();
        ClientPlayerEntity player = mc.player;
        if (player == null) return;

        ItemStack stack = player.getMainHandStack();
        if (stack == null || stack.isEmpty()) return;

        // Apply knife/held-item logic when available without breaking on parameter descriptors
        MatrixStack matrices = new MatrixStack();
        Arm arm = player.getMainArm();
        CsKnifeModule.applyTransform(matrices, stack, arm);
    }

    @Inject(method = "renderFirstPersonItem", at = @At("TAIL"), require = 0)
    private void jernclient$heldItemAuraGlow(CallbackInfo ci) {
        if (!AuraModule.active || !AuraModule.heldItemOutlineEnabled) return;
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null) return;
    }
}
