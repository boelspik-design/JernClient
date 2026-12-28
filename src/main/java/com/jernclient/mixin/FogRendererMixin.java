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
        float ar = ((rgb >>> 16) & 0xFF) / 255f;
        float ag = ((rgb >>> 8) & 0xFF) / 255f;
        float ab = (rgb & 0xFF) / 255f;

        // Exact horizon tint from AtmosphereRenderer SKY_FRAG: mix(accent, (0.92, 0.62, 1.0), 0.36)
        float tr = (ar + (0.92f - ar) * 0.36f) * 0.78f;
        float tg = (ag + (0.62f - ag) * 0.36f) * 0.70f;
        float tb = (ab + (1.00f - ab) * 0.36f) * 0.86f;

        float r = fog.x + (tr - fog.x) * factor;
        float g = fog.y + (tg - fog.y) * factor;
        float b = fog.z + (tb - fog.z) * factor;

        fog.set(r, g, b, fog.w);
        cir.setReturnValue(fog);
    }
}
