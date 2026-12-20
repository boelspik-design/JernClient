package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.util.math.Vec3d;

public final class SpeedModule extends GatedModule {
    private final NumberSetting multiplier = add(new NumberSetting("Multiplier", 1.3, 1.0, 1.8, 0.05));

    public SpeedModule() { super("Speed", "Walk faster on the ground.", Category.MOVEMENT); }

    @Override protected void tickGated(MinecraftClient mc, ClientPlayerEntity p) {
        var o = mc.options;
        boolean moving = o.forwardKey.isPressed() || o.backKey.isPressed() || o.leftKey.isPressed() || o.rightKey.isPressed();
        if (!moving || !p.isOnGround()) return;
        Vec3d v = p.getVelocity();
        double m = multiplier.get();
        p.setVelocity(v.x * m, v.y, v.z * m);
    }
}
