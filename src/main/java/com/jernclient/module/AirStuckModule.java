package com.jernclient.module;

import com.jernclient.core.Category;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.util.math.Vec3d;

public final class AirStuckModule extends GatedModule {
    public AirStuckModule() { super("Air Stuck", "Freezes your movement in place.", Category.MOVEMENT); }

    @Override protected void tickGated(MinecraftClient mc, ClientPlayerEntity p) {
        p.setVelocity(Vec3d.ZERO);
        p.fallDistance = 0;
    }
}
