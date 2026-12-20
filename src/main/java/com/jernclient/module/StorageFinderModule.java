package com.jernclient.module;

import com.jernclient.basefinder.BaseFinder;
import com.jernclient.basefinder.StorageScanner;
import com.jernclient.core.Category;
import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import com.jernclient.hud.HudModule;
import com.jernclient.render.EspStyle;
import com.jernclient.render.Gate;
import com.jernclient.render.HudOverlay;
import com.jernclient.render.Overlay3D;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Storage ESP: outlines and tracers for containers in loaded chunks, plus a HUD list. Singleplayer only. */
public final class StorageFinderModule extends HudModule implements HudOverlay {
    private static final int[] KIND_COLORS = {0xFFC24D, 0xD9954A, 0xB27CFF, 0xFF6AC1, 0xFF7A59, 0x9AA7B8};

    private final BoolSetting showHud = add(new BoolSetting("Show in HUD", true));
    private final NumberSetting radius = add(new NumberSetting("Radius (chunks)", 6, 1, 12, 1));
    private final NumberSetting maxEntries = add(new NumberSetting("HUD entries", 5, 0, 10, 1));
    private final BoolSetting byType = add(new BoolSetting("Color by type", true));
    private final EspStyle style = new EspStyle(this, Theme.ELECTRIC & 0xFFFFFF);
    private int counter;

    public StorageFinderModule() {
        super("Storage ESP", "Outlines and tracers for chests, barrels, shulkers and other storage in loaded chunks.",
              Category.BASE_FINDING, false, "Top Right", 4, 180);
    }

    @Override public void onTick(MinecraftClient mc) {
        if (!Gate.ok(mc)) return;
        if (counter++ % 10 == 0) StorageScanner.update(mc, radius.intValue());
    }

    @Override public void renderOverlay(DrawContext ctx, MinecraftClient mc, float tickDelta) {
        if (!Gate.ok(mc) || (!style.outline.get() && !style.tracer.get())) return;
        Overlay3D o = Overlay3D.begin(ctx, mc, tickDelta);
        if (o == null) return;
        double px = mc.player.getX(), py = mc.player.getY(), pz = mc.player.getZ();
        List<StorageScanner.Spot> list = new ArrayList<>(StorageScanner.spots());
        list.sort(Comparator.comparingDouble(s -> sq(s.x() + .5 - px) + sq(s.y() + .5 - py) + sq(s.z() + .5 - pz)));
        int n = Math.min(style.maxTargets.intValue(), list.size());
        int w = style.width.intValue();
        for (int i = 0; i < n; i++) {
            StorageScanner.Spot s = list.get(i);
            int rgb = byType.get() ? KIND_COLORS[s.kind().ordinal()] : style.color.rgb();
            int col = 0xFF000000 | rgb;
            if (style.outline.get()) o.blockBox(s.x(), s.y(), s.z(), col, w);
            if (style.tracer.get()) o.tracer(style.origin.get(), s.x() + .5, s.y() + .5, s.z() + .5,
                    Theme.alpha(col, 0.85f), w);
        }
    }

    private static double sq(double v) { return v * v; }

    private List<String> lines(MinecraftClient mc) {
        List<String> out = new ArrayList<>();
        if (mc.player == null) return out;
        if (!Gate.ok(mc)) {
            out.add(Gate.MESSAGE);
            return out;
        }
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
            sorted.sort(Comparator.comparingDouble(s -> sq(s.x() - px) + sq(s.z() - pz) + sq(s.y() - mc.player.getY())));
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
        if (!showHud.get()) return 0;
        int w = Gfx.width("STORAGE ESP");
        for (String s : lines(mc)) w = Math.max(w, Gfx.width(s));
        return w + 12;
    }

    @Override protected int hudHeight(MinecraftClient mc) { return showHud.get() ? (lines(mc).size() + 1) * 10 + 7 : 0; }

    @Override protected void drawHud(DrawContext ctx, MinecraftClient mc, int x, int y) {
        int w = hudWidth(mc);
        Gfx.hudBox(ctx, x, y, w, hudHeight(mc));
        Gfx.text(ctx, "STORAGE ESP", x + 6, y + 4, Theme.ELECTRIC);
        int ly = y + 15;
        for (String s : lines(mc)) {
            if (s.equals("-")) Gfx.rect(ctx, x + 6, ly + 3, w - 12, 1, Theme.alpha(Theme.BORDER, 0.9f));
            else Gfx.text(ctx, s, x + 6, ly, Theme.WHITE);
            ly += 10;
        }
    }
}
