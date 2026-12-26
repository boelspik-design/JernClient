package com.jernclient.module;

import com.jernclient.core.Module;
import com.jernclient.core.ModuleManager;
import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import com.jernclient.hud.HudModule;
import com.jernclient.setting.BoolSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Lists enabled modules (classic card in Jern Electric, stacked right-aligned rows in Jern Cleen). */
public final class ModuleListModule extends HudModule {
    private static final int ROW_H = 11;

    private final BoolSetting uppercase = add(new BoolSetting("Uppercase (Cleen)", true));
    private final BoolSetting sideBar = add(new BoolSetting("Edge bar (Cleen)", true));

    private record Entry(String label, int width) {}

    public ModuleListModule() {
        super("Module List", "Lists your enabled modules.", true, "Top Right", 4, 4);
    }

    private List<Entry> entries(boolean upper) {
        List<Entry> out = new ArrayList<>();
        for (Module m : ModuleManager.all()) {
            if (!m.enabled() || m == this) continue;
            String raw = m.name();
            if (raw == null || raw.isEmpty()) continue;
            String label = upper ? raw.toUpperCase(Locale.ROOT) : raw;
            out.add(new Entry(label, Gfx.width(label)));
        }
        out.sort(Comparator.comparingInt(Entry::width).reversed()
                .thenComparing(Entry::label, String.CASE_INSENSITIVE_ORDER));
        return out;
    }

    private static boolean useCleenLayout() {
        return Theme.blend() >= 0.5f;
    }

    @Override
    protected int hudWidth(MinecraftClient mc) {
        boolean cleen = useCleenLayout();
        List<Entry> list = entries(cleen && uppercase.get());
        if (list.isEmpty()) return 0;
        int maxW = list.get(0).width;
        return cleen ? maxW + (sideBar.get() ? 10 : 8) : maxW + 12;
    }

    @Override
    protected int hudHeight(MinecraftClient mc) {
        int n = entries(false).size();
        if (n == 0) return 0;
        return useCleenLayout() ? n * ROW_H : n * ROW_H + 3;
    }

    @Override
    protected void drawHud(DrawContext ctx, MinecraftClient mc, int x, int y) {
        float b = Theme.blend();
        if (b < 0.5f) {
            float fade = 1f - b * 2f;
            if (fade <= 0.04f) return;
            drawElectric(ctx, x, y, fade);
        } else {
            float fade = (b - 0.5f) * 2f;
            if (fade <= 0.04f) return;
            drawCleen(ctx, x, y, fade);
        }
    }

    private void drawElectric(DrawContext ctx, int x, int y, float fade) {
        List<Entry> list = entries(false);
        if (list.isEmpty()) return;

        int w = list.get(0).width + 12;
        int h = list.size() * ROW_H + 3;

        if (fade >= 0.99f) {
            Gfx.hudBox(ctx, x, y, w, h);
        } else {
            Gfx.bubbleCard(ctx, x, y, w, h, 10,
                    Theme.alpha(Theme.BG_SECOND, 0.84f * fade),
                    Theme.alpha(Theme.ELECTRIC, fade));
        }

        int barCol = Theme.alpha(Theme.ELECTRIC, fade);
        int textCol = Theme.alpha(Theme.WHITE, fade);
        int ly = y + 3;
        for (Entry e : list) {
            Gfx.rect(ctx, x + 1, ly, 2, 10, barCol);
            Gfx.text(ctx, e.label, x + 7, ly + 1, textCol);
            ly += ROW_H;
        }
    }

    private void drawCleen(DrawContext ctx, int x, int y, float fade) {
        List<Entry> list = entries(uppercase.get());
        if (list.isEmpty()) return;

        boolean bar = sideBar.get();
        int padExtra = bar ? 10 : 8;
        int right = x + list.get(0).width + padExtra;
        int count = list.size();

        int bg = Theme.alpha(Theme.cardBg(0.92f), fade);
        int textRight = right - (bar ? 5 : 4);
        int ly = y;

        for (int i = 0; i < count; i++) {
            Entry e = list.get(i);
            int rowW = e.width + padExtra;
            int rowX = right - rowW;

            // Non-overlapping fill keeps translucent obsidian even with a soft 1px left bevel
            Gfx.rect(ctx, rowX + 1, ly, rowW - 1, ROW_H, bg);
            Gfx.rect(ctx, rowX, ly + 1, 1, ROW_H - 2, bg);

            float grad = count <= 1 ? 0f : (i / (float) (count - 1)) * 0.25f;
            int tint = Theme.lerp(Theme.WHITE, Theme.SILVER, grad);

            if (bar) {
                Gfx.rect(ctx, right - 2, ly + 1, 2, ROW_H - 2, Theme.alpha(tint, fade * 0.95f));
            }
            Gfx.textRight(ctx, e.label, textRight, ly + 2, Theme.alpha(tint, fade));
            ly += ROW_H;
        }
    }
}
