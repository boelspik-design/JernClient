package com.jernclient.module;

import com.jernclient.anim.Anim;
import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import com.jernclient.hud.HudModule;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

public final class KeystrokesModule extends HudModule {
    private static final int K = 16, GAP = 2;
    private final Anim[] anims = {new Anim(0, 22f), new Anim(0, 22f), new Anim(0, 22f), new Anim(0, 22f), new Anim(0, 22f)};

    public KeystrokesModule() {
        super("Keystrokes", "Shows WASD and jump key state.", false, "Top Right", 4, 120);
    }

    @Override protected int hudWidth(MinecraftClient mc) { return 3 * K + 2 * GAP; }
    @Override protected int hudHeight(MinecraftClient mc) { return 2 * K + 2 * GAP + 10; }

    private void key(DrawContext ctx, int i, boolean down, String label, int x, int y, int w, int h) {
        anims[i].set(down ? 1f : 0f);
        float t = anims[i].get();
        Gfx.rect(ctx, x, y, w, h, Theme.lerp(Theme.alpha(Theme.BG_SECOND, 0.78f), Theme.alpha(Theme.ELECTRIC, 0.85f), t));
        Gfx.border(ctx, x, y, w, h, Theme.lerp(Theme.BORDER, Theme.BRIGHT, t));
        if (!label.isEmpty()) Gfx.textCentered(ctx, label, x + w / 2, y + (h - 8) / 2, Theme.lerp(Theme.WHITE, Theme.BG_MAIN, t));
    }

    @Override protected void drawHud(DrawContext ctx, MinecraftClient mc, int x, int y) {
        var o = mc.options;
        key(ctx, 0, o.forwardKey.isPressed(), "W", x + K + GAP, y, K, K);
        key(ctx, 1, o.leftKey.isPressed(), "A", x, y + K + GAP, K, K);
        key(ctx, 2, o.backKey.isPressed(), "S", x + K + GAP, y + K + GAP, K, K);
        key(ctx, 3, o.rightKey.isPressed(), "D", x + 2 * (K + GAP), y + K + GAP, K, K);
        key(ctx, 4, o.jumpKey.isPressed(), "", x, y + 2 * (K + GAP), hudWidth(mc), 10);
    }
}
