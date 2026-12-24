package com.jernclient.module.character.kit;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import com.jernclient.module.character.kit.Surface.Builder;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;

@Environment(EnvType.CLIENT)
public final class CharacterBuilder {
   private static final float DECAL_RESERVE = 0.1F;
   private static final float AO_STEP = 0.38F;
   private static final int MIN_TRIANGLES = 24;
   private static final float MAX_EXTENT = 160.0F;
   private static final float OUTLINE_SHARE = 0.5F;
   private static final float BURIED = 0.02F;
   private static final float SINK = 0.12F;
   private static final int CORNER = 10;

   private CharacterBuilder() {
   }

   public static CharacterModel build(CharacterDesign design, Detail detail) {
      if (design instanceof BakedDesign baked) {
         return BakedModel.load(baked, detail);
      } else {
         long start = System.nanoTime();
         Rig rig = design.rig();
         List<Part> order = order(rig);
         int n = order.size();
         if (n == 0) {
            throw new IllegalStateException(design.id() + ": the design defines no parts");
         }

         Map<Part, Integer> index = new IdentityHashMap();

         for (int i = 0; i < n; i++) {
            index.put((Part)order.get(i), i);
         }

         List<Shape> solids = new ArrayList();
         List<Canvas> canvases = new ArrayList();
         Shape[] shapes = new Shape[n];
         float[] steps = new float[n];

         for (int i = 0; i < n; i++) {
            Part p = (Part)order.get(i);
            if (p.shape != null) {
               Shape s = p.shape;
               if (!s.bounded()) {
                  throw new IllegalStateException(p.name + ": shape is unbounded; intersect planes with a box");
               }

               if (s.maxX - s.minX > 160.0F || s.maxY - s.minY > 160.0F || s.maxZ - s.minZ > 160.0F) {
                  throw new IllegalStateException(p.name + ": shape is larger than 160.0 units");
               }

               steps[i] = SurfaceNets.fitStep(s.maxX - s.minX, s.maxY - s.minY, s.maxZ - s.minZ, detail.step * p.resolution);
               float half = steps[i] * 0.75F;
               s = s.map(x -> (Shape)(x instanceof Strand strand ? strand.thickened(half) : x));
               shapes[i] = s;
               solids.add(s);
            }

            for (Decal d : p.decals) {
               canvases.add(d.canvas);
            }
         }

         Shape world = solids.isEmpty() ? null : Shapes.union((Shape[])solids.toArray(new Shape[0]));
         Shape[] covers = covers(order, shapes);
         Atlas atlas = Atlas.pack(canvases);
         float[] thickness = new float[n];

         for (int i = 0; i < n; i++) {
            Part p = (Part)order.get(i);
            thickness[i] = p.outline >= 0.0F ? p.outline : rig.outline;
         }

         Mesh[] fine = new Mesh[n];
         float[] shown = new float[n];
         IntStream.range(0, n).parallel().forEach(i -> {
            Shape s = shapes[i];
            if (s != null) {
               fine[i] = SurfaceNets.mesh(s, s.minX, s.minY, s.minZ, s.maxX, s.maxY, s.maxZ, steps[i]);
               shown[i] = visible(fine[i], covers[i]);
            }
         });
         int[] baseTarget = new int[n];
         budget(order, fine, shown, detail, baseTarget, thickness);
         Mesh[] base = new Mesh[n];
         IntStream.range(0, n).parallel().forEach(i -> {
            if (fine[i] != null && fine[i].triCount != 0) {
               Simplifier s = new Simplifier(fine[i]);
               s.reduce(baseTarget[i]);
               base[i] = s.snapshot();
            }
         });
         PartMesh[] parts = new PartMesh[n];
         float[] extent = new float[]{Float.MAX_VALUE, -Float.MAX_VALUE};
         int[] slots = new int[n];
         int slotCount = 0;

         for (int i = 0; i < n; i++) {
            Part p = (Part)order.get(i);
            slots[i] = p.extra && p.motion != null ? slotCount++ : -1;
         }

         IntStream.range(0, n)
            .parallel()
            .forEach(
               i -> {
                  Part px = (Part)order.get(i);
                  Surface baseSurface = null;
                  Surface hullSurface = null;
                  Surface decalSurface = null;
                  if (base[i] != null && base[i].triCount > 0) {
                     float strength = px.occlusion >= 0.0F ? px.occlusion : rig.occlusion;
                     float flat = px.flat >= 0.0F ? px.flat : rig.flat;
                     CharacterBuilder.Shaded shaded = shade(shapes[i], world, base[i], steps[i], strength, flat);
                     Mesh kept = bury(shaded, base[i], covers[i], steps[i]);
                     baseSurface = baseSurface(shaded, kept, px, atlas);
                     if (baseSurface != null && thickness[i] > 0.0F) {
                        int color = px.outlineColorSet ? px.outlineColor : rig.outlineColor;
                        hullSurface = hullSurface(shapes[i], shaded, baseSurface, px, thickness[i], steps[i], color, atlas);
                     }

                     if (!px.decals.isEmpty()) {
                        decalSurface = decalSurface(px, shaded, kept, atlas);
                     }

                     synchronized (extent) {
                        for (int v = 0; v < shaded.count; v++) {
                           extent[0] = Math.min(extent[0], shaded.pos[v * 3 + 1]);
                           extent[1] = Math.max(extent[1], shaded.pos[v * 3 + 1]);
                        }
                     }
                  }

                  int parent = px.parent == null ? -1 : (Integer)index.get(px.parent);
                  Motion motion = px.extra ? px.motion : null;
                  if (motion != null && motion.bendPower() > 0.0F) {
                     float reach = reach(baseSurface);
                     weigh(baseSurface, reach, motion.bendPower());
                     if (hullSurface != null && baseSurface != null) {
                        hullSurface.weight = baseSurface.weight;
                     }

                     weigh(decalSurface, reach, motion.bendPower());
                  }

                  boolean limb = !px.extra && (px.bone.arm() || px.bone.leg());
                  Part owner = px;

                  while (owner != null && !owner.jointSet) {
                     owner = owner.parent;
                  }

                  boolean jointed = owner != null;
                  if (jointed) {
                     jointWeights(baseSurface, px, owner);
                     jointWeights(decalSurface, px, owner);
