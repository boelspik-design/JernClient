package com.jernclient.render;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

/** A module that draws over the whole screen each frame (ESP outlines, vignettes, camera updates). */
public interface HudOverlay {
    void renderOverlay(DrawContext ctx, MinecraftClient mc, float tickDelta);
}
