package com.jernclient.basefinder;

/**
 * Fingerprints of naturally generated structures. A chunk that matches one lowers the evidence
 * scores of itself and of chunks within {@code radius}, so villages, mineshafts, strongholds,
 * bastions and so on do not show up as player bases.
 * Discount order: storage, build, redstone, light, farm, activity, tunnel.
 */
public enum Signature {
    VILLAGE(2, Dim.OVERWORLD, 0.85f, 0.90f, 0.60f, 0.90f, 0.90f, 0.85f, 0f),
    MINESHAFT(1, Dim.OVERWORLD, 0.60f, 0.90f, 0.70f, 0.90f, 0f, 0.50f, 0.85f),
    STRONGHOLD(2, Dim.OVERWORLD, 0.85f, 0.95f, 0.50f, 0.90f, 0f, 0.80f, 0.90f),
    DUNGEON(0, Dim.OVERWORLD, 0.90f, 0.80f, 0f, 0.50f, 0f, 0.50f, 0f),
    DESERT_TEMPLE(1, Dim.OVERWORLD, 0.90f, 0.90f, 1.00f, 0.50f, 0f, 0.50f, 0f),
    JUNGLE_TEMPLE(1, Dim.OVERWORLD, 0.90f, 0.90f, 0.95f, 0.50f, 0f, 0.50f, 0f),
    ANCIENT_CITY(3, Dim.OVERWORLD, 0.95f, 0.95f, 0.90f, 0.95f, 0f, 0.90f, 0.90f),
    TRIAL_CHAMBER(2, Dim.OVERWORLD, 0.95f, 0.95f, 0.95f, 0.95f, 0f, 0.90f, 0.90f),
    MANSION(2, Dim.OVERWORLD, 0.90f, 0.90f, 0.50f, 0.90f, 0.50f, 0.85f, 0.50f),
    MONUMENT(3, Dim.OVERWORLD, 0.95f, 0.95f, 0.50f, 0.95f, 0f, 0.90f, 0.90f),
    NETHER_FORTRESS(2, Dim.NETHER, 0.90f, 0.95f, 0.50f, 0.90f, 0.50f, 0.80f, 0.90f),
    BASTION(3, Dim.NETHER, 0.95f, 0.95f, 0.60f, 0.95f, 0f, 0.90f, 0.90f),
    RUINED_PORTAL(0, Dim.NETHER, 0.90f, 0.60f, 0f, 0f, 0f, 0.70f, 0f),
    END_CITY(3, Dim.END, 0.95f, 0.95f, 0.60f, 0.95f, 0f, 0.90f, 0.50f);

    public final int radius;
    public final Dim dim;
    public final float[] disc;

    Signature(int radius, Dim dim, float... disc) {
        this.radius = radius;
        this.dim = dim;
        this.disc = disc;
    }

    public static final int N = values().length;

    /** 0..1 how strongly the marker counts of one chunk match this structure. */
    public float strength(int[] m) {
        switch (this) {
            case VILLAGE:
                if (m[Marker.BELL] >= 1 || m[Marker.DIRT_PATH] >= 8) return 1f;
                if (m[Marker.HAY] >= 3 && m[Marker.DIRT_PATH] >= 3) return 0.8f;
                return 0f;
            case MINESHAFT:
                if (m[Marker.COBWEB] >= 1 && m[Marker.RAIL] >= 1) return 1f;
                if (m[Marker.OAK_FENCE] >= 8 && m[Marker.OAK_PLANKS] >= 8 && m[Marker.RAIL] >= 1) return 1f;
                return 0f;
            case STRONGHOLD:
                if (m[Marker.END_FRAME] >= 1) return 1f;
                return m[Marker.STONE_BRICKS] >= 30 ? 0.7f : 0f;
            case DUNGEON:
                if (m[Marker.SPAWNER] >= 1 && m[Marker.MOSSY_COBBLE] >= 6) return 1f;
                return m[Marker.SPAWNER] >= 1 ? 0.5f : 0f;
            case DESERT_TEMPLE:
                return m[Marker.CHISELED_SANDSTONE] >= 3 && m[Marker.TNT] >= 1 ? 1f : 0f;
            case JUNGLE_TEMPLE:
                return m[Marker.MOSSY_COBBLE] >= 12 && (m[Marker.TRIPWIRE_HOOK] + m[Marker.STICKY_PISTON]) >= 1 ? 1f : 0f;
            case ANCIENT_CITY:
                return m[Marker.SCULK] >= 8 || m[Marker.REINFORCED_DEEPSLATE] >= 1 ? 1f : 0f;
            case TRIAL_CHAMBER:
                return m[Marker.TUFF_BRICKS] >= 12 || m[Marker.TRIAL] >= 1 ? 1f : 0f;
            case MANSION:
                return m[Marker.DARK_OAK_PLANKS] >= 30 && m[Marker.COBBLE] >= 10 ? 1f : 0f;
            case MONUMENT:
                return m[Marker.PRISMARINE] >= 25 || m[Marker.SEA_LANTERN] >= 6 ? 1f : 0f;
            case NETHER_FORTRESS:
                return m[Marker.NETHER_BRICKS] >= 20 ? 1f : 0f;
            case BASTION:
                return m[Marker.BLACKSTONE] >= 25 ? 1f : 0f;
            case RUINED_PORTAL:
                return m[Marker.CRYING_OBSIDIAN] >= 1 ? 1f : 0f;
            case END_CITY:
                return m[Marker.PURPUR] >= 15 ? 1f : 0f;
            default:
                return 0f;
        }
    }
}
