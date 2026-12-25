package com.jernclient.hud;

import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/**
 * Advanced, icon-free top-right toast notification system.
 * Features: smart deduplication with xN counter badges, smooth spring Y-stacking,
 * overflow queueing, word-wrapping, and shrinking timer bars.
 */
public final class Notifications {
    public enum Kind {
        ALERT(0xFFFFD166),
        BASE(0xFFFFEE55),
        STORAGE(0xFF28DCBE),
        CAVE(0xFF4DEEEA),
        INFO(Theme.ELECTRIC),
        SUCCESS(0xFF55FF99),
        WARNING(0xFFFF6B6B);

        public final int color;

        Kind(int color) {
            this.color = color;
        }
    }

    private static final class Toast {
        final String key;
        final String title;
        String message;
        final int accent;
        long startMs;
        long durationMs;
        long lastPulseMs;
        int count = 1;

        // Smooth animated vertical position
        float animY = Float.NaN;
        float animAlpha = 0f;

        Toast(String title, String message, int accent, long durationMs) {
            this.key = (title + "|" + accent).toLowerCase(Locale.ROOT);
            this.title = title;
            this.message = message;
            this.accent = accent;
            this.startMs = System.currentTimeMillis();
            this.lastPulseMs = this.startMs;
            this.durationMs = Math.max(1200L, durationMs);
        }

        void refresh(String newMessage, long newDurationMs) {
            long now = System.currentTimeMillis();
            this.message = newMessage;
            this.count++;
            this.startMs = now;
            this.lastPulseMs = now;
            this.durationMs = Math.max(1200L, newDurationMs);
        }
    }

    private static final List<Toast> ACTIVE = new ArrayList<>();
    private static final Deque<Toast> QUEUE = new ArrayDeque<>();
    private static final int MAX_VISIBLE = 4;
    private static final int MAX_CARD_WIDTH = 220;
    private static final int MARGIN = 10;
    private static final int GAP = 7;

    private static long lastFrameNs = System.nanoTime();

    private Notifications() {}

    /** Push a notification using a preset Kind. */
    public static void push(Kind kind, String title, String message, long durationMs) {
        push(kind.color, title, message, durationMs);
    }

    /** Push a notification with a custom accent color. Automatically deduplicates matching active alerts. */
    public static void push(int accentColor, String title, String message, long durationMs) {
        if (title == null) title = "Alert";
        if (message == null) message = "";

        String dedupeKey = (title + "|" + accentColor).toLowerCase(Locale.ROOT);

        synchronized (ACTIVE) {
            // If an identical alert title + color is already visible, stack it cleanly instead of spamming
            for (Toast t : ACTIVE) {
                if (t.key.equals(dedupeKey)) {
                    t.refresh(message, durationMs);
                    return;
                }
            }
            for (Toast t : QUEUE) {
                if (t.key.equals(dedupeKey)) {
                    t.refresh(message, durationMs);
                    return;
                }
            }

            Toast created = new Toast(title, message, accentColor, durationMs);
            if (ACTIVE.size() < MAX_VISIBLE) {
                ACTIVE.add(0, created);
            } else {
                QUEUE.addLast(created);
                while (QUEUE.size() > 12) QUEUE.pollFirst();
            }
        }
    }

    /** Auto-picks a fitting accent color from keywords in the title/message. */
    public static void pushAuto(String title, String message) {
        String key = (title + " " + message).toLowerCase(Locale.ROOT);
        Kind k;
        if (key.contains("base") || key.contains("finding")) k = Kind.BASE;
        else if (key.contains("chest") || key.contains("shulker") || key.contains("storage")) k = Kind.STORAGE;
        else if (key.contains("cave") || key.contains("spawner") || key.contains("diamond")) k = Kind.CAVE;
        else if (key.contains("enabled") || key.contains("saved") || key.contains("done")) k = Kind.SUCCESS;
        else if (key.contains("error") || key.contains("disabled") || key.contains("fail")) k = Kind.WARNING;
        else if (key.contains("alert") || key.contains("warning") || key.contains("sus")) k = Kind.ALERT;
        else k = Kind.INFO;

        push(k, title, message, 4200L);
    }

    /** Clears all active and queued notifications immediately. */
    public static void clear() {
        synchronized (ACTIVE) {
            ACTIVE.clear();
            QUEUE.clear();
        }
    }

    /** Simple word-wrapper (up to 2 lines) so long messages stay crisp and readable. */
    private static List<String> wrapText(String text, int maxW) {
        List<String> lines = new ArrayList<>(2);
        if (text == null || text.isEmpty()) return lines;
        if (Gfx.width(text) <= maxW) {
            lines.add(text);
            return lines;
        }

        String[] words = text.split(" ");
        StringBuilder current = new StringBuilder();
        for (String word : words) {
            String test = current.isEmpty() ? word : current + " " + word;
            if (Gfx.width(test) <= maxW) {
                current.setLength(0);
                current.append(test);
            } else {
                if (!current.isEmpty()) {
                    lines.add(current.toString());
                    current.setLength(0);
                }
                if (lines.size() == 1) {
                    // Truncate gracefully on line 2 if still too long
                    String trimmed = word;
                    while (trimmed.length() > 3 && Gfx.width(trimmed + "...") > maxW) {
                        trimmed = trimmed.substring(0, trimmed.length() - 1);
                    }
                    lines.add(Gfx.width(word) <= maxW ? word : trimmed + "...");
                    return lines;
                }
                current.append(word);
            }
        }
        if (!current.isEmpty() && lines.size() < 2) {
            lines.add(current.toString());
        }
        return lines;
    }

