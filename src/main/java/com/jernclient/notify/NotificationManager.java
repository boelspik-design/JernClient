package com.jernclient.notify;

import com.jernclient.anim.Anim;
import com.jernclient.core.ModuleManager;
import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import com.jernclient.module.NotificationsModule;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

import java.util.ArrayList;
import java.util.List;

public final class NotificationManager {
    private static final int MAX = 5;
    private static final long FADE_MS = 260;

    private record Note(String title, String message, long created, long duration) {}

    private static final List<Note> NOTES = new ArrayList<>();

    private NotificationManager() {}

    public static void push(String title, String message) {
        NotificationsModule m = ModuleManager.get(NotificationsModule.class);
        if (m == null || !m.enabled()) return;
        boolean isToggle = "Enabled".equals(message) || "Disabled".equals(message);
        if (isToggle && !m.showToggles()) return;
        synchronized (NOTES) {
            NOTES.add(new Note(title, message, System.currentTimeMillis(), m.durationMs()));
            while (NOTES.size() > MAX) NOTES.remove(0);
        }
    }

    public static void render(DrawContext ctx, MinecraftClient mc) {
        long now = System.currentTimeMillis();
        int sw = mc.getWindow().getScaledWidth();
        int sh = mc.getWindow().getScaledHeight();
        int y = sh - 44;
        synchronized (NOTES) {
            NOTES.removeIf(n -> now - n.created() > n.duration());
            for (int i = NOTES.size() - 1; i >= 0; i--) {
                Note n = NOTES.get(i);
                long age = now - n.created();
                float in = Anim.easeOutCubic(age / (float) FADE_MS);
                float out = Anim.easeOutCubic((n.duration() - age) / (float) FADE_MS);
                float t = Math.min(in, out);

                int w = Math.max(Gfx.width(n.title()), Gfx.width(n.message())) + 20;
                int h = 24;
                int x = sw - w - 6 + Math.round((1f - t) * (w + 12));
                y -= h + 4;

                Gfx.rect(ctx, x, y, w, h, Theme.alpha(Theme.BG_SECOND, 0.88f * t));
                Gfx.border(ctx, x, y, w, h, Theme.alpha(Theme.BORDER, t));
                Gfx.rect(ctx, x, y, 2, h, Theme.alpha(Theme.ELECTRIC, t));
                Gfx.text(ctx, n.title(), x + 8, y + 4, Theme.alpha(Theme.WHITE, t));
                Gfx.text(ctx, n.message(), x + 8, y + 14, Theme.alpha(Theme.MUTED, t));
            }
        }
    }
}
