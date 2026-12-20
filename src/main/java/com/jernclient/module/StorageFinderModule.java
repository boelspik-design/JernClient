package com.jernclient.module;

import com.jernclient.basefinder.BaseFinder;
import com.jernclient.basefinder.StorageScanner;
import com.jernclient.core.Category;
import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import com.jernclient.hud.HudModule;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class StorageFinderModule extends HudModule {
    private final NumberSetting radius = add(new NumberSetting("Radius (chunks)", 6, 1, 12, 1));
    private final NumberSetting maxEntries = add(new NumberSetting("Nearest entries", 5, 0, 10, 1));
    private int counter;

    public StorageFinderModule() {
        super("Storage Finder", "Counts and lists the storage blocks in loaded chunks (chests, barrels, shulkers...).",
              Category.BASE_FINDING, false, "Top Right", 4, 180);
    }

    @Override public void onTick(MinecraftClient mc) {
        if (counter++ % 10 == 0) StorageScanner.update(mc, radius.intValue());
    }

    private List<String> lines(MinecraftClient mc) {
        List<String> out = new ArrayList<>();
        if (mc.player == null) return out;
        boolean any = false;
        for (StorageScanner.Kind k : StorageScanner.Kind.values()) {
            int c = StorageScanner.count(k);
            if (c > 0) { out.add(k.label + "  " + c); any = true; }
        }
        if (!any) {
            out.add("No storage nearby");
            return out;
        }
        int n = maxEntries.intValue();
        if (n > 0) {
            double px = mc.player.getX(), pz = mc.player.getZ();
            List<StorageScanner.Spot> sorted = new ArrayList<>(StorageScanner.spots());
            sorted.sort(Comparator.comparingDouble(s -> (s.x() - px) * (s.x() - px) + (s.z() - pz) * (s.z() - pz)
                    + (s.y() - mc.player.getY()) * (s.y() - mc.player.getY())));
            out.add("-");
            for (int i = 0; i < Math.min(n, sorted.size()); i++) {
                StorageScanner.Spot s = sorted.get(i);
                double dx = s.x() - px, dz = s.z() - pz;
                out.add(s.kind().label.split(" ")[0] + "  " + BaseFinder.compass(dx, dz) + " "
                        + BaseFinder.fmtDist(Math.sqrt(dx * dx + dz * dz)) + "  " + s.x() + ", " + s.y() + ", " + s.z());
            }
        }
        return out;
    }

    @Override protected int hudWidth(MinecraftClient mc) {
        int w = Gfx.width("STORAGE");
        for (String s : lines(mc)) w = Math.max(w, Gfx.width(s));
        return w + 12;
    }

    @Override protected int hudHeight(MinecraftClient mc) { return (lines(mc).size() + 1) * 10 + 7; }

    @Override protected void drawHud(DrawContext ctx, MinecraftClient mc, int x, int y) {
        int w = hudWidth(mc);
        Gfx.hudBox(ctx, x, y, w, hudHeight(mc));
        Gfx.text(ctx, "STORAGE", x + 6, y + 4, Theme.ELECTRIC);
        int ly = y + 15;
        for (String s : lines(mc)) {
            if (s.equals("-")) {
                Gfx.rect(ctx, x + 6, ly + 3, w - 12, 1, Theme.alpha(Theme.BORDER, 0.9f));
            } else {
                Gfx.text(ctx, s, x + 6, ly, Theme.WHITE);
            }
            ly += 10;
        }
    }
}
