package com.jernclient.module;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import com.jernclient.render.HudOverlay;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.util.Identifier;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Shows the currently playing song, album art, progress, and animated synced lyrics. */
public final class MusicHudModule extends Module implements HudOverlay {
    private final NumberSetting posX = add(new NumberSetting("X", 10, 0, 1000, 2));
    private final NumberSetting posY = add(new NumberSetting("Y", 10, 0, 600, 2));
    private final NumberSetting width = add(new NumberSetting("Width", 220, 170, 320, 5));
    private final BoolSetting showLyrics = add(new BoolSetting("Show lyrics area", true));
    private final BoolSetting hideWhenPaused = add(new BoolSetting("Hide when idle", false));

    private static volatile String trackTitle = "Nothing playing";
    private static volatile String trackArtist = "Spotify / YT Music";
    private static volatile String lastTrackKey = "";
    private static volatile boolean isPlaying = false;
    private static volatile long positionSec = 0;
    private static volatile long durationSec = 0;
    private static volatile long lastPollMs = 0;
    private static volatile boolean pollerStarted = false;

    // Synced lyrics + slide/fade animation state
    private static final Pattern LRC_LINE = Pattern.compile("\\[(\\d+):(\\d+)(?:\\.(\\d+))?](.*)");
    private record LyricLine(double timeSec, String text) {}
    private static volatile List<LyricLine> syncedLyrics = new ArrayList<>();
    private static volatile boolean fetchingLyrics = false;
    private static int lastLyricIdx = -1;
    private static long lyricChangeMs = 0;

    // Album art state
    private static final File COVER_FILE = new File(System.getProperty("java.io.tmpdir"), "jernclient_cover.png");
    private static final Identifier COVER_ID = Identifier.of("jernclient", "music_cover");
    private static volatile boolean coverDirty = false;
    private static volatile boolean hasCover = false;
    private static NativeImageBackedTexture coverTexture = null;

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
            String coverPath = COVER_FILE.getAbsolutePath().replace("'", "''");
            String ps = "Add-Type -AssemblyName System.Runtime.WindowsRuntime; "
                    + "$asTask = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object { $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1' })[0]; "
                    + "Function Await($WinRtTask,$ResultType) { $netTask =$asTask.MakeGenericMethod($ResultType).Invoke($null, @($WinRtTask));$netTask.Wait(-1)
