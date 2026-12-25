package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.SimpleOption;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Objects;

public final class CustomFovModule extends Module {
    private final NumberSetting fov = add(new NumberSetting("FOV", 90, 30, 160, 1));
    private int saved = -1;

    private static Field valueField;
    private static boolean fieldSearched;

    public CustomFovModule() {
        super("Custom Fov", "Sets your field of view while enabled and restores it afterwards.", Category.VISUALS, false);
    }

    @Override
    protected void onEnable() {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc != null && mc.options != null) {
            saved = mc.options.getFov().getValue();
            setRawFov(mc, fov.intValue());
        }
    }

    @Override
    public void onTick(MinecraftClient mc) {
        if (mc == null || mc.options == null) return;
        int target = fov.intValue();
        if (!Integer.valueOf(target).equals(mc.options.getFov().getValue())) {
            setRawFov(mc, target);
        }
    }

    @Override
    protected void onDisable() {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (saved > 0 && mc != null && mc.options != null) {
            setRawFov(mc, saved);
        }
        saved = -1;
    }

    private static void setRawFov(MinecraftClient mc, int value) {
        SimpleOption<Integer> opt = mc.options.getFov();
        if (valueField == null && !fieldSearched) {
            fieldSearched = true;
            valueField = findValueField(opt);
        }
        if (valueField != null) {
            try {
                valueField.set(opt, value);
                if (mc.worldRenderer != null) {
                    mc.worldRenderer.scheduleTerrainUpdate();
                }
                return;
            } catch (Exception ignored) {
            }
        }
        opt.setValue(Math.max(30, Math.min(110, value)));
    }

    private static Field findValueField(SimpleOption<Integer> opt) {
        Object current = opt.getValue();
        Field fallback = null;
        for (Field f : SimpleOption.class.getDeclaredFields()) {
            int mods = f.getModifiers();
            if (Modifier.isStatic(mods) || Modifier.isFinal(mods)) continue;
            if (f.getType() != Object.class) continue;
            try {
                f.setAccessible(true);
                if (fallback == null) fallback = f;
                if (Objects.equals(f.get(opt), current)) {
                    return f;
                }
            } catch (Exception ignored) {
            }
        }
        return fallback;
    }
}
