package com.jernclient.module.character;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.module.FreecamModule;
import com.jernclient.module.character.kit.CharacterDesign;
import com.jernclient.setting.BoolSetting;
import java.lang.ref.WeakReference;
import java.util.List;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;

@Environment(EnvType.CLIENT)
public final class CharacterModule extends Module {
   private static volatile CharacterModule active;

   private final BoolSetting friends = add(new BoolSetting("On Friends", false));
   private final BoolSetting heldItems = add(new BoolSetting("Held Items", false));
   private WeakReference<ClientWorld> level = new WeakReference<>(null);

   public CharacterModule() {
      super("3D Character", "Replaces your player model with a 3D character.", Category.MISC, false);
   }

   @Override
   protected void onEnable() {
      reset();
      CharacterCatalog.refresh();
      active = this;
   }

   @Override
   protected void onDisable() {
      if (active == this) {
         active = null;
      }
      reset();
   }

   private void reset() {
      CharacterMotion.clear();
      this.level = new WeakReference<>(MinecraftClient.getInstance().world);
   }

   public CharacterDesign selectedDesign() {
      List<CharacterDesign> all = CharacterCatalog.all();
      return all.isEmpty() ? null : all.get(0);
   }

   public boolean showsOnFriends() {
      return friends.get();
   }

   public boolean showsHeldItems() {
      return heldItems.get();
   }

   public static boolean isActive() {
      return active != null;
   }

   public static boolean isFreecamActive() {
      return FreecamModule.active != null;
   }
}
