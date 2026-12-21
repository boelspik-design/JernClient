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
    private final NumberSetting width = add(new NumberSetting("Width", 170, 120, 260, 5));
    private final BoolSetting hideWhenPaused = add(new BoolSetting("Hide when idle", false));

    private static volatile String trackTitle = "Nothing playing";
    private static volatile String trackArtist = "Spotify / YT Music";
    private static volatile boolean isPlaying = false;
    private static volatile boolean pollerStarted = false;

    private static ScheduledExecutorService executor;

    public MusicHudModule() {
        super("Music HUD", "Shows what you're listening to on Spotify or YouTube Music.", Category.VISUALS, false);
        startPoller();
    }

    private static synchronized void startPoller() {
        if (pollerStarted) return;
        pollerStarted = true;
        // Only run SMTC PowerShell query on Windows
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
                    + "  Write-Output \"$st|||$($p.Title)|||$($p.Artist)\" "
                    + "}";

            ProcessBuilder pb = new ProcessBuilder("powershell.exe", "-NoProfile", "-WindowStyle", "Hidden", "-Command", ps);
            pb.redirectErrorStream(true);
            Process proc = pb.start();

            try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.contains("|||")) {
                        String[] parts = line.split("\\|\\|\\|", 3);
                        String status = parts[0].trim();
                        String title = parts.length > 1 ? parts[1].trim() : "";
                        String artist = parts.length > 2 ? parts[2].trim() : "";
                        isPlaying = "Playing".equalsIgnoreCase(status);
                        trackTitle = title.isEmpty() ? "Unknown track" : title;
                        trackArtist = artist.isEmpty() ? "Unknown artist" : artist;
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
        int h = 38;

        // Card background using JernClient's exact current theme colors
        Gfx.roundRect(ctx, x, y, w, h, 4, Theme.alpha(Theme.BG_SECOND, 0.82f));
        Gfx.border(ctx, x, y, w, h, Theme.alpha(Theme.BORDER, 0.9f));
        Gfx.rect(ctx, x + 1, y, w - 2, 1, Theme.alpha(Theme.ELECTRIC, 0.75f));

        // Album/music icon box on the left
        int iconSize = 26;
        int ix = x + 6;
        int iy = y + 6;
        Gfx.roundRect(ctx, ix, iy, iconSize, iconSize, 3, Theme.alpha(Theme.ELECTRIC, 0.18f));
        Gfx.border(ctx, ix, iy, iconSize, iconSize, Theme.alpha(Theme.ELECTRIC, 0.55f));
        Gfx.textCentered(ctx, isPlaying ? "♪" : "II", ix + iconSize / 2, iy + 9, Theme.ELECTRIC);

        // Track title & artist
        int textX = ix + iconSize + 7;
        int maxTextW = w - (textX - x) - 8;
        String title = trimToWidth(trackTitle, maxTextW);
        String artist = trimToWidth(trackArtist, maxTextW);

        Gfx.text(ctx, title, textX, y + 7, 0xFFFFFFFF);
        Gfx.text(ctx, artist, textX, y + 18, Theme.alpha(0xFFB8C7D9, 0.9f));

        // Thin animated equalizer/status bar at the bottom
        int barX = textX;
        int barY = y + 30;
        int barW = maxTextW;
        Gfx.rect(ctx, barX, barY, barW, 2, Theme.alpha(Theme.BORDER, 0.6f));
        if (isPlaying) {
            double wave = (Math.sin(System.nanoTime() / 250_000_000.0) * 0.5 + 0.5);
            int fillW = (int) Math.max(12, barW * (0.25 + wave * 0.65));
            Gfx.rect(ctx, barX, barY, fillW, 2, Theme.ELECTRIC);
        }
    }
}
