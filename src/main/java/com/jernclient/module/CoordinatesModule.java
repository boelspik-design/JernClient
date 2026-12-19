package com.jernclient.module;

import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import com.jernclient.hud.HudModule;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.util.math.BlockPos;

public final class CoordinatesModule extends HudModule {
    public CoordinatesModule() {
        super("Coordinates", "Shows your block position and facing direction.", false, "Top Left", 4, 53);
    }

    private String coords(MinecraftClient mc) {
        BlockPos p = mc.player.getBlockPos();
        return p.getX() + " " + p.getY() + " " + p.getZ();
    }

    private String facing(MinecraftClient mc) {
        return mc.player.getHorizontalFacing().asString();
    }

    @Override protected int hudWidth(MinecraftClient mc) {
        if (mc.player == null) return 0;
        return Math.max(Gfx.width("XYZ " + coords(mc)), Gfx.width("Facing " + facing(mc))) + 10;
    }

    @Override protected int hudHeight(MinecraftClient mc) { return mc.player == null ? 0 : 26; }

    @Override protected void drawHud(DrawContext ctx, MinecraftClient mc, int x, int y) {
        Gfx.hudBox(ctx, x, y, hudWidth(mc), hudHeight(mc));
        Gfx.text(ctx, "XYZ", x + 5, y + 4, Theme.ELECTRIC);
        Gfx.text(ctx, coords(mc), x + 5 + Gfx.width("XYZ "), y + 4, Theme.WHITE);
        Gfx.text(ctx, "Facing", x + 5, y + 14, Theme.ELECTRIC);
        Gfx.text(ctx, facing(mc), x + 5 + Gfx.width("Facing "), y + 14, Theme.SILVER);
    }
}
