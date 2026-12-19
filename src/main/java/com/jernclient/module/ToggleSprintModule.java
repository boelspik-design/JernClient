package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;

public final class ToggleSprintModule extends Module {
    public ToggleSprintModule() {
        super("Toggle Sprint", "Sprints automatically while you hold forward.", Category.MOVEMENT, false);
    }

    @Override public void onTick(MinecraftClient mc) {
        ClientPlayerEntity p = mc.player;
        if (p == null || mc.currentScreen != null) return;
        if (mc.options.forwardKey.isPressed()
                && !p.isSneaking()
                && !p.isUsingItem()
                && !p.horizontalCollision
                && p.getHungerManager().getFoodLevel() > 6) {
            p.setSprinting(true);
        }
    }
}
