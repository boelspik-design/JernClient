package com.jernclient;

import com.jernclient.basefinder.BaseFinder;
import com.jernclient.config.ConfigManager;
import com.jernclient.core.Module;
import com.jernclient.core.ModuleManager;
import com.jernclient.hud.HudModule;
import com.jernclient.input.KeybindManager;
import com.jernclient.notify.NotificationManager;
import com.jernclient.perf.PerfMonitor;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.util.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class JernClient implements ClientModInitializer {
    public static final String MOD_ID = "jernclient";
    public static final Logger LOGGER = LoggerFactory.getLogger("JernClient");

    public static String version() {
        return FabricLoader.getInstance().getModContainer(MOD_ID)
                .map(c -> c.getMetadata().getVersion().getFriendlyString())
                .orElse("dev");
    }

    @Override
    public void onInitializeClient() {
        ModuleManager.init();
        ConfigManager.load();

        ClientTickEvents.END_CLIENT_TICK.register(this::onTick);
        ClientChunkEvents.CHUNK_LOAD.register((world, chunk) -> {
            try {
                BaseFinder.onChunkLoad(world, chunk);
            } catch (RuntimeException e) {
                LOGGER.error("Base finder chunk intake failed", e);
            }
        });
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            ConfigManager.saveAll();
            BaseFinder.shutdown();
        });
        HudElementRegistry.attachElementAfter(
                VanillaHudElements.MISC_OVERLAYS,
                Identifier.of(MOD_ID, "hud"),
                this::onHud);

        LOGGER.info("JernClient Premium {} loaded ({} modules)", version(), ModuleManager.all().size());
    }

    private void onTick(MinecraftClient mc) {
        try {
            KeybindManager.tick(mc);
            BaseFinder.tick(mc);
            for (Module m : ModuleManager.all()) {
                if (m.enabled()) m.onTick(mc);
            }
        } catch (RuntimeException e) {
            // A misbehaving module must never crash the game.
            LOGGER.error("Error during client tick", e);
        }
    }

    private void onHud(DrawContext ctx, RenderTickCounter tickCounter) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.options.hudHidden) return;
        PerfMonitor.frame();
        try {
            for (Module m : ModuleManager.all()) {
                if (m.enabled() && m instanceof HudModule hud) hud.renderHud(ctx, mc);
            }
            NotificationManager.render(ctx, mc);
        } catch (RuntimeException e) {
            LOGGER.error("Error while rendering HUD", e);
        }
    }
}
