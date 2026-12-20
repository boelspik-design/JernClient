package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.gui.Theme;
import com.jernclient.render.HudOverlay;
import com.jernclient.setting.ColorSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

/** Pulsing screen-edge warning when your health is low. */
public final class LowHealthModule extends Module implements HudOverlay {
    private final NumberSetting threshold = add(new NumberSetting("Hearts", 4, 1, 10, 1));
    private final NumberSetting strength = add(new NumberSetting("Strength", 60, 10, 100, 5));
    private final ColorSetting color = add(new ColorSetting("Color", 0xFF3B3B));

    public LowHealthModule() {
        super("Low Health Warning", "Pulses the screen edges when your health drops below a set number of hearts.",
              Category.VISUALS, false);
    }

    @Override public void renderOverlay(DrawContext ctx, MinecraftClient mc, float tickDelta) {
        if (mc.player == null || mc.player.isCreative() || mc.player.isSpectator()) return;
        float hp = mc.player.getHealth();
        float limit = threshold.floatValue() * 2f;
        if (hp > limit || hp <= 0f) return;
        float severity = 1f - hp / limit;
        float pulse = 0.65f + 0.35f * (float) Math.sin(System.currentTimeMillis() / 220.0);
        float a = (strength.floatValue() / 100f) * (0.35f + 0.65f * severity) * pulse;
        int w = mc.getWindow().getScaledWidth(), h = mc.getWindow().getScaledHeight();
        int edge = Math.max(24, Math.min(w, h) / 5);
        int strong = Theme.alpha(color.argb(255), a), none = color.argb(0) & 0x00FFFFFF;
        ctx.fillGradient(0, 0, w, edge, strong, none);
        ctx.fillGradient(0, h - edge, w, h, none, strong);
        // sides: stacked thin columns
        for (int i = 0; i < edge; i += 2) {
            int col = Theme.alpha(color.argb(255), a * (1f - i / (float) edge));
            ctx.fill(i, edge, i + 2, h - edge, col);
            ctx.fill(w - i - 2, edge, w - i, h - edge, col);
        }
    }
}
