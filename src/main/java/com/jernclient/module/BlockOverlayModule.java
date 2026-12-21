package com.jernclient.module;

import com.jernclient.anim.Anim;
import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.render.HudOverlay;
import com.jernclient.render.Overlay3D;
import com.jernclient.setting.ColorSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;

/** Smoothly fades and eases the outline between targeted blocks. */
public final class BlockOverlayModule extends Module implements HudOverlay {
    private final ColorSetting color = add(new ColorSetting("Color", 0x00BFFF));
    private final NumberSetting width = add(new NumberSetting("Line width", 2, 1, 3, 1));

    private final Anim opacity = new Anim(0f, 18f);
    private final Anim x = new Anim(0f, 24f);
    private final Anim y = new Anim(0f, 24f);
    private final Anim z = new Anim(0f, 24f);
    private BlockPos lastBlock;

    public BlockOverlayModule() {
        super("Block Overlay", "Highlights the block you are looking at with a smooth outline.", Category.VISUALS, false);
    }

    @Override
    public void renderOverlay(DrawContext ctx, MinecraftClient mc, float delta) {
        if (mc.world == null || mc.player == null) return;

        if (mc.crosshairTarget instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK) {
            BlockPos target = hit.getBlockPos();
            if (lastBlock == null) {
                x.snap(target.getX());
                y.snap(target.getY());
                z.snap(target.getZ());
            }
            lastBlock = target;
            x.set(target.getX());
            y.set(target.getY());
            z.set(target.getZ());
            opacity.set(1f);
        } else {
            opacity.set(0f);
        }

        float alpha = opacity.get();
        if (alpha < 0.015f) {
            lastBlock = null;
            return;
        }
        if (lastBlock == null) return;

        Overlay3D overlay = Overlay3D.begin(ctx, mc, delta);
        if (overlay == null) return;

        int a = Math.max(0, Math.min(255, Math.round(alpha * 255f)));
        int argb = (a << 24) | color.rgb();
        overlay.box(x.get(), y.get(), z.get(), x.get() + 1, y.get() + 1, z.get() + 1,
                argb, width.intValue());
        if (alpha < 0.02f) lastBlock = null;
    }

    @Override
    protected void onDisable() {
        opacity.snap(0f);
        lastBlock = null;
    }
}
