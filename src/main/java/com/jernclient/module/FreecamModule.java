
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

    private float savedYaw, savedPitch;

    private boolean fwd, back, left, right, up, down;

    public FreecamModule() {
        super(
                "Freecam",
                "Detach the camera and fly around while your player stays where it is.",
                Category.MISC,
                false
        );

        setDefaultKey(GLFW.GLFW_KEY_U);
    }

    @Override
    protected void onEnable() {
        MinecraftClient mc = MinecraftClient.getInstance();

        if (mc.player == null || mc.world == null) return;

        cam = new OtherClientPlayerEntity(
                mc.world,
                mc.player.getGameProfile()
        );

        cam.copyPositionAndRotation(mc.player);
        cam.noClip = true;

        savedYaw = mc.player.getYaw();
        savedPitch = mc.player.getPitch();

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
            cam = null;
            setEnabled(false, false);
            return;
        }

        var o = mc.options;

        fwd = o.forwardKey.isPressed();
        back = o.backKey.isPressed();
        left = o.leftKey.isPressed();
        right = o.rightKey.isPressed();
        up = o.jumpKey.isPressed();
        down = o.sneakKey.isPressed();

        if (lockPlayer.get() && mc.currentScreen == null) {
            for (KeyBinding k : new KeyBinding[] {
                    o.forwardKey,
                    o.backKey,
                    o.leftKey,
                    o.rightKey,
                    o.jumpKey,
                    o.sneakKey,
                    o.sprintKey,
                    o.attackKey,
                    o.useKey
            }) {
                k.setPressed(false);
            }
        }

        if (mc.currentScreen != null) return;

        double yaw = Math.toRadians(cam.getYaw());
        double pitch = Math.toRadians(cam.getPitch());

        double fx = -Math.sin(yaw) * Math.cos(pitch);
        double fy = -Math.sin(pitch);
        double fz = Math.cos(yaw) * Math.cos(pitch);

        double rx = -Math.cos(yaw);
        double rz = -Math.sin(yaw);

        double mx = 0;
        double my = 0;
        double mz = 0;

        if (fwd) {
            mx += fx;
            my += fy;
            mz += fz;
        }

        if (back) {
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

        double len = Math.sqrt(mx * mx + my * my + mz * mz);
        double step = 0.6 * speed.get();

        if (len > 1e-6) {
            cam.setPosition(
                    cam.getX() + mx / len * step,
                    cam.getY() + my / len * step,
                    cam.getZ() + mz / len * step
            );
        }

        if (mc.getCameraEntity() != cam) {
            mc.setCameraEntity(cam);
        }
    }

    @Override
    public void renderOverlay(
            DrawContext ctx,
            MinecraftClient mc,
            float tickDelta
    ) {
        if (cam == null || mc.player == null) return;

        cam.setYaw(mc.player.getYaw());
        cam.setPitch(mc.player.getPitch());
    }
}
