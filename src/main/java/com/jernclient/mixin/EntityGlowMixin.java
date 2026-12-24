package com.jernclient.mixin;

import com.jernclient.module.EspModule;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Entity.class)
public class EntityGlowMixin {
    @Inject(method = "isGlowing", at = @At("HEAD"), cancellable = true)
    private void jernclient$isGlowing(CallbackInfoReturnable<Boolean> cir) {
        if (EspModule.glowColorFor((Entity) (Object) this) != -1) {
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "getTeamColorValue", at = @At("HEAD"), cancellable = true)
    private void jernclient$teamColor(CallbackInfoReturnable<Integer> cir) {
        int color = EspModule.glowColorFor((Entity) (Object) this);
        if (color != -1) {
            cir.setReturnValue(color);
        }
    }
}
