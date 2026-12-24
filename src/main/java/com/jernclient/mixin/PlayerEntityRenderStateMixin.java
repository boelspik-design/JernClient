package com.jernclient.mixin;

import com.jernclient.module.character.CharacterHolder;
import com.jernclient.module.character.WornCharacter;
import net.minecraft.client.render.entity.state.PlayerEntityRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(PlayerEntityRenderState.class)
public final class PlayerEntityRenderStateMixin implements CharacterHolder {
   @Unique
   private WornCharacter jernclient$character;
   @Unique
   private float jernclient$seat;

   @Override
   public WornCharacter jernclient$character() {
      return this.jernclient$character;
   }

   @Override
   public void jernclient$setCharacter(WornCharacter character) {
      this.jernclient$character = character;
   }

   @Override
   public float jernclient$seat() {
      return this.jernclient$seat;
   }

   @Override
   public void jernclient$setSeat(float seat) {
      this.jernclient$seat = seat;
   }
}
