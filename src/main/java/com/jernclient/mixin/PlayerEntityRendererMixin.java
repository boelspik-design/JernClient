package com.jernclient.mixin;

import com.jernclient.module.character.CharacterLayer;
import com.jernclient.module.character.CharacterModule;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.entity.EntityRendererFactory;
import net.minecraft.client.render.entity.LivingEntityRenderer;
import net.minecraft.client.render.entity.PlayerEntityRenderer;
import net.minecraft.client.render.entity.model.PlayerEntityModel;
import net.minecraft.client.render.entity.state.PlayerEntityRenderState;
import net.minecraft.entity.PlayerLikeEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PlayerEntityRenderer.class)
public abstract class PlayerEntityRendererMixin extends LivingEntityRenderer<AbstractClientPlayerEntity, PlayerEntityRenderState, PlayerEntityModel> {
   protected PlayerEntityRendererMixin(EntityRendererFactory.Context ctx, PlayerEntityModel model, float shadowRadius) {
      super(ctx, model, shadowRadius);
   }

   @Inject(method = "<init>", at = @At("TAIL"))
   private void jernclient$addCharacterLayer(EntityRendererFactory.Context ctx, boolean slim, CallbackInfo ci) {
      this.addFeature(new CharacterLayer(this));
   }

   @Inject(method = "updateRenderState", at = @At("TAIL"))
   private void jernclient$extractCharacter(PlayerLikeEntity entity, PlayerEntityRenderState state, float tickDelta, CallbackInfo ci) {
      if (entity instanceof AbstractClientPlayerEntity player) {
         CharacterModule.extract(player, state);
      }
   }
}
