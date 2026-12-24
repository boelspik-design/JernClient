package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.render.HudOverlay;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.network.OtherClientPlayerEntity;
import net.minecraft.client.option.Perspective;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;

/**
 * Freecam (default key U): Anubis-style detached camera with vertical speed,
 * scroll-wheel speed scaling, smooth gliding, keep-walking, and body toggle.
 */
public final class FreecamModule extends Module implements HudOverlay {
    private static final int WALK_FWD = 1;
    private static final int WALK_BACK = 2;
    private static final int WALK_LEFT = 4;
    private static final int WALK_RIGHT = 8;
    private static final int WALK_JUMP = 16;
    private static final int WALK_SNEAK = 32;
    private static final int WALK_SPRINT = 64;

    public static volatile FreecamModule active;

    private final NumberSetting speed = add(new NumberSetting("Speed", 1.0, 0.1, 50.0, 0.1));
    private final NumberSetting verticalSpeed = add(new NumberSetting("Vertical", 1.0, 0.2, 5.0, 0.05));
    private final NumberSetting sprintMult = add(new NumberSetting("Sprint boost", 2.0, 1.0, 4.0, 0.25));
    private final BoolSetting smoothing = add(new BoolSetting("Smooth", true));
    private final BoolSetting showOwnBody = add(new BoolSetting("Body", true));
    private final BoolSetting bodyFollowsKeys = add(new BoolSetting("Keys Move Body", false));
    private final BoolSetting keepWalking = add(new BoolSetting("Keep Walking", true));
    private final BoolSetting scrollSpeed = add(new BoolSetting("Scroll Speed", true));
    private final BoolSetting scrollResets = add(new BoolSetting("Reset Scroll Speed", true));

    private OtherClientPlayerEntity cam;
    private float savedYaw, savedPitch;
    private float camYaw, camPitch;
    private float lastPlayerYaw, lastPlayerPitch;
    private boolean cullBefore;
    private Perspective viewBefore;
    private boolean viewPushed;
    private double velX, velY, velZ;
    private int walk;
    private float scrolled = 1.0f;

    public FreecamModule() {
        super("Freecam", "Detached camera with Anubis-style controls.", Category.MISC, false);
        setDefaultKey(GLFW.GLFW_KEY_U);
    }

    @Override
    protected void onEnable() {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null || mc.world == null) return;

        savedYaw = mc.player.getYaw();
        savedPitch = mc.player.getPitch();
        camYaw = savedYaw;
        camPitch = savedPitch;
        lastPlayerYaw = savedYaw;
        lastPlayerPitch = savedPitch;

        cam = new OtherClientPlayerEntity(mc.world, mc.player.getGameProfile());
        cam.copyPositionAndRotation(mc.player);
        cam.setYaw(camYaw);
        cam.setPitch(camPitch);
        cam.setHeadYaw(camYaw);
        cam.lastYaw = camYaw;
        cam.lastPitch = camPitch;
        cam.lastHeadYaw = camYaw;
        cam.noClip = true;

        velX = velY = velZ = 0;
        scrolled = 1.0f;

        viewPushed = false;
        if (showOwnBody.get()) {
            viewBefore = mc.options.getPerspective();
            if (viewBefore.isFirstPerson()) {
                mc.options.setPerspective(Perspective.THIRD_PERSON_BACK);
                viewPushed = true;
            }
        }

        cullBefore = mc.chunkCullingEnabled;
        mc.chunkCullingEnabled = false;

        walk = 0;
        absorbWalk(mc);

