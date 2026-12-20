package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;

public final class CustomFovModule extends Module {
    private final NumberSetting fov = add(new NumberSetting("FOV", 90, 30, 110, 1));
    private int saved = -1;

    public CustomFovModule() {
        super("Custom Fov", "Sets your field of view while enabled and restores it afterwards.", Category.VISUALS, false);
    }

    @Override protected void onEnable() {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc != null && mc.options != null) saved = mc.options.getFov().getValue();
    }

    @Override public void onTick(MinecraftClient mc) {
        if (mc.options.getFov().getValue() != fov.intValue()) mc.options.getFov().setValue(fov.intValue());
    }

    @Override protected void onDisable() {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (saved > 0 && mc != null && mc.options != null) mc.options.getFov().setValue(saved);
        saved = -1;
    }
}
