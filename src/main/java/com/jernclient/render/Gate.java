package com.jernclient.render;

import net.minecraft.client.MinecraftClient;

public final class Gate {
    public static final String MESSAGE = "World not loaded";

    private Gate() {}

    public static boolean ok(MinecraftClient mc) {
        if (mc == null) {
            return false;
        }
        return mc.world != null && mc.player != null;
    }
}
