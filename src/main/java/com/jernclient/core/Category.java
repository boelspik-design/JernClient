package com.jernclient.core;

public enum Category {
    MOVEMENT("Movement", "move"),
    VISUALS("Visuals", "eye"),
    HUD("HUD", "hud"),
    BASE_FINDING("Base Finding", "house"),
    MISC("Misc", "dots"),
    CLIENT("Client", "gear");

    public final String title;
    public final String icon;

    Category(String title, String icon) {
        this.title = title;
        this.icon = icon;
    }
}
