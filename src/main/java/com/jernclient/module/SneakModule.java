package com.jernclient.module;

import com.jernclient.core.Category;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;

public final class SneakModule extends GatedModule {
    public SneakModule() { super("Sneak", "Holds sneak for you.", Category.MOVEMENT); }

    @Override protected void tickGated(MinecraftClient mc, ClientPlayerEntity p) { mc.options.sneakKey.setPressed(true); }

    @Override protected void onDisable() {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc != null && mc.options != null) mc.options.sneakKey.setPressed(false);
    }
}
