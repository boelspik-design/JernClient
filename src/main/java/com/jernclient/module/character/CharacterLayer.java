package com.jernclient.module.character;

import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.model.ModelPart;
import net.minecraft.client.render.command.OrderedRenderCommandQueue;
import net.minecraft.client.render.entity.feature.FeatureRenderer;
import net.minecraft.client.render.entity.feature.FeatureRendererContext;
import net.minecraft.client.render.entity.model.PlayerEntityModel;
import net.minecraft.client.render.entity.state.PlayerEntityRenderState;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.Arm;

@Environment(EnvType.CLIENT)
public final class CharacterLayer extends FeatureRenderer<PlayerEntityRenderState, PlayerEntityModel> {
   public CharacterLayer(FeatureRendererContext<PlayerEntityRenderState, PlayerEntityModel> parent) {
      super(parent);
   }

   @Override
   public void render(MatrixStack matrices, OrderedRenderCommandQueue queue, int light, PlayerEntityRenderState state, float limbAngle, float limbDistance) {
      WornCharacter worn = CharacterModule.worn(state);
      if (worn != null && (!state.invisible || !state.invisibleToPlayer)) {
         CharacterRenderer.submit(worn, this.getContextModel(), matrices, queue, light, state);
      }
   }

   public static boolean firstPersonHand(PlayerEntityModel model, MatrixStack matrices, OrderedRenderCommandQueue queue, int light, ModelPart arm) {
      return CharacterRenderer.firstPersonHand(model, matrices, queue, light, arm);
   }

   public static boolean translateToHand(PlayerEntityModel model, PlayerEntityRenderState state, Arm arm, MatrixStack matrices) {
      return CharacterRenderer.translateToHand(model, state, arm, matrices);
   }
}
