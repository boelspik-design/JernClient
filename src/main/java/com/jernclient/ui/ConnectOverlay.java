package com.jernclient.ui;

import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.multiplayer.ConnectScreen;
import net.minecraft.client.gui.widget.ClickableWidget;
import net.minecraft.client.network.ServerInfo;

/**
 * Themed "connecting to server" screen. Drawn on top of the vanilla ConnectScreen after it
 * renders, so connecting, cancelling and errors keep working exactly as in vanilla. The
 * vanilla Cancel button stays clickable; this screen only paints over it.
 */
public final class ConnectOverlay {
    private static long startedAt;

    private ConnectOverlay() {}

    public static void init() {
        ScreenEvents.AFTER_INIT.register((client, screen, w, h) -> {
            if (screen instanceof ConnectScreen) {
                startedAt = System.currentTimeMillis();
                ScreenEvents.afterRender(screen).register((s, ctx, mx, my, delta) -> draw(client, s, ctx, mx, my));
            }
        });
    }

    private static void draw(MinecraftClient mc, Screen screen, DrawContext ctx, int mx, int my) {
        int w = screen.width, h = screen.height;
        long now = System.currentTimeMillis();
        float t = Math.min(1f, (now - startedAt) / 350f);
        float ease = 1f - (1f - t) * (1f - t);

        // Deep, restrained backdrop with moving ambient light columns.
        Gfx.gradient(ctx, 0, 0, w, h, Theme.BG_MAIN, Theme.BG_SECOND);
        for (int i = 0; i < 9; i++) {
            int x = (int) ((now / 65 + i * 131) % (w + 160)) - 80;
            Gfx.rect(ctx, x, 0, 1, h, Theme.alpha(Theme.ELECTRIC, 0.025f));
        }

        int cx = w / 2, cy = h / 2 - 26 + Math.round((1f - ease) * 12);

        // Soft pulse behind the logo, plus a rotating orbit of particles.
        float pulse = 0.5f + 0.5f * (float) Math.sin(now / 520.0);
        Gfx.roundRect(ctx, cx - 39, cy - 59, 78, 78, 12,
                Theme.alpha(Theme.ELECTRIC, (0.035f + pulse * 0.035f) * ease));
        Gfx.logo(ctx, cx - 32, cy - 52, 64);
        int r = 44;
        int dots = 14;
        double phase = (now % 1900) / 1900.0;
        for (int i = 0; i < dots; i++) {
            double ang = 2 * Math.PI * i / dots - Math.PI / 2;
            double lead = ((phase * dots) - i + dots * 4) % dots;
            float a = (float) Math.max(0.10, 1.0 - lead / (dots * 0.72));
            int px = cx + (int) Math.round(Math.cos(ang) * r), py = cy - 20 + (int) Math.round(Math.sin(ang) * r);
            int dot = lead < 1.2 ? 4 : 2;
            Gfx.roundRect(ctx, px - dot / 2, py - dot / 2, dot, dot, 1, Theme.alpha(Theme.ELECTRIC, a * ease));
        }

        // title and address
        Gfx.textCentered(ctx, "CONNECTING", cx, cy + 40, Theme.alpha(Theme.WHITE, ease));
        ServerInfo info = mc.getCurrentServerEntry();
        String address = info != null && info.address != null ? info.address : "server";
        int dotsOn = (int) ((now / 400) % 4);
        Gfx.textCentered(ctx, address + ".".repeat(dotsOn), cx, cy + 54, Theme.alpha(Theme.MUTED, ease));

        // indeterminate bar
        int bw = 150, bx = cx - bw / 2, by = cy + 72;
        Gfx.roundRect(ctx, bx, by, bw, 4, 2, Theme.alpha(Theme.BORDER, 0.9f * ease));
        double cycle = (now % 1800) / 1800.0;
        double smooth = cycle < 0.5 ? cycle * 2.0 : (1.0 - cycle) * 2.0;
        int segW = 54;
        int sx = bx + (int) Math.round((bw - segW) * smooth);
        Gfx.roundRect(ctx, sx, by, segW, 4, 2, Theme.alpha(Theme.ELECTRIC, ease));

        Gfx.textCentered(ctx, "JERNCLIENT PREMIUM", cx, h - 16, Theme.alpha(Theme.MUTED, 0.8f * ease));

        // paint over the vanilla Cancel button with a themed one (the real button underneath still handles the click)
        for (ClickableWidget wd : Screens.getButtons(screen)) {
            int bx0 = wd.getX(), by0 = wd.getY(), bw0 = wd.getWidth(), bh0 = wd.getHeight();
            boolean hov = Gfx.in(mx, my, bx0, by0, bw0, bh0);
            Gfx.roundRect(ctx, bx0 + 38, by0 + 1, bw0 - 76, bh0 - 2, 5, hov ? Theme.BRIGHT : Theme.BORDER);
            Gfx.roundRect(ctx, bx0 + 39, by0 + 2, bw0 - 78, bh0 - 4, 4, hov ? Theme.ELEVATED : Theme.PANEL);
            Gfx.textCentered(ctx, "Cancel", bx0 + bw0 / 2, by0 + (bh0 - 8) / 2, hov ? Theme.WHITE : Theme.SILVER);
        }
    }
}
