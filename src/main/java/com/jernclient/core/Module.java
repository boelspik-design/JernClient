package com.jernclient.core;

import com.jernclient.anim.Anim;
import com.jernclient.notify.NotificationManager;
import com.jernclient.setting.Setting;
import net.minecraft.client.MinecraftClient;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public abstract class Module {
    private final String name;
    private final String description;
    private final Category category;
    private final boolean defaultEnabled;
    private boolean enabled;
    private int key = -1;
    private int defaultKey = -1;
    private final Anim hover = new Anim(0f, 18f);
    private final List<Setting<?>> settings = new ArrayList<>();
    private final Anim highlight;

    protected Module(String name, String description, Category category, boolean defaultEnabled) {
        this.name = name;
        this.description = description;
        this.category = category;
        this.defaultEnabled = defaultEnabled;
        this.enabled = defaultEnabled;
        this.highlight = new Anim(defaultEnabled ? 1f : 0f);
    }

    public <S extends Setting<?>> S add(S s) {
        settings.add(s);
        return s;
    }

    public String name() { return name; }
    public String description() { return description; }
    public Category category() { return category; }
    public boolean enabled() { return enabled; }
    public int key() { return key; }
    public void setKey(int key) { this.key = key; }
    public List<Setting<?>> settings() { return Collections.unmodifiableList(settings); }
    public Anim highlight() { return highlight; }
    public Anim hover() { return hover; }
    protected void setDefaultKey(int k) { this.defaultKey = k; this.key = k; }

    public void toggle() { setEnabled(!enabled, true); }

    public void setEnabled(boolean e, boolean notify) {
        if (e == enabled) return;
        enabled = e;
        highlight.set(e ? 1f : 0f);
        if (e) onEnable(); else onDisable();
        if (notify) NotificationManager.push(name, e ? "Enabled" : "Disabled");
    }

    public void resetToDefaults() {
        setEnabled(defaultEnabled, false);
        key = defaultKey;
        for (Setting<?> s : settings) s.reset();
    }

    protected void onEnable() {}
    protected void onDisable() {}
    public void onTick(MinecraftClient mc) {}
}
