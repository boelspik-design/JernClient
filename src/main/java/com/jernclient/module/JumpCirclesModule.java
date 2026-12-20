package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.gui.Theme;
import com.jernclient.render.HudOverlay;
import com.jernclient.render.Overlay3D;
import com.jernclient.setting.ColorSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

import java.util.ArrayList;
import java.util.List;

/** An expanding ring on the ground each time you jump. */
public final class JumpCirclesModule extends Module implements HudOverlay {
    private record Circle(double x, double y, double z, long start) {}

    private final ColorSetting color = add(new ColorSetting("Color", 0x00BFFF));
    private final NumberSetting duration = add(new NumberSetting("Duration (ms)", 800, 300, 2000, 100));
    private final NumberSetting size = add(new NumberSetting("Size", 2.0, 0.5, 4.0, 0.25));
    private final List<Circle> circles = new ArrayList<>();
    private boolean wasGround = true;

    public JumpCirclesModule() {
        super("Jump Circles", "Draws an expanding ring on the ground when you jump.", Category.VISUALS, false);
    }

    @Override public void renderOverlay(DrawContext ctx, MinecraftClient mc, float delta) {
        if (mc.player == null || mc.world == null) return;
        long now = System.currentTimeMillis();
        boolean g = mc.player.isOnGround();
        if (wasGround && !g && mc.player.getVelocity().y > 0.2) {
            circles.add(new Circle(mc.player.getX(), mc.player.getY(), mc.player.getZ(), now));
        }
        wasGround = g;
        circles.removeIf(c -> now - c.start() > duration.get());
        if (circles.isEmpty()) return;
        Overlay3D o = Overlay3D.begin(ctx, mc, delta);
        if (o == null) return;
        int segs = 32;
        for (Circle c : circles) {
            float t = (now - c.start()) / duration.floatValue();
            double r = 0.3 + t * size.get();
            int col = Theme.alpha(0xFF000000 | color.rgb(), 1f - t);
            for (int i = 0; i < segs; i++) {
                double a0 = 2 * Math.PI * i / segs, a1 = 2 * Math.PI * (i + 1) / segs;
                o.line3(c.x() + Math.cos(a0) * r, c.y() + 0.02, c.z() + Math.sin(a0) * r,
                        c.x() + Math.cos(a1) * r, c.y() + 0.02, c.z() + Math.sin(a1) * r, col, 2);
            }
        }
    }
}
