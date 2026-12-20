package com.jernclient.setting;

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;

public final class ModeSetting extends Setting<String> {
    private final String[] modes;

    public ModeSetting(String name, String def, String... modes) {
        super(name, def);
        this.modes = modes;
    }

    public String[] modes() { return modes; }

    public int index() {
        for (int i = 0; i < modes.length; i++) if (modes[i].equals(get())) return i;
        return 0;
    }

    public void next() { set(modes[(index() + 1) % modes.length]); }
    public void prev() { set(modes[(index() - 1 + modes.length) % modes.length]); }
    public boolean is(String m) { return get().equals(m); }

    @Override public void set(String v) {
        for (String m : modes) if (m.equals(v)) { super.set(v); return; }
    }

    @Override public JsonElement toJson() { return new JsonPrimitive(get()); }

    @Override public void fromJson(JsonElement e) {
        if (e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString()) set(e.getAsString());
    }
}
