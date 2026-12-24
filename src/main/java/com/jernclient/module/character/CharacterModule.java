package com.jernclient.module.character;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.module.FreecamModule;
import com.jernclient.module.character.kit.CharacterBuilder;
import com.jernclient.module.character.kit.CharacterDesign;
import com.jernclient.module.character.kit.CharacterModel;
import com.jernclient.module.character.kit.Detail;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.ModeSetting;
import java.lang.ref.WeakReference;
import java.util.List;
import java.util.WeakHashMap;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.entity.feature.FeatureRenderer;
import net.minecraft.client.render.entity.state.EntityRenderState;
import net.minecraft.client.render.entity.state.LivingEntityRenderState;
import net.minecraft.client.render.entity.state.PlayerEntityRenderState;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.Identifier;

@Environment(EnvType.CLIENT)
public final class CharacterModule extends Module {
   private static volatile CharacterModule active;
   private static final WeakHashMap<CharacterDesign, WornCharacter> WORN_CACHE = new WeakHashMap<>();

   private final ModeSetting character = add(new ModeSetting("Character", "TungTungSahur", "TungTungSahur", "Tralalero"));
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
      if (all.isEmpty()) {
         return null;
      }
      String picked = character.get();
      for (CharacterDesign d : all) {
         if (d.name().equalsIgnoreCase(picked) || d.id().equalsIgnoreCase(picked)) {
            return d;
         }
      }
      return all.get(0);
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

   public static void extract(AbstractClientPlayerEntity entity, PlayerEntityRenderState state) {
      if (!(state instanceof CharacterHolder holder)) {
         return;
      }
      if (!isActive() || isFreecamActive()) {
         holder.jernclient$setCharacter(null);
         holder.jernclient$setSeat(0.0F);
         return;
      }
      MinecraftClient mc = MinecraftClient.getInstance();
      boolean isSelf = mc.player != null && entity == mc.player;
      if (!isSelf && !active.showsOnFriends()) {
         holder.jernclient$setCharacter(null);
         holder.jernclient$setSeat(0.0F);
         return;
      }
      WornCharacter worn = wornFor(active.selectedDesign());
      holder.jernclient$setCharacter(worn);
      holder.jernclient$setSeat(entity.hasVehicle() ? CharacterJoints.SADDLE_KNEE : CharacterJoints.SEAT_KNEE);
   }

   static WornCharacter worn(PlayerEntityRenderState state) {
      if (!isActive() || isFreecamActive()) {
         return null;
      }
      if (state instanceof CharacterHolder holder) {
         return holder.jernclient$character();
      }
      return wornFor(active.selectedDesign());
   }

   static WornCharacter firstPerson() {
      if (!isActive() || isFreecamActive() || !active.showsHeldItems()) {
         return null;
      }
      return wornFor(active.selectedDesign());
   }

   static float seat(PlayerEntityRenderState state) {
      if (state instanceof CharacterHolder holder && holder.jernclient$seat() != 0.0F) {
         return holder.jernclient$seat();
      }
      return CharacterJoints.SEAT_KNEE;
   }

   public static boolean hidesModel(LivingEntityRenderState state) {
      return state instanceof PlayerEntityRenderState playerState && worn(playerState) != null;
   }

   public static boolean hidesLayer(FeatureRenderer<?, ?> layer, EntityRenderState state) {
      if (layer instanceof CharacterLayer) {
         return false;
      }
      return state instanceof PlayerEntityRenderState playerState && worn(playerState) != null;
   }

   private static WornCharacter wornFor(CharacterDesign design) {
      if (design == null) {
         return null;
      }
      return WORN_CACHE.computeIfAbsent(design, d -> {
         CharacterModel model = CharacterBuilder.build(d, Detail.values()[0]);
         Identifier texture = Identifier.of("jernclient", "character/" + d.id());
         registerAtlas(texture, model);
         return new WornCharacter(model, texture);
      });
   }

   private static void registerAtlas(Identifier id, CharacterModel model) {
      int w = model.atlasWidth;
      int h = model.atlasHeight;
      int[] px = model.atlasMips[0];
      NativeImage image = new NativeImage(NativeImage.Format.RGBA, w, h, false);

      for (int y = 0; y < h; y++) {
         int row = y * w;
         for (int x = 0; x < w; x++) {
            image.setColorArgb(x, y, px[row + x]);
         }
      }

      NativeImageBackedTexture tex = new NativeImageBackedTexture(() -> id.toString(), image);
      MinecraftClient.getInstance().getTextureManager().registerTexture(id, tex);
      tex.upload();
   }
}
