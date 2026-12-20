package com.jernclient.setting;

import com.google.gson.JsonElement;

public abstract class Setting<T> {
    private final String name;
    protected T value;
    private final T defaultValue;

    protected Setting(String name, T defaultValue) {
        this.name = name;
        this.value = defaultValue;
        this.defaultValue = defaultValue;
    }

    public String name() { return name; }
    public T get() { return value; }
    public void set(T v) { this.value = v; }
    public void reset() { set(defaultValue); }
    public boolean isDefault() { return java.util.Objects.equals(value, defaultValue); }

    public abstract JsonElement toJson();
    public abstract void fromJson(JsonElement e);
}
