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
import com.jernclient.setting.ModeSetting;
import com.jernclient.setting.NumberSetting;
import com.jernclient.setting.Setting;
import net.minecraft.client.gui.Click;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.input.CharInput;
import net.minecraft.client.input.KeyInput;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

import java.util.*;

/**
 * Multi-panel ClickGUI.
 *
 * Left-click a module to toggle, right-click to open its settings.
 * Drag panel headers to move them, click the arrow to collapse.
 *
 * NOTE for maintainers: the only Minecraft 1.21.9+ input signatures used here are
 * mouseClicked(Click, boolean), mouseReleased(Click), mouseDragged(Click, double, double),
 * keyPressed(KeyInput) and charTyped(CharInput).
 */
public final class ClickGuiScreen extends Screen {
    private static final int PW = 124, HEADER_H = 22, ROW_H = 16, SET_H = 14, MAX_CONTENT = 230;
    private static final int TAB_W = 70, TAB_H = 20;
    private static final int SEARCH_W = 170, SEARCH_H = 18;
    private static final Object GUI_KEY_TARGET = new Object();
    private static final int[] DEFAULT_Y = {54, 34, 74, 44};

    private enum Tab {
        PANELS("Panels"), BASES("Bases"), STATS("Stats"), CONFIG("Config");
        final String label;
        Tab(String l) { label = l; }
    }

    private enum RowType { MODULE, SETTING, BIND }

    private record Row(RowType type, Module module, Setting<?> setting, int y, int h) {}

    private record Hit(int x, int y, int w, int h, Runnable action) {}

    private static final class Panel {
        final Category cat;
        final LayoutStore.PanelState st;
        final Anim open = new Anim(1f, 12f);
        final Set<Module> expanded = new HashSet<>();
        List<Row> rows = new ArrayList<>();
        int contentH;
        float scroll;

        Panel(Category cat) {
            this.cat = cat;
            this.st = LayoutStore.get(cat);
        }
    }

