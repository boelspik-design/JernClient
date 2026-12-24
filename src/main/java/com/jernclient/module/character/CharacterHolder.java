package com.jernclient.module.character;

import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;

@Environment(EnvType.CLIENT)
public interface CharacterHolder {
   WornCharacter jernclient$character();

   void jernclient$setCharacter(WornCharacter character);

   float jernclient$seat();

   void jernclient$setSeat(float seat);
}
