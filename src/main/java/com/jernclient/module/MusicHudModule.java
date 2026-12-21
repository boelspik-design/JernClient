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
    private final NumberSetting posX = add(new NumberSetting("X", 10, 0, 1000, 2));
    private final NumberSetting posY = add(new NumberSetting("Y", 10, 0, 600, 2));
    private final NumberSetting width = add(new NumberSetting("Width", 220, 170, 320, 5));
    private final BoolSetting showLyrics = add(new BoolSetting("Show lyrics area", false));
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
        int pad = 12;
        boolean lyrics = showLyrics.get();
        int h = lyrics ? 116 : 72;

        // Clean borderless translucent rounded card (keeps JernClient's exact BG color)
        Gfx.roundRect(ctx, x, y, w, h, 8, Theme.alpha(Theme.BG_SECOND, 0.88f));

        // 1. Top row: Rounded icon/album square + Title/Artist + Equalizer
        int iconSize = 32;
        int ix = x + pad;
        int iy = y + pad;
        Gfx.roundRect(ctx, ix, iy, iconSize, iconSize, 6, Theme.alpha(Theme.ELECTRIC, 0.14f));
        Gfx.textCentered(ctx, isPlaying ? "♪" : "II", ix + iconSize / 2, iy + 12, Theme.ELECTRIC);

        // 5-bar clean animated equalizer on the right
        int eqW = 5 * 3 + 4 * 1;
        int eqX = x + w - pad - eqW;
        int eqCenterY = iy + iconSize / 2;
        double t = System.nanoTime() / 160_000_000.0;
        for (int i = 0; i < 5; i++) {
            int barH = isPlaying
                    ? 4 + (int) Math.round((Math.sin(t + i * 1.15) * 0.5 + 0.5) * 8)
                    : 4;
            int bx = eqX + i * 4;
            Gfx.roundRect(ctx, bx, eqCenterY - barH / 2, 2, barH, 1, Theme.ELECTRIC);
        }

        // Bold-style uppercase title & soft artist
        int textX = ix + iconSize + 10;
        int maxTextW = Math.max(20, (eqX - textX) - 8);
        String title = trimToWidth(trackTitle.toUpperCase(), maxTextW);
        String artist = trimToWidth(trackArtist.toUpperCase(), maxTextW);

        Gfx.text(ctx, title, textX, iy + 7, 0xFFFFFFFF);
        Gfx.text(ctx, artist, textX, iy + 18, Theme.alpha(0xFFB8C7D9, 0.72f));

        // 2. Middle row: Elapsed time — thin progress bar — Total duration
        long livePos = positionSec;
        if (isPlaying && lastPollMs > 0) {
            livePos += (System.currentTimeMillis() - lastPollMs) / 1000L;
        }
        if (durationSec > 0 && livePos > durationSec) livePos = durationSec;

        String posStr = formatTime(livePos);
        String durStr = durationSec > 0 ? formatTime(durationSec) : "--:--";
        int timeY = iy + iconSize + 10;

        Gfx.text(ctx, posStr, x + pad, timeY, Theme.alpha(0xFFB8C7D9, 0.85f));
        Gfx.textRight(ctx, durStr, x + w - pad, timeY, Theme.alpha(0xFFB8C7D9, 0.85f));

        int barX = x + pad + Gfx.width(posStr) + 8;
        int barRight = x + w - pad - Gfx.width(durStr) - 8;
        int barW = Math.max(20, barRight - barX);
        int barY = timeY + 3;

        Gfx.roundRect(ctx, barX, barY, barW, 2, 1, Theme.alpha(0xFFFFFFFF, 0.16f));
        float progress = durationSec > 0 ? (float) livePos / durationSec : 0f;
        int fillW = Math.max(progress > 0 ? 3 : 0, Math.round(barW * progress));
        if (fillW > 0) {
            Gfx.roundRect(ctx, barX, barY, fillW, 2, 1, Theme.ELECTRIC);
        }

        // 3. Optional bottom 3-line lyrics section with clean spacing
        if (lyrics) {
            int ly = timeY + 19;
            int maxLyricW = w - pad * 2;
            Gfx.text(ctx, trimToWidth("LYRICS UNAVAILABLE", maxLyricW), x + pad, ly, Theme.alpha(0xFFB8C7D9, 0.35f));
            Gfx.text(ctx, trimToWidth(isPlaying ? trackTitle.toUpperCase() : "PAUSED", maxLyricW), x + pad, ly + 13, 0xFFFFFFFF);
            Gfx.text(ctx, trimToWidth(trackArtist.toUpperCase(), maxLyricW), x + pad, ly + 26, Theme.alpha(0xFFB8C7D9, 0.35f));
        }
    }
}
