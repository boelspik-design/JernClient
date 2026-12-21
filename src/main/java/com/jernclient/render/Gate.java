
package com.jernclient.render;

import net.minecraft.client.MinecraftClient;

public final class Gate {

    private Gate() {}

    public static boolean ok(MinecraftClient mc) {
        return mc != null
                && mc.world != null
                && mc.player != null;
    }

    public static final String MESSAGE = "World unavailable";
}
