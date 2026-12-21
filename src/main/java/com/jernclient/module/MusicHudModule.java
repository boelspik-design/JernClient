package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import com.jernclient.render.HudOverlay;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Shows the currently playing song from Spotify, YouTube Music, or other media apps. */
public final class MusicHudModule extends Module implements HudOverlay {
    private final NumberSetting posX = add(new NumberSetting("X", 8, 0, 1000, 2));
    private final NumberSetting posY = add(new NumberSetting("Y", 8, 0, 600, 2));
    private final NumberSetting width = add(new NumberSetting("Width", 210, 150, 300, 5));
    private final BoolSetting showLyrics = add(new BoolSetting("Show lyrics area", true));
    private final BoolSetting hideWhenPaused = add(new BoolSetting("Hide when idle", false));

    private static volatile String trackTitle = "Nothing playing";
    private static volatile String trackArtist = "Spotify / YT Music";
    private static volatile boolean isPlaying = false;
    private static volatile long positionSec = 0;
    private static volatile long durationSec = 0;
    private static volatile long lastPollMs = 0;
    private static volatile boolean pollerStarted = false;

    private static ScheduledExecutorService executor;

    public MusicHudModule() {
        super("Music HUD", "Shows what you're listening to on Spotify or YouTube Music.", Category.VISUALS, false);
        startPoller();
    }

