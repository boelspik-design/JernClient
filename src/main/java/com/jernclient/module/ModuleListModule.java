package com.jernclient.module;

import com.jernclient.core.Module;
import com.jernclient.core.ModuleManager;
import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import com.jernclient.hud.HudModule;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class ModuleListModule extends HudModule {
    public ModuleListModule() {
        super("Module List", "Lists your enabled modules.", true, "Top Right", 4, 4);
    }

    private List<Module> active() {
        List<Module> out = new ArrayList<>();
        for (Module m : ModuleManager.all()) if (m.enabled() && m != this) out.add(m);
        out.sort(Comparator.comparingInt((Module m) -> Gfx.width(m.name())).reversed());
        return out;
    }

    @Override protected int hudWidth(MinecraftClient mc) {
        int w = 0;
        for (Module m : active()) w = Math.max(w, Gfx.width(m.name()));
        return w == 0 ? 0 : w + 12;
    }

    @Override protected int hudHeight(MinecraftClient mc) {
        int n = active().size();
        return n == 0 ? 0 : n * 11 + 3;
    }

    @Override protected void drawHud(DrawContext ctx, MinecraftClient mc, int x, int y) {
        Gfx.hudBox(ctx, x, y, hudWidth(mc), hudHeight(mc));
        int ly = y + 3;
        for (Module m : active()) {
            Gfx.rect(ctx, x + 1, ly, 2, 10, Theme.ELECTRIC);
            Gfx.text(ctx, m.name(), x + 7, ly + 1, Theme.WHITE);
            ly += 11;
        }
    }
}
