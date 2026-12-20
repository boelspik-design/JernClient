package com.jernclient.basefinder;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.registry.Registries;

import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Which blocks count as evidence of player activity, and how strongly.
 * Built once from the block registry by block id, so it also covers every colour/wood variant.
 */
public final class BlockCatalog {
    public record Entry(Cat cat, float weight) {}

    private static final Map<Dim, Map<Block, Entry>> TABLES = new EnumMap<>(Dim.class);
    private static final Map<Block, Integer> MARKERS = new IdentityHashMap<>();
    private static boolean ready;

    private BlockCatalog() {}

    public static synchronized void init() {
        if (ready) return;
        for (Dim d : Dim.values()) TABLES.put(d, new IdentityHashMap<>());
        for (Block b : Registries.BLOCK) {
            String p = Registries.BLOCK.getId(b).getPath();
            int m = Marker.of(p);
            if (m >= 0) MARKERS.put(b, m);
            for (Dim d : Dim.values()) {
                Entry e = classify(p, d);
                if (e != null && e.weight() > 0f) TABLES.get(d).put(b, e);
            }
        }
        ready = true;
    }

    public static Map<Block, Entry> table(Dim d) {
        init();
        return TABLES.get(d);
    }

    public static Map<Block, Integer> markers() {
        init();
        return MARKERS;
    }

    public static boolean interesting(Dim d, BlockState s) {
        Block b = s.getBlock();
        return TABLES.get(d).containsKey(b) || MARKERS.containsKey(b);
    }

    private static Entry c(Cat cat, float w) { return new Entry(cat, w); }

    private static Entry classify(String p, Dim d) {
        Entry e = base(p);
        if (e == null) return null;
        if (d == Dim.NETHER) {
            // naturally generated in the Nether
            if (p.contains("nether_brick") || p.contains("blackstone") || p.equals("glowstone")) return null;
            if (p.equals("gold_block")) return c(e.cat(), e.weight() * 0.3f);
            if (p.equals("obsidian")) return c(e.cat(), e.weight() * 0.5f);
        } else if (d == Dim.END) {
            if (p.startsWith("purpur") || p.contains("end_stone_brick") || p.equals("end_rod")) return null;
        }
        return e;
    }

