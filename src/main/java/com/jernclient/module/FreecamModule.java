package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.render.HudOverlay;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.network.OtherClientPlayerEntity;
import org.lwjgl.glfw.GLFW;

/**
 * Freecam (default key U): detaches the camera from your player. Your character stands still
 * while you fly the camera around smoothly.
 */
public final class FreecamModule extends Module implements HudOverlay {
    private final NumberSetting speed = add(new NumberSetting("Speed", 1.5, 0.5, 5, 0.25));
    private final NumberSetting sprintMult = add(new NumberSetting("Sprint boost", 2.0, 1.0, 4.0, 0.25));
    private final BoolSetting smoothMove = add(new BoolSetting("Smooth glide", true));
    private final BoolSetting lockPlayer = add(new BoolSetting("Lock player", true));

    private OtherClientPlayerEntity cam;
    private float savedYaw, savedPitch;
    private double velX, velY, velZ;
    private boolean fwd, back, left, right, up, down, sprint;

    public FreecamModule() {
        super("Freecam", "Detach the camera and fly around while your player stays where it is.", Category.MISC, false);
        setDefaultKey(GLFW.GLFW_KEY_U);
    }

    @Override protected void onEnable() {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null || mc.world == null) return;
        cam = new OtherClientPlayerEntity(mc.world, mc.player.getGameProfile());
        cam.copyPositionAndRotation(mc.player);
        cam.noClip = true;
        savedYaw = mc.player.getYaw();
        savedPitch = mc.player.getPitch();
        velX = velY = velZ = 0;
        mc.setCameraEntity(cam);
    }

    @Override protected void onDisable() {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player != null) {
            mc.setCameraEntity(mc.player);
            mc.player.setYaw(savedYaw);
            mc.player.setPitch(savedPitch);
        }
        cam = null;
        velX = velY = velZ = 0;
    }

    /** Runs at the start of every tick, before the player reads its movement keys. */
    public void preTick(MinecraftClient mc) {
        if (cam == null) return;
        if (mc.player == null || mc.world == null) {
            cam = null;
            velX = velY = velZ = 0;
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
        sprint = o.sprintKey.isPressed();

        if (lockPlayer.get() && mc.currentScreen == null) {
            o.forwardKey.setPressed(false);
            o.backKey.setPressed(false);
            o.leftKey.setPressed(false);
            o.rightKey.setPressed(false);
            o.jumpKey.setPressed(false);
            o.sneakKey.setPressed(false);
            o.sprintKey.setPressed(false);
            o.attackKey.setPressed(false);
            o.useKey.setPressed(false);
        }

        cam.lastX = cam.getX();
        cam.lastY = cam.getY();
        cam.lastZ = cam.getZ();

        double targetX = 0, targetY = 0, targetZ = 0;
        if (mc.currentScreen == null) {
            double yaw = Math.toRadians(cam.getYaw()), pitch = Math.toRadians(cam.getPitch());
            double fx = -Math.sin(yaw) * Math.cos(pitch), fy = -Math.sin(pitch), fz = Math.cos(yaw) * Math.cos(pitch);
            double rx = -Math.cos(yaw), rz = -Math.sin(yaw);
            double mx = 0, my = 0, mz = 0;
            if (fwd) { mx += fx; my += fy; mz += fz; }
            if (back) { mx -= fx; my -= fy; mz -= fz; }
            if (right) { mx += rx; mz += rz; }
            if (left) { mx -= rx; mz -= rz; }
            if (up) my += 1;
            if (down) my -= 1;
            double len = Math.sqrt(mx * mx + my * my + mz * mz);
            if (len > 1e-6) {
                double step = 0.6 * speed.get() * (sprint ? sprintMult.get() : 1.0);
                targetX = (mx / len) * step;
                targetY = (my / len) * step;
                targetZ = (mz / len) * step;
            }
        }

        if (smoothMove.get()) {
            double blend = 0.35; // smooth acceleration & gentle stop
            velX += (targetX - velX) * blend;
            velY += (targetY - velY) * blend;
            velZ += (targetZ - velZ) * blend;
            if (Math.abs(velX) < 1e-4) velX = 0;
            if (Math.abs(velY) < 1e-4) velY = 0;
            if (Math.abs(velZ) < 1e-4) velZ = 0;
        } else {
            velX = targetX;
            velY = targetY;
            velZ = targetZ;
        }

        if (velX != 0 || velY != 0 || velZ != 0) {
            cam.setPosition(cam.getX() + velX, cam.getY() + velY, cam.getZ() + velZ);
        }
        if (mc.getCameraEntity() != cam) mc.setCameraEntity(cam);
    }

    /** Runs every frame so the camera turns smoothly with the mouse. */
    @Override public void renderOverlay(DrawContext ctx, MinecraftClient mc, float tickDelta) {
        if (cam == null || mc.player == null) return;
        float yaw = mc.player.getYaw();
        float pitch = mc.player.getPitch();
        cam.setYaw(yaw);
        cam.setPitch(pitch);
        cam.setHeadYaw(yaw);
        cam.lastYaw = yaw;
        cam.lastPitch = pitch;
    }
}
