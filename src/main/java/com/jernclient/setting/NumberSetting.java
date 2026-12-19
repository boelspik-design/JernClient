package com.jernclient.setting;

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;

public final class NumberSetting extends Setting<Double> {
    private final double min, max, step;

    public NumberSetting(String name, double def, double min, double max, double step) {
        super(name, def);
        this.min = min;
        this.max = max;
        this.step = step;
    }

    public double min() { return min; }
    public double max() { return max; }

    @Override public void set(Double v) {
        double x = Math.max(min, Math.min(max, v));
        if (step > 0) x = Math.round((x - min) / step) * step + min;
        x = Math.max(min, Math.min(max, x));
        super.set(x);
    }

    public int intValue() { return (int) Math.round(get()); }
    public float floatValue() { return get().floatValue(); }
    public double ratio() { return max == min ? 0 : (get() - min) / (max - min); }

    public String display() {
        double v = get();
        if (step >= 1 || v == Math.rint(v)) return String.valueOf((long) Math.round(v));
        return String.format(java.util.Locale.ROOT, "%.2f", v);
    }

    @Override public JsonElement toJson() { return new JsonPrimitive(get()); }

    @Override public void fromJson(JsonElement e) {
        if (e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber()) set(e.getAsDouble());
    }
}
