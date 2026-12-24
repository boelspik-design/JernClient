package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.ModeSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.Arm;
import net.minecraft.util.math.RotationAxis;
import org.lwjgl.glfw.GLFW;

/**
 * CS-style knife viewmodel & inspect animation (Karambit spin, Butterfly flip, M9 sway).
 * Press F (default) or right-click to trigger the inspect animation while holding a sword/item.
 */
public final class CsKnifeModule extends Module {
    public static volatile CsKnifeModule active;

    private final ModeSetting style = add(new ModeSetting("Style", "Karambit", "Karambit", "Butterfly", "M9 Bayonet"));
    private final NumberSetting speed = add(new NumberSetting("Spin Speed", 1.2, 0.4, 3.0, 0.1));
    private final NumberSetting scale = add(new NumberSetting("Scale", 1.0, 0.5, 1.5, 0.05));
    private final BoolSetting swordsOnly = add(new BoolSetting("Swords Only", true));
    private final BoolSetting alwaysSpin = add(new BoolSetting("Always Spin", false));

    private long inspectStartMs = 0L;
    private boolean inspectKeyWasDown = false;
    private static final long INSPECT_DURATION_MS = 1800L;

    public CsKnifeModule() {
        super("CS Knife", "Adds CS-style inspect spins and viewmodel animations.", Category.VISUALS, false);
    }

    @Override
    protected void onEnable() {
        active = this;
    }

    @Override
    protected void onDisable() {
        if (active == this) active = null;
        inspectStartMs = 0L;
    }

    @Override
    public void onTick(MinecraftClient mc) {
        if (mc.player == null || mc.currentScreen != null) return;
        boolean down = GLFW.glfwGetKey(mc.getWindow().getHandle(), GLFW.GLFW_KEY_F) == GLFW.GLFW_PRESS;
        if (down && !inspectKeyWasDown) {
            inspectStartMs = System.currentTimeMillis();
        }
        inspectKeyWasDown = down;
    }

    /** Returns true if the transform should apply to this held item. */
    private boolean matchesItem(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        if (!swordsOnly.get()) return true;
        return stack.isOf(Items.WOODEN_SWORD)
                || stack.isOf(Items.STONE_SWORD)
                || stack.isOf(Items.IRON_SWORD)
                || stack.isOf(Items.GOLDEN_SWORD)
                || stack.isOf(Items.DIAMOND_SWORD)
                || stack.isOf(Items.NETHERITE_SWORD);
    }

    /** Called from HeldItemRendererMixin right before rendering the first-person item. */
    public static void applyTransform(MatrixStack matrices, ItemStack stack, Arm arm) {
        CsKnifeModule m = active;
        if (m == null || !m.matchesItem(stack)) return;

        float dir = arm == Arm.RIGHT ? 1.0f : -1.0f;
        float s = m.scale.get().floatValue();
        matrices.scale(s, s, s);

        double elapsed = (System.currentTimeMillis() - m.inspectStartMs) / 1000.0;
        double duration = (INSPECT_DURATION_MS / 1000.0) / m.speed.get();
        boolean inspecting = m.alwaysSpin.get() || (m.inspectStartMs > 0 && elapsed < duration);

        // Subtle CS-style idle tilt
        matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(-12.0f * dir));
        matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(6.0f * dir));

        if (!inspecting) return;

        double t;
        if (m.alwaysSpin.get()) {
            t = (System.currentTimeMillis() / 1000.0) * m.speed.get();
        } else {
            // Smooth ease-in-out curve for the inspect animation
            double p = Math.min(1.0, elapsed / duration);
            t = p * p * (3.0 - 2.0 * p);
        }

        switch (m.style.get()) {
            case "Karambit" -> {
                // Iconic finger-ring spin around the Z axis
                matrices.translate(0.05 * dir, 0.08, -0.05);
                matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(-25.0f));
                matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees((float) (t * 720.0 * dir)));
            }
            case "Butterfly" -> {
                // Snappy double-flip wrist roll
                float wave = (float) Math.sin(t * Math.PI * 2.0);
                matrices.translate(0.06 * dir * wave, 0.04, 0.0);
                matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees((float) (t * 360.0 * dir)));
                matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(wave * 55.0f));
            }
            case "M9 Bayonet" -> {
                // Smooth side-to-side blade inspect tilt
                float swing = (float) Math.sin(t * Math.PI);
                matrices.translate(-0.08 * dir * swing, 0.06 * swing, -0.04 * swing);
                matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(-65.0f * dir * swing));
                matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(18.0f * swing));
            }
        }
    }
}
