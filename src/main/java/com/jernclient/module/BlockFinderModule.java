package com.jernclient.module;

import com.jernclient.basefinder.BaseFinder;
import com.jernclient.basefinder.BlockFinder;
import com.jernclient.core.Category;
import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import com.jernclient.hud.HudModule;
import com.jernclient.setting.ModeSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class BlockFinderModule extends HudModule {
    private final ModeSetting target = add(new ModeSetting("Target", "Diamond", BlockFinder.TARGETS));
    private final NumberSetting radius = add(new NumberSetting("Radius (chunks)", 4, 1, 8, 1));
    private final NumberSetting maxEntries = add(new NumberSetting("Entries", 5, 3, 10, 1));

    public BlockFinderModule() {
        super("Block Finder", "Finds ores, spawners or amethyst in loaded chunks and groups them into veins.",
              Category.BASE_FINDING, false, "Top Left", 4, 190);
    }

    @Override public void onTick(MinecraftClient mc) {
        BlockFinder.tick(mc, target.get(), radius.intValue());
    }

    private List<String> lines(MinecraftClient mc) {
        List<String> out = new ArrayList<>();
        if (mc.player == null) return out;
        double px = mc.player.getX(), pz = mc.player.getZ();
        List<BlockFinder.Vein> veins = new ArrayList<>(BlockFinder.veins());
        if (veins.isEmpty()) {
            out.add(BlockFinder.scanning() ? "Scanning..." : "None within " + radius.intValue() + " chunks");
            return out;
        }
        veins.sort(Comparator.comparingDouble(v -> (v.x() - px) * (v.x() - px) + (v.z() - pz) * (v.z() - pz)));
        for (int i = 0; i < Math.min(maxEntries.intValue(), veins.size()); i++) {
            BlockFinder.Vein v = veins.get(i);
            double dx = v.x() - px, dz = v.z() - pz;
            out.add("x" + v.count() + "  " + BaseFinder.compass(dx, dz) + " "
                    + BaseFinder.fmtDist(Math.sqrt(dx * dx + dz * dz)) + "  y " + v.y());
        }
        return out;
    }

    @Override protected int hudWidth(MinecraftClient mc) {
        int w = Gfx.width("BLOCK FINDER  " + target.get());
        for (String s : lines(mc)) w = Math.max(w, Gfx.width(s));
        return w + 12;
    }

    @Override protected int hudHeight(MinecraftClient mc) { return (lines(mc).size() + 1) * 10 + 7; }

    @Override protected void drawHud(DrawContext ctx, MinecraftClient mc, int x, int y) {
        Gfx.hudBox(ctx, x, y, hudWidth(mc), hudHeight(mc));
        Gfx.text(ctx, "BLOCK FINDER", x + 6, y + 4, Theme.ELECTRIC);
        Gfx.text(ctx, target.get(), x + 6 + Gfx.width("BLOCK FINDER  "), y + 4, Theme.WHITE);
        int ly = y + 15;
        for (String s : lines(mc)) {
            Gfx.text(ctx, s, x + 6, ly, Theme.WHITE);
            ly += 10;
        }
    }
}
