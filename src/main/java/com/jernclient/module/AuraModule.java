package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.render.Gate;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.ColorSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;

/**
 * Player visual aura: whole-character glow, expanding ground ring, orbital beads,
 * block trail, and glowing outlines on the player and held items.
 */
public class AuraModule extends Module {
    public static volatile boolean active = false;
    public static volatile boolean bodyHaloEnabled = true;
    public static volatile boolean groundRingEnabled = true;
    public static volatile boolean spiralRibbonsEnabled = true;
    public static volatile boolean blockTrailEnabled = true;
    public static volatile boolean selfOutlineEnabled = true;
    public static volatile boolean heldItemOutlineEnabled = true;
    public static volatile float intensity = 1.0f;
    public static volatile float radius = 1.0f;
    public static volatile int accentRgb = 0xE040FB;

    private final BoolSetting bodyHalo = add(new BoolSetting("Character Glow", true));
    private final BoolSetting groundRing = add(new BoolSetting("Ground Ring", true));
    private final BoolSetting spiralRibbons = add(new BoolSetting("Spiral Ribbons", true));
    private final BoolSetting blockTrail = add(new BoolSetting("Block Trail", true));
    private final BoolSetting selfOutline = add(new BoolSetting("Self Outline", true));
    private final BoolSetting heldItemOutline = add(new BoolSetting("Held Item Outline", true));
    private final NumberSetting power = add(new NumberSetting("Intensity", 1.0, 0.3, 1.6, 0.05));
    private final NumberSetting size = add(new NumberSetting("Radius", 1.0, 0.6, 1.8, 0.05));
    private final ColorSetting color = add(new ColorSetting("Aura Color", 0xFFE040FB));

    public AuraModule() {
        super("Aura",
                "Whole-character glow, ground ring, orbital beads, block trail, and self/item outlines.",
                Category.VISUALS, false);
    }

    @Override
    protected void onEnable() {
        sync(true);
    }

    @Override
    protected void onDisable() {
        sync(false);
    }

    @Override
    public void onTick(MinecraftClient mc) {
        if (!Gate.ok(mc)) {
            sync(false);
            return;
        }
        sync(true);
    }

    private void sync(boolean on) {
        active = on;
        if (!on) return;
        bodyHaloEnabled = bodyHalo.get();
        groundRingEnabled = groundRing.get();
        spiralRibbonsEnabled = spiralRibbons.get();
        blockTrailEnabled = blockTrail.get();
        selfOutlineEnabled = selfOutline.get();
        heldItemOutlineEnabled = heldItemOutline.get();
        intensity = power.get().floatValue();
        radius = size.get().floatValue();
        accentRgb = color.rgb() & 0xFFFFFF;
    }
}
