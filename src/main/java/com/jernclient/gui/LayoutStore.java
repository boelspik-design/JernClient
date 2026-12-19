package com.jernclient.gui;

import com.google.gson.JsonObject;
import com.jernclient.core.Category;

import java.util.EnumMap;
import java.util.Map;

/** Persistent panel layout (position and collapsed state). */
public final class LayoutStore {
    public static final class PanelState {
        public int x = -1;
        public int y = -1;
        public boolean collapsed;
    }

    private static final Map<Category, PanelState> STATES = new EnumMap<>(Category.class);

    private LayoutStore() {}

    public static PanelState get(Category c) { return STATES.computeIfAbsent(c, k -> new PanelState()); }

    public static void reset() { STATES.clear(); }

    public static JsonObject toJson() {
        JsonObject root = new JsonObject();
        for (Map.Entry<Category, PanelState> e : STATES.entrySet()) {
            PanelState s = e.getValue();
            if (s.x < 0) continue;
            JsonObject o = new JsonObject();
            o.addProperty("x", s.x);
            o.addProperty("y", s.y);
            o.addProperty("collapsed", s.collapsed);
            root.add(e.getKey().name(), o);
        }
        return root;
    }

    public static void fromJson(JsonObject root) {
        STATES.clear();
        for (Category c : Category.values()) {
            if (!root.has(c.name()) || !root.get(c.name()).isJsonObject()) continue;
            JsonObject o = root.getAsJsonObject(c.name());
            PanelState s = get(c);
            if (o.has("x")) s.x = o.get("x").getAsInt();
            if (o.has("y")) s.y = o.get("y").getAsInt();
            if (o.has("collapsed")) s.collapsed = o.get("collapsed").getAsBoolean();
        }
    }
}
