package com.jernclient.setting;

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import com.jernclient.anim.Anim;

public final class BoolSetting extends Setting<Boolean> {
    public final Anim anim;

    public BoolSetting(String name, boolean def) {
        super(name, def);
        this.anim = new Anim(def ? 1f : 0f, 18f);
    }

    public void toggle() { set(!get()); }

    @Override public JsonElement toJson() { return new JsonPrimitive(get()); }

    @Override public void fromJson(JsonElement e) {
        if (e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean()) set(e.getAsBoolean());
    }
}
