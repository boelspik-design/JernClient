package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.gui.Theme;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.ModeSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;

/** Switches the client HUD and GUI theme smoothly between Jern Electric and Jern Cleen. */
public final class ThemeModule extends Module {
    private final ModeSetting theme = add(new ModeSetting("Theme", "Jern Electric", "Jern Electric", "Jern Cleen"));
    private final ModeSetting textWeight = add(new ModeSetting("Text (Cleen)", "Thick", "Thick", "Bold", "Thin"));
    private final NumberSetting glassOpacity = add(new NumberSetting("Glass opacity", 1.0, 0.50, 1.0, 0.05));
    private final BoolSetting smoothFade = add(new BoolSetting("Smooth fade", true));
    private final NumberSetting fadeMs = add(new NumberSetting("Fade (ms)", 320, 120, 800, 40));

    private String lastApplied = "";
    private String lastWeight = "";
    private float lastOpacity = -1f;

    public ThemeModule() {
        super("Theme", "Switches the client GUI theme between Jern Electric and Jern Cleen.", Category.VISUALS, true);
    }

    @Override
    protected void onEnable() {
        lastOpacity = glassOpacity.floatValue();
        lastApplied = theme.get();
        lastWeight = textWeight.get();
        Theme.setGlassOpacity(lastOpacity);
        Theme.setTextWeight(lastWeight);
        // Snap cleanly on launch/enable instead of flashing from the wrong palette.
        Theme.transitionTo(lastApplied, false, 0);
    }

    @Override
    public void onTick(MinecraftClient mc) {
        String weight = textWeight.get();
        if (!weight.equals(lastWeight)) {
            lastWeight = weight;
            Theme.setTextWeight(weight);
        }

        float opacity = glassOpacity.floatValue();
        if (Math.abs(opacity - lastOpacity) > 0.001f) {
            lastOpacity = opacity;
            Theme.setGlassOpacity(opacity);
        }

        String selected = theme.get();
        if (!selected.equals(lastApplied)) {
            lastApplied = selected;
            Theme.transitionTo(selected, smoothFade.get(), fadeMs.intValue());
        }

        Theme.stepIfAnimating();
    }

    @Override
    protected void onDisable() {
        lastApplied = "";
        lastWeight = "";
        lastOpacity = -1f;
        Theme.setGlassOpacity(1.0f);
        Theme.setTextWeight(Theme.TextWeight.THICK);
        Theme.transitionTo(Theme.Preset.ELECTRIC, smoothFade.get(), fadeMs.intValue());
    }
}
