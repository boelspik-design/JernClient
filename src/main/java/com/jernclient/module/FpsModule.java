package com.jernclient.module;

import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import com.jernclient.hud.HudModule;
import com.jernclient.perf.PerfMonitor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

public final class FpsModule extends HudModule {
    public FpsModule() {
        super("FPS", "Shows your current frames per second.", true, "Top Left", 4, 34);
    }

    private String label() { return "FPS " + PerfMonitor.fps(); }

    @Override protected int hudWidth(MinecraftClient mc) { return Gfx.width(label()) + 10; }
    @Override protected int hudHeight(MinecraftClient mc) { return 15; }

    @Override protected void drawHud(DrawContext ctx, MinecraftClient mc, int x, int y) {
        Gfx.hudBox(ctx, x, y, hudWidth(mc), hudHeight(mc));
        Gfx.text(ctx, "FPS", x + 5, y + 4, Theme.ELECTRIC);
        Gfx.text(ctx, String.valueOf(PerfMonitor.fps()), x + 5 + Gfx.width("FPS "), y + 4, Theme.WHITE);
    }
}
