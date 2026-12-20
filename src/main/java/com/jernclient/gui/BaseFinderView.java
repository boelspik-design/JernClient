package com.jernclient.gui;

import com.jernclient.basefinder.BaseFinder;
import com.jernclient.basefinder.Cat;
import com.jernclient.basefinder.ChunkResult;
import com.jernclient.basefinder.Finding;
import com.jernclient.basefinder.TunnelTracker;
import com.jernclient.core.ModuleManager;
import com.jernclient.module.BaseFinderModule;
import com.jernclient.notify.NotificationManager;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** "Bases" tab: ranked findings on the left, pannable and zoomable chunk map on the right. */
public final class BaseFinderView {
    private static final int LIST_W = 214, ROW = 30, DETAIL_H = 104;

    private record Hit(int x, int y, int w, int h, Runnable action) {}

    private final List<Hit> hits = new ArrayList<>();
    private double centerCX, centerCZ;
    private boolean centered;
    private int cell = 5;
    private float listScroll;
    private Finding selected;

    private boolean panning, dragged;
    private int lastMX, lastMY, pressX, pressY;

    // layout of the last render, reused for input
    private int mapX, mapY, mapW, mapH, listX, listY, listH;
    private List<Finding> shown = new ArrayList<>();

    // ---------------------------------------------------------------- render

    public void render(DrawContext ctx, int mx, int my, int x, int y, int w, int h) {
        MinecraftClient mc = MinecraftClient.getInstance();
        hits.clear();
        card(ctx, x, y, w, h);

        double px = mc.player == null ? 0 : mc.player.getX();
        double pz = mc.player == null ? 0 : mc.player.getZ();
        if (!centered) {
            centerCX = px / 16.0;
            centerCZ = pz / 16.0;
            centered = true;
        }
        shown = BaseFinder.findings(px, pz);
        if (selected != null && !shown.contains(selected)) selected = null;

        // header / status
        Gfx.text(ctx, "BASE FINDER", x + 10, y + 8, Theme.ELECTRIC);
        String status;
        int statusColor = Theme.MUTED;
        if (!BaseFinder.running()) {
            status = "Base Finder is OFF - enable it in the Base Finding panel";
            statusColor = Theme.BRIGHT;
        } else {
            status = BaseFinder.scannedChunks() + " chunks scanned  |  " + BaseFinder.queued() + " queued  |  "
                    + shown.size() + " findings  |  " + shortDim(BaseFinder.dimKey());
        }
        Gfx.textRight(ctx, status, x + w - 10, y + 8, statusColor);

        listX = x + 8;
        listY = y + 24;
        listH = h - 24 - 8 - DETAIL_H - 6;
        mapX = x + LIST_W + 16;
        mapY = y + 24;
        mapW = w - LIST_W - 24;
        mapH = h - 32;

        renderList(ctx, mx, my);
        renderDetails(ctx, mx, my, x + 8, y + h - 8 - DETAIL_H);
        renderMap(ctx, mx, my, px, pz);
    }

    private static String shortDim(String k) {
        int i = k.indexOf(':');
        return i >= 0 ? k.substring(i + 1) : k;
    }

    private void card(DrawContext ctx, int x, int y, int w, int h) {
        Gfx.roundRect(ctx, x + 1, y + 3, w, h, 9, 0x59000000);
        Gfx.roundRect(ctx, x - 1, y - 1, w + 2, h + 2, 10, Theme.alpha(Theme.ELECTRIC, 0.20f));
        Gfx.roundRect(ctx, x, y, w, h, 9, Theme.alpha(Theme.PANEL, 0.97f));
    }

    private void button(DrawContext ctx, int mx, int my, int x, int y, int w, int h, String label, Runnable a) {
        boolean hov = Gfx.in(mx, my, x, y, w, h);
        Gfx.roundRect(ctx, x - 1, y - 1, w + 2, h + 2, 5, hov ? Theme.BRIGHT : Theme.BORDER);
        Gfx.roundRect(ctx, x, y, w, h, 4, hov ? Theme.ELEVATED : Theme.alpha(Theme.BG_SECOND, 0.95f));
        Gfx.textCentered(ctx, label, x + w / 2, y + (h - 8) / 2, Theme.SILVER);
        hits.add(new Hit(x, y, w, h, a));
    }

    // ---------------------------------------------------------------- list

