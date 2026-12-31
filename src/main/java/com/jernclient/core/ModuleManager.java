package com.jernclient.core;

import com.jernclient.module.*;
import com.jernclient.module.character.CharacterModule;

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
        register(new CaveAnalyzerModule());
        register(new RedstoneTrackerModule());
        register(new DeepScanModule());
        // Combat
        register(new KillAuraModule());
        register(new AutoTotemModule());
        // Render
        register(new EspModule());
        register(new ItemEspModule());
        register(new TracersModule());
        register(new TrajectoriesModule());
        register(new FullbrightModule());
        // Visuals
        register(new CrosshairModule());
        register(new CsKnifeModule());
        register(new CharacterModule());
        register(new CustomFovModule());
        register(new BlockOverlayModule());
        register(new TargetEspModule());
        register(new ColorGradingModule());
        register(new AtmosphereModule());
        register(new AuraModule());
        register(new JumpCirclesModule());
        register(new LowHealthModule());
        register(new StaffListModule());
        register(new ThemeModule());
        // Misc
        register(new FreecamModule());
        register(new PlayerBypassModule());
        // Movement
        register(new ToggleSprintModule());
        register(new SneakModule());
        register(new AutoWalkModule());
        register(new AutoJumpModule());
        register(new SpeedModule());
        register(new FlyModule());
        register(new SpiderModule());
        register(new JesusModule());
        register(new AirStuckModule());
        // Client
        register(new NotificationsModule());
        register(new SusChunkFinderModule());
        register(new MusicHudModule());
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
