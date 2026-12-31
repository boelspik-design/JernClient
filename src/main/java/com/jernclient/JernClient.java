package com.jernclient;

import com.jernclient.basefinder.BaseFinder;
import com.jernclient.config.ConfigManager;
import com.jernclient.core.Module;
import com.jernclient.core.ModuleManager;
import com.jernclient.hud.HudModule;
import com.jernclient.input.KeybindManager;
import com.jernclient.module.CrosshairModule;
import com.jernclient.module.DeepScanModule;
import com.jernclient.module.FreecamModule;
import com.jernclient.notify.NotificationManager;
import com.jernclient.perf.PerfMonitor;
import com.jernclient.render.HudOverlay;
import com.jernclient.ui.ConnectOverlay;
import com.jernclient.ui.WindowIcon;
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

    private long ticks;

    public static String version() {
        return FabricLoader.getInstance().getModContainer(MOD_ID)
                .map(c -> c.getMetadata().getVersion().getFriendlyString())
                .orElse("dev");
    }

    @Override
    public void onInitializeClient() {
        ModuleManager.init();
        ConfigManager.load();

        ClientTickEvents.START_CLIENT_TICK.register(this::onPreTick);
        ClientTickEvents.END_CLIENT_TICK.register(this::onTick);
        ClientChunkEvents.CHUNK_LOAD.register((world, chunk) -> {
            try {
                BaseFinder.onChunkLoad(world, chunk);
            } catch (RuntimeException e) {
                LOGGER.error("Base finder chunk intake failed", e);
            }
        });
        ClientLifecycleEvents.CLIENT_STARTED.register(client -> WindowIcon.apply());
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            ConfigManager.saveAll();
            BaseFinder.shutdown();
            DeepScanModule.shutdownAndSave();
        });

        HudElementRegistry.attachElementAfter(
                VanillaHudElements.MISC_OVERLAYS,
                Identifier.of(MOD_ID, "hud"),
                this::onHud);
        HudElementRegistry.replaceElement(VanillaHudElements.CROSSHAIR, original -> (ctx, tickCounter) -> {
            MinecraftClient mc = MinecraftClient.getInstance();
            CrosshairModule cm = ModuleManager.get(CrosshairModule.class);
            if (cm != null && cm.enabled() && !mc.options.hudHidden && mc.options.getPerspective().isFirstPerson()) {
                cm.draw(ctx, mc);
            } else {
                original.render(ctx, tickCounter);
            }
        });

        ConnectOverlay.init();
        LOGGER.info("JernClient Premium {} loaded ({} modules)", version(), ModuleManager.all().size());
    }

    private void onPreTick(MinecraftClient mc) {
        try {
            FreecamModule fc = ModuleManager.get(FreecamModule.class);
            if (fc != null && fc.enabled()) fc.preTick(mc);
        } catch (RuntimeException e) {
            LOGGER.error("Error during pre-tick", e);
        }
    }

    private void onTick(MinecraftClient mc) {
        try {
            ticks++;
            if (ticks == 60 || ticks == 600) WindowIcon.apply(); // launchers may reset the icon after startup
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
        float delta = tickCounter.getTickProgress(false);
        try {
            for (Module m : ModuleManager.all()) {
                if (!m.enabled() || !(m instanceof HudOverlay ov)) continue;
                // the freecam camera must keep turning even with the HUD hidden
                if (mc.options.hudHidden && !(m instanceof FreecamModule)) continue;
                ov.renderOverlay(ctx, mc, delta);
            }
            if (mc.options.hudHidden) return;
            PerfMonitor.frame();
            for (Module m : ModuleManager.all()) {
                if (m.enabled() && m instanceof HudModule hud) hud.renderHud(ctx, mc);
            }
            NotificationManager.render(ctx, mc);
        } catch (RuntimeException e) {
            LOGGER.error("Error while rendering HUD", e);
        }
    }
}
