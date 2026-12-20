package com.jernclient.basefinder;

/** Evidence categories. Order matters: Signature discount arrays use this order. */
public enum Cat {
    STORAGE("Storage", 30f),
    BUILD("Building", 20f),
    REDSTONE("Redstone", 14f),
    LIGHT("Lighting", 8f),
    FARM("Farms", 8f),
    ACTIVITY("Activity", 24f),
    TUNNEL("Tunnels", 25f);

    public final String label;
    public final float cap;

    Cat(String label, float cap) {
        this.label = label;
        this.cap = cap;
    }

    public static final int N = values().length;
}
