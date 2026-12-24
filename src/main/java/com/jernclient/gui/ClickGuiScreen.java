package com.jernclient.gui;

import com.jernclient.JernClient;
import com.jernclient.anim.Anim;
import com.jernclient.config.ConfigManager;
import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.core.ModuleManager;
import com.jernclient.input.KeyNames;
import com.jernclient.notify.NotificationManager;
import com.jernclient.perf.PerfMonitor;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.ColorSetting;
import com.jernclient.setting.ModeSetting;
import com.jernclient.setting.NumberSetting;
import com.jernclient.setting.Setting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.Click;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.input.CharInput;
import net.minecraft.client.input.KeyInput;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

import java.util.*;
import java.util.function.DoubleConsumer;
import java.util.function.IntUnaryOperator;

/**
 * Multi-panel ClickGUI.
 *
 * Left-click a module to toggle it, right-click to open its settings card.
 * Drag panel headers to move them; click the arrow to collapse.
 *
 * Minecraft 1.21.9+ input signatures used: mouseClicked(Click, boolean), mouseReleased(Click),
 * mouseDragged(Click, double, double), keyPressed(KeyInput), charTyped(CharInput).
 */
public final class ClickGuiScreen extends Screen {
    private static final int PW = 132, HEADER_H = 24, ROW_H = 19, MAX_CONTENT = 264;
    private static final int TAB_W = 74, TAB_H = 22;
    private static final int SEARCH_W = 192, SEARCH_H = 20;
    private static final int POP_W = 248;
    private static final int[] PRESETS = {0xFFFFFF, 0x00BFFF, 0x087FFF, 0x38A7FF, 0xFF4D4D, 0xFFA64D, 0xFFE14D, 0x4DFF88, 0xFF6AC1, 0xB27CFF};
    private static final Object GUI_KEY_TARGET = new Object();

    private enum Tab {
        PANELS("Panels"), BASES("Bases"), STATS("Stats"), CONFIG("Config");
        final String label;
        Tab(String l) { label = l; }
    }

    private record Hit(int x, int y, int w, int h, Runnable action) {}
    private record PHit(int x, int y, int w, int h, Runnable left, Runnable right, boolean content) {}
    private record SliderHit(int x, int y, int w, int h, DoubleConsumer set) {}

    private static final class Panel {
        final Category cat;
        final LayoutStore.PanelState st;
        final Anim open = new Anim(1f, 13f);
        final Anim scroll = new Anim(0f, 17f);
        float scrollTarget;
        List<Module> mods = new ArrayList<>();
        int contentH;

        Panel(Category cat) {
            this.cat = cat;
            this.st = LayoutStore.get(cat);
        }
    }

    private final List<Panel> panels = new ArrayList<>();
    private final List<Hit> hits = new ArrayList<>();
    private final List<PHit> phits = new ArrayList<>();
    private final List<SliderHit> psliders = new ArrayList<>();
    private final Anim fade = new Anim(0f, 10f);
    private final BaseFinderView baseView = new BaseFinderView();
    private float fv;
    private Tab tab = Tab.PANELS;
    private String query = "";
    private boolean searchFocused;
    private Panel dragPanel;
    private int dragDX, dragDY;
    private boolean dragMoved;
    private Object listening;
    private List<String> profileCache = new ArrayList<>();

    // tooltip
    private Module hoveredModule, tipModule;
    private long hoverStart;
    private final Anim tipAnim = new Anim(0f, 14f);

    // settings popup
    private Module popup, popupShown;
    private final Anim popupAnim = new Anim(0f, 16f);
    private float popupScroll;
    private final Anim popupScrollAnim = new Anim(0f, 17f);
    private SliderHit activeSlider;
    private boolean settingsChanged;
    private int pCardX, pCardY, pCardH, pViewTop, pViewBottom;

    public ClickGuiScreen() {
        super(Text.literal("JernClient"));
    }

    @Override
    protected void init() {
        initPanels();
        profileCache = ConfigManager.listProfiles();
    }

