package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.render.Gate;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.ColorSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.CloudRenderMode;

/**
 * 3D purple aurora atmosphere (sky dome, zenith vortex, shooting stars, depth-tested glass cubes,
 * horizon-matched fog, cloud toggle) and floating frosted glass hotbar.
 */
public class AtmosphereModule extends Module {
    // Shared state read by AtmosphereRenderer, HotbarMixin, and FogRendererMixin
    public static volatile boolean active = false;
    public static volatile boolean auroraEnabled = true;
    public static volatile boolean starsEnabled = true;
    public static volatile boolean cubesEnabled = true;
    public static volatile float skyStrength = 1.0f;
    public static volatile float cubeOpacity = 0.85f;
    public static volatile float nightFactor = 1.0f;
    public static volatile boolean glassHotbarEnabled = false;
    public static volatile float hotbarOpacity = 1.0f;
    public static volatile boolean fogActive = false;
    public static volatile float fogStrength = 0.70f;
    public static volatile boolean nightOnlyFog = false;
    public static volatile int accentRgb = 0xB84DFF;

    private final BoolSetting glassHotbar = add(new BoolSetting("Glass Hotbar", true));
    private final NumberSetting hotbarOpSetting = add(new NumberSetting("Hotbar Opacity", 1.0, 0.4, 1.3, 0.05));
    private final BoolSetting purpleFog = add(new BoolSetting("Purple Fog", true));
    private final NumberSetting fogAmount = add(new NumberSetting("Fog Strength", 0.70, 0.0, 1.0, 0.02));
    private final BoolSetting auroraSky = add(new BoolSetting("Aurora Sky", true));
    private final NumberSetting auroraPower = add(new NumberSetting("Sky Intensity", 1.0, 0.3, 1.6, 0.05));
    private final BoolSetting shootingStars = add(new BoolSetting("Shooting Stars", true));
    private final BoolSetting glassCubes = add(new BoolSetting("Glass Cubes", true));
    private final NumberSetting cubeOpSetting = add(new NumberSetting("Cube Opacity", 0.85, 0.2, 1.4, 0.05));
    private final BoolSetting hideClouds = add(new BoolSetting("Hide Clouds", true));
    private final BoolSetting nightOnly = add(new BoolSetting("Night Only", false));
    private final ColorSetting accent = add(new ColorSetting("Glow Color", 0xFFB84DFF));

    private CloudRenderMode savedCloudMode = null;
    private boolean cloudsOverridden = false;

    public AtmosphereModule() {
        super("Atmosphere",
                "3D purple aurora dome, vortex sky, curved meteors, depth-tested glass cubes, and glass hotbar.",
                Category.VISUALS, false);
    }

    @Override
    protected void onEnable() {
        MinecraftClient mc = MinecraftClient.getInstance();
        syncStaticState(mc, true);
        applyCloudOverride(mc, hideClouds.get());
    }

    @Override
    protected void onDisable() {
        MinecraftClient mc = MinecraftClient.getInstance();
        syncStaticState(mc, false);
        restoreClouds(mc);
    }

    @Override
    public void onTick(MinecraftClient mc) {
        if (!Gate.ok(mc)) {
            syncStaticState(mc, false);
            return;
        }
        syncStaticState(mc, true);
        applyCloudOverride(mc, hideClouds.get());
    }

    private void syncStaticState(MinecraftClient mc, boolean on) {
        if (!on) {
            active = false;
            glassHotbarEnabled = false;
            fogActive = false;
            nightFactor = 0f;
            return;
        }
        float night = (nightOnly.get() && mc != null && mc.world != null)
                ? nightBlend(mc.world.getTimeOfDay())
                : 1.0f;
        active = true;
        auroraEnabled = auroraSky.get();
        starsEnabled = shootingStars.get();
        cubesEnabled = glassCubes.get();
        skyStrength = auroraPower.get().floatValue();
        cubeOpacity = cubeOpSetting.get().floatValue();
        nightFactor = night;
        glassHotbarEnabled = glassHotbar.get();
        hotbarOpacity = hotbarOpSetting.get().floatValue();
        fogActive = purpleFog.get();
        fogStrength = fogAmount.get().floatValue();
        nightOnlyFog = nightOnly.get();
        accentRgb = accent.rgb() & 0xFFFFFF;
    }

    private void applyCloudOverride(MinecraftClient mc, boolean hide) {
        if (mc == null || mc.options == null) return;
        if (hide) {
            CloudRenderMode current = mc.options.getCloudRenderMode().getValue();
            if (!cloudsOverridden && current != CloudRenderMode.OFF) {
                savedCloudMode = current;
                cloudsOverridden = true;
            }
            if (current != CloudRenderMode.OFF) {
                mc.options.getCloudRenderMode().setValue(CloudRenderMode.OFF);
            }
        } else {
            restoreClouds(mc);
        }
    }

    private void restoreClouds(MinecraftClient mc) {
        if (cloudsOverridden && mc != null && mc.options != null && savedCloudMode != null) {
            mc.options.getCloudRenderMode().setValue(savedCloudMode);
        }
        cloudsOverridden = false;
        savedCloudMode = null;
    }

    public static float nightBlend(long timeOfDay) {
        long t = ((timeOfDay % 24000L) + 24000L) % 24000L;
        if (t >= 13500L && t <= 22500L) return 1.0f;
        if (t > 12000L && t < 13500L) return (t - 12000L) / 1500f;
        if (t > 22500L) return (24000L - t) / 1500f;
        return 0.0f;
    }
}
