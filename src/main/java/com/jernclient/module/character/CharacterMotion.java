package com.jernclient.module.character;

import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;

@Environment(EnvType.CLIENT)
final class CharacterMotion {
   private CharacterMotion() {
   }

   static void clear() {
      // Motion state will be wired up once the player render mixin is added.
   }
}
