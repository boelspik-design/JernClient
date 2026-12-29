package com.jernclient.mixin;

import com.jernclient.module.EspModule;
import com.jernclient.module.ItemEspModule;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Entity.class)
public class EntityGlowMixin {
    @Inject(method = "isGlowing", at = @At("HEAD"), cancellable = true)
    private void jernclient$isGlowing(CallbackInfoReturnable<Boolean> cir) {
        Entity self = (Entity) (Object) this;
        if (EspModule.glowColorFor(self) != -1) {
            cir.setReturnValue(true);
            return;
        }
        ItemEspModule itemEsp = ItemEspModule.instance;
        if (itemEsp != null && itemEsp.shouldSilhouette(self)) {
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "getTeamColorValue", at = @At("HEAD"), cancellable = true)
    private void jernclient$teamColor(CallbackInfoReturnable<Integer> cir) {
        Entity self = (Entity) (Object) this;
        int color = EspModule.glowColorFor(self);
        if (color != -1) {
            cir.setReturnValue(color);
            return;
        }
        ItemEspModule itemEsp = ItemEspModule.instance;
        if (itemEsp != null && itemEsp.shouldSilhouette(self)) {
            cir.setReturnValue(itemEsp.innerColorRgb());
        }
    }
}
