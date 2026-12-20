package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.notify.NotificationManager;
import com.jernclient.render.Gate;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;

/** A gameplay module that only runs in singleplayer worlds. */
public abstract class GatedModule extends Module {
    private int warnCooldown;

    protected GatedModule(String name, String description, Category category) {
        super(name, description, category, false);
    }

    @Override
    public final void onTick(MinecraftClient mc) {
        if (mc.player == null || mc.world == null) return;
        if (!Gate.ok(mc)) {
            if (warnCooldown-- <= 0) {
                NotificationManager.push(name(), Gate.MESSAGE);
                warnCooldown = 400;
            }
            return;
        }
        if (mc.currentScreen != null) return;
        tickGated(mc, mc.player);
    }

    protected abstract void tickGated(MinecraftClient mc, ClientPlayerEntity p);
}
