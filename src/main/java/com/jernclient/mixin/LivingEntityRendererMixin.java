package com.jernclient.mixin;

import com.jernclient.module.character.CharacterModule;
import net.minecraft.client.render.entity.LivingEntityRenderer;
import net.minecraft.client.render.entity.feature.FeatureRenderer;
import net.minecraft.client.render.entity.model.EntityModel;
import net.minecraft.client.render.entity.state.LivingEntityRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(LivingEntityRenderer.class)
public abstract class LivingEntityRendererMixin<S extends LivingEntityRenderState, M extends EntityModel<? super S>> {
   @Redirect(
      method = "render(Lnet/minecraft/client/render/entity/state/LivingEntityRenderState;Lnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/render/command/OrderedRenderCommandQueue;Lnet/minecraft/client/render/state/CameraRenderState;)V",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/render/entity/feature/FeatureRenderer;render(Lnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/render/command/OrderedRenderCommandQueue;ILnet/minecraft/client/render/entity/state/EntityRenderState;FF)V"
      )
   )
   private void jernclient$skipHiddenLayers(
      FeatureRenderer<S, M> layer,
      net.minecraft.client.util.math.MatrixStack matrices,
      net.minecraft.client.render.command.OrderedRenderCommandQueue queue,
      int light,
      net.minecraft.client.render.entity.state.EntityRenderState state,
      float limbAngle,
      float limbDistance
   ) {
      if (!CharacterModule.hidesLayer(layer, state)) {
         layer.render(matrices, queue, light, (S) state, limbAngle, limbDistance);
      }
   }
}
