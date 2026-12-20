package com.jernclient.config;

import com.google.gson.*;
import com.jernclient.JernClient;
import com.jernclient.core.Module;
import com.jernclient.core.ModuleManager;
import com.jernclient.gui.LayoutStore;
import com.jernclient.setting.Setting;
import net.fabricmc.loader.api.FabricLoader;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Persistent configuration.
 *   config/jernclient/client.json            active profile + GUI key
 *   config/jernclient/layout.json            panel layout (shared by all profiles)
 *   config/jernclient/profiles/NAME.json     module states, binds and settings
 */
public final class ConfigManager {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Pattern VALID_NAME = Pattern.compile("[A-Za-z0-9_-]{1,24}");
    private static final Path DIR = FabricLoader.getInstance().getConfigDir().resolve("jernclient");
    private static final Path PROFILES = DIR.resolve("profiles");

    private static String activeProfile = "default";
    private static int guiKey = GLFW.GLFW_KEY_RIGHT_SHIFT;

    private ConfigManager() {}

    public static String activeProfile() { return activeProfile; }
    public static int guiKey() { return guiKey; }
    public static void setGuiKey(int key) { guiKey = key; }

    // ---------------------------------------------------------------- load

    public static void load() {
        try {
            Files.createDirectories(PROFILES);
        } catch (IOException e) {
            JernClient.LOGGER.error("Could not create config directory", e);
            return;
        }
        JsonObject client = readJson(DIR.resolve("client.json"));
        if (client != null) {
            if (client.has("profile") && VALID_NAME.matcher(client.get("profile").getAsString()).matches())
                activeProfile = client.get("profile").getAsString();
            if (client.has("guiKey")) guiKey = client.get("guiKey").getAsInt();
        }
        applyProfile(readJson(PROFILES.resolve(activeProfile + ".json")));
        JsonObject layout = readJson(DIR.resolve("layout.json"));
        if (layout != null) LayoutStore.fromJson(layout);
    }

    private static void applyProfile(JsonObject root) {
        if (root == null || !root.has("modules")) return;
        JsonObject mods = root.getAsJsonObject("modules");
        for (Module m : ModuleManager.all()) {
            if (!mods.has(m.name()) || !mods.get(m.name()).isJsonObject()) continue;
            try {
                applyModuleJson(m, mods.getAsJsonObject(m.name()));
            } catch (RuntimeException ex) {
                JernClient.LOGGER.warn("Ignoring invalid config for module {}", m.name(), ex);
            }
        }
    }

    public static void applyModuleJson(Module m, JsonObject o) {
        if (o.has("enabled")) m.setEnabled(o.get("enabled").getAsBoolean(), false);
        if (o.has("key")) m.setKey(o.get("key").getAsInt());
        if (o.has("settings") && o.get("settings").isJsonObject()) {
            JsonObject so = o.getAsJsonObject("settings");
            for (Setting<?> s : m.settings()) if (so.has(s.name())) s.fromJson(so.get(s.name()));
        }
    }

    public static JsonObject moduleToJson(Module m) {
        JsonObject o = new JsonObject();
        o.addProperty("enabled", m.enabled());
        o.addProperty("key", m.key());
        JsonObject so = new JsonObject();
        for (Setting<?> s : m.settings()) so.add(s.name(), s.toJson());
        o.add("settings", so);
        return o;
    }

    /** Settings of one module as text, for the Copy Config button. */
    public static String exportModule(Module m) {
        return GSON.toJson(moduleToJson(m));
    }

    /** Applies text produced by exportModule. Returns false if it was not valid. */
    public static boolean importModule(Module m, String text) {
        try {
            applyModuleJson(m, JsonParser.parseString(text).getAsJsonObject());
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    // ---------------------------------------------------------------- save

    public static void saveAll() {
        try {
            Files.createDirectories(PROFILES);
            JsonObject client = new JsonObject();
            client.addProperty("profile", activeProfile);
            client.addProperty("guiKey", guiKey);
            writeJson(DIR.resolve("client.json"), client);
            writeJson(PROFILES.resolve(activeProfile + ".json"), profileJson());
            writeJson(DIR.resolve("layout.json"), LayoutStore.toJson());
        } catch (IOException e) {
            JernClient.LOGGER.error("Could not save configuration", e);
        }
    }

    private static JsonObject profileJson() {
        JsonObject root = new JsonObject();
        JsonObject mods = new JsonObject();
        for (Module m : ModuleManager.all()) mods.add(m.name(), moduleToJson(m));
        root.add("modules", mods);
        return root;
    }

    // ------------------------------------------------------------ profiles

    public static List<String> listProfiles() {
        List<String> out = new ArrayList<>();
        try (Stream<Path> files = Files.list(PROFILES)) {
            files.map(p -> p.getFileName().toString())
                 .filter(n -> n.endsWith(".json"))
                 .map(n -> n.substring(0, n.length() - 5))
                 .filter(n -> VALID_NAME.matcher(n).matches())
                 .forEach(out::add);
        } catch (IOException ignored) {
            // directory missing: fall through with whatever we have
        }
        if (!out.contains(activeProfile)) out.add(activeProfile);
        Collections.sort(out);
        return out;
    }

    public static void switchProfile(String name) {
        if (!VALID_NAME.matcher(name).matches() || name.equals(activeProfile)) return;
        saveAll();
        activeProfile = name;
        ModuleManager.resetAll();
        applyProfile(readJson(PROFILES.resolve(name + ".json")));
        saveAll();
    }

    /** Creates a new profile from the current settings and switches to it. */
    public static String createProfile() {
        List<String> existing = listProfiles();
        int i = 1;
        while (existing.contains("profile-" + i)) i++;
        String name = "profile-" + i;
        saveAll();
        activeProfile = name;
        saveAll();
        return name;
    }

    // ---------------------------------------------------------------- io

    private static JsonObject readJson(Path path) {
        if (!Files.isRegularFile(path)) return null;
        try {
            JsonElement el = JsonParser.parseString(Files.readString(path));
            return el.isJsonObject() ? el.getAsJsonObject() : null;
        } catch (IOException | JsonParseException | IllegalStateException e) {
            JernClient.LOGGER.warn("Corrupt config {}, backing it up and using defaults", path.getFileName());
            try {
                Files.move(path, path.resolveSibling(path.getFileName() + ".bad"), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ignored) {
                // nothing more we can do
            }
            return null;
        }
    }

    private static void writeJson(Path path, JsonObject obj) throws IOException {
        Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
        Files.writeString(tmp, GSON.toJson(obj));
        try {
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
