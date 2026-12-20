package com.jernclient.core;

public enum Category {
    MOVEMENT("Movement", "M"),
    HUD("HUD", "H"),
    BASE_FINDING("Base Finding", "B"),
    CLIENT("Client", "C");

    public final String title;
    public final String badge;

    Category(String title, String badge) {
        this.title = title;
        this.badge = badge;
    }
}
