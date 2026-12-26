package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.gui.Theme;
import com.jernclient.setting.ModeSetting;
import net.minecraft.client.MinecraftClient;

/** Switches the client HUD and GUI theme between Jern Electric and Jern Cleen. */
public final class ThemeModule extends Module {
    private final ModeSetting theme = add(new ModeSetting("Theme", "Jern Electric", "Jern Electric", "Jern Cleen"));
    private String lastApplied = "";

    public ThemeModule() {
        super("Theme", "Switches the client GUI theme between Jern Electric and Jern Cleen.", Category.VISUALS, true);
    }

    @Override
    protected void onEnable() {
        applyCurrent();
    }

    @Override
    public void onTick(MinecraftClient mc) {
        if (!theme.get().equals(lastApplied)) {
            applyCurrent();
        }
    }

    @Override
    protected void onDisable() {
        Theme.apply(Theme.Preset.ELECTRIC);
        lastApplied = "";
    }

    private void applyCurrent() {
        lastApplied = theme.get();
        Theme.apply(lastApplied);
    }
}
