package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.render.HudOverlay;
import com.jernclient.render.Overlay3D;
import com.jernclient.setting.ColorSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.Vec3d;

/** Outline around the entity under your crosshair. */
public final class TargetEspModule extends Module implements HudOverlay {
    private final ColorSetting color = add(new ColorSetting("Color", 0xFF4D4D));
    private final NumberSetting width = add(new NumberSetting("Line width", 2, 1, 3, 1));

    public TargetEspModule() {
        super("Target ESP", "Outlines the entity you are looking at.", Category.VISUALS, false);
    }

    @Override public void renderOverlay(DrawContext ctx, MinecraftClient mc, float delta) {
        Entity e = mc.targetedEntity;
        if (e == null || mc.world == null) return;
        Overlay3D o = Overlay3D.begin(ctx, mc, delta);
        if (o == null) return;
        Vec3d p = e.getLerpedPos(delta);
        double hw = e.getWidth() / 2.0, h = e.getHeight();
        o.box(p.x - hw, p.y, p.z - hw, p.x + hw, p.y + h, p.z + hw, 0xFF000000 | color.rgb(), width.intValue());
    }
}
