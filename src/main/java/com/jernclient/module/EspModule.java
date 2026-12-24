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

/** Glow-outline ESP matching the tight red player silhouette style. */
public final class EspModule extends Module implements HudOverlay {
    public static volatile EspModule active;

    private final BoolSetting players = add(new BoolSetting("PlayerESP", true));
    private final ColorSetting playerColor = add(new ColorSetting("Player Color", 0xFFFF0000));
    private final NumberSetting playerRange = add(new NumberSetting("Player Range", 64, 8, 256, 8));

    private final BoolSetting entities = add(new BoolSetting("EntityESP", true));
    private final ColorSetting entityColor = add(new ColorSetting("Entity Color", 0xFFFF9600));
    private final NumberSetting entityRange = add(new NumberSetting("Entity Range", 64, 8, 256, 8));

    private final BoolSetting items = add(new BoolSetting("ItemESP", true));
    private final ColorSetting itemColor = add(new ColorSetting("Item Color", 0xFF50C8FF));
    private final NumberSetting itemRange = add(new NumberSetting("Item Range", 64, 8, 256, 8));

    private final BoolSetting showLabels = add(new BoolSetting("Labels", false));
    private final BoolSetting showTracers = add(new BoolSetting("Tracers", false));

    public EspModule() {
        super("Entity ESP", "Highlights players, mobs, and items with a glowing outline.", Category.RENDER, false);
    }

    @Override
    protected void onEnable() {
        active = this;
    }

    @Override
    protected void onDisable() {
        if (active == this) active = null;
    }

    /** Returns the RGB outline color if this entity should glow, or -1 if not. */
    public static int glowColorFor(Entity e) {
        EspModule m = active;
        if (m == null) return -1;
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null || e == mc.player) return -1;

        int color;
        double range;
        if (e instanceof PlayerEntity && m.players.get()) {
            color = m.playerColor.rgb() & 0xFFFFFF;
            range = m.playerRange.get();
        } else if (e instanceof ItemEntity && m.items.get()) {
            color = m.itemColor.rgb() & 0xFFFFFF;
            range = m.itemRange.get();
        } else if (e instanceof MobEntity && m.entities.get()) {
            color = m.entityColor.rgb() & 0xFFFFFF;
            range = m.entityRange.get();
        } else {
            return -1;
        }

        return mc.player.squaredDistanceTo(e) <= range * range ? color : -1;
    }

    @Override
    public void renderOverlay(DrawContext ctx, MinecraftClient mc, float tickDelta) {
        if (!Gate.ok(mc) || mc.player == null || mc.world == null) return;
        if (!showLabels.get() && !showTracers.get()) return;

        Overlay3D o = Overlay3D.begin(ctx, mc, tickDelta);
        if (o == null) return;

        for (Entity e : mc.world.getEntities()) {
            int color = glowColorFor(e);
            if (color == -1) continue;

            int argb = 0xFF000000 | color;
            if (showTracers.get()) {
                o.tracer("Center", e.getX(), e.getY() + e.getHeight() * 0.5, e.getZ(), Theme.alpha(argb, 0.65f), 1);
            }
            if (showLabels.get()) {
                int dist = (int) Math.sqrt(mc.player.squaredDistanceTo(e));
                o.label(e.getName().getString() + " " + dist + "m", e.getX(), e.getY() + e.getHeight() + 0.3, e.getZ(), argb, 1.0f);
            }
        }
    }
}
