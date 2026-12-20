package com.jernclient.module;

import com.jernclient.basefinder.BaseFinder;
import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.ModeSetting;
import com.jernclient.setting.NumberSetting;

public final class BaseFinderModule extends Module {
    private final NumberSetting budget = add(new NumberSetting("Scan budget (ms)", 2, 0.5, 8, 0.5));
    private final NumberSetting minScore = add(new NumberSetting("Min base score", 15, 4, 120, 1));
    private final BoolSetting natural = add(new BoolSetting("Ignore natural", true));
    private final BoolSetting tunnels = add(new BoolSetting("Detect tunnels", true));
    private final NumberSetting tunnelLen = add(new NumberSetting("Tunnel min length", 20, 8, 80, 2));
    private final BoolSetting entities = add(new BoolSetting("Detect entities", true));
    private final BoolSetting alerts = add(new BoolSetting("Alerts", true));
    private final BoolSetting chat = add(new BoolSetting("Chat alerts", true));
    private final BoolSetting save = add(new BoolSetting("Save found bases", true));
    private final ModeSetting sort = add(new ModeSetting("Sort", "Score", "Score", "Distance"));

    public BaseFinderModule() {
        super("Base Finder",
              "Scores chunks the server already sent you for signs of player bases: storage, builds, redstone, tunnels.",
              Category.BASE_FINDING, false);
    }

    public double budgetMs() { return budget.get(); }
    public float minScore() { return minScore.floatValue(); }
    public boolean naturalFilter() { return natural.get(); }
    public boolean tunnels() { return tunnels.get(); }
    public int tunnelMinLength() { return tunnelLen.intValue(); }
    public boolean entities() { return entities.get(); }
    public boolean alerts() { return alerts.get(); }
    public boolean chatAlerts() { return chat.get(); }
    public boolean saveBases() { return save.get(); }
    public boolean sortByDistance() { return sort.is("Distance"); }

    @Override protected void onEnable() { BaseFinder.onModuleEnabled(); }
    @Override protected void onDisable() { BaseFinder.onModuleDisabled(); }
}
