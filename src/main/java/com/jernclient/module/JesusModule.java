package com.jernclient.module;

import com.jernclient.core.Category;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.util.math.Vec3d;

public final class JesusModule extends GatedModule {
    public JesusModule() { super("Jesus", "Float on top of water. Sneak to dive.", Category.MOVEMENT); }

    @Override protected void tickGated(MinecraftClient mc, ClientPlayerEntity p) {
        if (p.isTouchingWater() && !p.isSneaking()) {
            Vec3d v = p.getVelocity();
            p.setVelocity(v.x, Math.max(v.y, 0.1), v.z);
        }
    }
}
