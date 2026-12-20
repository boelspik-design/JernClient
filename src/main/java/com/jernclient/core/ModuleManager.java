package com.jernclient.core;

import com.jernclient.module.*;

import java.util.*;

public final class ModuleManager {
    private static final List<Module> MODULES = new ArrayList<>();

    private ModuleManager() {}

    public static void init() {
        if (!MODULES.isEmpty()) return;
        // HUD
        register(new WatermarkModule());
        register(new ModuleListModule());
        register(new FpsModule());
        register(new CoordinatesModule());
        register(new PerformanceHudModule());
        register(new KeystrokesModule());
        register(new PlayerRadarModule());
        // Base finding
        register(new BaseFinderModule());
        register(new BaseRadarModule());
        register(new BaseListModule());
        register(new RegionMapModule());
        register(new StorageFinderModule());
        register(new BlockFinderModule());
        // Visuals
        register(new CrosshairModule());
        register(new LowHealthModule());
        // Misc
        register(new FreecamModule());
        // Movement
        register(new ToggleSprintModule());
        // Client
        register(new NotificationsModule());
    }

    private static void register(Module m) { MODULES.add(m); }

    public static List<Module> all() { return Collections.unmodifiableList(MODULES); }

    public static List<Module> byCategory(Category c) {
        List<Module> out = new ArrayList<>();
        for (Module m : MODULES) if (m.category() == c) out.add(m);
        return out;
    }

    public static List<Category> activeCategories() {
        List<Category> out = new ArrayList<>();
        for (Category c : Category.values()) if (!byCategory(c).isEmpty()) out.add(c);
        return out;
    }

    public static <T extends Module> T get(Class<T> type) {
        for (Module m : MODULES) if (type.isInstance(m)) return type.cast(m);
        return null;
    }

    public static Module byName(String name) {
        for (Module m : MODULES) if (m.name().equalsIgnoreCase(name)) return m;
        return null;
    }

    public static void resetAll() {
        for (Module m : MODULES) m.resetToDefaults();
    }
}
