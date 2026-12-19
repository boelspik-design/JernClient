package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.NumberSetting;

public final class NotificationsModule extends Module {
    private final BoolSetting toggles = add(new BoolSetting("Module alerts", true));
    private final NumberSetting duration = add(new NumberSetting("Duration (s)", 3, 1, 10, 0.5));

    public NotificationsModule() {
        super("Notifications", "Pop-up alerts, for example when a module is toggled.", Category.CLIENT, true);
    }

    public boolean showToggles() { return toggles.get(); }
    public long durationMs() { return Math.round(duration.get() * 1000); }
}
