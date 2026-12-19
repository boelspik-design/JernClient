package com.jernclient.input;

import com.jernclient.config.ConfigManager;
import com.jernclient.core.Module;
import com.jernclient.core.ModuleManager;
import com.jernclient.gui.ClickGuiScreen;
import net.minecraft.client.MinecraftClient;
import org.lwjgl.glfw.GLFW;

import java.util.HashSet;
import java.util.Set;

/**
 * Polls GLFW directly (no Minecraft input classes), so it behaves the same on
 * vanilla Fabric and on Lunar Client. Edge-detected: one trigger per key press.
 */
public final class KeybindManager {
    private static Set<Integer> previouslyDown = new HashSet<>();

    private KeybindManager() {}

    public static void tick(MinecraftClient mc) {
        if (mc.getWindow() == null) return;
        long handle = mc.getWindow().getHandle();

        Set<Integer> interest = new HashSet<>();
        interest.add(ConfigManager.guiKey());
        for (Module m : ModuleManager.all()) if (m.key() >= 0) interest.add(m.key());

        Set<Integer> down = new HashSet<>();
        for (int key : interest) {
            if (key >= 0 && GLFW.glfwGetKey(handle, key) == GLFW.GLFW_PRESS) down.add(key);
        }

        // Only fire when no screen is open; state is always tracked so closing
        // the GUI with its own key does not instantly re-open it.
        if (mc.currentScreen == null) {
            for (int key : down) {
                if (previouslyDown.contains(key)) continue;
                if (key == ConfigManager.guiKey()) {
                    mc.setScreen(new ClickGuiScreen());
                    continue;
                }
                for (Module m : ModuleManager.all()) if (m.key() == key) m.toggle();
            }
        }
        previouslyDown = down;
    }
}
