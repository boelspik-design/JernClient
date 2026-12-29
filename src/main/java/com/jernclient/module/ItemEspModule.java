package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.gui.Theme;
import com.jernclient.render.EspStyle;
import com.jernclient.render.HudOverlay;
import com.jernclient.render.Overlay3D;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Outlines dropped items with a double-border silhouette (cyan inner + black outer). */
public final class ItemEspModule extends Module implements HudOverlay {
    public static volatile ItemEspModule instance;

    private static final int DEFAULT_CYAN = 0x38B5FA;
    private static final int OUTER_BLACK = 0x050508;

    private final NumberSetting range = add(new NumberSetting("Range (blocks)", 48, 8, 128, 4));
    private final BoolSetting silhouette = add(new BoolSetting("Silhouette", true));
    private final NumberSetting innerWidth = add(new NumberSetting("Inner Width", 2.0, 0.5, 4.0, 0.5));
    private final NumberSetting outerWidth = add(new NumberSetting("Outer Width", 1.0, 0.0, 3.0, 0.5));
    private final NumberSetting fillAlpha = add(new NumberSetting("Fill Alpha", 0.0, 0.0, 0.6, 0.05));
    private final BoolSetting boxFallback = add(new BoolSetting("Box Fallback", false));
    private final EspStyle style = new EspStyle(this, DEFAULT_CYAN, true, false);

    private final Set<Integer> activeIds = Collections.newSetFromMap(new ConcurrentHashMap<>());

    public ItemEspModule() {
        super("Item ESP", "Outlines dropped items, through walls.", Category.RENDER, false);
        instance = this;
    }

    @Override
    protected void onDisable() {
        activeIds.clear();
    }

    @Override
    public void renderOverlay(DrawContext ctx, MinecraftClient mc, float delta) {
        if (!enabled() || mc.world == null || mc.player == null) {
            activeIds.clear();
            return;
        }

        List<ItemEntity> targets = collectTargets(mc);
        activeIds.clear();
        for (ItemEntity e : targets) {
            activeIds.add(e.getId());
        }

        Overlay3D o = Overlay3D.begin(ctx, mc, delta);
        if (o == null) return;

        int col = 0xFF000000 | style.color.rgb();
        int w = style.width.intValue();
        boolean drawBox = style.outline.get() && (!silhouette.get() || boxFallback.get());

        for (ItemEntity e : targets) {
            Vec3d p = e.getLerpedPos(delta);
            double hw = 0.25, h = 0.5;
            if (drawBox) {
                o.box(p.x - hw, p.y, p.z - hw, p.x + hw, p.y + h, p.z + hw, col, w);
            }
            if (style.tracer.get()) {
                o.tracer(style.origin.get(), p.x, p.y + h / 2, p.z, Theme.alpha(col, 0.85f), w);
            }
        }
    }

    /** Returns the closest in-range dropped items, capped by style.maxTargets. */
    public List<ItemEntity> collectTargets(MinecraftClient mc) {
        if (!enabled() || mc.world == null || mc.player == null) {
            return List.of();
        }
        double maxRange = range.get();
        List<ItemEntity> list = new ArrayList<>();
        for (Entity e : mc.world.getEntities()) {
            if (e instanceof ItemEntity ie && mc.player.distanceTo(ie) <= maxRange) {
                list.add(ie);
            }
        }
        list.sort(Comparator.comparingDouble(e -> mc.player.distanceTo(e)));
        int limit = Math.min(list.size(), style.maxTargets.intValue());
        return list.subList(0, limit);
    }

    public boolean shouldSilhouette(Entity entity) {
        return enabled()
                && silhouette.get()
                && style.outline.get()
                && entity instanceof ItemEntity
                && activeIds.contains(entity.getId());
    }

    public int innerColorRgb() {
        return style.color.rgb();
    }

    public int outerColorRgb() {
        return OUTER_BLACK;
    }

    public float innerWidth() {
        return innerWidth.get().floatValue();
    }

    public float outerWidth() {
        return outerWidth.get().floatValue();
    }

    public float fillAlpha() {
        return fillAlpha.get().floatValue();
    }
}
