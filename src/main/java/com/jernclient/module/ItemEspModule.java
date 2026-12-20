package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.gui.Theme;
import com.jernclient.render.EspStyle;
import com.jernclient.render.Gate;
import com.jernclient.render.HudOverlay;
import com.jernclient.render.Overlay3D;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Outlines dropped items. */
public final class ItemEspModule extends Module implements HudOverlay {
    private final NumberSetting range = add(new NumberSetting("Range (blocks)", 48, 8, 128, 4));
    private final EspStyle style = new EspStyle(this, 0xFFE14D, true, false);

    public ItemEspModule() {
        super("Item ESP", "Outlines dropped items, through walls. Singleplayer only.", Category.RENDER, false);
    }

    @Override public void renderOverlay(DrawContext ctx, MinecraftClient mc, float delta) {
        if (!Gate.ok(mc)) return;
        Overlay3D o = Overlay3D.begin(ctx, mc, delta);
        if (o == null) return;
        List<ItemEntity> list = new ArrayList<>();
        for (Entity e : mc.world.getEntities()) {
            if (e instanceof ItemEntity ie && mc.player.distanceTo(ie) <= range.get()) list.add(ie);
        }
        list.sort(Comparator.comparingDouble(e -> mc.player.distanceTo(e)));
        int col = 0xFF000000 | style.color.rgb(), w = style.width.intValue();
        for (int i = 0; i < Math.min(list.size(), style.maxTargets.intValue()); i++) {
            ItemEntity e = list.get(i);
            Vec3d p = e.getLerpedPos(delta);
            double hw = 0.25, h = 0.5;
            if (style.outline.get()) o.box(p.x - hw, p.y, p.z - hw, p.x + hw, p.y + h, p.z + hw, col, w);
            if (style.tracer.get()) o.tracer(style.origin.get(), p.x, p.y + h / 2, p.z, Theme.alpha(col, 0.85f), w);
        }
    }
}
