package com.jernclient.basefinder;

import net.minecraft.client.world.ClientWorld;

public enum Dim {
    OVERWORLD, NETHER, END;

    public static Dim of(String key) {
        if (key.contains("the_nether")) return NETHER;
        if (key.contains("the_end")) return END;
        return OVERWORLD;
    }

    public static String keyOf(ClientWorld w) {
        return w.getRegistryKey().getValue().toString();
    }
}
