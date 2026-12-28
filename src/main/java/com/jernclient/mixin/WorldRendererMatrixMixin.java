package com.jernclient.mixin;

import com.jernclient.render.AtmosphereRenderer;
import com.jernclient.render.AuraRenderer;
import com.jernclient.render.WorldProjection;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.client.util.ObjectAllocator;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(WorldRenderer.class)
public abstract class WorldRendererMatrixMixin {
    @Inject(method = "render", at = @At("HEAD"))
    private void jernclient$captureMatrices(
            ObjectAllocator allocator,
            RenderTickCounter tickCounter,
            boolean renderBlockOutline,
            Camera camera,
            Matrix4f positionMatrix,
            Matrix4f basicProjectionMatrix,
            Matrix4f projectionMatrix,
            GpuBufferSlice fogBuffer,
            Vector4f fogColor,
            boolean renderSky,
            CallbackInfo ci
    ) {
        WorldProjection.capture(camera, positionMatrix, projectionMatrix, basicProjectionMatrix);
    }

    @Inject(method = "render", at = @At("TAIL"))
    private void jernclient$renderAtmosphere(
            ObjectAllocator allocator,
            RenderTickCounter tickCounter,
            boolean renderBlockOutline,
            Camera camera,
            Matrix4f positionMatrix,
            Matrix4f basicProjectionMatrix,
            Matrix4f projectionMatrix,
            GpuBufferSlice fogBuffer,
            Vector4f fogColor,
            boolean renderSky,
            CallbackInfo ci
    ) {
        AtmosphereRenderer.renderWorld3D(camera, positionMatrix, projectionMatrix);
        AuraRenderer.renderWorld3D(camera, positionMatrix, projectionMatrix);
    }
}
