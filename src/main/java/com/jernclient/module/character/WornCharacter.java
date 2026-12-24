package com.jernclient.module.character;

import com.jernclient.module.character.kit.CharacterModel;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.util.Identifier;

@Environment(EnvType.CLIENT)
public final class WornCharacter {
   final CharacterModel model;
   final RenderLayer solid;
   final RenderLayer decal;
   final RenderLayer ghost;

   WornCharacter(CharacterModel model, Identifier texture) {
      this.model = model;
      this.solid = RenderLayer.getEntityCutoutNoCull(texture);
      this.decal = RenderLayer.getEntityDecal(texture);
      this.ghost = RenderLayer.getEntityTranslucent(texture);
   }
}
