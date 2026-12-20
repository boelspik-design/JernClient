package com.jernclient.module;

import com.jernclient.core.Category;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;

public final class AutoJumpModule extends GatedModule {
    private boolean pressedByUs;

    public AutoJumpModule() { super("Auto Jump", "Jumps for you whenever you are walking on the ground.", Category.MOVEMENT); }

    @Override protected void tickGated(MinecraftClient mc, ClientPlayerEntity p) {
        var o = mc.options;
        boolean moving = o.forwardKey.isPressed() || o.backKey.isPressed() || o.leftKey.isPressed() || o.rightKey.isPressed();
        if (moving && p.isOnGround()) {
            o.jumpKey.setPressed(true);
            pressedByUs = true;
        } else if (pressedByUs) {
            o.jumpKey.setPressed(false);
            pressedByUs = false;
        }
    }

    @Override protected void onDisable() {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (pressedByUs && mc != null && mc.options != null) mc.options.jumpKey.setPressed(false);
        pressedByUs = false;
    }
}
