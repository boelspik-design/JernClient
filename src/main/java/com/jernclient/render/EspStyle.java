package com.jernclient.render;

import com.jernclient.core.Module;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.ColorSetting;
import com.jernclient.setting.ModeSetting;
import com.jernclient.setting.NumberSetting;

/** The shared look settings of outline and tracer ESPs. */
public final class EspStyle {
    public final BoolSetting outline;
    public final BoolSetting tracer;
    public final ColorSetting color;
    public final NumberSetting width;
    public final ModeSetting origin;
    public final NumberSetting maxTargets;

    public EspStyle(Module owner, int defaultColor) {
        this(owner, defaultColor, true, true);
    }

    public EspStyle(Module owner, int defaultColor, boolean outlineOn, boolean tracerOn) {
        outline = owner.add(new BoolSetting("Outline", outlineOn));
        tracer = owner.add(new BoolSetting("Tracer", tracerOn));
        color = owner.add(new ColorSetting("Color", defaultColor));
        width = owner.add(new NumberSetting("Line width", 1, 1, 3, 1));
        origin = owner.add(new ModeSetting("Tracer from", "Crosshair", "Crosshair", "Bottom", "Top"));
        maxTargets = owner.add(new NumberSetting("Max targets", 40, 5, 120, 5));
    }
}