    private static float easeOutCubic(float t) {
        float inv = 1f - Math.max(0f, Math.min(1f, t));
        return 1f - inv * inv * inv;
    }

    /** Call once per frame from your main HUD renderer (after normal modules). */
    public static void render(DrawContext ctx, MinecraftClient mc) {
        long nowNs = System.nanoTime();
        float dt = Math.min(0.05f, Math.max(0.001f, (nowNs - lastFrameNs) / 1_000_000_000f));
        lastFrameNs = nowNs;

        synchronized (ACTIVE) {
            if (ACTIVE.isEmpty() && QUEUE.isEmpty()) return;

            long now = System.currentTimeMillis();
            int screenW = mc.getWindow().getScaledWidth();
            float targetY = MARGIN;
            float smoothFactor = 1f - (float) Math.exp(-14.0 * dt);

            Iterator<Toast> it = ACTIVE.iterator();
            while (it.hasNext()) {
                Toast t = it.next();
                long elapsed = now - t.startMs;
                if (elapsed >= t.durationMs) {
                    it.remove();
                    continue;
                }

                // Slide in (220ms) and slide out (260ms)
                float inT = Math.min(1f, elapsed / 220f);
                float outT = elapsed > t.durationMs - 260 ? Math.max(0f, (t.durationMs - elapsed) / 260f) : 1f;
                float vis = easeOutCubic(Math.min(inT, outT));
                t.animAlpha += (vis - t.animAlpha) * Math.min(1f, smoothFactor * 1.5f);

                // Pulse flash when deduplicated counter increments
                long pulseElapsed = now - t.lastPulseMs;
                float pulse = (t.count > 1 && pulseElapsed < 320) ? (1f - pulseElapsed / 320f) : 0f;

                int badgeW = t.count > 1 ? Gfx.width("x" + t.count) + 8 : 0;
                int maxTextW = MAX_CARD_WIDTH - 28;
                List<String> lines = wrapText(t.message, maxTextW);

                int contentW = Gfx.width(t.title) + badgeW;
                for (String line : lines) {
                    contentW = Math.max(contentW, Gfx.width(line));
                }
                int cardW = Math.max(128, Math.min(MAX_CARD_WIDTH, 16 + contentW + 12));
                int cardH = 18 + Math.max(1, lines.size()) * 10 + 4;

                if (Float.isNaN(t.animY)) {
                    t.animY = targetY - 6f;
                } else {
                    t.animY += (targetY - t.animY) * smoothFactor;
                }

                int targetX = screenW - cardW - MARGIN;
                int x = targetX + Math.round((1f - vis) * (cardW + MARGIN + 16));
                int y = Math.round(t.animY);
                float alpha = Math.max(0.02f, Math.min(1f, vis));

                // Soft outer pulse glow when stacked/refreshed
                if (pulse > 0.01f) {
                    Gfx.roundRect(ctx, x - 2, y - 2, cardW + 4, cardH + 4, 10,
                            Theme.alpha(t.accent, 0.22f * pulse * alpha));
                }

                // Bubbly rounded card
                Gfx.bubbleCard(ctx, x, y, cardW, cardH, 8,
                        Theme.alpha(Theme.BG_SECOND, 0.90f * alpha),
                        Theme.alpha(t.accent, (0.75f + 0.25f * pulse) * alpha));

                // Sleek left accent pill + faint glow
                Gfx.roundRect(ctx, x + 5, y + 6, 5, cardH - 13, 2,
                        Theme.alpha(t.accent, 0.20f * alpha));
                Gfx.roundRect(ctx, x + 6, y + 7, 3, cardH - 15, 1,
                        Theme.alpha(t.accent, 0.98f * alpha));

                // Title
                Gfx.text(ctx, t.title, x + 14, y + 6, Theme.alpha(t.accent, alpha));

                // Optional xN stack counter pill on top-right of the card
                if (t.count > 1) {
                    String badge = "x" + t.count;
                    int bw = Gfx.width(badge) + 6;
                    int bx = x + cardW - bw - 6;
                    int by = y + 5;
                    Gfx.roundRect(ctx, bx, by, bw, 9, 4, Theme.alpha(t.accent, (0.22f + 0.25f * pulse) * alpha));
                    Gfx.textCentered(ctx, badge, bx + bw / 2, by + 1, Theme.alpha(0xFFFFFFFF, alpha));
                }

                // Wrapped message lines
                int ly = y + 17;
                for (String line : lines) {
                    Gfx.text(ctx, line, x + 14, ly, Theme.alpha(0xFFE6EDF5, 0.90f * alpha));
                    ly += 10;
                }

                // Smooth shrinking progress bar along the bottom
                float remaining = 1f - Math.min(1f, elapsed / (float) t.durationMs);
                int barX = x + 8;
                int barY = y + cardH - 3;
                int barW = cardW - 16;
                Gfx.roundRect(ctx, barX, barY, barW, 1, 1, Theme.alpha(0xFFFFFFFF, 0.10f * alpha));
                int fillW = Math.max(1, Math.round(barW * remaining));
                Gfx.roundRect(ctx, barX, barY, fillW, 1, 1, Theme.alpha(t.accent, 0.92f * alpha));

                targetY += cardH + GAP;
            }

            // Promote queued notifications smoothly as slots open
            while (ACTIVE.size() < MAX_VISIBLE && !QUEUE.isEmpty()) {
                Toast next = QUEUE.pollFirst();
                next.startMs = now;
                ACTIVE.add(next);
            }
        }
    }
}
