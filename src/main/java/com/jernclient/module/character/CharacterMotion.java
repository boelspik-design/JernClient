package com.jernclient.module.character;

import com.jernclient.module.character.kit.CharacterModel;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.render.entity.model.PlayerEntityModel;
import net.minecraft.client.render.entity.state.PlayerEntityRenderState;

@Environment(EnvType.CLIENT)
final class CharacterMotion {
   private CharacterMotion() {
   }

   static void clear() {
      // Motion state will be wired up once the player render mixin is added.
   }

   static float[] update(PlayerEntityRenderState state, CharacterModel model, PlayerEntityModel pm, float[] pitch) {
      return null;
   }
}
