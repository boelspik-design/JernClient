package com.jernclient.setting;

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;

import java.util.Locale;

/** An RGB colour (0xRRGGBB). */
public final class ColorSetting extends Setting<Integer> {
    public ColorSetting(String name, int rgb) {
        super(name, rgb & 0xFFFFFF);
    }

    @Override public void set(Integer v) { super.set(v & 0xFFFFFF); }

    public int rgb() { return get(); }

    public int channel(int i) { return (get() >> (16 - 8 * i)) & 0xFF; }

    public void setChannel(int i, int v) {
        int shift = 16 - 8 * i;
        int cleared = get() & ~(0xFF << shift);
        set(cleared | (Math.max(0, Math.min(255, v)) << shift));
    }

    public int argb(int alpha) { return ((alpha & 0xFF) << 24) | get(); }

    public String hex() { return String.format(Locale.ROOT, "#%06X", get()); }

    @Override public JsonElement toJson() { return new JsonPrimitive(hex()); }

    @Override public void fromJson(JsonElement e) {
        if (e == null || !e.isJsonPrimitive()) return;
        try {
            String s = e.getAsString().replace("#", "");
            set(Integer.parseInt(s, 16));
        } catch (NumberFormatException ignored) {
            // keep the current colour
        }
    }
}