    private static Entry base(String p) {
        switch (p) {
            // ---- storage
            case "chest": return c(Cat.STORAGE, 2.0f);
            case "trapped_chest": return c(Cat.STORAGE, 2.5f);
            case "barrel": return c(Cat.STORAGE, 2.0f);
            case "ender_chest": return c(Cat.STORAGE, 2.5f);
            case "hopper": return c(Cat.STORAGE, 2.5f);
            case "dropper": case "dispenser": return c(Cat.STORAGE, 1.5f);
            case "furnace": return c(Cat.STORAGE, 1.5f);
            case "blast_furnace": case "smoker": return c(Cat.STORAGE, 2.0f);
            case "brewing_stand": return c(Cat.STORAGE, 2.0f);
            case "crafter": return c(Cat.STORAGE, 2.5f);
            case "enchanting_table": return c(Cat.STORAGE, 3.0f);
            case "decorated_pot": return c(Cat.STORAGE, 0.8f);
            case "chiseled_bookshelf": return c(Cat.STORAGE, 1.0f);
            case "iron_block": case "gold_block": case "diamond_block": case "emerald_block":
            case "netherite_block": return c(Cat.STORAGE, 3.0f);
            case "lapis_block": case "redstone_block": case "coal_block": case "raw_iron_block":
            case "raw_gold_block": case "raw_copper_block": return c(Cat.STORAGE, 1.0f);
            // ---- activity
            case "beacon": return c(Cat.ACTIVITY, 14f);
            case "conduit": return c(Cat.ACTIVITY, 8f);
            case "respawn_anchor": return c(Cat.ACTIVITY, 3f);
            case "dragon_egg": return c(Cat.ACTIVITY, 10f);
            case "jukebox": return c(Cat.ACTIVITY, 2f);
            case "note_block": return c(Cat.ACTIVITY, 2.5f);
            case "nether_portal": return c(Cat.ACTIVITY, 2f);
            case "anvil": case "chipped_anvil": case "damaged_anvil": return c(Cat.ACTIVITY, 1.5f);
            case "lectern": return c(Cat.ACTIVITY, 1.2f);
            case "player_head": case "player_wall_head": return c(Cat.ACTIVITY, 1.5f);
            // ---- redstone
            case "repeater": return c(Cat.REDSTONE, 1.5f);
            case "comparator": return c(Cat.REDSTONE, 2.0f);
            case "observer": return c(Cat.REDSTONE, 1.5f);
            case "piston": return c(Cat.REDSTONE, 1.5f);
            case "sticky_piston": return c(Cat.REDSTONE, 1.8f);
            case "redstone_lamp": return c(Cat.REDSTONE, 1.0f);
            case "daylight_detector": return c(Cat.REDSTONE, 3.0f);
            case "target": return c(Cat.REDSTONE, 1.5f);
            case "slime_block": return c(Cat.REDSTONE, 2.5f);
            case "honey_block": return c(Cat.REDSTONE, 2.0f);
            case "tnt": return c(Cat.REDSTONE, 1.0f);
            case "lightning_rod": return c(Cat.REDSTONE, 1.5f);
            case "redstone_wire": return c(Cat.REDSTONE, 0.15f);
            case "redstone_torch": case "redstone_wall_torch": return c(Cat.REDSTONE, 0.5f);
            case "lever": return c(Cat.REDSTONE, 0.4f);
            case "tripwire_hook": return c(Cat.REDSTONE, 0.4f);
            case "activator_rail": return c(Cat.REDSTONE, 1.0f);
            case "detector_rail": return c(Cat.REDSTONE, 0.5f);
            case "powered_rail": return c(Cat.REDSTONE, 0.3f);
            case "rail": return c(Cat.REDSTONE, 0.1f);
            // ---- lighting
            case "torch": case "wall_torch": return c(Cat.LIGHT, 0.2f);
            case "soul_torch": case "soul_wall_torch": return c(Cat.LIGHT, 0.3f);
            case "lantern": case "soul_lantern": return c(Cat.LIGHT, 0.4f);
            case "campfire": case "soul_campfire": return c(Cat.LIGHT, 0.5f);
            case "glowstone": return c(Cat.LIGHT, 2.0f);
            case "sea_lantern": return c(Cat.LIGHT, 0.5f);
            case "jack_o_lantern": return c(Cat.LIGHT, 1.0f);
            case "end_rod": return c(Cat.LIGHT, 0.3f);
            case "candle": return c(Cat.LIGHT, 0.4f);
            // ---- farms
            case "farmland": return c(Cat.FARM, 0.3f);
            case "hay_block": return c(Cat.FARM, 0.3f);
            case "composter": return c(Cat.FARM, 0.5f);
            case "beehive": return c(Cat.FARM, 1.5f);
            case "dried_kelp_block": return c(Cat.FARM, 1.5f);
            case "wheat": case "carrots": case "potatoes": case "beetroots": return c(Cat.FARM, 0.15f);
            // ---- building
            case "glass": return c(Cat.BUILD, 0.5f);
            case "glass_pane": return c(Cat.BUILD, 0.3f);
            case "tinted_glass": return c(Cat.BUILD, 1.0f);
            case "iron_door": return c(Cat.BUILD, 2.0f);
            case "crafting_table": return c(Cat.BUILD, 0.8f);
            case "smithing_table": case "loom": case "stonecutter": case "cartography_table":
            case "fletching_table": case "grindstone": return c(Cat.BUILD, 0.6f);
            case "cauldron": return c(Cat.BUILD, 0.4f);
            case "bookshelf": return c(Cat.BUILD, 0.3f);
            case "scaffolding": return c(Cat.BUILD, 1.0f);
            case "ladder": return c(Cat.BUILD, 0.4f);
            case "iron_bars": return c(Cat.BUILD, 0.25f);
            case "chain": return c(Cat.BUILD, 0.2f);
            case "obsidian": return c(Cat.BUILD, 0.4f);
            case "bricks": return c(Cat.BUILD, 0.35f);
            case "copper_block": return c(Cat.BUILD, 0.8f);
            case "smooth_stone": case "smooth_sandstone": case "smooth_red_sandstone":
            case "cut_sandstone": case "cut_red_sandstone": return c(Cat.BUILD, 0.3f);
            case "stone_bricks": case "mossy_stone_bricks": case "cracked_stone_bricks":
            case "chiseled_stone_bricks": case "deepslate_bricks": case "deepslate_tiles":
                return c(Cat.BUILD, 0.15f);
            case "cobblestone": return c(Cat.BUILD, 0.06f);
            default: break;
        }
        if (p.endsWith("shulker_box")) return c(Cat.STORAGE, 5.0f);
        if (p.endsWith("_sign")) return c(Cat.ACTIVITY, 3.5f);
        if (p.endsWith("_banner")) return c(Cat.ACTIVITY, 1.5f);
        if (p.endsWith("_bed")) return c(Cat.ACTIVITY, 2.0f);
        if (p.endsWith("_candle")) return c(Cat.LIGHT, 0.4f);
        if (p.endsWith("_froglight")) return c(Cat.LIGHT, 3.0f);
        if (p.endsWith("_button") || p.endsWith("_pressure_plate")) return c(Cat.REDSTONE, 0.3f);
        if (p.endsWith("_concrete")) return c(Cat.BUILD, 0.6f);
        if (p.endsWith("_concrete_powder")) return c(Cat.BUILD, 0.15f);
        if (p.endsWith("_glazed_terracotta")) return c(Cat.BUILD, 0.5f);
        if (p.endsWith("_stained_glass")) return c(Cat.BUILD, 0.5f);
        if (p.endsWith("_stained_glass_pane")) return c(Cat.BUILD, 0.35f);
        if (p.startsWith("waxed_")) return c(Cat.BUILD, 0.8f);
        if (p.startsWith("stripped_")) return c(Cat.BUILD, 0.5f);
        if (p.endsWith("_wood")) return c(Cat.BUILD, 0.4f);
        if (p.contains("quartz") && !p.endsWith("_ore")) return c(Cat.BUILD, 0.4f);
        if (p.startsWith("brick_")) return c(Cat.BUILD, 0.3f);
        if (p.startsWith("polished_")) return c(Cat.BUILD, 0.25f);
        if (p.endsWith("_door")) return c(Cat.BUILD, 0.25f);
        if (p.endsWith("_fence_gate")) return c(Cat.BUILD, 0.35f);
        if (p.endsWith("_planks")) return c(Cat.BUILD, 0.1f);
        if (p.endsWith("_wool")) return c(Cat.BUILD, 0.15f);
        if (p.endsWith("_stairs") || p.endsWith("_slab") || p.endsWith("_wall") || p.endsWith("_fence"))
            return c(Cat.BUILD, 0.08f);
        return null;
    }
}
