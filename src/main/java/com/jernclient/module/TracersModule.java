package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.gui.Theme;
import com.jernclient.render.Gate;
import com.jernclient.render.HudOverlay;
import com.jernclient.render.Overlay3D;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.ColorSetting;
import com.jernclient.setting.ModeSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.mob.Monster;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Lines from your screen to nearby mobs and items. */
public final class TracersModule extends Module implements HudOverlay {
    private final BoolSetting hostile = add(new BoolSetting("Hostile mobs", true));
    private final BoolSetting passive = add(new BoolSetting("Passive mobs", false));
    private final BoolSetting items = add(new BoolSetting("Items", false));
    private final BoolSetting byType = add(new BoolSetting("Color by type", true));
    private final ColorSetting color = add(new ColorSetting("Color", 0x00BFFF));
    private final NumberSetting width = add(new NumberSetting("Line width", 1, 1, 3, 1));
    private final ModeSetting origin = add(new ModeSetting("Tracer from", "Crosshair", "Crosshair", "Bottom", "Top"));
    private final NumberSetting range = add(new NumberSetting("Range (blocks)", 48, 8, 128, 4));

    public TracersModule() {
        super("Tracers", "Draws lines to mobs and items around you. Singleplayer only.", Category.RENDER, false);
    }

    @Override public void renderOverlay(DrawContext ctx, MinecraftClient mc, float delta) {
        if (!Gate.ok(mc)) return;
        Overlay3D o = Overlay3D.begin(ctx, mc, delta);
        if (o == null) return;
        List<Entity> list = new ArrayList<>();
        for (Entity e : mc.world.getEntities()) {
            if (e == mc.player || e instanceof PlayerEntity || mc.player.distanceTo(e) > range.get()) continue;
            if (e instanceof ItemEntity) { if (items.get()) list.add(e); }
            else if (e instanceof LivingEntity le && le.isAlive()) {
                if (le instanceof Monster ? hostile.get() : passive.get()) list.add(e);
            }
        }
        list.sort(Comparator.comparingDouble(e -> mc.player.distanceTo(e)));
        for (int i = 0; i < Math.min(list.size(), 40); i++) {
            Entity e = list.get(i);
            int rgb = !byType.get() ? color.rgb()
                    : e instanceof ItemEntity ? 0xFFE14D
                    : e instanceof Monster ? 0xFF4D4D : 0x4DFF88;
            Vec3d p = e.getLerpedPos(delta);
            o.tracer(origin.get(), p.x, p.y + e.getHeight() / 2, p.z, Theme.alpha(0xFF000000 | rgb, 0.9f), width.intValue());
        }
    }
}