    private void renderList(DrawContext ctx, int mx, int my) {
        Gfx.roundRect(ctx, listX, listY, LIST_W, listH, 6, Theme.alpha(Theme.BG_SECOND, 0.85f));
        int total = shown.size() * ROW;
        listScroll = Math.max(0, Math.min(listScroll, Math.max(0, total - listH + 6)));

        MinecraftClient mc = MinecraftClient.getInstance();
        double px = mc.player == null ? 0 : mc.player.getX();
        double pz = mc.player == null ? 0 : mc.player.getZ();

        ctx.enableScissor(listX, listY, listX + LIST_W, listY + listH);
        if (shown.isEmpty()) {
            Gfx.text(ctx, BaseFinder.running() ? "Nothing yet. Keep exploring." : "Waiting for Base Finder.",
                    listX + 8, listY + 8, Theme.MUTED);
            Gfx.text(ctx, "Findings appear once an area scores", listX + 8, listY + 22, Theme.MUTED);
            Gfx.text(ctx, "above the Min base score.", listX + 8, listY + 32, Theme.MUTED);
        }
        for (int i = 0; i < shown.size(); i++) {
            Finding f = shown.get(i);
            int ry = listY + 3 + i * ROW - (int) listScroll;
            if (ry + ROW < listY || ry > listY + listH) continue;
            boolean sel = f == selected;
            boolean hov = Gfx.in(mx, my, listX, ry, LIST_W, ROW - 2) && Gfx.in(mx, my, listX, listY, LIST_W, listH);
            if (sel) Gfx.roundRect(ctx, listX + 3, ry, LIST_W - 6, ROW - 3, 5, Theme.alpha(Theme.PRIMARY, 0.85f));
            else if (hov) Gfx.roundRect(ctx, listX + 3, ry, LIST_W - 6, ROW - 3, 5, Theme.alpha(Theme.WHITE, 0.07f));

            double dx = f.cx - px, dz = f.cz - pz;
            Gfx.text(ctx, f.type, listX + 9, ry + 4, Theme.WHITE);
            Gfx.textRight(ctx, Math.round(f.confidence * 100) + "%", listX + LIST_W - 9, ry + 4,
                    sel ? Theme.WHITE : Theme.ELECTRIC);
            String sub = BaseFinder.compass(dx, dz) + " " + BaseFinder.fmtDist(Math.sqrt(dx * dx + dz * dz))
                    + "   " + f.cx + ", " + f.cz + (f.saved ? "   saved" : "");
            Gfx.text(ctx, sub, listX + 9, ry + 15, sel ? Theme.WHITE : Theme.MUTED);
            int barW = LIST_W - 24;
            Gfx.roundRect(ctx, listX + 9, ry + ROW - 7, barW, 2, 1, Theme.alpha(Theme.BORDER, 0.9f));
            Gfx.roundRect(ctx, listX + 9, ry + ROW - 7, Math.max(2, Math.round(barW * f.confidence)), 2, 1,
                    sel ? Theme.WHITE : Theme.ELECTRIC);
        }
        ctx.disableScissor();
    }

    // ---------------------------------------------------------------- details

    private void renderDetails(DrawContext ctx, int mx, int my, int x, int y) {
        Gfx.roundRect(ctx, x, y, LIST_W, DETAIL_H, 6, Theme.alpha(Theme.BG_SECOND, 0.85f));
        if (selected == null) {
            Gfx.text(ctx, "Select a finding to see details.", x + 9, y + 9, Theme.MUTED);
            Gfx.text(ctx, "Click the list or a marker on the map.", x + 9, y + 21, Theme.MUTED);
            return;
        }
        Finding f = selected;
        Gfx.text(ctx, f.type, x + 9, y + 7, Theme.WHITE);
        Gfx.textRight(ctx, String.format(Locale.ROOT, "score %.0f", f.score), x + LIST_W - 9, y + 7, Theme.ELECTRIC);
        Gfx.text(ctx, "Hot spot  " + f.x + ", " + f.y + ", " + f.z, x + 9, y + 19, Theme.SILVER);
        Gfx.text(ctx, "Area  " + f.chunks + " chunks  |  natural overlap " + Math.round(f.discount * 100) + "%",
                x + 9, y + 30, Theme.MUTED);

        // top three evidence categories
        Integer[] order = {0, 1, 2, 3, 4, 5, 6};
        java.util.Arrays.sort(order, (a, b) -> Float.compare(f.cats[b], f.cats[a]));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 3; i++) {
            if (f.cats[order[i]] < 1f) break;
            if (sb.length() > 0) sb.append("  ");
            sb.append(Cat.values()[order[i]].label).append(' ').append(Math.round(f.cats[order[i]]));
        }
        Gfx.text(ctx, sb.length() == 0 ? "Remembered from an earlier visit" : sb.toString(), x + 9, y + 41, Theme.MUTED);