    private static synchronized void startPoller() {
        if (pollerStarted) return;
        pollerStarted = true;
        String os = System.getProperty("os.name", "").toLowerCase();
        if (!os.contains("win")) return;

        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "JernClient-MediaPoller");
            t.setDaemon(true);
            return t;
        });

        executor.scheduleAtFixedRate(MusicHudModule::pollWindowsMedia, 0, 2, TimeUnit.SECONDS);
    }

    private static void pollWindowsMedia() {
        try {
            String ps = "Add-Type -AssemblyName System.Runtime.WindowsRuntime; "
                    + "$asTask = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object { $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1' })[0]; "
                    + "Function Await($WinRtTask, $ResultType) { $netTask = $asTask.MakeGenericMethod($ResultType).Invoke($null, @($WinRtTask)); $netTask.Wait(-1) | Out-Null; $netTask.Result }; "
                    + "$mgr = Await ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager, Windows.Media.Control, ContentType=WindowsRuntime]::RequestAsync()) ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager]); "
                    + "$s = $mgr.GetCurrentSession(); "
                    + "if ($s) { "
                    + "  $p = Await ($s.TryGetMediaPropertiesAsync()) ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionMediaProperties]); "
                    + "  $st = $s.GetPlaybackInfo().PlaybackStatus; "
                    + "  $tl = $s.GetTimelineProperties(); "
                    + "  $pos = [int][Math]::Floor($tl.Position.TotalSeconds); "
                    + "  $end = [int][Math]::Floor($tl.EndTime.TotalSeconds); "
                    + "  Write-Output ($st.ToString() + '|||' + $p.Title + '|||' + $p.Artist + '|||' + $pos + '|||' + $end) "
                    + "}";

            ProcessBuilder pb = new ProcessBuilder("powershell.exe", "-NoProfile", "-WindowStyle", "Hidden", "-Command", ps);
            pb.redirectErrorStream(true);
            Process proc = pb.start();

            try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.contains("|||")) {
                        String[] parts = line.split("\\|\\|\\|", 5);
                        String status = parts[0].trim();
                        String title = parts.length > 1 ? parts[1].trim() : "";
                        String artist = parts.length > 2 ? parts[2].trim() : "";
                        long pos = parseLongSafe(parts.length > 3 ? parts[3].trim() : "0");
                        long dur = parseLongSafe(parts.length > 4 ? parts[4].trim() : "0");

                        isPlaying = "Playing".equalsIgnoreCase(status);
                        trackTitle = title.isEmpty() ? "Unknown track" : title;
                        trackArtist = artist.isEmpty() ? "Unknown artist" : artist;
                        positionSec = Math.max(0, pos);
                        durationSec = Math.max(0, dur);
                        lastPollMs = System.currentTimeMillis();

                        proc.waitFor(2, TimeUnit.SECONDS);
                        return;
                    }
                }
            }
            proc.waitFor(2, TimeUnit.SECONDS);
            isPlaying = false;
        } catch (Exception ignored) {
            isPlaying = false;
        }
    }

    private static long parseLongSafe(String s) {
        try { return Long.parseLong(s); } catch (NumberFormatException e) { return 0; }
    }

    private static String formatTime(long totalSeconds) {
        long m = totalSeconds / 60;
        long s = totalSeconds % 60;
        return m + ":" + (s < 10 ? "0" : "") + s;
    }

    private static String trimToWidth(String text, int maxW) {
        if (Gfx.width(text) <= maxW) return text;
        String dots = "...";
        int dotsW = Gfx.width(dots);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (Gfx.width(sb.toString() + ch) + dotsW > maxW) break;
            sb.append(ch);
        }
        return sb + dots;
    }

    @Override
    public void renderOverlay(DrawContext ctx, MinecraftClient mc, float delta) {
        if (hideWhenPaused.get() && !isPlaying) return;

        int x = posX.intValue();
        int y = posY.intValue();
        int w = width.intValue();
        boolean lyrics = showLyrics.get();
        int h = lyrics ? 94 : 58;

        // Main rounded card using JernClient's exact theme colors
        Gfx.roundRect(ctx, x, y, w, h, 6, Theme.alpha(Theme.BG_SECOND, 0.85f));
        Gfx.border(ctx, x, y, w, h, Theme.alpha(Theme.BORDER, 0.9f));
        Gfx.rect(ctx, x + 6, y, w - 12, 1, Theme.alpha(Theme.ELECTRIC, 0.75f));

        // 1. Top row: Rounded icon box + Title/Artist + 4-bar equalizer
        int iconSize = 28;
        int ix = x + 8;
        int iy = y + 8;
        Gfx.roundRect(ctx, ix, iy, iconSize, iconSize, 5, Theme.alpha(Theme.ELECTRIC, 0.16f));
        Gfx.border(ctx, ix, iy, iconSize, iconSize, Theme.alpha(Theme.ELECTRIC, 0.55f));
        Gfx.textCentered(ctx, isPlaying ? "♪" : "II", ix + iconSize / 2, iy + 10, Theme.ELECTRIC);

        // 4-bar animated equalizer on the far right
        int eqX = x + w - 22;
        int eqBaseY = iy + 19;
        double t = System.nanoTime() / 180_000_000.0;
        for (int i = 0; i < 4; i++) {
            int barH = isPlaying
                    ? 3 + (int) Math.round((Math.sin(t + i * 1.4) * 0.5 + 0.5) * 9)
                    : 3;
            int bx = eqX + i * 4;
            Gfx.rect(ctx, bx, eqBaseY - barH, 2, barH, Theme.ELECTRIC);
        }

        // Song title & artist (uppercase to match the screenshot look)
        int textX = ix + iconSize + 8;
        int maxTextW = (eqX - textX) - 6;
        String title = trimToWidth(trackTitle.toUpperCase(), Math.max(20, maxTextW));
        String artist = trimToWidth(trackArtist.toUpperCase(), Math.max(20, maxTextW));

        Gfx.text(ctx, title, textX, iy + 4, 0xFFFFFFFF);
        Gfx.text(ctx, artist, textX, iy + 15, Theme.alpha(0xFFB8C7D9, 0.85f));

        // 2. Middle row: Elapsed time — Progress bar — Total duration
        long livePos = positionSec;
        if (isPlaying && lastPollMs > 0) {
            livePos += (System.currentTimeMillis() - lastPollMs) / 1000L;
        }
        if (durationSec > 0 && livePos > durationSec) livePos = durationSec;

        String posStr = formatTime(livePos);
        String durStr = durationSec > 0 ? formatTime(durationSec) : "--:--";
        int timeY = y + 44;

        Gfx.text(ctx, posStr, x + 8, timeY, Theme.alpha(0xFFB8C7D9, 0.9f));
        Gfx.textRight(ctx, durStr, x + w - 8, timeY, Theme.alpha(0xFFB8C7D9, 0.9f));

        int barX = x + 8 + Gfx.width(posStr) + 6;
        int barRight = x + w - 8 - Gfx.width(durStr) - 6;
        int barW = Math.max(20, barRight - barX);
        int barY = timeY + 3;

        Gfx.rect(ctx, barX, barY, barW, 2, Theme.alpha(Theme.BORDER, 0.7f));
        float progress = durationSec > 0 ? (float) livePos / durationSec : 0f;
        int fillW = Math.max(progress > 0 ? 2 : 0, Math.round(barW * progress));
        if (fillW > 0) {
            Gfx.rect(ctx, barX, barY, fillW, 2, Theme.ELECTRIC);
        }

        // 3. Bottom row: 3-line lyrics area (optional toggle)
        if (lyrics) {
            int ly = y + 58;
            int maxLyricW = w - 16;
            Gfx.text(ctx, trimToWidth("LYRICS UNAVAILABLE", maxLyricW), x + 8, ly, Theme.alpha(0xFF9FB0C4, 0.45f));
            Gfx.text(ctx, trimToWidth(isPlaying ? "NOW PLAYING: " + trackTitle.toUpperCase() : "PAUSED", maxLyricW), x + 8, ly + 11, 0xFFFFFFFF);
            Gfx.text(ctx, trimToWidth(trackArtist.toUpperCase(), maxLyricW), x + 8, ly + 22, Theme.alpha(0xFF9FB0C4, 0.45f));
        }
    }
}
