package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.gui.Theme;
import com.jernclient.render.EspStyle;
import com.jernclient.render.Gate;
import com.jernclient.render.HudOverlay;
import com.jernclient.render.Overlay3D;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.ColorSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.mob.Monster;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Outlines hostile and passive mobs in your singleplayer world. */
public final class EspModule extends Module implements HudOverlay {
    private final BoolSetting hostile = add(new BoolSetting("Hostile mobs", true));
    private final BoolSetting passive = add(new BoolSetting("Passive mobs", false));
    private final NumberSetting range = add(new NumberSetting("Range (blocks)", 48, 8, 128, 4));
    private final EspStyle style = new EspStyle(this, 0xFF4D4D, true, false);
    private final ColorSetting passiveColor = add(new ColorSetting("Passive color", 0x4DFF88));

    public EspModule() {
        super("ESP", "Outlines mobs around you, through walls. Singleplayer only.", Category.RENDER, false);
    }

    @Override public void renderOverlay(DrawContext ctx, MinecraftClient mc, float delta) {
        if (!Gate.ok(mc)) return;
        Overlay3D o = Overlay3D.begin(ctx, mc, delta);
        if (o == null) return;
        List<LivingEntity> list = new ArrayList<>();
        for (Entity e : mc.world.getEntities()) {
            if (!(e instanceof LivingEntity le) || le == mc.player || le instanceof PlayerEntity || !le.isAlive()) continue;
            if (mc.player.distanceTo(le) > range.get()) continue;
            if (le instanceof Monster ? hostile.get() : passive.get()) list.add(le);
        }
        list.sort(Comparator.comparingDouble(e -> mc.player.distanceTo(e)));
        int w = style.width.intValue();
        for (int i = 0; i < Math.min(list.size(), style.maxTargets.intValue()); i++) {
            LivingEntity e = list.get(i);
            int rgb = e instanceof Monster ? style.color.rgb() : passiveColor.rgb();
            int col = 0xFF000000 | rgb;
            Vec3d p = e.getLerpedPos(delta);
            double hw = e.getWidth() / 2.0, h = e.getHeight();
            if (style.outline.get()) o.box(p.x - hw, p.y, p.z - hw, p.x + hw, p.y + h, p.z + hw, col, w);
            if (style.tracer.get()) o.tracer(style.origin.get(), p.x, p.y + h / 2, p.z, Theme.alpha(col, 0.85f), w);
        }
    }
}
