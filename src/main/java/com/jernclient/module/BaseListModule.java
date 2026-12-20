package com.jernclient.module;

import com.jernclient.basefinder.BaseFinder;
import com.jernclient.basefinder.Finding;
import com.jernclient.core.Category;
import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import com.jernclient.hud.HudModule;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

import java.util.ArrayList;
import java.util.List;

public final class BaseListModule extends HudModule {
    private final NumberSetting maxEntries = add(new NumberSetting("Max entries", 5, 3, 10, 1));
    private final BoolSetting showConf = add(new BoolSetting("Show confidence", true));

    public BaseListModule() {
        super("Base List", "Lists the best base candidates with distance and direction.",
              Category.BASE_FINDING, false, "Top Left", 4, 120);
    }

    private List<String> lines(MinecraftClient mc) {
        List<String> out = new ArrayList<>();
        if (!BaseFinder.running()) {
            out.add("Enable Base Finder");
            return out;
        }
        if (mc.player == null) return out;
        List<Finding> list = BaseFinder.findings(mc.player.getX(), mc.player.getZ());
        if (list.isEmpty()) {
            out.add("Scanning... " + BaseFinder.scannedChunks() + " chunks");
            return out;
        }
        int n = Math.min(maxEntries.intValue(), list.size());
        for (int i = 0; i < n; i++) {
            Finding f = list.get(i);
            double dx = f.cx - mc.player.getX(), dz = f.cz - mc.player.getZ();
            String conf = showConf.get() ? " " + Math.round(f.confidence * 100) + "%" : "";
            out.add(f.type + conf + "  " + BaseFinder.compass(dx, dz) + " " + BaseFinder.fmtDist(Math.sqrt(dx * dx + dz * dz)));
        }
        return out;
    }

    @Override protected int hudWidth(MinecraftClient mc) {
        int w = Gfx.width("BASES");
        for (String s : lines(mc)) w = Math.max(w, Gfx.width(s));
        return w + 12;
    }

    @Override protected int hudHeight(MinecraftClient mc) { return (lines(mc).size() + 1) * 10 + 7; }

    @Override protected void drawHud(DrawContext ctx, MinecraftClient mc, int x, int y) {
        Gfx.hudBox(ctx, x, y, hudWidth(mc), hudHeight(mc));
        Gfx.text(ctx, "BASES", x + 6, y + 4, Theme.ELECTRIC);
        int ly = y + 15;
        for (String s : lines(mc)) {
            Gfx.text(ctx, s, x + 6, ly, Theme.WHITE);
            ly += 10;
        }
    }
}
