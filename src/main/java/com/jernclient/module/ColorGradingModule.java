package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.render.HudOverlay;
import com.jernclient.setting.ColorSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

/** Tints the whole game view. */
public final class ColorGradingModule extends Module implements HudOverlay {
    private final ColorSetting tint = add(new ColorSetting("Tint", 0x087FFF));
    private final NumberSetting strength = add(new NumberSetting("Strength", 12, 1, 40, 1));

    public ColorGradingModule() {
        super("Color Grading", "Adds a color tint over the game view.", Category.VISUALS, false);
    }

    @Override public void renderOverlay(DrawContext ctx, MinecraftClient mc, float delta) {
        int a = Math.round(strength.floatValue() * 2.55f);
        ctx.fill(0, 0, mc.getWindow().getScaledWidth(), mc.getWindow().getScaledHeight(), tint.argb(a));
    }
}
