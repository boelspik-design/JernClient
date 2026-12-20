package com.jernclient.module;

import com.jernclient.core.Category;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;

/** Full brightness using a client-side night vision effect. */
public final class FullbrightModule extends GatedModule {
    public FullbrightModule() {
        super("Fullbright", "See clearly in the dark with a client-side night vision effect.", Category.RENDER);
    }

    @Override protected void tickGated(MinecraftClient mc, ClientPlayerEntity p) {
        if (!p.hasStatusEffect(StatusEffects.NIGHT_VISION)) {
            p.addStatusEffect(new StatusEffectInstance(StatusEffects.NIGHT_VISION, StatusEffectInstance.INFINITE, 0, false, false, false));
        }
    }

    @Override protected void onDisable() {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc != null && mc.player != null) mc.player.removeStatusEffect(StatusEffects.NIGHT_VISION);
    }
}
