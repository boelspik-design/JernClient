package com.jernclient.module;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import com.jernclient.render.HudOverlay;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.ModeSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Shows the currently playing song, album art, progress, and synced lyrics (Classic or Floating style). */
public final class MusicHudModule extends Module implements HudOverlay {
    private static final Style LYRICS_STYLE = Style.EMPTY;

    private final ModeSetting style = add(new ModeSetting("Style", "Floating", "Classic", "Floating"));
    private final NumberSetting posX = add(new NumberSetting("X", 14, 0, 1000, 2));
    private final NumberSetting posY = add(new NumberSetting("Y", 14, 0, 600, 2));
    private final NumberSetting width = add(new NumberSetting("Width", 220, 170, 320, 5));
    private final BoolSetting showLyrics = add(new BoolSetting("Show lyrics", true));
    private final NumberSetting lyricsSize = add(new NumberSetting("Lyrics size", 1.0, 0.6, 2.0, 0.05));
    private final NumberSetting lyricsThickness = add(new NumberSetting("Lyrics thickness", 0.0, 0.0, 2.0, 0.1));
    private final BoolSetting hideWhenPaused = add(new BoolSetting("Hide when idle", false));

    private static volatile String trackTitle = "Nothing playing";
    private static volatile String trackArtist = "Spotify / YT Music";
    private static volatile String lastTrackKey = "";
    private static volatile boolean isPlaying = false;
    private static volatile double positionSec = 0.0;
    private static volatile double durationSec = 0.0;
    private static volatile long lastPollMs = 0;
    private static volatile boolean pollerStarted = false;

    // Synced lyrics + smooth scroll/fade state
    private static final Pattern LRC_LINE = Pattern.compile("\\[(\\d+):(\\d+)(?:\\.(\\d+))?](.*)");
    private record LyricLine(double timeSec, String text) {}
    private static volatile List<LyricLine> syncedLyrics = new ArrayList<>();
    private static volatile boolean fetchingLyrics = false;
    private static int lastLyricIdx = -1;
    private static long lyricChangeMs = 0;
    private static double smoothPosSec = 0.0;
    private static long lastFrameNs = 0;

    // Album art state
    private static final File COVER_FILE = new File(System.getProperty("java.io.tmpdir"), "jernclient_cover.png");
    private static final Identifier COVER_ID = Identifier.of("jernclient", "music_cover");
    private static volatile boolean coverDirty = false;
    private static volatile boolean hasCover = false;
    private static volatile int coverW = 0;
    private static volatile int coverH = 0;
    private static NativeImageBackedTexture coverTexture = null;

    private static ScheduledExecutorService executor;

    public MusicHudModule() {
        super("Music HUD", "Shows what you're listening to. Switch between Classic and Floating styles in settings.", Category.VISUALS, false);
        startPoller();
    }

