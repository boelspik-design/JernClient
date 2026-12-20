package com.jernclient.basefinder;

/** Blocks counted only to recognise naturally generated structures. */
public final class Marker {
    public static final int BELL = 0, DIRT_PATH = 1, HAY = 2, COBWEB = 3, RAIL = 4, OAK_FENCE = 5,
            OAK_PLANKS = 6, END_FRAME = 7, STONE_BRICKS = 8, IRON_BARS = 9, MOSSY_COBBLE = 10,
            SPAWNER = 11, CHISELED_SANDSTONE = 12, TNT = 13, TRIPWIRE_HOOK = 14, STICKY_PISTON = 15,
            SCULK = 16, REINFORCED_DEEPSLATE = 17, TUFF_BRICKS = 18, TRIAL = 19, NETHER_BRICKS = 20,
            BLACKSTONE = 21, GILDED = 22, PURPUR = 23, PRISMARINE = 24, SEA_LANTERN = 25,
            DARK_OAK_PLANKS = 26, COBBLE = 27, CRYING_OBSIDIAN = 28;
    public static final int N = 29;

    private Marker() {}

    public static int of(String p) {
        switch (p) {
            case "bell": return BELL;
            case "dirt_path": return DIRT_PATH;
            case "hay_block": return HAY;
            case "cobweb": return COBWEB;
            case "rail": return RAIL;
            case "oak_fence": return OAK_FENCE;
            case "oak_planks": return OAK_PLANKS;
            case "end_portal_frame": return END_FRAME;
            case "stone_bricks": case "mossy_stone_bricks": case "cracked_stone_bricks":
            case "chiseled_stone_bricks": return STONE_BRICKS;
            case "iron_bars": return IRON_BARS;
            case "mossy_cobblestone": return MOSSY_COBBLE;
            case "spawner": return SPAWNER;
            case "chiseled_sandstone": return CHISELED_SANDSTONE;
            case "tnt": return TNT;
            case "tripwire_hook": return TRIPWIRE_HOOK;
            case "sticky_piston": return STICKY_PISTON;
            case "sculk": case "sculk_catalyst": case "sculk_shrieker": case "sculk_sensor":
            case "calibrated_sculk_sensor": return SCULK;
            case "reinforced_deepslate": return REINFORCED_DEEPSLATE;
            case "trial_spawner": case "vault": return TRIAL;
            case "gilded_blackstone": return GILDED;
            case "sea_lantern": return SEA_LANTERN;
            case "dark_oak_planks": return DARK_OAK_PLANKS;
            case "cobblestone": return COBBLE;
            case "crying_obsidian": return CRYING_OBSIDIAN;
            default: break;
        }
        if (p.contains("tuff_brick")) return TUFF_BRICKS;
        if (p.contains("nether_brick")) return NETHER_BRICKS;
        if (p.contains("blackstone")) return BLACKSTONE;
        if (p.startsWith("purpur")) return PURPUR;
        if (p.contains("prismarine")) return PRISMARINE;
        return -1;
    }
}