        int by = y + DETAIL_H - 24;
        button(ctx, mx, my, x + 8, by, 60, 16, "Copy", () -> {
            MinecraftClient.getInstance().keyboard.setClipboard(f.x + " " + f.y + " " + f.z);
            NotificationManager.push("Copied", f.x + " " + f.y + " " + f.z);
        });
        button(ctx, mx, my, x + 72, by, 60, 16, "Center", () -> {
            centerCX = f.cx / 16.0;
            centerCZ = f.cz / 16.0;
        });
        if (f.saved) {
            button(ctx, mx, my, x + 136, by, 64, 16, "Remove", () -> {
                BaseFinder.deleteSaved(f);
                selected = null;
            });
        }
    }

    // ---------------------------------------------------------------- map

    private int toX(double chunkX) { return mapX + mapW / 2 + (int) Math.round((chunkX - centerCX) * cell); }
    private int toY(double chunkZ) { return mapY + mapH / 2 + (int) Math.round((chunkZ - centerCZ) * cell); }

    private static int tier(ChunkResult r) {
        float s = r.score;
        int c;
        if (s >= 60) c = Theme.WHITE;
        else if (s >= 30) c = Theme.ELECTRIC;
        else if (s >= 14) c = Theme.BRIGHT;
        else if (s >= 6) c = Theme.PRIMARY;
        else if (s >= 2) c = Theme.alpha(Theme.PRIMARY, 0.45f);
        else c = Theme.ELEVATED;
        return r.discount > 0.5f ? Theme.lerp(c, Theme.MUTED, 0.6f) : c;
    }

    private void renderMap(DrawContext ctx, int mx, int my, double px, double pz) {
        if (panning) {
            if (Math.abs(mx - pressX) + Math.abs(my - pressY) > 3) dragged = true;
            if (dragged) {
                centerCX -= (mx - lastMX) / (double) cell;
                centerCZ -= (my - lastMY) / (double) cell;
            }
        }
        lastMX = mx;
        lastMY = my;

        Gfx.roundRect(ctx, mapX - 1, mapY - 1, mapW + 2, mapH + 2, 6, Theme.alpha(Theme.BORDER, 0.9f));
        Gfx.roundRect(ctx, mapX, mapY, mapW, mapH, 5, Theme.alpha(Theme.BG_MAIN, 0.95f));
        ctx.enableScissor(mapX, mapY, mapX + mapW, mapY + mapH);

        int minCX = (int) Math.floor(centerCX - mapW / 2.0 / cell) - 1;
        int maxCX = (int) Math.ceil(centerCX + mapW / 2.0 / cell) + 1;
        int minCZ = (int) Math.floor(centerCZ - mapH / 2.0 / cell) - 1;
        int maxCZ = (int) Math.ceil(centerCZ + mapH / 2.0 / cell) + 1;

        for (int cx = minCX; cx <= maxCX; cx++) {
            for (int cz = minCZ; cz <= maxCZ; cz++) {
                ChunkResult r = BaseFinder.result(cx, cz);
                if (r == null) continue;
                Gfx.rect(ctx, toX(cx), toY(cz), cell, cell, tier(r));
            }
        }
        // region grid (every 32 chunks = one region file)
        if (cell >= 2) {
            for (int cx = Math.floorDiv(minCX, 32) * 32; cx <= maxCX; cx += 32)
                Gfx.rect(ctx, toX(cx), mapY, 1, mapH, Theme.alpha(Theme.BORDER, 0.55f));
            for (int cz = Math.floorDiv(minCZ, 32) * 32; cz <= maxCZ; cz += 32)
                Gfx.rect(ctx, mapX, toY(cz), mapW, 1, Theme.alpha(Theme.BORDER, 0.55f));
        }

        // tunnels
        for (TunnelTracker.Seg s : BaseFinder.tunnelSegs()) {
            if (s.axis() == 2) continue;
            double a = s.a() / 16.0, b = (s.b() + 1) / 16.0, f = s.fixedB() / 16.0;
            int x1, x2, y1, y2;
            if (s.axis() == 0) { x1 = toX(a); x2 = toX(b); y1 = toY(f); y2 = y1 + 1; }
            else { y1 = toY(a); y2 = toY(b); x1 = toX(f); x2 = x1 + 1; }
            Gfx.rect(ctx, Math.min(x1, x2), Math.min(y1, y2), Math.abs(x2 - x1) + 1, Math.abs(y2 - y1) + 1,
                    Theme.alpha(Theme.SILVER, 0.85f));
        }

        // findings
        for (Finding f : shown) {
            int fx = toX(f.cx / 16.0), fy = toY(f.cz / 16.0);
            boolean sel = f == selected;
            if (!f.saved) {
                int bx1 = toX(f.minX / 16.0), by1 = toY(f.minZ / 16.0);
                int bx2 = toX((f.maxX + 1) / 16.0), by2 = toY((f.maxZ + 1) / 16.0);
                Gfx.border(ctx, bx1, by1, Math.max(3, bx2 - bx1), Math.max(3, by2 - by1),
                        Theme.alpha(sel ? Theme.WHITE : Theme.ELECTRIC, 0.8f));
            }
            int col = sel ? Theme.WHITE : (f.saved ? Theme.SILVER : Theme.ELECTRIC);
            Gfx.rect(ctx, fx - 3, fy, 7, 1, col);
            Gfx.rect(ctx, fx, fy - 3, 1, 7, col);
            if (sel) Gfx.border(ctx, fx - 5, fy - 5, 11, 11, Theme.WHITE);
        }

        // player
        int ppx = toX(px / 16.0), ppy = toY(pz / 16.0);
        Gfx.rect(ctx, ppx - 1, ppy - 1, 3, 3, Theme.WHITE);
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player != null) {
            double yaw = Math.toRadians(mc.player.getYaw());
            Gfx.rect(ctx, ppx + (int) Math.round(-Math.sin(yaw) * 5), ppy + (int) Math.round(Math.cos(yaw) * 5), 1, 1,
                    Theme.ELECTRIC);
        }
        ctx.disableScissor();

        // controls + cursor readout
        button(ctx, mx, my, mapX + mapW - 22, mapY + 4, 18, 14, "+", () -> cell = Math.min(16, cell + 1));
        button(ctx, mx, my, mapX + mapW - 44, mapY + 4, 18, 14, "-", () -> cell = Math.max(1, cell - 1));
        button(ctx, mx, my, mapX + mapW - 78, mapY + 4, 30, 14, "Me", () -> {
            centerCX = px / 16.0;
            centerCZ = pz / 16.0;
        });
        if (Gfx.in(mx, my, mapX, mapY, mapW, mapH)) {
            double wcx = centerCX + (mx - (mapX + mapW / 2.0)) / cell;
            double wcz = centerCZ + (my - (mapY + mapH / 2.0)) / cell;
            ChunkResult r = BaseFinder.result((int) Math.floor(wcx), (int) Math.floor(wcz));
            String t = String.format(Locale.ROOT, "x %d  z %d", (int) Math.floor(wcx * 16), (int) Math.floor(wcz * 16))
                    + (r != null ? String.format(Locale.ROOT, "  score %.1f", r.score) : "  not scanned");
            Gfx.text(ctx, t, mapX + 6, mapY + mapH - 12, Theme.SILVER);
        }
    }

    // ---------------------------------------------------------------- input

    public void click(int mx, int my, int btn) {
        for (Hit h : new ArrayList<>(hits)) {
            if (Gfx.in(mx, my, h.x(), h.y(), h.w(), h.h())) {
                if (btn == 0) h.action().run();
                return;
            }
        }
        if (btn != 0) return;
        if (Gfx.in(mx, my, listX, listY, LIST_W, listH)) {
            int i = (my - listY - 3 + (int) listScroll) / ROW;
            if (i >= 0 && i < shown.size()) {
                selected = shown.get(i);
                centerCX = selected.cx / 16.0;
                centerCZ = selected.cz / 16.0;
            }
            return;
        }
        if (Gfx.in(mx, my, mapX, mapY, mapW, mapH)) {
            panning = true;
            dragged = false;
            pressX = mx;
            pressY = my;
            lastMX = mx;
            lastMY = my;
        }
    }

    public void release() {
        if (panning && !dragged) {
            Finding best = null;
            double bd = 100;
            for (Finding f : shown) {
                double dx = toX(f.cx / 16.0) - pressX, dy = toY(f.cz / 16.0) - pressY;
                double d = dx * dx + dy * dy;
                if (d < bd) { bd = d; best = f; }
            }
            if (best != null) selected = best;
        }
        panning = false;
        dragged = false;
    }

    public boolean scroll(double mx, double my, double vertical) {
        if (Gfx.in((int) mx, (int) my, listX, listY, LIST_W, listH)) {
            listScroll -= (float) vertical * 18f;
            return true;
        }
        if (Gfx.in((int) mx, (int) my, mapX, mapY, mapW, mapH)) {
            cell = Math.max(1, Math.min(16, cell + (vertical > 0 ? 1 : -1)));
            return true;
        }
        return false;
    }
}
