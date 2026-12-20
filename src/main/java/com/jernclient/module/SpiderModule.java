package com.jernclient.module;

import com.jernclient.core.Category;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.util.math.Vec3d;

public final class SpiderModule extends GatedModule {
    public SpiderModule() { super("Spider", "Climb walls by walking into them.", Category.MOVEMENT); }

    @Override protected void tickGated(MinecraftClient mc, ClientPlayerEntity p) {
        if (p.horizontalCollision && mc.options.forwardKey.isPressed()) {
            Vec3d v = p.getVelocity();
            p.setVelocity(v.x, 0.2, v.z);
            p.fallDistance = 0;
        }
    }
}
