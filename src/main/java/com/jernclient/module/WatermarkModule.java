package com.jernclient.module;

import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import com.jernclient.hud.HudModule;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

public final class WatermarkModule extends HudModule {
    public WatermarkModule() {
        super("Watermark", "JernClient logo and branding on the HUD.", true, "Top Left", 4, 4);
    }

    @Override protected int hudWidth(MinecraftClient mc) { return 4 + 18 + 6 + Gfx.width("PREMIUM EDITION") + 6; }
    @Override protected int hudHeight(MinecraftClient mc) { return 26; }

    @Override protected void drawHud(DrawContext ctx, MinecraftClient mc, int x, int y) {
        Gfx.hudBox(ctx, x, y, hudWidth(mc), hudHeight(mc));
        Gfx.logo(ctx, x + 4, y + 5, 16);
        int tx = x + 4 + 18 + 4;
        Gfx.text(ctx, "JERN", tx, y + 4, Theme.WHITE);
        Gfx.text(ctx, "CLIENT", tx + Gfx.width("JERN"), y + 4, Theme.ELECTRIC);
        Gfx.text(ctx, "PREMIUM EDITION", tx, y + 14, Theme.MUTED);
    }
}
