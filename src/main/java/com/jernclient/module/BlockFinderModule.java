package com.jernclient.module;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.gui.Theme;
import com.jernclient.render.Gate;
import com.jernclient.render.HudOverlay;
import com.jernclient.render.Overlay3D;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.block.Block;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Customizable Block ESP with multi-block selection, custom colors, persistent JSON storage, and cached scanning. */
public final class BlockFinderModule extends Module implements HudOverlay {
    private static final File CONFIG_FILE = new File("config", "jernclient_blockesp.json");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private final NumberSetting radius = add(new NumberSetting("Scan radius", 24, 8, 48, 4));
    private final NumberSetting maxTargets = add(new NumberSetting("Max targets", 80, 10, 200, 10));
    private final NumberSetting lineWidth = add(new NumberSetting("Thickness", 1, 1, 4, 1));
    private final BoolSetting boxFill = add(new BoolSetting("Box ESP fill", true));
    private final BoolSetting outline = add(new BoolSetting("Outline ESP", true));
    private final BoolSetting tracer = add(new BoolSetting("Tracer ESP", false));
    private final BoolSetting showLabels = add(new BoolSetting("Show labels", true));

    // Block ID (e.g. "minecraft:diamond_ore") -> RGB color
    private final Map<String, Integer> selected = new LinkedHashMap<>();

    private record FoundBlock(int x, int y, int z, String name, int rgb, double dist) {}
    private volatile List<FoundBlock> cache = List.of();
    private int tickCounter = 0;

    public BlockFinderModule() {
        super("Block ESP", "Highlight any selected blocks through walls with custom colors.", Category.BASE_FINDING, false);
        loadConfig();
        if (selected.isEmpty()) {
            selected.put("minecraft:diamond_ore", 0x38D9FF);
            selected.put("minecraft:deepslate_diamond_ore", 0x38D9FF);
            selected.put("minecraft:ancient_debris", 0xFF8A4C);
            saveConfig();
        }
    }

    public Map<String, Integer> selectedBlocks() { return selected; }

    public void addBlock(String blockId, int rgb) {
        selected.put(blockId, rgb & 0xFFFFFF);
        saveConfig();
        tickCounter = 0;
    }

    public void removeBlock(String blockId) {
        selected.remove(blockId);
        saveConfig();
        tickCounter = 0;
    }

    /** Helper for the searchable ClickGUI block picker. */
    public static List<Identifier> searchBlocks(String query) {
        String q = query == null ? "" : query.trim().toLowerCase();
        List<Identifier> out = new ArrayList<>();
        for (Identifier id : Registries.BLOCK.getIds()) {
            if (q.isEmpty() || id.toString().toLowerCase().contains(q)) {
                out.add(id);
                if (out.size() >= 60) break;
            }
        }
        return out;
    }

    private void loadConfig() {
        if (!CONFIG_FILE.exists()) return;
        try (FileReader reader = new FileReader(CONFIG_FILE, StandardCharsets.UTF_8)) {
            JsonObject obj = JsonParser.parseReader(reader).getAsJsonObject();
            selected.clear();
            for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
                selected.put(e.getKey(), e.getValue().getAsInt() & 0xFFFFFF);
            }
        } catch (Exception ignored) {}
    }

    private void saveConfig() {
        try {
            File parent = CONFIG_FILE.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            try (FileWriter writer = new FileWriter(CONFIG_FILE, StandardCharsets.UTF_8)) {
                GSON.toJson(selected, writer);
            }
        } catch (Exception ignored) {}
    }

    @Override
    public void onTick(MinecraftClient mc) {
        if (!Gate.ok(mc) || mc.player == null || mc.world == null || selected.isEmpty()) {
            cache = List.of();
            return;
        }
        // Scan only once per second (20 ticks) to keep CPU usage minimal
        if (tickCounter++ % 20 != 0) return;

        int r = radius.intValue();
        int px = mc.player.getBlockX();
        int py = mc.player.getBlockY();
        int pz = mc.player.getBlockZ();
        int minY = Math.max(mc.world.getBottomY(), py - r);
        int maxY = Math.min(mc.world.getTopYInclusive(), py + r);

        BlockPos.Mutable pos = new BlockPos.Mutable();
        List<FoundBlock> found = new ArrayList<>();

        for (int x = px - r; x <= px + r; x++) {
            for (int z = pz - r; z <= pz + r; z++) {
                for (int y = minY; y <= maxY; y++) {
                    pos.set(x, y, z);
                    Block block = mc.world.getBlockState(pos).getBlock();
                    String id = Registries.BLOCK.getId(block).toString();
                    Integer rgb = selected.get(id);
                    if (rgb != null) {
                        double dx = x + 0.5 - mc.player.getX();
                        double dy = y + 0.5 - mc.player.getY();
                        double dz = z + 0.5 - mc.player.getZ();
                        double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
                        String cleanName = block.getName().getString();
                        found.add(new FoundBlock(x, y, z, cleanName, rgb, dist));
                    }
                }
            }
        }

        found.sort(Comparator.comparingDouble(FoundBlock::dist));
        int cap = maxTargets.intValue();
        if (found.size() > cap) found = new ArrayList<>(found.subList(0, cap));
        cache = found;
    }

    @Override
    public void renderOverlay(DrawContext ctx, MinecraftClient mc, float tickDelta) {
        if (!Gate.ok(mc)) return;
        List<FoundBlock> list = cache;
        if (list.isEmpty()) return;

        boolean doFill = boxFill.get();
        boolean doOutline = outline.get();
        boolean doTracer = tracer.get();
        boolean doLabels = showLabels.get();
        if (!doFill && !doOutline && !doTracer && !doLabels) return;

        Overlay3D o = Overlay3D.begin(ctx, mc, tickDelta);
        if (o == null) return;

        int thick = lineWidth.intValue();
        double maxD = radius.get() * 1.25;

        for (FoundBlock b : list) {
            float alpha = Math.max(0.30f, 1.0f - (float) Math.min(1.0, b.dist / maxD) * 0.65f);
            int base = 0xFF000000 | b.rgb;
            if (doFill || doOutline) {
                o.blockEsp(b.x, b.y, b.z, doFill, doOutline, Theme.alpha(base, alpha * 0.18f), Theme.alpha(base, alpha), thick);
            }
            if (doTracer) {
                o.tracer("Crosshair", b.x + 0.5, b.y + 0.5, b.z + 0.5, Theme.alpha(base, alpha * 0.65f), thick);
            }
            if (doLabels && b.dist <= 28.0) {
                o.label(b.name, b.x + 0.5, b.y + 1.2, b.z + 0.5, base, alpha);
            }
        }
    }
}
