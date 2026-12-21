
package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.render.HudOverlay;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.NumberSetting;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.network.OtherClientPlayerEntity;
import net.minecraft.client.option.KeyBinding;

import org.lwjgl.glfw.GLFW;

public final class FreecamModule extends Module implements HudOverlay {

    private final NumberSetting speed =
            add(new NumberSetting("Speed", 1.5, 0.5, 5, 0.25));

    private final BoolSetting lockPlayer =
            add(new BoolSetting("Lock player", true));

    private OtherClientPlayerEntity cam;

    private float savedYaw;
    private float savedPitch;

    public FreecamModule() {
        super(
                "Freecam",
                "Detach the camera and fly around while your player stays still.",
                Category.MISC,
                false
        );

        setDefaultKey(GLFW.GLFW_KEY_U);
    }

    @Override
    protected void onEnable() {
        MinecraftClient mc = MinecraftClient.getInstance();

        if (mc.player == null || mc.world == null) {
            setEnabled(false, false);
            return;
        }

        savedYaw = mc.player.getYaw();
        savedPitch = mc.player.getPitch();

        cam = new OtherClientPlayerEntity(
                mc.world,
                mc.player.getGameProfile()
        );

        cam.copyPositionAndRotation(mc.player);
        cam.noClip = true;

        mc.setCameraEntity(cam);
    }

    @Override
    protected void onDisable() {
        MinecraftClient mc = MinecraftClient.getInstance();

        if (mc.player != null) {
            mc.setCameraEntity(mc.player);
            mc.player.setYaw(savedYaw);
            mc.player.setPitch(savedPitch);
        }

        cam = null;
    }

    public void preTick(MinecraftClient mc) {

        if (cam == null) return;

        if (mc.player == null || mc.world == null) {
            setEnabled(false, false);
            return;
        }

        // Keep camera rotation synchronized with mouse look.
        cam.setYaw(mc.player.getYaw());
        cam.setPitch(mc.player.getPitch());

        // Ensure camera remains active.
        if (mc.getCameraEntity() != cam) {
            mc.setCameraEntity(cam);
        }

        if (mc.currentScreen != null) return;

        var options = mc.options;

        boolean forward = options.forwardKey.isPressed();
        boolean backward = options.backKey.isPressed();
        boolean left = options.leftKey.isPressed();
        boolean right = options.rightKey.isPressed();
        boolean up = options.jumpKey.isPressed();
        boolean down = options.sneakKey.isPressed();

        // Prevent normal player movement while Freecam is active.
        if (lockPlayer.get()) {
            clearPlayerMovement(options);
        }

        double yaw = Math.toRadians(cam.getYaw());
        double pitch = Math.toRadians(cam.getPitch());

        double fx = -Math.sin(yaw) * Math.cos(pitch);
        double fy = -Math.sin(pitch);
        double fz = Math.cos(yaw) * Math.cos(pitch);

        double rx = Math.cos(yaw);
        double rz = -Math.sin(yaw);

        double mx = 0;
        double my = 0;
        double mz = 0;

        if (forward) {
            mx += fx;
            my += fy;
            mz += fz;
        }

        if (backward) {
            mx -= fx;
            my -= fy;
            mz -= fz;
        }

        if (right) {
            mx += rx;
            mz += rz;
        }

        if (left) {
            mx -= rx;
            mz -= rz;
        }

        if (up) my += 1;
        if (down) my -= 1;

        double length = Math.sqrt(mx * mx + my * my + mz * mz);

        if (length > 0.0001) {
            double step = speed.get() * 0.6;

            cam.setPosition(
                    cam.getX() + (mx / length) * step,
                    cam.getY() + (my / length) * step,
                    cam.getZ() + (mz / length) * step
            );
        }
    }

    private void clearPlayerMovement(
            net.minecraft.client.option.GameOptions options
    ) {
        KeyBinding[] keys = {
                options.forwardKey,
                options.backKey,
                options.leftKey,
                options.rightKey,
                options.jumpKey,
                options.sneakKey,
                options.sprintKey,
                options.attackKey,
                options.useKey
        };

        for (KeyBinding key : keys) {
            key.setPressed(false);
        }
    }

    @Override
    public void renderOverlay(
            DrawContext ctx,
            MinecraftClient mc,
            float tickDelta
    ) {
        // Camera movement and rotation are handled in preTick().
    }
}
