package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;

public final class FlyModule extends GatedModule {
    private final NumberSetting speed = add(new NumberSetting("Speed", 1.0, 0.25, 4.0, 0.25));

    public FlyModule() {
        super("Fly", "Fly freely: WASD to move, jump to rise, sneak to descend.", Category.MOVEMENT);
    }

    @Override protected void tickGated(MinecraftClient mc, ClientPlayerEntity p) {
        var o = mc.options;
        double yaw = Math.toRadians(p.getYaw());
        double fx = -Math.sin(yaw), fz = Math.cos(yaw), rx = -Math.cos(yaw), rz = -Math.sin(yaw);
        double mx = 0, mz = 0;
        if (o.forwardKey.isPressed()) { mx += fx; mz += fz; }
        if (o.backKey.isPressed()) { mx -= fx; mz -= fz; }
        if (o.rightKey.isPressed()) { mx += rx; mz += rz; }
        if (o.leftKey.isPressed()) { mx -= rx; mz -= rz; }
        double len = Math.hypot(mx, mz);
        if (len > 0) { mx /= len; mz /= len; }
        double s = speed.get() * 0.45;
        double vy = o.jumpKey.isPressed() ? s * 0.8 : (o.sneakKey.isPressed() ? -s * 0.8 : 0);
        p.setVelocity(mx * s, vy, mz * s);
        p.fallDistance = 0;
    }
}
