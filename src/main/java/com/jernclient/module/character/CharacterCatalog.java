package com.jernclient.module.character;

import java.util.ArrayList;
import java.util.List;
import com.jernclient.module.character.designs.Tralalero;
import com.jernclient.module.character.designs.TungTungSahur;
import com.jernclient.module.character.kit.CharacterDesign;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;

@Environment(EnvType.CLIENT)
public final class CharacterCatalog {
   private static final List<CharacterDesign> BUILT_IN = List.of(
      new TungTungSahur(),
      new Tralalero()
   );
   private static volatile List<CharacterDesign> designs = BUILT_IN;

   private CharacterCatalog() {
   }

   public static List<CharacterDesign> all() {
      return designs;
   }

   static boolean refresh() {
      List<CharacterDesign> next = new ArrayList<>(BUILT_IN);
      List<CharacterDesign> old = designs;
      designs = List.copyOf(next);
      if (old.size() != next.size()) {
         return true;
      }

      for (int i = 0; i < next.size(); i++) {
         if (!old.get(i).id().equals(next.get(i).id())) {
            return true;
         }
      }

      return false;
   }

   static List<String> names() {
      return names(designs);
   }

   private static List<String> names(List<CharacterDesign> list) {
      List<String> out = new ArrayList<>(list.size());

      for (CharacterDesign design : list) {
         out.add(design.name());
      }

      return out;
   }

   static CharacterDesign byName(String name) {
      List<CharacterDesign> list = designs;

      for (CharacterDesign design : list) {
         if (design.name().equals(name)) {
            return design;
         }
      }

      return list.get(0);
   }
}