        mc.setCameraEntity(cam);
        active = this;
    }

    @Override
    protected void onDisable() {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (active == this) active = null;

        if (viewPushed && viewBefore != null) {
            mc.options.setPerspective(viewBefore);
            viewPushed = false;
        }

        mc.chunkCullingEnabled = cullBefore;

        if (mc.player != null) {
            mc.setCameraEntity(mc.player);
            mc.player.setYaw(savedYaw);
            mc.player.setPitch(savedPitch);
            mc.player.setHeadYaw(savedYaw);
        }

        cam = null;
        velX = velY = velZ = 0;
        walk = 0;
        scrolled = 1.0f;
    }

    private void absorbWalk(MinecraftClient mc) {
        if (!keepWalking.get() || mc.player == null) return;
        var o = mc.options;
        if (o.forwardKey.isPressed()) walk |= WALK_FWD;
        if (o.backKey.isPressed()) walk |= WALK_BACK;
        if (o.leftKey.isPressed()) walk |= WALK_LEFT;
        if (o.rightKey.isPressed()) walk |= WALK_RIGHT;
        if (o.jumpKey.isPressed()) walk |= WALK_JUMP;
        if (o.sneakKey.isPressed() || mc.player.isSneaking()) walk |= WALK_SNEAK;
        if (o.sprintKey.isPressed()) walk |= WALK_SPRINT;

        if ((walk & (WALK_FWD | WALK_BACK | WALK_LEFT | WALK_RIGHT)) == 0) {
            Vec3d motion = mc.player.getVelocity();
            if (motion.x * motion.x + motion.z * motion.z >= 1e-8) {
                double yaw = Math.toRadians(savedYaw);
                double lx = -Math.sin(yaw);
                double lz = Math.cos(yaw);
                double along = motion.x * lx + motion.z * lz;
                double across = motion.z * lx - motion.x * lz;
                if (Math.abs(along) >= Math.abs(across)) {
                    if (along > 0.01) walk |= WALK_FWD;
                    else if (along < -0.01) walk |= WALK_BACK;
                } else {
                    if (across > 0.01) walk |= WALK_LEFT;
                    else if (across < -0.01) walk |= WALK_RIGHT;
                }
            }
        }
    }

    private float flySpeed() {
        float base = speed.get().floatValue();
        if (!scrollResets.get()) return base;
        return MathHelper.clamp(base * scrolled, 0.1f, 50.0f);
    }

    /** Optional hook: call from your mouse-scroll mixin if you have one. */
    public static boolean scroll(double amount) {
        FreecamModule module = active;
        if (module == null || !module.scrollSpeed.get() || amount == 0.0) return false;
        float factor = amount > 0.0 ? 1.2f : 0.8333333f;
        float base = module.speed.get().floatValue();
        module.scrolled = MathHelper.clamp(module.scrolled * factor, 0.1f / Math.max(0.1f, base), 50.0f / Math.max(0.1f, base));
        return true;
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

        // Apply wrapped mouse-look delta to the freecam entity without spinning
        float curYaw = mc.player.getYaw();
        float curPitch = mc.player.getPitch();
        float dYaw = MathHelper.wrapDegrees(curYaw - lastPlayerYaw);
        float dPitch = curPitch - lastPlayerPitch;
        lastPlayerYaw = curYaw;
        lastPlayerPitch = curPitch;

        camYaw += dYaw;
        camPitch = MathHelper.clamp(camPitch + dPitch, -90.0f, 90.0f);

        cam.lastYaw = cam.getYaw();
        cam.lastPitch = cam.getPitch();
        cam.lastHeadYaw = cam.getHeadYaw();
        cam.setYaw(camYaw);
        cam.setPitch(camPitch);
        cam.setHeadYaw(camYaw);

        var o = mc.options;
        boolean fwd = o.forwardKey.isPressed();
        boolean back = o.backKey.isPressed();
        boolean left = o.leftKey.isPressed();
        boolean right = o.rightKey.isPressed();
        boolean up = o.jumpKey.isPressed();
        boolean down = o.sneakKey.isPressed();
        boolean sprint = o.sprintKey.isPressed();

        boolean moveBody = bodyFollowsKeys.get();
        if (mc.currentScreen == null) {
            o.forwardKey.setPressed(moveBody ? fwd : (walk & WALK_FWD) != 0);
            o.backKey.setPressed(moveBody ? back : (walk & WALK_BACK) != 0);
            o.leftKey.setPressed(moveBody ? left : (walk & WALK_LEFT) != 0);
            o.rightKey.setPressed(moveBody ? right : (walk & WALK_RIGHT) != 0);
            o.jumpKey.setPressed(moveBody ? up : (walk & WALK_JUMP) != 0);
            o.sneakKey.setPressed(moveBody ? down : (walk & WALK_SNEAK) != 0);
            o.sprintKey.setPressed(moveBody ? sprint : (walk & WALK_SPRINT) != 0);
            o.attackKey.setPressed(false);
            o.useKey.setPressed(false);
        }

        cam.lastX = cam.getX();
        cam.lastY = cam.getY();
        cam.lastZ = cam.getZ();

        double targetX = 0, targetY = 0, targetZ = 0;
        if (mc.currentScreen == null) {
            double ahead = (fwd ? 1 : 0) - (back ? 1 : 0);
            double side = (left ? 1 : 0) - (right ? 1 : 0);
            double rise = (up ? 1 : 0) - (down ? 1 : 0);

            double yaw = Math.toRadians(camYaw);
            double lx = -Math.sin(yaw);
            double lz = Math.cos(yaw);
            double leftX = lz;
            double leftZ = -lx;

            double step = flySpeed() * (smoothing.get() ? 0.5 : 1.0) * (sprint ? sprintMult.get() : 1.0);
            targetX = (lx * ahead + leftX * side) * step;
            targetY = rise * step * verticalSpeed.get();
            targetZ = (lz * ahead + leftZ * side) * step;
        }

        if (smoothing.get()) {
            double blend = 0.35;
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

    @Override
    public void renderOverlay(DrawContext ctx, MinecraftClient mc, float tickDelta) {
        // Rotation is now updated cleanly via wrapped deltas in preTick()
    }
}
