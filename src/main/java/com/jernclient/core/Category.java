package com.jernclient.core;

public enum Category {
    MOVEMENT("Movement", "M"),
    HUD("HUD", "H"),
    CLIENT("Client", "C");

    public final String title;
    public final String badge;

    Category(String title, String badge) {
        this.title = title;
        this.badge = badge;
    }
}
