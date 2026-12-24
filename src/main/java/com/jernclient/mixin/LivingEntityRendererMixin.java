package com.jernclient.mixin;

import com.jernclient.module.character.CharacterModule;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.command.OrderedRenderCommandQueue;
import net.minecraft.client.render.entity.LivingEntityRenderer;
import net.minecraft.client.render.entity.feature.FeatureRenderer;
import net.minecraft.client.render.entity.model.EntityModel;
import net.minecraft.client.render.entity.state.EntityRenderState;
import net.minecraft.client.render.entity.state.LivingEntityRenderState;
import net.minecraft.client.util.math.MatrixStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(LivingEntityRenderer.class)
public abstract class LivingEntityRendererMixin<S extends LivingEntityRenderState, M extends EntityModel<? super S>> {
   @Shadow
   protected abstract boolean shouldRenderFeatures(S state);

   @Redirect(
      method = "render",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/render/command/OrderedRenderCommandQueue;submitModel(Lnet/minecraft/client/model/Model;Ljava/lang/Object;Lnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/render/RenderLayer;IIILnet/minecraft/client/texture/Sprite;ILnet/minecraft/client/render/command/ModelCommandRenderer$CrumblingOverlayCommand;)V"
      )
   )
   private void jernclient$hideVanillaModel(
      OrderedRenderCommandQueue queue,
      net.minecraft.client.model.Model<?> model,
      Object state,
      MatrixStack matrices,
      RenderLayer renderLayer,
      int light,
      int overlay,
      int color,
      net.minecraft.client.texture.Sprite sprite,
      int outlineColor,
      net.minecraft.client.render.command.ModelCommandRenderer.CrumblingOverlayCommand crumbling
   ) {
      if (state instanceof LivingEntityRenderState livingState && CharacterModule.hidesModel(livingState)) {
         return;
      }
      queue.submitModel((net.minecraft.client.model.Model) model, state, matrices, renderLayer, light, overlay, color, sprite, outlineColor, crumbling);
   }

   @Redirect(
      method = "render",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/render/entity/feature/FeatureRenderer;render(Lnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/render/command/OrderedRenderCommandQueue;ILnet/minecraft/client/render/entity/state/EntityRenderState;FF)V"
      )
   )
   private void jernclient$skipHiddenLayers(
      FeatureRenderer<S, M> layer,
      MatrixStack matrices,
      OrderedRenderCommandQueue queue,
      int light,
      EntityRenderState state,
      float limbAngle,
      float limbDistance
   ) {
      if (!CharacterModule.hidesLayer(layer, state)) {
         layer.render(matrices, queue, light, (S) state, limbAngle, limbDistance);
      }
   }

   @Redirect(
      method = "render",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/render/entity/LivingEntityRenderer;shouldRenderFeatures(Lnet/minecraft/client/render/entity/state/LivingEntityRenderState;)Z"
      )
   )
   private boolean jernclient$alwaysRenderFeaturesForCharacter(LivingEntityRenderer<?, S, M> renderer, S state) {
      return CharacterModule.hidesModel(state) || this.shouldRenderFeatures(state);
   }
}
