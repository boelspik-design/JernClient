package com.jernclient.module;

import com.jernclient.basefinder.BaseFinder;
import com.jernclient.basefinder.BlockFinder;
import com.jernclient.core.Category;
import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import com.jernclient.hud.HudModule;
import com.jernclient.render.EspStyle;
import com.jernclient.render.Gate;
import com.jernclient.render.HudOverlay;
import com.jernclient.render.Overlay3D;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.ModeSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Block Finder: ores, spawners and more in loaded chunks, with outlines, tracers and a HUD list. Singleplayer only. */
public final class BlockFinderModule extends HudModule implements HudOverlay {
    private final ModeSetting target = add(new ModeSetting("Target", "Diamond", BlockFinder.TARGETS));
    private final BoolSetting showHud = add(new BoolSetting("Show in HUD", true));
    private final NumberSetting radius = add(new NumberSetting("Radius (chunks)", 4, 1, 8, 1));
    private final NumberSetting maxEntries = add(new NumberSetting("HUD entries", 5, 3, 10, 1));
    private final EspStyle style = new EspStyle(this, 0x4DFFC3);

    public BlockFinderModule() {
        super("Block Finder", "Finds ores, spawners or amethyst in loaded chunks with outlines, tracers and a vein list.",
              Category.BASE_FINDING, false, "Top Left", 4, 190);
    }

    @Override public void onTick(MinecraftClient mc) {
        if (!Gate.ok(mc)) return;
        BlockFinder.tick(mc, target.get(), radius.intValue());
    }

    @Override public void renderOverlay(DrawContext ctx, MinecraftClient mc, float tickDelta) {
        if (!Gate.ok(mc) || (!style.outline.get() && !style.tracer.get())) return;
        Overlay3D o = Overlay3D.begin(ctx, mc, tickDelta);
        if (o == null) return;
        int col = 0xFF000000 | style.color.rgb();
        int w = style.width.intValue();
        if (style.outline.get()) {
            List<int[]> pts = BlockFinder.points();
            for (int i = 0; i < Math.min(pts.size(), style.maxTargets.intValue() * 3); i++) {
                int[] p = pts.get(i);
                o.blockBox(p[0], p[1], p[2], col, w);
            }
        }
        if (style.tracer.get()) {
            List<BlockFinder.Vein> veins = new ArrayList<>(BlockFinder.veins());
            double px = mc.player.getX(), pz = mc.player.getZ();
            veins.sort(Comparator.comparingDouble(v -> (v.x() - px) * (v.x() - px) + (v.z() - pz) * (v.z() - pz)));
            for (int i = 0; i < Math.min(veins.size(), style.maxTargets.intValue()); i++) {
                BlockFinder.Vein v = veins.get(i);
                o.tracer(style.origin.get(), v.x() + .5, v.y() + .5, v.z() + .5, Theme.alpha(col, 0.85f), w);
            }
        }
    }

    private List<String> lines(MinecraftClient mc) {
        List<String> out = new ArrayList<>();
        if (mc.player == null) return out;
        if (!Gate.ok(mc)) {
            out.add(Gate.MESSAGE);
            return out;
        }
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
        if (!showHud.get()) return 0;
        int w = Gfx.width("BLOCK FINDER  " + target.get());
        for (String s : lines(mc)) w = Math.max(w, Gfx.width(s));
        return w + 12;
    }

    @Override protected int hudHeight(MinecraftClient mc) { return showHud.get() ? (lines(mc).size() + 1) * 10 + 7 : 0; }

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
