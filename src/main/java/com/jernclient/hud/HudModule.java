package com.jernclient.hud;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.setting.ModeSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

/** Base class for modules that draw a box on the HUD, with configurable anchor and offset. */
public abstract class HudModule extends Module {
    protected final ModeSetting anchor;
    protected final NumberSetting offsetX;
    protected final NumberSetting offsetY;

    protected HudModule(String name, String description, boolean defaultEnabled,
                        String defaultAnchor, int defX, int defY) {
        this(name, description, Category.HUD, defaultEnabled, defaultAnchor, defX, defY);
    }

    protected HudModule(String name, String description, Category category, boolean defaultEnabled,
                        String defaultAnchor, int defX, int defY) {
        super(name, description, category, defaultEnabled);
        anchor = add(new ModeSetting("Anchor", defaultAnchor, "Top Left", "Top Right", "Bottom Left", "Bottom Right"));
        offsetX = add(new NumberSetting("Offset X", defX, 0, 400, 1));
        offsetY = add(new NumberSetting("Offset Y", defY, 0, 400, 1));
    }

    protected abstract int hudWidth(MinecraftClient mc);
    protected abstract int hudHeight(MinecraftClient mc);
    protected abstract void drawHud(DrawContext ctx, MinecraftClient mc, int x, int y);

    public final void renderHud(DrawContext ctx, MinecraftClient mc) {
        int w = hudWidth(mc);
        int h = hudHeight(mc);
        if (w <= 0 || h <= 0) return;
        int sw = mc.getWindow().getScaledWidth();
        int sh = mc.getWindow().getScaledHeight();
        boolean right = anchor.get().endsWith("Right");
        boolean bottom = anchor.get().startsWith("Bottom");
        int x = right ? sw - w - offsetX.intValue() : offsetX.intValue();
        int y = bottom ? sh - h - offsetY.intValue() : offsetY.intValue();
        drawHud(ctx, mc, x, y);
    }
}
