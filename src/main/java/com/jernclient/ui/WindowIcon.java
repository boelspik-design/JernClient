package com.jernclient.ui;

import com.jernclient.JernClient;
import net.minecraft.client.MinecraftClient;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWImage;
import org.lwjgl.stb.STBImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;

/** Sets the game window / taskbar icon to the JernClient logo. */
public final class WindowIcon {
    private WindowIcon() {}

    public static void apply() {
        try {
            MinecraftClient mc = MinecraftClient.getInstance();
            if (mc == null || mc.getWindow() == null) return;
            byte[] data;
            try (InputStream in = JernClient.class.getResourceAsStream("/assets/jernclient/textures/gui/logo_256.png")) {
                if (in == null) return;
                data = in.readAllBytes();
            }
            ByteBuffer file = MemoryUtil.memAlloc(data.length);
            try {
                file.put(data).flip();
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    IntBuffer w = stack.mallocInt(1), h = stack.mallocInt(1), c = stack.mallocInt(1);
                    ByteBuffer pixels = STBImage.stbi_load_from_memory(file, w, h, c, 4);
                    if (pixels == null) return;
                    try {
                        GLFWImage.Buffer icons = GLFWImage.malloc(1, stack);
                        icons.width(w.get(0));
                        icons.height(h.get(0));
                        icons.pixels(pixels);
                        GLFW.glfwSetWindowIcon(mc.getWindow().getHandle(), icons);
                    } finally {
                        STBImage.stbi_image_free(pixels);
                    }
                }
            } finally {
                MemoryUtil.memFree(file);
            }
        } catch (Exception | LinkageError e) {
            JernClient.LOGGER.warn("Could not set the window icon", e);
        }
    }
}
