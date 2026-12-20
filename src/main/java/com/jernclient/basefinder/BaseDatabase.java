package com.jernclient.basefinder;

import com.google.gson.*;
import com.jernclient.JernClient;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/** Remembers found bases per server/world so they survive restarts. */
public final class BaseDatabase {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path DIR = FabricLoader.getInstance().getConfigDir().resolve("jernclient").resolve("bases");

    private BaseDatabase() {}

    private static String clean(String key) { return key.replaceAll("[^A-Za-z0-9._-]", "_"); }

    private static Path file(String key, String ext) { return DIR.resolve(clean(key) + ext); }

    public static List<Finding> load(String key) {
        List<Finding> out = new ArrayList<>();
        Path p = file(key, ".json");
        if (!Files.isRegularFile(p)) return out;
        try {
            JsonObject root = JsonParser.parseString(Files.readString(p)).getAsJsonObject();
            for (JsonElement el : root.getAsJsonArray("bases")) {
                JsonObject o = el.getAsJsonObject();
                Finding f = new Finding();
                f.dimKey = o.get("dim").getAsString();
                f.x = o.get("x").getAsInt();
                f.y = o.get("y").getAsInt();
                f.z = o.get("z").getAsInt();
                f.cx = o.get("cx").getAsInt();
                f.cz = o.get("cz").getAsInt();
                f.score = o.get("score").getAsFloat();
                f.confidence = o.get("confidence").getAsFloat();
                f.type = o.get("type").getAsString();
                f.chunks = o.get("chunks").getAsInt();
                f.time = o.get("time").getAsLong();
                f.minX = f.maxX = f.cx;
                f.minZ = f.maxZ = f.cz;
                f.saved = true;
                out.add(f);
            }
        } catch (IOException | RuntimeException e) {
            JernClient.LOGGER.warn("Could not read saved bases {}", p.getFileName());
        }
        return out;
    }

    public static void save(String key, List<Finding> list) {
        try {
            Files.createDirectories(DIR);
            JsonArray arr = new JsonArray();
            for (Finding f : list) {
                JsonObject o = new JsonObject();
                o.addProperty("dim", f.dimKey);
                o.addProperty("x", f.x);
                o.addProperty("y", f.y);
                o.addProperty("z", f.z);
                o.addProperty("cx", f.cx);
                o.addProperty("cz", f.cz);
                o.addProperty("score", f.score);
                o.addProperty("confidence", f.confidence);
                o.addProperty("type", f.type);
                o.addProperty("chunks", f.chunks);
                o.addProperty("time", f.time);
                arr.add(o);
            }
            JsonObject root = new JsonObject();
            root.addProperty("version", 1);
            root.add("bases", arr);
            Path p = file(key, ".json");
            Path tmp = p.resolveSibling(p.getFileName() + ".tmp");
            Files.writeString(tmp, GSON.toJson(root));
            Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            JernClient.LOGGER.warn("Could not save bases", e);
        }
    }

    /** Human-readable log line, appended once per newly found base. */
    public static void log(String key, Finding f) {
        try {
            Files.createDirectories(DIR);
            String line = String.format("[%s] %s  %s  x=%d y=%d z=%d  score=%.0f  confidence=%d%%%n",
                    LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")),
                    f.dimKey, f.type, f.x, f.y, f.z, f.score, Math.round(f.confidence * 100));
            Files.writeString(file(key, ".txt"), line, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
            // logging is best-effort
        }
    }
}
