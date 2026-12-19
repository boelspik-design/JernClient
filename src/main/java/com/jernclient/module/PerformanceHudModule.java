package com.jernclient.module;

import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import com.jernclient.hud.HudModule;
import com.jernclient.perf.PerfMonitor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

import java.util.Locale;

public final class PerformanceHudModule extends HudModule {
    public PerformanceHudModule() {
        super("Performance", "Frame time, 1% low FPS and memory usage.", false, "Top Left", 4, 83);
    }

    private String[] values() {
        return new String[] {
            String.format(Locale.ROOT, "%.1f ms", PerfMonitor.avgFrameMs()),
            PerfMonitor.onePercentLowFps() + " fps",
            PerfMonitor.usedMemoryMb() + "/" + PerfMonitor.maxMemoryMb() + " MB"
        };
    }

    private static final String[] LABELS = {"Frame", "1% low", "Mem"};

    @Override protected int hudWidth(MinecraftClient mc) {
        String[] v = values();
        int w = 0;
        for (int i = 0; i < v.length; i++) w = Math.max(w, Gfx.width(LABELS[i] + " ") + Gfx.width(v[i]));
        return w + 10;
    }

    @Override protected int hudHeight(MinecraftClient mc) { return 3 * 10 + 6; }

    @Override protected void drawHud(DrawContext ctx, MinecraftClient mc, int x, int y) {
        Gfx.hudBox(ctx, x, y, hudWidth(mc), hudHeight(mc));
        String[] v = values();
        for (int i = 0; i < v.length; i++) {
            int ly = y + 4 + i * 10;
            Gfx.text(ctx, LABELS[i], x + 5, ly, Theme.ELECTRIC);
            Gfx.text(ctx, v[i], x + 5 + Gfx.width(LABELS[i] + " "), ly, Theme.WHITE);
        }
    }
}