    private final List<Panel> panels = new ArrayList<>();
    private final List<Hit> hits = new ArrayList<>();
    private final Anim fade = new Anim(0f, 10f);
    private final BaseFinderView baseView = new BaseFinderView();
    private Tab tab = Tab.PANELS;
    private String query = "";
    private boolean searchFocused;
    private Panel dragPanel;
    private int dragDX, dragDY;
    private boolean dragMoved;
    private NumberSetting sliderSetting;
    private int sliderX, sliderW;
    private Object listening;
    private List<String> profileCache = new ArrayList<>();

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
        int i = 0;
        for (Category c : ModuleManager.activeCategories()) {
            Panel p = new Panel(c);
            if (p.st.x < 0) {
                p.st.x = 14 + i * (PW + 14);
                p.st.y = DEFAULT_Y[i % DEFAULT_Y.length];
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
        float f = fade.get();
        Gfx.gradient(ctx, 0, 0, width, height,
                Theme.alpha(Theme.BG_MAIN, 0.55f * f), Theme.alpha(Theme.BG_SECOND, 0.82f * f));

        renderTitle(ctx);
        switch (tab) {
            case PANELS -> {
                renderSearch(ctx);
                renderPanels(ctx, mx, my);
            }
            case BASES -> baseView.render(ctx, mx, my, 14, 44, width - 28, tabY() - 44 - 14);
            case STATS -> renderStats(ctx);
            case CONFIG -> renderConfig(ctx, mx, my);
        }
        renderTabs(ctx, mx, my);
    }

    private void renderTitle(DrawContext ctx) {
        Gfx.logo(ctx, 8, 3, 32);
        Gfx.text(ctx, "JERN", 46, 8, Theme.WHITE);
        Gfx.text(ctx, "CLIENT", 46 + Gfx.width("JERN"), 8, Theme.ELECTRIC);
        Gfx.text(ctx, "PREMIUM EDITION", 46, 19, Theme.MUTED);
        Gfx.textRight(ctx, "ESC close  |  drag headers", width - 10, 10, Theme.MUTED);
    }

    private int searchX() { return width / 2 - SEARCH_W / 2; }

    private void renderSearch(DrawContext ctx) {
        int x = searchX(), y = 10;
        Gfx.roundRect(ctx, x - 1, y - 1, SEARCH_W + 2, SEARCH_H + 2, 5,
                searchFocused ? Theme.alpha(Theme.ELECTRIC, 0.85f) : Theme.alpha(Theme.BORDER, 0.9f));
        Gfx.roundRect(ctx, x, y, SEARCH_W, SEARCH_H, 4, Theme.alpha(Theme.PANEL, 0.97f));
        int ty = y + (SEARCH_H - 8) / 2;
        if (query.isEmpty() && !searchFocused) {
            Gfx.text(ctx, "Search modules...", x + 8, ty, Theme.MUTED);
        } else {
            String shown = query + (searchFocused && (System.currentTimeMillis() / 500) % 2 == 0 ? "_" : "");
            Gfx.text(ctx, shown, x + 8, ty, Theme.WHITE);
        }
    }

    // -- panels

    private int shownHeight(Panel p) {
        return Math.round(Math.min(p.contentH, MAX_CONTENT) * p.open.get());
    }

    private void layoutPanel(Panel p, String q) {
        List<Row> rows = new ArrayList<>();
        int y = 3;
        for (Module m : ModuleManager.byCategory(p.cat)) {
            if (!q.isEmpty() && !m.name().toLowerCase(Locale.ROOT).contains(q)
                    && !m.description().toLowerCase(Locale.ROOT).contains(q)) continue;
            rows.add(new Row(RowType.MODULE, m, null, y, ROW_H));
            y += ROW_H;
            if (p.expanded.contains(m)) {
                for (Setting<?> s : m.settings()) {
                    rows.add(new Row(RowType.SETTING, m, s, y, SET_H));
                    y += SET_H;
                }
                rows.add(new Row(RowType.BIND, m, null, y, SET_H));
                y += SET_H;
            }
        }
        p.rows = rows;
        p.contentH = y + 4;
    }

    private boolean panelVisible(Panel p) {
        return query.trim().isEmpty() || !p.rows.isEmpty();
    }

    private void renderPanels(DrawContext ctx, int mx, int my) {
        String q = query.trim().toLowerCase(Locale.ROOT);

        if (dragPanel != null) {
            dragMoved = true;
            dragPanel.st.x = Math.max(0, Math.min(width - PW, mx - dragDX));
            dragPanel.st.y = Math.max(0, Math.min(height - HEADER_H - 30, my - dragDY));
        }
        if (sliderSetting != null) updateSlider(mx);

        for (Panel p : panels) {
            layoutPanel(p, q);
            if (!panelVisible(p)) continue;
            renderPanel(ctx, p, mx, my);
        }
    }

    private void renderPanel(DrawContext ctx, Panel p, int mx, int my) {
        int x = p.st.x, y = p.st.y;
        p.open.set(p.st.collapsed ? 0f : 1f);
        int vis = Math.min(p.contentH, MAX_CONTENT);
        int shown = shownHeight(p);
        int total = HEADER_H + shown;
        p.scroll = Math.max(0, Math.min(p.scroll, Math.max(0, p.contentH - vis)));

        // soft shadow, thin accent outline, rounded body
        Gfx.roundRect(ctx, x + 1, y + 3, PW, total, 7, 0x59000000);
        Gfx.roundRect(ctx, x - 1, y - 1, PW + 2, total + 2, 8, Theme.alpha(Theme.ELECTRIC, 0.20f));
        Gfx.roundRect(ctx, x, y, PW, total, 7, Theme.alpha(Theme.PANEL, 0.96f));

        // header: icon badge, title, chevron
        Gfx.roundRect(ctx, x + 6, y + 5, 12, 12, 3, Theme.alpha(Theme.PRIMARY, 0.30f));
        Gfx.textCentered(ctx, p.cat.badge, x + 12, y + 7, Theme.ELECTRIC);
        Gfx.text(ctx, p.cat.title, x + 23, y + 7, Theme.WHITE);
        Gfx.chevron(ctx, x + PW - 12, y + 11, !p.st.collapsed, Theme.SILVER);
        if (shown > 0) Gfx.rect(ctx, x + 6, y + HEADER_H - 1, PW - 12, 1, Theme.alpha(Theme.BORDER, 0.8f));

        if (shown <= 0) return;
        int top = y + HEADER_H;
        ctx.enableScissor(x + 1, top, x + PW - 1, top + shown);
        boolean contentHover = Gfx.in(mx, my, x, top, PW, shown);
        for (Row r : p.rows) {
            int ry = top + r.y() - (int) p.scroll;
            if (ry + r.h() < top || ry > top + shown) continue;
            boolean hov = contentHover && my >= ry && my < ry + r.h() && !isCoveredByLaterPanel(p, mx, my);
            switch (r.type()) {
                case MODULE -> renderModuleRow(ctx, p, r, x, ry, hov);
                case SETTING -> renderSettingRow(ctx, r, x, ry, hov);
                case BIND -> renderBindRow(ctx, r, x, ry, hov);
            }
        }
        ctx.disableScissor();

        if (p.contentH > vis) {
            float ratio = vis / (float) p.contentH;
            int barH = Math.max(10, Math.round(shown * ratio));
            int barY = top + Math.round((shown - barH) * (p.scroll / (p.contentH - vis)));
            Gfx.roundRect(ctx, x + PW - 4, barY, 2, barH, 1, Theme.alpha(Theme.ELECTRIC, 0.6f));
        }
    }

    private boolean isCoveredByLaterPanel(Panel p, int mx, int my) {
        boolean after = false;
        for (Panel o : panels) {
            if (o == p) { after = true; continue; }
            if (!after || !panelVisible(o)) continue;
            int h = HEADER_H + shownHeight(o);
            if (Gfx.in(mx, my, o.st.x, o.st.y, PW, h)) return true;
        }
        return false;
    }

    private void renderModuleRow(DrawContext ctx, Panel p, Row r, int px, int ry, boolean hov) {
        Module m = r.module();
        m.highlight().set(m.enabled() ? 1f : 0f);
        float on = m.highlight().get();
        int x = px + 4, w = PW - 8, h = ROW_H - 2;

        if (hov) Gfx.roundRect(ctx, x, ry + 1, w, h, 4, Theme.alpha(Theme.WHITE, 0.07f));
        if (on > 0.01f) Gfx.roundRect(ctx, x, ry + 1, w, h, 4, Theme.alpha(Theme.PRIMARY, 0.92f * on));
        Gfx.text(ctx, m.name(), x + 6, ry + 4, Theme.lerp(Theme.SILVER, Theme.WHITE, on));

        boolean expanded = p.expanded.contains(m);
        if (m.key() >= 0) {
            Gfx.textRight(ctx, KeyNames.name(m.key()), x + w - 5, ry + 4, Theme.lerp(Theme.MUTED, Theme.WHITE, on));
        } else if (hov || expanded) {
            int dot = expanded ? Theme.ELECTRIC : Theme.lerp(Theme.MUTED, Theme.WHITE, on);
            for (int i = 0; i < 3; i++) Gfx.rect(ctx, x + w - 15 + i * 3, ry + 7, 1, 2, dot);
        }
    }

    private void renderSettingRow(DrawContext ctx, Row r, int px, int ry, boolean hov) {
        Setting<?> s = r.setting();
        int x = px + 4, w = PW - 8;
        Gfx.roundRect(ctx, x, ry, w, SET_H, 3, Theme.alpha(Theme.BG_SECOND, hov ? 0.95f : 0.75f));

        if (s instanceof BoolSetting b) {
            b.anim.set(b.get() ? 1f : 0f);
            float t = b.anim.get();
            Gfx.text(ctx, b.name(), x + 5, ry + 3, Theme.SILVER);
            int tx = x + w - 22, ty = ry + 3;
            Gfx.roundRect(ctx, tx, ty, 17, 8, 4, Theme.lerp(Theme.BORDER, Theme.PRIMARY, t));
            Gfx.roundRect(ctx, tx + 1 + Math.round(9 * t), ty + 1, 6, 6, 3, Theme.WHITE);
        } else if (s instanceof NumberSetting n) {
            int barW = w - 10;
            Gfx.roundRect(ctx, x + 5, ry + SET_H - 4, barW, 2, 1, Theme.BORDER);
            Gfx.roundRect(ctx, x + 5, ry + SET_H - 4, Math.max(2, (int) Math.round(barW * n.ratio())), 2, 1, Theme.ELECTRIC);
            Gfx.text(ctx, n.name(), x + 5, ry + 1, Theme.SILVER);
            Gfx.textRight(ctx, n.display(), x + w - 5, ry + 1, Theme.ELECTRIC);
        } else if (s instanceof ModeSetting md) {
            Gfx.text(ctx, md.name(), x + 5, ry + 3, Theme.SILVER);
            Gfx.textRight(ctx, md.get(), x + w - 5, ry + 3, Theme.ELECTRIC);
        }
    }

    private void renderBindRow(DrawContext ctx, Row r, int px, int ry, boolean hov) {
        int x = px + 4, w = PW - 8;
        Gfx.roundRect(ctx, x, ry, w, SET_H, 3, Theme.alpha(Theme.BG_SECOND, hov ? 0.95f : 0.75f));
        Gfx.text(ctx, "Bind", x + 5, ry + 3, Theme.SILVER);
        boolean wait = listening == r.module();
        Gfx.textRight(ctx, wait ? "press a key..." : "[" + KeyNames.name(r.module().key()) + "]",
                x + w - 5, ry + 3, wait ? Theme.BRIGHT : Theme.ELECTRIC);
    }

    // -- stats

    private void renderStats(DrawContext ctx) {
        int w = 320, x = width / 2 - w / 2, y = 44, h = 200;
        card(ctx, x, y, w, h);
        Gfx.text(ctx, "PERFORMANCE", x + 10, y + 8, Theme.ELECTRIC);

        String[][] lines = {
            {"FPS", String.valueOf(PerfMonitor.fps())},
            {"Avg frame time", String.format(Locale.ROOT, "%.2f ms", PerfMonitor.avgFrameMs())},
            {"1% low", PerfMonitor.onePercentLowFps() + " fps"},
            {"Memory", PerfMonitor.usedMemoryMb() + " / " + PerfMonitor.maxMemoryMb() + " MB"},
            {"Modules enabled", countEnabled() + " / " + ModuleManager.all().size()},
            {"Profile", ConfigManager.activeProfile()},
        };
        for (int i = 0; i < lines.length; i++) {
            int ly = y + 24 + i * 12;
            Gfx.text(ctx, lines[i][0], x + 10, ly, Theme.MUTED);
            Gfx.textRight(ctx, lines[i][1], x + w - 10, ly, Theme.WHITE);
        }

        // frame-time graph (frame times are only recorded while the in-game HUD is visible)
        int gx = x + 10, gy = y + 108, gw = w - 20, gh = 70;
        Gfx.rect(ctx, gx, gy, gw, gh, Theme.alpha(Theme.BG_MAIN, 0.8f));
        Gfx.border(ctx, gx, gy, gw, gh, Theme.BORDER);
        float[] ms = PerfMonitor.recentMs(gw - 2);
        for (int i = 0; i < ms.length; i++) {
            float v = Math.min(ms[i], 33f) / 33f;
            int bh = Math.max(1, Math.round((gh - 2) * v));
            int col = ms[i] > 25f ? Theme.PRIMARY : Theme.ELECTRIC;
            Gfx.rect(ctx, gx + 1 + i, gy + gh - 1 - bh, 1, bh, Theme.alpha(col, 0.9f));
        }
        Gfx.text(ctx, "33 ms", gx + 3, gy + 3, Theme.MUTED);
        Gfx.text(ctx, "Frame times (needs HUD visible in-game)", gx, gy + gh + 4, Theme.MUTED);
    }

    private int countEnabled() {
        int n = 0;
        for (Module m : ModuleManager.all()) if (m.enabled()) n++;
        return n;
    }

    // -- config / about

    private void card(DrawContext ctx, int x, int y, int w, int h) {
        Gfx.roundRect(ctx, x + 1, y + 3, w, h, 9, 0x59000000);
        Gfx.roundRect(ctx, x - 1, y - 1, w + 2, h + 2, 10, Theme.alpha(Theme.ELECTRIC, 0.20f));
        Gfx.roundRect(ctx, x, y, w, h, 9, Theme.alpha(Theme.PANEL, 0.97f));
    }

    private void renderConfig(DrawContext ctx, int mx, int my) {
        hits.clear();
        int w = 340, x = width / 2 - w / 2, y = 44, h = 236;
        card(ctx, x, y, w, h);

        // about
        Gfx.logo(ctx, x + 12, y + 12, 64);
        Gfx.text(ctx, "JERN", x + 88, y + 16, Theme.WHITE);
        Gfx.text(ctx, "CLIENT", x + 88 + Gfx.width("JERN"), y + 16, Theme.ELECTRIC);
        Gfx.text(ctx, "PREMIUM EDITION", x + 88, y + 28, Theme.SILVER);
        Gfx.text(ctx, "BUILT DIFFERENT.", x + 88, y + 40, Theme.ELECTRIC);
        Gfx.text(ctx, "v" + JernClient.version() + "  |  Minecraft 1.21.11", x + 88, y + 56, Theme.MUTED);

        // profiles
        int py = y + 90;
        Gfx.text(ctx, "PROFILES", x + 12, py, Theme.ELECTRIC);
        int bx = x + 12, by = py + 12;
        for (String name : profileCache) {
            int bw = Gfx.width(name) + 14;
            if (bx + bw > x + w - 12) { bx = x + 12; by += 20; }
            boolean active = name.equals(ConfigManager.activeProfile());
            button(ctx, mx, my, bx, by, bw, 16, name, active, () -> {
                ConfigManager.switchProfile(name);
                profileCache = ConfigManager.listProfiles();
                NotificationManager.push("Profile", "Loaded " + name);
            });
            bx += bw + 4;
        }
        by += 24;
        button(ctx, mx, my, x + 12, by, 76, 16, "Save now", false, () -> {
            ConfigManager.saveAll();
            NotificationManager.push("Config", "Saved profile " + ConfigManager.activeProfile());
        });
        button(ctx, mx, my, x + 92, by, 86, 16, "New profile", false, () -> {
            String n = ConfigManager.createProfile();
            profileCache = ConfigManager.listProfiles();
            NotificationManager.push("Profile", "Created " + n);
        });

        // layout and reset
        by += 28;
        Gfx.text(ctx, "LAYOUT & SETTINGS", x + 12, by, Theme.ELECTRIC);
        by += 12;
        button(ctx, mx, my, x + 12, by, 90, 16, "Reset layout", false, () -> {
            LayoutStore.reset();
            initPanels();
            ConfigManager.saveAll();
        });
        button(ctx, mx, my, x + 106, by, 110, 16, "Reset all settings", false, () -> {
            ModuleManager.resetAll();
            ConfigManager.saveAll();
        });

        // gui key
        by += 28;
        Gfx.text(ctx, "GUI KEY", x + 12, by + 4, Theme.ELECTRIC);
        boolean wait = listening == GUI_KEY_TARGET;
        String label = wait ? "press a key..." : KeyNames.name(ConfigManager.guiKey());
        button(ctx, mx, my, x + 70, by, 110, 16, label, wait, () -> listening = GUI_KEY_TARGET);
    }

    private void button(DrawContext ctx, int mx, int my, int x, int y, int w, int h,
                        String label, boolean active, Runnable action) {
        boolean hov = Gfx.in(mx, my, x, y, w, h);
        int bg = active ? Theme.alpha(Theme.PRIMARY, 0.4f)
                : hov ? Theme.ELEVATED : Theme.alpha(Theme.BG_SECOND, 0.95f);
        Gfx.roundRect(ctx, x - 1, y - 1, w + 2, h + 2, 5, active ? Theme.ELECTRIC : hov ? Theme.BRIGHT : Theme.BORDER);
        Gfx.roundRect(ctx, x, y, w, h, 4, bg);
        Gfx.textCentered(ctx, label, x + w / 2, y + (h - 8) / 2, active ? Theme.WHITE : Theme.SILVER);
        hits.add(new Hit(x, y, w, h, action));
    }

    // -- tabs

    private int tabX(Tab t) { return width / 2 - (Tab.values().length * TAB_W) / 2 + t.ordinal() * TAB_W; }
    private int tabY() { return height - 30; }

    private void renderTabs(DrawContext ctx, int mx, int my) {
        int fx = tabX(Tab.PANELS) - 4, fy = tabY() - 4, fw = Tab.values().length * TAB_W + 8, fh = TAB_H + 8;
        Gfx.roundRect(ctx, fx - 1, fy - 1, fw + 2, fh + 2, fh / 2 + 1, Theme.alpha(Theme.BORDER, 0.9f));
        Gfx.roundRect(ctx, fx, fy, fw, fh, fh / 2, Theme.alpha(Theme.BG_SECOND, 0.96f));
        for (Tab t : Tab.values()) {
            int x = tabX(t), y = tabY();
            boolean active = t == tab;
            boolean hov = Gfx.in(mx, my, x, y, TAB_W, TAB_H);
            if (active) Gfx.roundRect(ctx, x, y, TAB_W, TAB_H, TAB_H / 2, Theme.PRIMARY);
            else if (hov) Gfx.roundRect(ctx, x, y, TAB_W, TAB_H, TAB_H / 2, Theme.alpha(Theme.WHITE, 0.07f));
            Gfx.textCentered(ctx, t.label, x + TAB_W / 2, y + (TAB_H - 8) / 2, active ? Theme.WHITE : Theme.MUTED);
        }
    }

    // ---------------------------------------------------------------- input

    @Override
    public boolean mouseClicked(Click click, boolean doubled) {
        int mx = (int) click.x(), my = (int) click.y(), btn = click.button();

        for (Tab t : Tab.values()) {
            if (Gfx.in(mx, my, tabX(t), tabY(), TAB_W, TAB_H)) {
                tab = t;
                listening = null;
                searchFocused = false;
                return true;
            }
        }

        if (tab == Tab.BASES) {
            baseView.click(mx, my, btn);
            return true;
        }

        if (tab == Tab.CONFIG) {
            listening = null;
            for (Hit h : new ArrayList<>(hits)) {
                if (Gfx.in(mx, my, h.x(), h.y(), h.w(), h.h())) {
                    if (btn == 0) h.action().run();
                    return true;
                }
            }
            return true;
        }
        if (tab != Tab.PANELS) return true;

        // clicking anywhere cancels a pending key bind (a bind row click re-arms it below)
        listening = null;

        searchFocused = Gfx.in(mx, my, searchX(), 10, SEARCH_W, SEARCH_H);
        if (searchFocused) return true;

        for (int i = panels.size() - 1; i >= 0; i--) {
            Panel p = panels.get(i);
            if (!panelVisible(p)) continue;
            int x = p.st.x, y = p.st.y;
            int shown = shownHeight(p);

            if (Gfx.in(mx, my, x, y, PW, HEADER_H)) {
                panels.remove(p);
                panels.add(p); // bring to front
                if (btn == 1 || (btn == 0 && mx >= x + PW - 18)) {
                    p.st.collapsed = !p.st.collapsed;
                    ConfigManager.saveAll();
                } else if (btn == 0) {
                    dragPanel = p;
                    dragDX = mx - x;
                    dragDY = my - y;
                    dragMoved = false;
                }
                return true;
            }
            if (shown > 0 && Gfx.in(mx, my, x, y + HEADER_H, PW, shown)) {
                int rel = my - (y + HEADER_H) + (int) p.scroll;
                for (Row r : p.rows) {
                    if (rel >= r.y() && rel < r.y() + r.h()) {
                        handleRow(p, r, btn, mx);
                        break;
                    }
                }
                return true;
            }
        }
        return super.mouseClicked(click, doubled);
    }

    private void handleRow(Panel p, Row r, int btn, int mx) {
        switch (r.type()) {
            case MODULE -> {
                if (btn == 0) {
                    r.module().toggle();
                } else if (btn == 1) {
                    // every module has at least its key bind row, so right-click always expands
                    if (!p.expanded.remove(r.module())) p.expanded.add(r.module());
                }
            }
            case SETTING -> {
                Setting<?> s = r.setting();
                if (s instanceof BoolSetting b && btn == 0) {
                    b.toggle();
                } else if (s instanceof NumberSetting n && btn == 0) {
                    sliderSetting = n;
                    sliderX = p.st.x + 9;
                    sliderW = PW - 18;
                    updateSlider(mx);
                } else if (s instanceof ModeSetting m) {
                    if (btn == 0) m.next();
                    else if (btn == 1) m.prev();
                }
            }
            case BIND -> {
                if (btn == 0) listening = r.module();
            }
        }
    }

    private void updateSlider(int mx) {
        if (sliderSetting == null || sliderW <= 0) return;
        double ratio = Math.max(0, Math.min(1, (mx - sliderX) / (double) sliderW));
        sliderSetting.set(sliderSetting.min() + ratio * (sliderSetting.max() - sliderSetting.min()));
    }

    @Override
    public boolean mouseReleased(Click click) {
        baseView.release();
        boolean save = dragMoved || sliderSetting != null;
        dragPanel = null;
        sliderSetting = null;
        dragMoved = false;
        if (save) ConfigManager.saveAll();
        return true;
    }

    @Override
    public boolean mouseDragged(Click click, double offsetX, double offsetY) {
        // Dragging is applied in render() using the live mouse position.
        return dragPanel != null || sliderSetting != null;
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double horizontal, double vertical) {
        if (tab == Tab.BASES) return baseView.scroll(mx, my, vertical);
        if (tab != Tab.PANELS) return false;
        for (int i = panels.size() - 1; i >= 0; i--) {
            Panel p = panels.get(i);
            if (!panelVisible(p)) continue;
            int shown = shownHeight(p);
            if (Gfx.in((int) mx, (int) my, p.st.x, p.st.y + HEADER_H, PW, shown)) {
                int vis = Math.min(p.contentH, MAX_CONTENT);
                p.scroll = Math.max(0, Math.min(p.scroll - (float) vertical * 12f, Math.max(0, p.contentH - vis)));
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean keyPressed(KeyInput input) {
        int key = input.key();

        if (listening != null) {
            if (key == GLFW.GLFW_KEY_ESCAPE) {
                listening = null;
            } else if (listening == GUI_KEY_TARGET) {
                if (key != GLFW.GLFW_KEY_BACKSPACE && key != GLFW.GLFW_KEY_DELETE) {
                    ConfigManager.setGuiKey(key);
                    ConfigManager.saveAll();
                }
                listening = null;
            } else if (listening instanceof Module m) {
                m.setKey(key == GLFW.GLFW_KEY_BACKSPACE || key == GLFW.GLFW_KEY_DELETE ? -1 : key);
                ConfigManager.saveAll();
                listening = null;
            }
            return true;
        }

        if (searchFocused) {
            if (key == GLFW.GLFW_KEY_ESCAPE) {
                if (query.isEmpty()) return super.keyPressed(input);
                query = "";
                return true;
            }
            if (key == GLFW.GLFW_KEY_BACKSPACE) {
                if (!query.isEmpty()) query = query.substring(0, query.length() - 1);
                return true;
            }
            if (key == GLFW.GLFW_KEY_ENTER) {
                searchFocused = false;
                return true;
            }
            return true; // swallow everything else so shortcuts don't fire while typing
        }

        if (key == ConfigManager.guiKey()) {
            close();
            return true;
        }
        return super.keyPressed(input);
    }

    @Override
    public boolean charTyped(CharInput input) {
        if (searchFocused) {
            int cp = input.codepoint();
            if (cp >= 32 && cp != 127 && query.length() < 24) query += new String(Character.toChars(cp));
            return true;
        }
        return super.charTyped(input);
    }
}
