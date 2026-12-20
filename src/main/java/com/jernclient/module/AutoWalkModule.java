package com.jernclient.module;

import com.jernclient.core.Category;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;

public final class AutoWalkModule extends GatedModule {
    public AutoWalkModule() { super("Auto Walk", "Keeps walking forward until you turn it off.", Category.MOVEMENT); }

    @Override protected void tickGated(MinecraftClient mc, ClientPlayerEntity p) { mc.options.forwardKey.setPressed(true); }

    @Override protected void onDisable() {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc != null && mc.options != null) mc.options.forwardKey.setPressed(false);
    }
}
