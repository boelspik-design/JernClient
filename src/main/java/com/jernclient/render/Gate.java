package com.jernclient.render;

import net.minecraft.client.MinecraftClient;

/**
 * The base-finding and ESP features are limited to singleplayer worlds (including worlds opened
 * to LAN by you). They never run on other people's servers.
 */
public final class Gate {
    private Gate() {}

    public static boolean ok(MinecraftClient mc) {
        return mc != null && mc.world != null && mc.player != null && mc.isInSingleplayer();
    }

    public static final String MESSAGE = "Singleplayer only";
}