    private void initPanels() {
        panels.clear();
        List<Category> cats = new ArrayList<>(ModuleManager.activeCategories());
        int gap = 10;
        int cols = Math.max(1, Math.min(cats.size(), (width - 28) / (PW + gap)));
        int totalRowW = cols * PW + (cols - 1) * gap;
        int startX = Math.max(14, (width - totalRowW) / 2);

        int i = 0;
        for (Category c : cats) {
            Panel p = new Panel(c);
            if (p.st.x < 0) {
                p.st.x = startX + (i % cols) * (PW + gap);
                p.st.y = 48 + (i / cols) * 185;
            }
            p.open.snap(p.st.collapsed ? 0f : 1f);
            panels.add(p);
            i++;
        }
    }

    @Override public boolean shouldPause() { return false; }

    @Override
    public void removed() {
        ConfigManager.saveAll();
        super.removed();
    }

    // ------------------------------------------------------------ rendering

    @Override
    public void render(DrawContext ctx, int mx, int my, float delta) {
        fade.set(1f);
        fv = fade.get();
        Gfx.gradient(ctx, 0, 0, width, height,
                Theme.alpha(Theme.BG_MAIN, 0.42f * fv), Theme.alpha(Theme.BG_SECOND, 0.62f * fv));

        boolean blocked = popup != null;
        int hmx = blocked ? -1000 : mx, hmy = blocked ? -1000 : my;
        hoveredModule = null;

        renderTitle(ctx);
        switch (tab) {
            case PANELS -> {
                renderSearch(ctx);
                renderPanels(ctx, mx, my, hmx, hmy);
            }
            case BASES -> baseView.render(ctx, hmx, hmy, 14, 48, width - 28, tabY() - 48 - 14);
            case STATS -> renderStats(ctx);
            case CONFIG -> renderConfig(ctx, hmx, hmy);
        }
        renderTabs(ctx, hmx, hmy);
        if (tab == Tab.PANELS) renderTooltip(ctx, mx, my);
        renderPopup(ctx, mx, my);
    }

    private int fa(int color) { return Theme.alpha(color, fv); }

    private void renderTitle(DrawContext ctx) {
        Gfx.logo(ctx, 12, 6, 30);
        Gfx.text(ctx, "JERN", 48, 10, fa(Theme.WHITE));
        Gfx.text(ctx, "CLIENT", 48 + Gfx.width("JERN"), 10, fa(Theme.ELECTRIC));
        Gfx.text(ctx, "PREMIUM EDITION", 48, 21, fa(Theme.MUTED));
        Gfx.textRight(ctx, "ESC close  ·  Right-click module for settings", width - 14, 15, fa(Theme.MUTED));
    }

    private int searchX() { return width / 2 - SEARCH_W / 2; }

    private void renderSearch(DrawContext ctx) {
        int x = searchX(), y = 11;
        Gfx.roundRect(ctx, x, y + 2, SEARCH_W, SEARCH_H, 6, fa(0x40000000));
        Gfx.roundRect(ctx, x - 1, y - 1, SEARCH_W + 2, SEARCH_H + 2, 7,
                fa(searchFocused ? Theme.alpha(Theme.ELECTRIC, 0.85f) : Theme.alpha(Theme.BORDER, 0.72f)));
        Gfx.roundRect(ctx, x, y, SEARCH_W, SEARCH_H, 6, fa(Theme.alpha(Theme.PANEL, 0.88f)));
        int ty = y + (SEARCH_H - 8) / 2;
        if (query.isEmpty() && !searchFocused) {
            Gfx.text(ctx, "Search modules...", x + 10, ty, fa(Theme.MUTED));
        } else {
            String shown = query + (searchFocused && (System.currentTimeMillis() / 500) % 2 == 0 ? "_" : "");
            Gfx.text(ctx, shown, x + 10, ty, fa(Theme.WHITE));
        }
    }

    // -- panels

    private int panelY(Panel p) { return p.st.y + Math.round((1f - fv) * 8f); }

    private int shownHeight(Panel p) {
        return Math.round(Math.min(p.contentH, MAX_CONTENT) * p.open.get());
    }

    private void layoutPanel(Panel p, String q) {
        List<Module> mods = new ArrayList<>();
        for (Module m : ModuleManager.byCategory(p.cat)) {
            if (!q.isEmpty() && !m.name().toLowerCase(Locale.ROOT).contains(q)
                    && !m.description().toLowerCase(Locale.ROOT).contains(q))
