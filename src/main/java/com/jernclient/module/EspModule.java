// Drop into a new EntityEspModule.java or your existing entity renderer
package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.gui.Theme;
import com.jernclient.render.Gate;
import com.jernclient.render.HudOverlay;
import com.jernclient.render.Overlay3D;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.ColorSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.player.PlayerEntity;

/** Port of Crimson's PlayerESP, EntityESP, and ItemESP using jernclient's Overlay3D. */
public final class CrimsonEntityEspModule extends Module implements HudOverlay {
    private final BoolSetting players = add(new BoolSetting("PlayerESP", true));
    private final ColorSetting playerColor = add(new ColorSetting("Player Color", 0xFFDC1E2D)); // 220, 30, 45
    private final NumberSetting playerRange = add(new NumberSetting("Player Range", 64, 8, 256, 8));

    private final BoolSetting entities = add(new BoolSetting("EntityESP", true));
    private final ColorSetting entityColor = add(new ColorSetting("Entity Color", 0xFFFF9600)); // 255, 150, 0
    private final NumberSetting entityRange = add(new NumberSetting("Entity Range", 64, 8, 256, 8));

    private final BoolSetting items = add(new BoolSetting("ItemESP", true));
    private final ColorSetting itemColor = add(new ColorSetting("Item Color", 0xFF50C8FF)); // 80, 200, 255
    private final NumberSetting itemRange = add(new NumberSetting("Item Range", 64, 8, 256, 8));

    private final BoolSetting showLabels = add(new BoolSetting("Labels", true));
    private final BoolSetting showTracers = add(new BoolSetting("Tracers", false));

    public CrimsonEntityEspModule() {
        super("Entity ESP", "Highlights players, mobs, and items (ported from Crimson).", Category.RENDER, false);
    }

    @Override
    public void renderOverlay(DrawContext ctx, MinecraftClient mc, float tickDelta) {
        if (!Gate.ok(mc) || mc.player == null || mc.world == null) return;
        Overlay3D o = Overlay3D.begin(ctx, mc, tickDelta);
        if (o == null) return;

        for (Entity e : mc.world.getEntities()) {
            if (e == mc.player) continue;

            int color = 0;
            double range = 0;
            if (e instanceof PlayerEntity && players.get()) {
                color = playerColor.rgb();
                range = playerRange.get();
            } else if (e instanceof ItemEntity && items.get()) {
                color = itemColor.rgb();
                range = itemRange.get();
            } else if (e instanceof MobEntity && entities.get()) {
                color = entityColor.rgb();
                range = entityRange.get();
            } else {
                continue;
            }

            double distSq = mc.player.squaredDistanceTo(e);
            if (distSq > range * range) continue;

            int argb = 0xFF000000 | (color & 0xFFFFFF);
            int fill = Theme.alpha(argb, 0.16f);
            o.blockEsp(
                    (int) Math.floor(e.getX() - 0.5),
                    (int) Math.floor(e.getY()),
                    (int) Math.floor(e.getZ() - 0.5),
                    true, true, true, 1.0f, fill, argb, 1
            );

            if (showTracers.get()) {
                o.tracer("Center", e.getX(), e.getY() + e.getHeight() * 0.5, e.getZ(), Theme.alpha(argb, 0.65f), 1);
            }
            if (showLabels.get()) {
                int dist = (int) Math.sqrt(distSq);
                o.label(e.getName().getString() + " " + dist + "m", e.getX(), e.getY() + e.getHeight() + 0.3, e.getZ(), argb, 1.0f);
            }
        }
    }
}
