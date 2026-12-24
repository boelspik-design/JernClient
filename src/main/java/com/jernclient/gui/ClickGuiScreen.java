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
                    && !m.description().toLowerCase(Locale.ROOT).contains(q)) continue;
            mods.add(m);
        }
        p.mods = mods;
        p.contentH = 4 + mods.size() * ROW_H + 5;
    }

    private boolean panelVisible(Panel p) {
        return query.trim().isEmpty() || !p.mods.isEmpty();
    }

    private void renderPanels(DrawContext ctx, int mx, int my, int hmx, int hmy) {
        String q = query.trim().toLowerCase(Locale.ROOT);
        if (dragPanel != null && popup == null) {
            dragMoved = true;
            dragPanel.st.x = Math.max(0, Math.min(width - PW, mx - dragDX));
            dragPanel.st.y = Math.max(0, Math.min(height - HEADER_H - 34, my - dragDY));
        }
        for (Panel p : panels) {
            layoutPanel(p, q);
            if (!panelVisible(p)) continue;
            renderPanel(ctx, p, hmx, hmy);
        }
    }

    private void renderPanel(DrawContext ctx, Panel p, int mx, int my) {
        int x = p.st.x, y = panelY(p);
        p.open.set(p.st.collapsed ? 0f : 1f);
        int vis = Math.min(p.contentH, MAX_CONTENT);
        int shown = shownHeight(p);
        int total = HEADER_H + shown;
        float maxScroll = Math.max(0, p.contentH - vis);
        p.scrollTarget = Math.max(0, Math.min(p.scrollTarget, maxScroll));
        p.scroll.set(p.scrollTarget);
        float scroll = p.scroll.get();

        // Soft elevation shadow & crisp border
        Gfx.roundRect(ctx, x, y + 4, PW, total, 8, fa(0x52000000));
        Gfx.roundRect(ctx, x - 1, y - 1, PW + 2, total + 2, 9, fa(Theme.alpha(Theme.BORDER, 0.65f)));
        Gfx.roundRect(ctx, x, y, PW, total, 8, fa(Theme.alpha(Theme.PANEL, 0.88f)));

        // Subtle electric top hairline
        Gfx.rect(ctx, x + 10, y, PW - 20, 1, fa(Theme.alpha(Theme.ELECTRIC, 0.45f)));

        // Header
        Icons.draw(ctx, p.cat.icon, x + 9, y + 8, fa(Theme.ELECTRIC));
        Gfx.text(ctx, p.cat.title, x + 24, y + 8, fa(Theme.WHITE));
        float open = p.open.get();
        if (open > 0.5f) Gfx.chevron(ctx, x + PW - 12, y + 12, true, fa(Theme.SILVER));
        else Gfx.chevronSide(ctx, x + PW - 12, y + 12, true, fa(Theme.SILVER));
        if (shown > 0) Gfx.rect(ctx, x + 8, y + HEADER_H - 1, PW - 16, 1, fa(Theme.alpha(Theme.BORDER, 0.55f)));

        if (shown <= 0) return;
        int top = y + HEADER_H;
        ctx.enableScissor(x + 1, top, x + PW - 1, top + shown);
        boolean inside = Gfx.in(mx, my, x, top, PW, shown) && !coveredByLaterPanel(p, mx, my);
        for (int i = 0; i < p.mods.size(); i++) {
            Module m = p.mods.get(i);
            int ry = top + 4 + i * ROW_H - Math.round(scroll);
            if (ry + ROW_H < top || ry > top + shown) continue;
            boolean hov = inside && my >= ry && my < ry + ROW_H;
            if (hov && hoveredModule != m) { hoveredModule = m; hoverStart = System.currentTimeMillis(); }
            else if (hov) hoveredModule = m;
            renderModuleRow(ctx, m, x, ry, hov);
        }
        ctx.disableScissor();

        if (p.contentH > vis) {
            float ratio = vis / (float) p.contentH;
            int barH = Math.max(12, Math.round(shown * ratio));
            int barY = top + Math.round((shown - barH) * (scroll / (p.contentH - vis)));
            Gfx.roundRect(ctx, x + PW - 4, barY, 2, barH, 1, fa(Theme.alpha(Theme.ELECTRIC, 0.55f)));
        }
    }

    private boolean coveredByLaterPanel(Panel p, int mx, int my) {
        boolean after = false;
        for (Panel o : panels) {
            if (o == p) { after = true; continue; }
            if (!after || !panelVisible(o)) continue;
            if (Gfx.in(mx, my, o.st.x, panelY(o), PW, HEADER_H + shownHeight(o))) return true;
        }
        return false;
    }

    private void renderModuleRow(DrawContext ctx, Module m, int px, int ry, boolean hov) {
        m.highlight().set(m.enabled() ? 1f : 0f);
        m.hover().set(hov ? 1f : 0f);
        float on = m.highlight().get(), hv = m.hover().get();
        int x = px + 5, w = PW - 10, h = ROW_H - 2;

        // Subtle hover highlight
        if (hv > 0.01f) {
            Gfx.roundRect(ctx, x, ry + 1, w, h, 5, fa(Theme.alpha(Theme.WHITE, 0.06f * hv)));
        }

        // Sleek translucent active state with crisp border + left accent bar
        if (on > 0.01f) {
            Gfx.roundRect(ctx, x, ry + 1, w, h, 5, fa(Theme.alpha(Theme.PRIMARY, 0.22f * on)));
            Gfx.roundRect(ctx, x, ry + 1, 2, h, 1, fa(Theme.alpha(Theme.ELECTRIC, 0.95f * on)));
        }

        float bright = Math.max(on, hv * 0.65f);
        int textX = x + 7 + Math.round(on * 2f);
        Gfx.text(ctx, m.name(), textX, ry + 5, fa(Theme.lerp(Theme.SILVER, Theme.WHITE, bright)));

        if (m.key() >= 0) {
            Gfx.textRight(ctx, KeyNames.name(m.key()), x + w - 6, ry + 5, fa(Theme.lerp(Theme.MUTED, Theme.ELECTRIC, on)));
        } else if (hv > 0.2f) {
            for (int i = 0; i < 3; i++)
                Gfx.rect(ctx, x + w - 15 + i * 3, ry + 9, 1, 2, fa(Theme.alpha(Theme.lerp(Theme.MUTED, Theme.WHITE, on), hv)));
        }
    }

    // -- tooltip

    private List<String> wrap(String s, int maxW) {
        List<String> out = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String word : s.split(" ")) {
            String test = line.length() == 0 ? word : line + " " + word;
            if (Gfx.width(test) > maxW && line.length() > 0) {
                out.add(line.toString());
                line = new StringBuilder(word);
            } else {
                line = new StringBuilder(test);
            }
        }
        if (line.length() > 0) out.add(line.toString());
        return out;
    }

    private void renderTooltip(DrawContext ctx, int mx, int my) {
        if (popup != null || hoveredModule == null || dragPanel != null) {
            tipAnim.set(0f);
        } else {
            tipModule = hoveredModule;
            tipAnim.set(System.currentTimeMillis() - hoverStart > 350 ? 1f : 0f);
        }
        float a = tipAnim.get();
        if (a < 0.02f || tipModule == null) return;
        List<String> lines = wrap(tipModule.description(), 196);
        lines.add("Right-click for settings");
        int w = 0;
        for (String l : lines) w = Math.max(w, Gfx.width(l));
        w += 18;
        int h = lines.size() * 11 + 10;
        int x = Math.min(width - w - 6, mx + 12), y = Math.min(height - h - 6, my + 14);
        Gfx.roundRect(ctx, x + 1, y + 3, w, h, 7, Theme.alpha(0x66000000, a));
        Gfx.roundRect(ctx, x - 1, y - 1, w + 2, h + 2, 8, Theme.alpha(Theme.BORDER, a));
        Gfx.roundRect(ctx, x, y, w, h, 7, Theme.alpha(Theme.BG_SECOND, a));
        for (int i = 0; i < lines.size(); i++) {
            boolean hint = i == lines.size() - 1;
            Gfx.text(ctx, lines.get(i), x + 9, y + 6 + i * 11,
                    Theme.alpha(hint ? Theme.MUTED : Theme.WHITE, a));
        }
    }

    // -- settings popup

    private int popupRowHeight(Setting<?> s) {
        if (s instanceof NumberSetting) return 36;
        if (s instanceof ColorSetting) return 26 + 3 * 17 + 22;
        return 26;
    }

    private int popupContentHeight(Module m) {
        int h = 10 + 20;
        if (m.settings().isEmpty()) h += 22;
        for (Setting<?> s : m.settings()) h += popupRowHeight(s);
        h += 12 + 16 + 30;
        h += 12 + 16 + 30;
        return h + 6;
    }

    private void drawSwitch(DrawContext ctx, int x, int y, int w, int h, float on, IntUnaryOperator a) {
        Gfx.roundRect(ctx, x, y, w, h, h / 2, a.applyAsInt(Theme.lerp(Theme.BORDER, Theme.PRIMARY, on)));
        int k = h - 4;
        Gfx.roundRect(ctx, x + 2 + Math.round((w - h) * on), y + 2, k, k, k / 2, a.applyAsInt(Theme.WHITE));
    }

    private void pill(DrawContext ctx, int mx, int my, int x, int y, int w, int h, String label, boolean primary,
                      IntUnaryOperator a, Runnable left, Runnable right) {
        boolean hov = Gfx.in(mx, my, x, y, w, h);
        int bg = primary ? (hov ? Theme.BRIGHT : Theme.PRIMARY) : (hov ? Theme.ELEVATED : Theme.BG_SECOND);
        Gfx.roundRect(ctx, x, y, w, h, 5, a.applyAsInt(bg));
        Gfx.textCentered(ctx, label, x + w / 2, y + (h - 8) / 2, a.applyAsInt(primary ? Theme.WHITE : Theme.SILVER));
        phits.add(new PHit(x, y, w, h, left, right, true));
    }

    private void applySlider(SliderHit s, int mx) {
        double ratio = Math.max(0, Math.min(1, (mx - s.x()) / (double) s.w()));
        s.set().accept(ratio);
        settingsChanged = true;
    }

    private void renderPopup(DrawContext ctx, int mx, int my) {
        popupAnim.set(popup != null ? 1f : 0f);
        float t = popupAnim.get();
        if (popup != null) popupShown = popup;
        if (popupShown == null) return;
        if (t < 0.02f && popup == null) { popupShown = null; return; }
        Module m = popupShown;
        IntUnaryOperator A = c -> Theme.alpha(c, t);

        phits.clear();
        psliders.clear();
        if (activeSlider != null) applySlider(activeSlider, mx);

        Gfx.rect(ctx, 0, 0, width, height, Theme.alpha(Theme.BG_MAIN, 0.62f * t));

        int headerH = 50;
        List<String> desc = wrap(m.description(), POP_W - 28);
        int descH = desc.size() * 10 + 12;
        int content = popupContentHeight(m);
        int cardH = Math.min(height - 50, headerH + descH + content);
        int x = (width - POP_W) / 2, y = (height - cardH) / 2 + Math.round((1f - t) * 16f);
        pCardX = x; pCardY = y; pCardH = cardH;

        Gfx.roundRect(ctx, x + 2, y + 4, POP_W, cardH, 10, A.applyAsInt(0x66000000));
        Gfx.roundRect(ctx, x - 1, y - 1, POP_W + 2, cardH + 2, 11, A.applyAsInt(Theme.alpha(Theme.ELECTRIC, 0.25f)));
        Gfx.roundRect(ctx, x, y, POP_W, cardH, 10, A.applyAsInt(Theme.PANEL));

        // banner
        Gfx.roundRect(ctx, x, y, POP_W, headerH, 10, A.applyAsInt(Theme.ELEVATED));
        Gfx.rect(ctx, x, y + headerH / 2, POP_W, headerH / 2, A.applyAsInt(Theme.ELEVATED));
        Gfx.rect(ctx, x, y + headerH, POP_W, 1, A.applyAsInt(Theme.alpha(Theme.BORDER, 0.9f)));
        Icons.draw(ctx, m.category().icon, x + POP_W - 70, y + 6, A.applyAsInt(Theme.alpha(Theme.ELECTRIC, 0.35f)));

        int bx = x + 10, by = y + (headerH - 20) / 2;
        boolean backHov = Gfx.in(mx, my, bx, by, 20, 20);
        Gfx.roundRect(ctx, bx, by, 20, 20, 10, A.applyAsInt(backHov ? Theme.BORDER : Theme.BG_SECOND));
        Gfx.chevronSide(ctx, bx + 9, by + 10, false, A.applyAsInt(Theme.SILVER));
        phits.add(new PHit(bx, by, 20, 20, () -> popup = null, null, false));

        Gfx.text(ctx, m.name(), x + 38, y + (headerH - 8) / 2, A.applyAsInt(Theme.WHITE));
        m.highlight().set(m.enabled() ? 1f : 0f);
        int sx = x + POP_W - 46, sy = y + (headerH - 16) / 2;
        drawSwitch(ctx, sx, sy, 34, 16, m.highlight().get(), A);
        phits.add(new PHit(sx, sy, 34, 16, m::toggle, m::toggle, false));

        for (int i = 0; i < desc.size(); i++)
            Gfx.text(ctx, desc.get(i), x + 14, y + headerH + 7 + i * 10, A.applyAsInt(Theme.SILVER));

        // scrolling content
        int top = y + headerH + descH, bottom = y + cardH - 4;
        pViewTop = top;
        pViewBottom = bottom;
        int viewH = bottom - top;
        float maxScroll = Math.max(0, content - viewH);
        popupScroll = Math.max(0, Math.min(popupScroll, maxScroll));
        popupScrollAnim.set(popupScroll);
        int sc = Math.round(popupScrollAnim.get());

        Gfx.rect(ctx, x + 14, top - 2, POP_W - 28, 1, A.applyAsInt(Theme.alpha(Theme.BORDER, 0.6f)));
        ctx.enableScissor(x + 1, top, x + POP_W - 1, bottom);
        int cy = top - sc + 8;

        Gfx.text(ctx, "Settings", x + 14, cy + 6, A.applyAsInt(Theme.MUTED));
        pill(ctx, mx, my, x + POP_W - 14 - 54, cy + 2, 54, 15, "Reset all", false, A, () -> {
            for (Setting<?> s : m.settings()) s.reset();
            settingsChanged = true;
        }, null);
        cy += 20;

        if (m.settings().isEmpty()) {
            Gfx.text(ctx, "This module has no settings.", x + 14, cy + 6, A.applyAsInt(Theme.MUTED));
            cy += 22;
        }
        for (Setting<?> s : m.settings()) {
            int rh = popupRowHeight(s);
            if (!s.isDefault()) Gfx.roundRect(ctx, x + 6, cy + rh / 2 - 2, 3, 3, 1, A.applyAsInt(Theme.PRIMARY));
            int labelCol = A.applyAsInt(Theme.WHITE);

            if (s instanceof BoolSetting b) {
                Gfx.text(ctx, b.name(), x + 14, cy + (rh - 8) / 2, labelCol);
                b.anim.set(b.get() ? 1f : 0f);
                drawSwitch(ctx, x + POP_W - 14 - 30, cy + (rh - 14) / 2, 30, 14, b.anim.get(), A);
                Runnable flip = () -> { b.toggle(); settingsChanged = true; };
                phits.add(new PHit(x + 8, cy, POP_W - 16, rh, flip, flip, true));
            } else if (s instanceof ModeSetting md) {
                Gfx.text(ctx, md.name(), x + 14, cy + (rh - 8) / 2, labelCol);
                String v = md.get();
                int pw = Math.max(64, Gfx.width(v) + 28);
                int px = x + POP_W - 14 - pw, py = cy + (rh - 18) / 2;
                boolean hov = Gfx.in(mx, my, px, py, pw, 18);
                Gfx.roundRect(ctx, px, py, pw, 18, 5, A.applyAsInt(hov ? Theme.ELEVATED : Theme.BG_SECOND));
                Gfx.text(ctx, v, px + 8, py + 5, A.applyAsInt(Theme.WHITE));
                Gfx.chevron(ctx, px + pw - 9, py + 8, true, A.applyAsInt(Theme.SILVER));
                phits.add(new PHit(px, py, pw, 18, () -> { md.next(); settingsChanged = true; },
                        () -> { md.prev(); settingsChanged = true; }, true));
            } else if (s instanceof NumberSetting n) {
                Gfx.text(ctx, n.name(), x + 14, cy + 6, labelCol);
                String d = n.display();
                int bw = Gfx.width(d) + 12;
                Gfx.roundRect(ctx, x + POP_W - 14 - bw, cy + 3, bw, 15, 6, A.applyAsInt(Theme.BG_SECOND));
                Gfx.textRight(ctx, d, x + POP_W - 14 - 6, cy + 7, A.applyAsInt(Theme.WHITE));
                int tx = x + 14, tw = POP_W - 28, ty = cy + 26;
                Gfx.roundRect(ctx, tx, ty, tw, 4, 2, A.applyAsInt(Theme.BORDER));
                int fill = Math.max(4, (int) Math.round(tw * n.ratio()));
                Gfx.roundRect(ctx, tx, ty, fill, 4, 2, A.applyAsInt(Theme.PRIMARY));
                Gfx.roundRect(ctx, tx + fill - 4, ty - 2, 8, 8, 4, A.applyAsInt(Theme.WHITE));
                psliders.add(new SliderHit(tx, cy + 20, tw, 16, r -> n.set(n.min() + r * (n.max() - n.min()))));
            } else if (s instanceof ColorSetting cs) {
                Gfx.text(ctx, cs.name(), x + 14, cy + 9, labelCol);
                String hex = cs.hex();
                int bw = Gfx.width(hex) + 12;
                Gfx.roundRect(ctx, x + POP_W - 14 - bw, cy + 5, bw, 15, 6, A.applyAsInt(Theme.BG_SECOND));
                Gfx.textRight(ctx, hex, x + POP_W - 14 - 6, cy + 9, A.applyAsInt(Theme.WHITE));
                Gfx.roundRect(ctx, x + POP_W - 14 - bw - 20, cy + 5, 15, 15, 4, A.applyAsInt(Theme.BORDER));
                Gfx.roundRect(ctx, x + POP_W - 14 - bw - 19, cy + 6, 13, 13, 3, A.applyAsInt(0xFF000000 | cs.rgb()));
                String[] ch = {"R", "G", "B"};
                int[] chCol = {0xFF5C5C, 0x5CFF8A, 0x5C9BFF};
                for (int i = 0; i < 3; i++) {
                    final int idx = i;
                    int ry = cy + 26 + i * 17;
                    Gfx.text(ctx, ch[i], x + 14, ry + 3, A.applyAsInt(Theme.MUTED));
                    int tx = x + 28, tw = POP_W - 28 - 14 - 26;
                    Gfx.roundRect(ctx, tx, ry + 5, tw, 4, 2, A.applyAsInt(Theme.BORDER));
                    int fill = Math.max(4, (int) Math.round(tw * cs.channel(i) / 255.0));
                    Gfx.roundRect(ctx, tx, ry + 5, fill, 4, 2, A.applyAsInt(0xFF000000 | chCol[i]));
                    Gfx.roundRect(ctx, tx + fill - 4, ry + 3, 8, 8, 4, A.applyAsInt(Theme.WHITE));
                    Gfx.textRight(ctx, String.valueOf(cs.channel(i)), x + POP_W - 14, ry + 3, A.applyAsInt(Theme.SILVER));
                    psliders.add(new SliderHit(tx, ry, tw, 14, r -> cs.setChannel(idx, (int) Math.round(r * 255))));
                }
                int py = cy + 26 + 3 * 17 + 3;
                for (int i = 0; i < PRESETS.length; i++) {
                    final int rgb = PRESETS[i];
                    int px = x + 14 + i * 20;
                    boolean sel = cs.rgb() == rgb;
                    Gfx.roundRect(ctx, px - 1, py - 1, 17, 14, 4, A.applyAsInt(sel ? Theme.WHITE : Theme.BORDER));
                    Gfx.roundRect(ctx, px, py, 15, 12, 3, A.applyAsInt(0xFF000000 | rgb));
                    phits.add(new PHit(px, py, 15, 12, () -> { cs.set(rgb); settingsChanged = true; }, null, true));
                }
            }
            Gfx.rect(ctx, x + 14, cy + rh - 1, POP_W - 28, 1, A.applyAsInt(Theme.alpha(Theme.BORDER, 0.45f)));
            cy += rh;
        }

        // keybind
        cy += 12;
        Gfx.text(ctx, "Keybind", x + 14, cy + 2, A.applyAsInt(Theme.MUTED));
        cy += 16;
        Gfx.text(ctx, "Key", x + 14, cy + 11, A.applyAsInt(Theme.WHITE));
        boolean wait = listening == m;
        String keyLabel = wait ? "press a key..." : (m.key() >= 0 ? KeyNames.name(m.key()) : "None");
        int kx = x + POP_W - 14 - 134;
        pill(ctx, mx, my, kx, cy + 6, 84, 18, keyLabel, wait, A, () -> listening = m, null);
        pill(ctx, mx, my, kx + 88, cy + 6, 46, 18, "Clear", false, A, () -> {
            m.setKey(-1);
            listening = null;
            settingsChanged = true;
        }, null);
        cy += 30;

        // config
        cy += 12;
        Gfx.text(ctx, "Config", x + 14, cy + 2, A.applyAsInt(Theme.MUTED));
        cy += 16;
        int bw2 = (POP_W - 28 - 6) / 2;
        pill(ctx, mx, my, x + 14, cy + 4, bw2, 22, "Copy Config", true, A, () -> {
            MinecraftClient.getInstance().keyboard.setClipboard(ConfigManager.exportModule(m));
            NotificationManager.push(m.name(), "Config copied");
        }, null);
        pill(ctx, mx, my, x + 14 + bw2 + 6, cy + 4, bw2, 22, "Paste Config", false, A, () -> {
            boolean ok = ConfigManager.importModule(m, MinecraftClient.getInstance().keyboard.getClipboard());
            NotificationManager.push(m.name(), ok ? "Config pasted" : "Clipboard is not a config");
            settingsChanged = true;
        }, null);
        ctx.disableScissor();

        if (maxScroll > 0) {
            int barH = Math.max(14, Math.round(viewH * (viewH / (float) content)));
            int barY = top + Math.round((viewH - barH) * (sc / maxScroll));
            Gfx.roundRect(ctx, x + POP_W - 5, barY, 2, barH, 1, A.applyAsInt(Theme.alpha(Theme.ELECTRIC, 0.5f)));
        }
    }

    // -- stats

    private void renderStats(DrawContext ctx) {
        int w = 320, x = width / 2 - w / 2, y = 48, h = 200;
        card(ctx, x, y, w, h);
        Gfx.text(ctx, "PERFORMANCE", x + 12, y + 10, Theme.ELECTRIC);

        String[][] lines = {
            {"FPS", String.valueOf(PerfMonitor.fps())},
            {"Avg frame time", String.format(Locale.ROOT, "%.2f ms", PerfMonitor.avgFrameMs())},
            {"1% low", PerfMonitor.onePercentLowFps() + " fps"},
            {"Memory", PerfMonitor.usedMemoryMb() + " / " + PerfMonitor.maxMemoryMb() + " MB"},
            {"Modules enabled", countEnabled() + " / " + ModuleManager.all().size()},
            {"Profile", ConfigManager.activeProfile()},
        };
        for (int i = 0; i < lines.length; i++) {
            int ly = y + 26 + i * 12;
            Gfx.text(ctx, lines[i][0], x + 12, ly, Theme.MUTED);
            Gfx.textRight(ctx, lines[i][1], x + w - 12, ly, Theme.WHITE);
        }

        int gx = x + 12, gy = y + 108, gw = w - 24, gh = 70;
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
        Gfx.roundRect(ctx, x + 1, y + 4, w, h, 9, 0x55000000);
        Gfx.roundRect(ctx, x - 1, y - 1, w + 2, h + 2, 10, Theme.alpha(Theme.ELECTRIC, 0.22f));
        Gfx.roundRect(ctx, x, y, w, h, 9, Theme.alpha(Theme.PANEL, 0.88f));
    }

    private void renderConfig(DrawContext ctx, int mx, int my) {
        hits.clear();
        int w = 340, x = width / 2 - w / 2, y = 48, h = 236;
        card(ctx, x, y, w, h);

        Gfx.logo(ctx, x + 12, y + 12, 64);
        Gfx.text(ctx, "JERN", x + 88, y + 16, Theme.WHITE);
        Gfx.text(ctx, "CLIENT", x + 88 + Gfx.width("JERN"), y + 16, Theme.ELECTRIC);
        Gfx.text(ctx, "PREMIUM EDITION", x + 88, y + 28, Theme.SILVER);
        Gfx.text(ctx, "BUILT DIFFERENT.", x + 88, y + 40, Theme.ELECTRIC);
        Gfx.text(ctx, "v" + JernClient.version() + "  |  Minecraft 1.21.11", x + 88, y + 56, Theme.MUTED);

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

        by += 28;
        Gfx.text(ctx, "GUI KEY", x + 12, by + 4, Theme.ELECTRIC);
        boolean wait = listening == GUI_KEY_TARGET;
        String label = wait ? "press a key..." : KeyNames.name(ConfigManager.guiKey());
        button(ctx, mx, my, x + 70, by, 110, 16, label, wait, () -> listening = GUI_KEY_TARGET);
    }

    private void button(DrawContext ctx, int mx, int my, int x, int y, int w, int h,
                        String label, boolean active, Runnable action) {
        boolean hov = Gfx.in(mx, my, x, y, w, h);
        int bg = active ? Theme.alpha(Theme.PRIMARY, 0.35f)
                : hov ? Theme.ELEVATED : Theme.alpha(Theme.BG_SECOND, 0.92f);
        Gfx.roundRect(ctx, x - 1, y - 1, w + 2, h + 2, 5, active ? Theme.ELECTRIC : hov ? Theme.BRIGHT : Theme.BORDER);
        Gfx.roundRect(ctx, x, y, w, h, 4, bg);
        Gfx.textCentered(ctx, label, x + w / 2, y + (h - 8) / 2, active ? Theme.WHITE : Theme.SILVER);
        hits.add(new Hit(x, y, w, h, action));
    }

    // -- tabs

    private int tabX(Tab t) { return width / 2 - (Tab.values().length * TAB_W) / 2 + t.ordinal() * TAB_W; }
    private int tabY() { return height - 34; }

    private void renderTabs(DrawContext ctx, int mx, int my) {
        int fx = tabX(Tab.PANELS) - 4, fy = tabY() - 4, fw = Tab.values().length * TAB_W + 8, fh = TAB_H + 8;
        Gfx.roundRect(ctx, fx, fy + 3, fw, fh, fh / 2, 0x4D000000);
        Gfx.roundRect(ctx, fx - 1, fy - 1, fw + 2, fh + 2, fh / 2 + 1, Theme.alpha(Theme.BORDER, 0.85f));
        Gfx.roundRect(ctx, fx, fy, fw, fh, fh / 2, Theme.alpha(Theme.BG_SECOND, 0.94f));
        for (Tab t : Tab.values()) {
            int x = tabX(t), y = tabY();
            boolean active = t == tab;
            boolean hov = Gfx.in(mx, my, x, y, TAB_W, TAB_H);
            if (active) {
                Gfx.roundRect(ctx, x, y, TAB_W, TAB_H, TAB_H / 2, Theme.alpha(Theme.PRIMARY, 0.88f));
            } else if (hov) {
                Gfx.roundRect(ctx, x, y, TAB_W, TAB_H, TAB_H / 2, Theme.alpha(Theme.WHITE, 0.07f));
            }
            Gfx.textCentered(ctx, t.label, x + TAB_W / 2, y + (TAB_H - 8) / 2, active ? Theme.WHITE : Theme.MUTED);
        }
    }

    // ---------------------------------------------------------------- input

    private boolean popupClick(int mx, int my, int btn) {
        if (!Gfx.in(mx, my, pCardX, pCardY, POP_W, pCardH)) {
            popup = null;
            listening = null;
            return true;
        }
        listening = null;
        for (SliderHit s : psliders) {
            if (my >= pViewTop && my < pViewBottom && Gfx.in(mx, my, s.x(), s.y(), s.w(), s.h())) {
                activeSlider = s;
                applySlider(s, mx);
                return true;
            }
        }
        for (PHit h : phits) {
            if (h.content() && (my < pViewTop || my >= pViewBottom)) continue;
            if (Gfx.in(mx, my, h.x(), h.y(), h.w(), h.h())) {
                Runnable r = btn == 0 ? h.left() : (btn == 1 ? h.right() : null);
                if (r != null) r.run();
                return true;
            }
        }
        return true;
    }

    private void openPopup(Module m) {
        popup = m;
        popupShown = m;
        popupScroll = 0;
        popupScrollAnim.snap(0f);
        listening = null;
        activeSlider = null;
    }

    @Override
    public boolean mouseClicked(Click click, boolean doubled) {
        int mx = (int) click.x(), my = (int) click.y(), btn = click.button();

        if (popup != null) return popupClick(mx, my, btn);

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

        searchFocused = Gfx.in(mx, my, searchX(), 11, SEARCH_W, SEARCH_H);
        if (searchFocused) return true;

        for (int i = panels.size() - 1; i >= 0; i--) {
            Panel p = panels.get(i);
            if (!panelVisible(p)) continue;
            int x = p.st.x, y = panelY(p);
            int shown = shownHeight(p);

            if (Gfx.in(mx, my, x, y, PW, HEADER_H)) {
                panels.remove(p);
                panels.add(p);
                if (btn == 1 || (btn == 0 && mx >= x + PW - 20)) {
                    p.st.collapsed = !p.st.collapsed;
                    ConfigManager.saveAll();
                } else if (btn == 0) {
                    dragPanel = p;
                    dragDX = mx - x;
                    dragDY = my - p.st.y;
                    dragMoved = false;
                }
                return true;
            }
            int top = y + HEADER_H;
            if (shown > 0 && Gfx.in(mx, my, x, top, PW, shown)) {
                int rel = my - top + Math.round(p.scroll.get());
                int idx = (rel - 4) / ROW_H;
                if (rel >= 4 && idx >= 0 && idx < p.mods.size()) {
                    Module m = p.mods.get(idx);
                    if (btn == 0) m.toggle();
                    else if (btn == 1) openPopup(m);
                }
                return true;
            }
        }
        return super.mouseClicked(click, doubled);
    }

    @Override
    public boolean mouseReleased(Click click) {
        baseView.release();
        boolean save = dragMoved || activeSlider != null || settingsChanged;
        dragPanel = null;
        activeSlider = null;
        dragMoved = false;
        settingsChanged = false;
        if (save) ConfigManager.saveAll();
        return true;
    }

    @Override
    public boolean mouseDragged(Click click, double offsetX, double offsetY) {
        return dragPanel != null || activeSlider != null;
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double horizontal, double vertical) {
        if (popup != null) {
            if (Gfx.in((int) mx, (int) my, pCardX, pCardY, POP_W, pCardH)) popupScroll -= (float) vertical * 22f;
            return true;
        }
        if (tab == Tab.BASES) return baseView.scroll(mx, my, vertical);
        if (tab != Tab.PANELS) return false;
        for (int i = panels.size() - 1; i >= 0; i--) {
            Panel p = panels.get(i);
            if (!panelVisible(p)) continue;
            int shown = shownHeight(p);
            if (Gfx.in((int) mx, (int) my, p.st.x, panelY(p) + HEADER_H, PW, shown)) {
                p.scrollTarget -= (float) vertical * 28f;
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

        if (popup != null) {
            if (key == GLFW.GLFW_KEY_ESCAPE) popup = null;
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
            return true;
        }

        if (key == ConfigManager.guiKey()) {
            close();
            return true;
        }
        return super.keyPressed(input);
    }

    @Override
    public boolean charTyped(CharInput input) {
        if (searchFocused && popup == null) {
            int cp = input.codepoint();
            if (cp >= 32 && cp != 127 && query.length() < 24) query += new String(Character.toChars(cp));
            return true;
        }
        return super.charTyped(input);
    }
}
