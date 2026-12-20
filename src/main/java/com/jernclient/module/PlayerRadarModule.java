package com.jernclient.module;

import com.jernclient.basefinder.BaseFinder;
import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import com.jernclient.hud.HudModule;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.entity.player.PlayerEntity;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Shows other players the game is already tracking around you. */
public final class PlayerRadarModule extends HudModule {
    private final NumberSetting size = add(new NumberSetting("Size", 90, 60, 160, 2));
    private final NumberSetting range = add(new NumberSetting("Range (blocks)", 96, 32, 256, 8));
    private final BoolSetting rotate = add(new BoolSetting("Rotate with view", true));
    private final BoolSetting names = add(new BoolSetting("Name list", true));

    public PlayerRadarModule() {
        super("Player Radar", "Radar of other players the game already knows about near you.",
              false, "Bottom Right", 4, 50);
    }

    private List<PlayerEntity> others(MinecraftClient mc) {
        List<PlayerEntity> out = new ArrayList<>();
        if (mc.world == null || mc.player == null) return out;
        for (PlayerEntity p : mc.world.getPlayers()) {
            if (p != mc.player) out.add(p);
        }
        double px = mc.player.getX(), pz = mc.player.getZ();
        out.sort(Comparator.comparingDouble(p -> (p.getX() - px) * (p.getX() - px) + (p.getZ() - pz) * (p.getZ() - pz)));
        return out;
    }

    private int listLines(MinecraftClient mc) { return names.get() ? Math.min(5, others(mc).size()) : 0; }

    @Override protected int hudWidth(MinecraftClient mc) { return size.intValue() + 6 + (names.get() ? 70 : 0); }

    @Override protected int hudHeight(MinecraftClient mc) {
        return size.intValue() + 17 + (names.get() ? 0 : 0);
    }

    @Override protected void drawHud(DrawContext ctx, MinecraftClient mc, int x, int y) {
        int w = hudWidth(mc);
        Gfx.hudBox(ctx, x, y, w, hudHeight(mc));
        List<PlayerEntity> list = others(mc);
        Gfx.text(ctx, "PLAYERS", x + 4, y + 4, Theme.ELECTRIC);
        Gfx.textRight(ctx, String.valueOf(list.size()), x + w - 4, y + 4, Theme.MUTED);
        if (mc.player == null) return;

        int s = size.intValue();
        int mx0 = x + 3, my0 = y + 15;
        Gfx.rect(ctx, mx0, my0, s, s, Theme.alpha(Theme.BG_MAIN, 0.9f));
        Gfx.border(ctx, mx0, my0, s, s, Theme.BORDER);
        Gfx.rect(ctx, mx0 + s / 2, my0 + 1, 1, s - 2, Theme.alpha(Theme.BORDER, 0.8f));
        Gfx.rect(ctx, mx0 + 1, my0 + s / 2, s - 2, 1, Theme.alpha(Theme.BORDER, 0.8f));

        double yaw = Math.toRadians(mc.player.getYaw());
        double fx = -Math.sin(yaw), fz = Math.cos(yaw);   // forward
        double rx = -Math.cos(yaw), rz = -Math.sin(yaw);  // right
        double scale = (s / 2.0 - 3) / range.get();
        double px = mc.player.getX(), pz = mc.player.getZ();

        int shown = 0;
        for (PlayerEntity p : list) {
            double dx = p.getX() - px, dz = p.getZ() - pz;
            double sx, sy;
            if (rotate.get()) {
                sx = dx * rx + dz * rz;
                sy = -(dx * fx + dz * fz);
            } else {
                sx = dx;
                sy = dz;
            }
            double d = Math.sqrt(sx * sx + sy * sy);
            boolean far = d > range.get();
            if (far) { sx = sx / d * range.get(); sy = sy / d * range.get(); }
            int dotX = mx0 + s / 2 + (int) Math.round(sx * scale);
            int dotY = my0 + s / 2 + (int) Math.round(sy * scale);
            int col = far ? Theme.alpha(Theme.BRIGHT, 0.5f) : Theme.BRIGHT;
            Gfx.rect(ctx, dotX - 1, dotY - 1, 3, 3, col);

            if (names.get() && shown < 5) {
                double dist = Math.sqrt(dx * dx + dz * dz);
                String line = p.getName().getString() + " " + BaseFinder.fmtDist(dist);
                Gfx.text(ctx, line, mx0 + s + 4, my0 + 2 + shown * 10, Theme.WHITE);
                shown++;
            }
        }
        // you, at the centre
        int cx = mx0 + s / 2, cy = my0 + s / 2;
        Gfx.rect(ctx, cx - 1, cy - 1, 3, 3, Theme.WHITE);
        if (!rotate.get()) {
            Gfx.rect(ctx, cx + (int) Math.round(fx * 4), cy + (int) Math.round(fz * 4), 1, 1, Theme.ELECTRIC);
        } else {
            Gfx.rect(ctx, cx, cy - 4, 1, 1, Theme.ELECTRIC);
        }
    }
}
