package com.jernclient.mixin;

import com.jernclient.module.AtmosphereModule;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.fog.FogRenderer;
import net.minecraft.client.world.ClientWorld;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(FogRenderer.class)
public class FogRendererMixin {

    @Inject(method = "getFogColor", at = @At("RETURN"), cancellable = true)
    private void jernclient$tintFog(Camera camera, float tickProgress, ClientWorld world,
                                    int viewDistance, float skyDarkness,
                                    CallbackInfoReturnable<Vector4f> cir) {
        if (!AtmosphereModule.fogActive) return;
        Vector4f fog = cir.getReturnValue();
        if (fog == null || world == null) return;

        float factor = AtmosphereModule.fogStrength;
        if (AtmosphereModule.nightOnlyFog) {
            factor *= AtmosphereModule.nightBlend(world.getTimeOfDay());
        }
        if (factor <= 0.005f) return;
        if (factor > 1.0f) factor = 1.0f;

        int rgb = AtmosphereModule.accentRgb;
        float tr = ((rgb >>> 16) & 0xFF) / 255f;
        float tg = ((rgb >>> 8) & 0xFF) / 255f;
        float tb = (rgb & 0xFF) / 255f;

        // Slightly deepen target fog so it glows against a dark night horizon without washing white
        float r = fog.x + (tr * 0.80f - fog.x) * factor;
        float g = fog.y + (tg * 0.60f - fog.y) * factor;
        float b = fog.z + (tb * 0.90f - fog.z) * factor;

        fog.set(r, g, b, fog.w);
        cir.setReturnValue(fog);
    }
}