    private static synchronized void startPoller() {
        if (pollerStarted) return;
        pollerStarted = true;
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (!os.contains("win")) return;

        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "JernClient-MediaPoller");
            t.setDaemon(true);
            return t;
        });

        executor.scheduleAtFixedRate(MusicHudModule::pollWindowsMedia, 0, 1, TimeUnit.SECONDS);
    }

    private static void pollWindowsMedia() {
        try {
            String coverPath = COVER_FILE.getAbsolutePath().replace("'", "''");
            String ps = "Add-Type -AssemblyName System.Runtime.WindowsRuntime; "
                    + "$asTask = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object { $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1' })[0]; "
                    + "Function Await($WinRtTask, $ResultType) { $netTask = $asTask.MakeGenericMethod($ResultType).Invoke($null, @($WinRtTask)); $netTask.Wait(-1) | Out-Null; $netTask.Result }; "
                    + "$mgr = Await ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager, Windows.Media.Control, ContentType=WindowsRuntime]::RequestAsync()) ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager]); "
                    + "$s = $mgr.GetCurrentSession(); "
                    + "if ($s) { "
                    + "  $p = Await ($s.TryGetMediaPropertiesAsync()) ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionMediaProperties]); "
                    + "  $st = $s.GetPlaybackInfo().PlaybackStatus; "
                    + "  $tl = $s.GetTimelineProperties(); "
                    + "  $pos = [Math]::Round($tl.Position.TotalSeconds, 3); "
                    + "  $end = [Math]::Round($tl.EndTime.TotalSeconds, 3); "
                    + "  $hasImg = 0; "
                    + "  if ($p.Thumbnail) { "
                    + "    try { "
                    + "      $stream = Await ($p.Thumbnail.OpenReadAsync()) ([Windows.Storage.Streams.IRandomAccessStreamWithContentType]); "
                    + "      $netStream = [System.IO.WindowsRuntimeStreamExtensions]::AsStreamForRead($stream); "
                    + "      $fs = [System.IO.File]::Open('" + coverPath + "', [System.IO.FileMode]::Create); "
                    + "      $netStream.CopyTo($fs); $fs.Close(); $netStream.Close(); "
                    + "      $hasImg = 1; "
                    + "    } catch {} "
                    + "  } "
                    + "  Write-Output ($st.ToString() + '|||' + $p.Title + '|||' + $p.Artist + '|||' + $pos.ToString([CultureInfo]::InvariantCulture) + '|||' + $end.ToString([CultureInfo]::InvariantCulture) + '|||' + $hasImg) "
                    + "}";

            ProcessBuilder pb = new ProcessBuilder("powershell.exe", "-NoProfile", "-WindowStyle", "Hidden", "-Command", ps);
            pb.redirectErrorStream(true);
            Process proc = pb.start();

            try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.contains("|||")) {
                        String[] parts = line.split("\\|\\|\\|", 6);
                        String status = parts[0].trim();
                        String title = parts.length > 1 ? parts[1].trim() : "";
                        String artist = parts.length > 2 ? parts[2].trim() : "";
                        double pos = parseDoubleSafe(parts.length > 3 ? parts[3].trim() : "0");
                        double dur = parseDoubleSafe(parts.length > 4 ? parts[4].trim() : "0");
                        boolean imgOk = parts.length > 5 && "1".equals(parts[5].trim());

                        isPlaying = "Playing".equalsIgnoreCase(status);
                        String newTitle = title.isEmpty() ? "Unknown track" : title;
                        String newArtist = artist.isEmpty() ? "Unknown artist" : artist;
                        positionSec = Math.max(0.0, pos);
                        durationSec = Math.max(0.0, dur);
                        lastPollMs = System.currentTimeMillis();

                        String key = newTitle + "|" + newArtist;
                        if (!key.equals(lastTrackKey)) {
                            lastTrackKey = key;
                            trackTitle = newTitle;
                            trackArtist = newArtist;
                            syncedLyrics = new ArrayList<>();
                            lastLyricIdx = -1;
                            smoothPosSec = positionSec;
                            hasCover = false;
                            if (imgOk && COVER_FILE.exists()) {
                                coverDirty = true;
                            } else {
                                new Thread(() -> fetchCoverFallback(newTitle, newArtist), "JernClient-CoverFallback").start();
                            }
                            fetchLyricsAsync(newTitle, newArtist, Math.round(dur));
                        } else if (imgOk && !hasCover && COVER_FILE.exists()) {
                            coverDirty = true;
                        }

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

    private static void fetchCoverFallback(String title, String artist) {
        if ("Unknown track".equals(title)) return;
        try {
            String q = URLEncoder.encode(title + " " + ("Unknown artist".equals(artist) ? "" : artist), StandardCharsets.UTF_8);
            HttpURLConnection conn = (HttpURLConnection) URI.create("https://itunes.apple.com/search?term=" + q + "&entity=song&limit=1").toURL().openConnection();
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", "JernClient-MusicHUD/1.0");
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(4000);
            if (conn.getResponseCode() == 200) {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    StringBuilder sb = new StringBuilder();
                    String l;
                    while ((l = br.readLine()) != null) sb.append(l);
                    JsonObject root = JsonParser.parseString(sb.toString()).getAsJsonObject();
                    if (root.has("results") && root.getAsJsonArray("results").size() > 0) {
                        JsonObject first = root.getAsJsonArray("results").get(0).getAsJsonObject();
                        if (first.has("artworkUrl100")) {
                            String artUrl = first.get("artworkUrl100").getAsString().replace("100x100bb", "300x300bb");
                            try (InputStream in = URI.create(artUrl).toURL().openStream();
                                 FileOutputStream out = new FileOutputStream(COVER_FILE)) {
                                in.transferTo(out);
                            }
                            coverDirty = true;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static void fetchLyricsAsync(String title, String artist, long duration) {
        if (fetchingLyrics || "Unknown track".equals(title)) return;
        fetchingLyrics = true;
        Thread t = new Thread(() -> {
            try {
                String qTitle = URLEncoder.encode(title, StandardCharsets.UTF_8);
                String qArtist = URLEncoder.encode("Unknown artist".equals(artist) ? "" : artist, StandardCharsets.UTF_8);
                String urlStr = "https://lrclib.net/api/get?track_name=" + qTitle + "&artist_name=" + qArtist;
                if (duration > 0) urlStr += "&duration=" + duration;

                HttpURLConnection conn = (HttpURLConnection) URI.create(urlStr).toURL().openConnection();
                conn.setRequestMethod("GET");
                conn.setRequestProperty("User-Agent", "JernClient-MusicHUD/1.0");
                conn.setConnectTimeout(4000);
                conn.setReadTimeout(4000);

                if (conn.getResponseCode() == 200) {
                    try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                        StringBuilder sb = new StringBuilder();
                        String l;
                        while ((l = br.readLine()) != null) sb.append(l);
                        JsonObject json = JsonParser.parseString(sb.toString()).getAsJsonObject();
                        if (json.has("syncedLyrics") && !json.get("syncedLyrics").isJsonNull()) {
                            syncedLyrics = parseLrc(json.get("syncedLyrics").getAsString());
                        }
                    }
                }
            } catch (Exception ignored) {
            } finally {
                fetchingLyrics = false;
            }
        }, "JernClient-LyricsFetcher");
        t.setDaemon(true);
        t.start();
    }

    private static List<LyricLine> parseLrc(String lrc) {
        List<LyricLine> out = new ArrayList<>();
        for (String line : lrc.split("\n")) {
            Matcher m = LRC_LINE.matcher(line.trim());
            if (m.matches()) {
                double min = Double.parseDouble(m.group(1));
                double sec = Double.parseDouble(m.group(2));
                double ms = m.group(3) != null ? Double.parseDouble("0." + m.group(3)) : 0.0;
                String text = m.group(4).trim();
                if (!text.isEmpty()) {
                    out.add(new LyricLine(min * 60.0 + sec + ms, text));
                }
            }
        }
        return out;
    }

    private static void uploadCoverTextureIfDirty(MinecraftClient mc) {
        if (!coverDirty || !COVER_FILE.exists()) return;
        coverDirty = false;
        try {
            BufferedImage bi = ImageIO.read(COVER_FILE);
            if (bi == null) {
                hasCover = false;
                return;
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            ImageIO.write(bi, "png", baos);
            try (ByteArrayInputStream bais = new ByteArrayInputStream(baos.toByteArray())) {
                NativeImage img = NativeImage.read(bais);
                coverW = img.getWidth();
                coverH = img.getHeight();
                if (coverTexture != null) {
                    coverTexture.close();
                }
                coverTexture = new NativeImageBackedTexture(() -> "jernclient_music_cover", img);
                mc.getTextureManager().registerTexture(COVER_ID, coverTexture);
                coverTexture.upload();
                hasCover = true;
            }
        } catch (Exception e) {
            e.printStackTrace();
            hasCover = false;
        }
    }

    private static double parseDoubleSafe(String s) {
        try { return Double.parseDouble(s); } catch (NumberFormatException e) { return 0.0; }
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

    private static Text styled(String s) {
        return Text.literal(s).setStyle(LYRICS_STYLE);
    }

    private static int lyricWidth(String s) {
        return MinecraftClient.getInstance().textRenderer.getWidth(styled(s));
    }

    private static String trimLyricToWidth(String text, int maxUnscaledW) {
        if (lyricWidth(text) <= maxUnscaledW) return text;
        String dots = "...";
        int dotsW = lyricWidth(dots);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (lyricWidth(sb.toString() + ch) + dotsW > maxUnscaledW) break;
            sb.append(ch);
        }
        return sb + dots;
    }

    /** Renders slightly thicker text for the song title on the card. */
    private static void boldText(DrawContext ctx, String text, int x, int y, int color) {
        Gfx.text(ctx, text, x, y, color);
        var matrices = ctx.getMatrices();
        matrices.pushMatrix();
        matrices.translate(0.5f, 0.0f);
        Gfx.text(ctx, text, x, y, color);
        matrices.popMatrix();
    }

    /** Draws lyric text scaled via Matrix3x2fStack with adjustable horizontal thickness. */
    private static void lyricTextScaled(DrawContext ctx, String text, float x, float y, float scale, float thickness, int color) {
        int a = (color >>> 24) & 0xFF;
        if (a == 0 || text.isEmpty()) return;

        var tr = MinecraftClient.getInstance().textRenderer;
        Text styledText = styled(text);
        var matrices = ctx.getMatrices();
        matrices.pushMatrix();
        matrices.translate(x, y);
        matrices.scale(scale, scale);

        ctx.drawText(tr, styledText, 0, 0, color, false);
        if (thickness > 0.001f) {
            // Keep opaque lines solid; soften overlapping passes on faded lines and shadows
            int extraColor = (a >= 240)
                    ? color
                    : ((Math.max(1, Math.round(a * 0.55f)) << 24) | (color & 0x00FFFFFF));

            float drawn = 0.0f;
            while (drawn + 0.5f < thickness - 0.001f) {
                matrices.translate(0.5f, 0.0f);
                drawn += 0.5f;
                ctx.drawText(tr, styledText, 0, 0, extraColor, false);
            }
            float rem = thickness - drawn;
            if (rem > 0.001f) {
                matrices.translate(rem, 0.0f);
                ctx.drawText(tr, styledText, 0, 0, extraColor, false);
            }
        }

        matrices.popMatrix();
    }

    /** Renders the floating karaoke-style line with a scale- and thickness-accurate cyan left-to-right sweep. */
    private static void drawKaraokeLine(DrawContext ctx, String text, int x, int y, float scale, float thickness, float progress, float alpha) {
        float unscaledW = lyricWidth(text) + thickness;
        int scaledW = Math.round(unscaledW * scale);
        int fillW = Math.round(scaledW * Math.max(0f, Math.min(1f, progress)));
        int scissorH = Math.max(12, (int) Math.ceil(11f * scale));
        float shadowOff = Math.max(0.5f, scale);

        // Subtle dark drop shadow
        lyricTextScaled(ctx, text, x + shadowOff, y + shadowOff, scale, thickness, Theme.alpha(0xFF000000, 0.55f * alpha));

        // Base un-sung white text
        lyricTextScaled(ctx, text, x, y, scale, thickness, Theme.alpha(Theme.WHITE, alpha));

        // Sweeping cyan highlight clipped in unscaled screen coordinates
        if (fillW > 0) {
            ctx.enableScissor(x, y - 2, x + fillW, y + scissorH + 3);
            lyricTextScaled(ctx, text, x, y, scale, thickness, Theme.alpha(Theme.ELECTRIC, alpha));
            ctx.disableScissor();
        }
    }

    @Override
    public void renderOverlay(DrawContext ctx, MinecraftClient mc, float delta) {
        if (hideWhenPaused.get() && !isPlaying) return;
        uploadCoverTextureIfDirty(mc);

        long nowNs = System.nanoTime();
        double dt = lastFrameNs == 0 ? 0.016 : Math.min(0.1, (nowNs - lastFrameNs) / 1_000_000_000.0);
        lastFrameNs = nowNs;

        // Smoothly interpolate playback position between polls
        double targetPos = positionSec;
        if (isPlaying && lastPollMs > 0) {
            targetPos += (System.currentTimeMillis() - lastPollMs) / 1000.0;
        }
        if (durationSec > 0 && targetPos > durationSec) targetPos = durationSec;

        if (Math.abs(targetPos - smoothPosSec) > 1.5) {
            smoothPosSec = targetPos;
        } else {
            double alpha = 1.0 - Math.exp(-dt * 12.0);
            smoothPosSec += (targetPos - smoothPosSec) * alpha;
        }

        int x = posX.intValue();
        int y = posY.intValue();
        int w = width.intValue();
        int pad = 12;
        int iconSize = 34;
        boolean lyrics = showLyrics.get();
        boolean floating = "Floating".equalsIgnoreCase(style.get());
        float lScale = Math.max(0.5f, lyricsSize.floatValue());
        float lThick = Math.max(0.0f, lyricsThickness.floatValue());

        int classicLineH = Math.max(8, Math.round(13f * lScale));
        int classicGlyphH = Math.max(6, Math.round(9f * lScale));
        int classicLyricsH = 2 * classicLineH + classicGlyphH + 10;
        int cardH = (lyrics && !floating) ? (pad + iconSize + 10 + 19 + classicLyricsH) : 70;

        // Player card
        if (floating) {
            Gfx.bubbleCard(ctx, x, y, w, cardH, 12, Theme.alpha(Theme.BG_SECOND, 0.84f), Theme.ELECTRIC);
        } else {
            Gfx.roundRect(ctx, x, y, w, cardH, 8, Theme.alpha(Theme.BG_SECOND, 0.88f));
        }

        // 1. Top row: Album Art + Bold Title/Artist + Equalizer
        int ix = x + pad;
        int iy = y + (floating ? 10 : pad);
        if (hasCover && coverW > 0 && coverH > 0) {
            Gfx.roundRect(ctx, ix - 1, iy - 1, iconSize + 2, iconSize + 2, floating ? 6 : 4, Theme.alpha(0xFF000000, 0.35f));
            ctx.drawTexture(RenderPipelines.GUI_TEXTURED, COVER_ID, ix, iy, 0f, 0f, iconSize, iconSize, coverW, coverH, coverW, coverH);
        } else {
            Gfx.roundRect(ctx, ix, iy, iconSize, iconSize, floating ? 17 : 6, Theme.alpha(Theme.ELECTRIC, 0.14f));
            Gfx.textCentered(ctx, isPlaying ? "♪" : "II", ix + iconSize / 2, iy + 13, Theme.ELECTRIC);
        }

        // 5-bar animated equalizer on the right
        int eqW = 5 * 3 + 4 * 1;
        int eqX = x + w - pad - eqW;
        int eqCenterY = iy + iconSize / 2;
        double t = nowNs / 160_000_000.0;
        for (int i = 0; i < 5; i++) {
            int barH = isPlaying
                    ? 4 + (int) Math.round((Math.sin(t + i * 1.15) * 0.5 + 0.5) * 9)
                    : 4;
            int bx = eqX + i * 4;
            Gfx.roundRect(ctx, bx, eqCenterY - barH / 2, 2, barH, 1, Theme.ELECTRIC);
        }

        int textX = ix + iconSize + 10;
        int maxTextW = Math.max(20, (eqX - textX) - 8);
        boldText(ctx, trimToWidth(trackTitle, maxTextW), textX, iy + 7, 0xFFFFFFFF);
        Gfx.text(ctx, trimToWidth(trackArtist, maxTextW), textX, iy + 19, Theme.alpha(0xFFB8C7D9, 0.80f));

        // 2. Middle row: Elapsed time — smooth progress bar — Total duration
        String posStr = formatTime((long) Math.floor(smoothPosSec));
        String durStr = durationSec > 0 ? formatTime((long) Math.floor(durationSec)) : "--:--";
        int timeY = iy + iconSize + (floating ? 9 : 10);

        Gfx.text(ctx, posStr, x + pad, timeY, Theme.alpha(0xFFB8C7D9, 0.85f));
        Gfx.textRight(ctx, durStr, x + w - pad, timeY, Theme.alpha(0xFFB8C7D9, 0.85f));

        int barX = x + pad + Gfx.width(posStr) + 8;
        int barRight = x + w - pad - Gfx.width(durStr) - 8;
        int barW = Math.max(20, barRight - barX);
        int barY = timeY + 3;

        Gfx.roundRect(ctx, barX, barY, barW, 2, 1, Theme.alpha(0xFFFFFFFF, 0.16f));
        float progress = durationSec > 0 ? (float) (smoothPosSec / durationSec) : 0f;
        int fillW = Math.max(progress > 0 ? 3 : 0, Math.round(barW * progress));
        if (fillW > 0) {
            Gfx.roundRect(ctx, barX, barY, fillW, 2, 1, Theme.ELECTRIC);
        }

        if (!lyrics) return;

        List<LyricLine> list = syncedLyrics;
        if (list.isEmpty()) {
            lastLyricIdx = -1;
            if (!floating) {
                int emptyMaxW = Math.max(20, (int) Math.floor((w - pad * 2) / lScale - lThick));
                String msg = trimLyricToWidth(fetchingLyrics ? "Loading lyrics..." : "No synced lyrics", emptyMaxW);
                lyricTextScaled(ctx, msg, x + pad, timeY + 19 + classicLineH, lScale, lThick, Theme.alpha(0xFFB8C7D9, 0.50f));
            }
            return;
        }

        int idx = 0;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).timeSec <= smoothPosSec + 0.08) idx = i;
            else break;
        }
        if (idx != lastLyricIdx) {
            lastLyricIdx = idx;
            lyricChangeMs = System.currentTimeMillis();
        }

        float rawT = Math.min(1.0f, (System.currentTimeMillis() - lyricChangeMs) / 320.0f);
        float ease = 1.0f - (float) Math.pow(1.0 - rawT, 3);
        int slideOffset = Math.round((1.0f - ease) * (floating ? 10.0f : 8.0f) * lScale);

        if (floating) {
            // 3A. Floating lyrics stack directly on screen
            double lineStart = list.get(idx).timeSec;
            double lineEnd = (idx + 1 < list.size()) ? list.get(idx + 1).timeSec : Math.max(lineStart + 3.0, durationSec);
            double lineDur = Math.max(0.5, lineEnd - lineStart);
            float karaokeProg = (float) ((smoothPosSec - lineStart) / lineDur);

            int ly = y + cardH + 14;
            int lineSpacing = Math.max(9, Math.round(15f * lScale));
            int screenRemain = Math.max(120, mc.getWindow().getScaledWidth() - x - 12);
            int maxScreenLyricW = Math.min(screenRemain, Math.max(w + 60, Math.round(260 * Math.max(1.0f, lScale * 0.85f))));
            int maxUnscaledW = Math.max(20, (int) Math.floor(maxScreenLyricW / lScale - lThick));
            float shadowOff = Math.max(0.5f, lScale);

            int[] offsets = {-1, 0, 1, 2, 3, 4, 5};
            float[] alphas = {0.42f, 1.0f, 0.78f, 0.60f, 0.44f, 0.28f, 0.14f};

            for (int k = 0; k < offsets.length; k++) {
                int lineIdx = idx + offsets[k];
                if (lineIdx < 0 || lineIdx >= list.size()) continue;
                String text = trimLyricToWidth(list.get(lineIdx).text, maxUnscaledW);
                int rowY = ly + k * lineSpacing + slideOffset;
                float a = alphas[k];

                if (offsets[k] == 0) {
                    drawKaraokeLine(ctx, text, x + 2, rowY - 1, lScale, lThick, karaokeProg, a);
                } else {
                    lyricTextScaled(ctx, text, x + 2 + shadowOff, rowY + shadowOff, lScale, lThick, Theme.alpha(0xFF000000, 0.45f * a));
                    lyricTextScaled(ctx, text, x + 2, rowY, lScale, lThick, Theme.alpha(Theme.SILVER, a));
                }
            }
        } else {
            // 3B. Classic mode (3 lines inside the auto-sized card)
            int ly = timeY + 19;
            int maxUnscaledW = Math.max(20, (int) Math.floor((w - pad * 2) / lScale - lThick));
            String prev = idx > 0 ? list.get(idx - 1).text : "";
            String curr = list.get(idx).text;
            String next = idx + 1 < list.size() ? list.get(idx + 1).text : "";

            int prevAlpha = Math.max(20, Math.round(95 * (0.4f + 0.6f * ease)));
            int mainAlpha = Math.max(30, Math.round(255 * ease));
            int nextAlpha = Math.max(20, Math.round(105 * (0.4f + 0.6f * ease)));

            lyricTextScaled(ctx, trimLyricToWidth(prev, maxUnscaledW), x + pad, ly + slideOffset, lScale, lThick, (prevAlpha << 24) | 0xB8C7D9);
            lyricTextScaled(ctx, trimLyricToWidth(curr, maxUnscaledW), x + pad, ly + classicLineH + slideOffset, lScale, lThick, (mainAlpha << 24) | 0xFFFFFF);
            lyricTextScaled(ctx, trimLyricToWidth(next, maxUnscaledW), x + pad, ly + classicLineH * 2 + slideOffset, lScale, lThick, (nextAlpha << 24) | 0xB8C7D9);
        }
    }
}
