package com.wgaccel.gpu;

import com.wgaccel.platform.Names;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;

/**
 * FreeTerraForged 1.0.0052's Modifier.getCoastFade: a terrain's own erosion modifier (badlands, mountains) fades in from the
 * coast's control point to the inland one. It depends on the cell alone, so the strength is worked out here (Modifier.modify's
 * float operations) and given to the kernels ready made: as the modifier, with edge {@link #READY} (ero_modify).
 */
record CoastFade(float coast, float span) {
   /** The region edge (never negative otherwise) that tells ero_modify the modifier is the strength already. */
   static final float READY = -1.0F;

   /** Cell.controlPoint, which the FreeTerraForged compiled against does not have; null when missing. */
   private static final MethodHandle CONTROL_POINT = controlPoint();

   /** The Modifier's fade, or null when it has none (older versions, or no usable control points). */
   static CoastFade of(Object modifier) throws ReflectiveOperationException {
      Field has;
      try {
         has = Names.declaredField(modifier.getClass(), "hasCoastFade");
      } catch (NoSuchFieldException none) {
         for (java.lang.reflect.Method each : modifier.getClass().getMethods()) {
            if (each.getName().equals("getCoastFade")) {
               // A later FreeTerraForged working it out another way: the callers leave the filter to FreeTerraForged.
               throw new NoSuchFieldException("Modifier.hasCoastFade");
            }
         }

         return null;
      }

      has.setAccessible(true);
      if (!has.getBoolean(modifier)) {
         return null;
      }

      if (CONTROL_POINT == null) {
         throw new NoSuchFieldException("Cell.controlPoint");
      }

      Field coast = Names.declaredField(modifier.getClass(), "coast");
      Field span = Names.declaredField(modifier.getClass(), "coastSpan");
      coast.setAccessible(true);
      span.setAccessible(true);
      return new CoastFade(coast.getFloat(modifier), span.getFloat(modifier));
   }

   /** Modifier.modify's strength from the terrain's modifier (not 1), before the river's part. */
   float strength(Cell cell, float erosionModifier) {
      float t = NoiseUtil.clamp((controlPoint(cell) - this.coast) / this.span, 0.0F, 1.0F);
      float alpha = NoiseUtil.map(cell.terrainRegionEdge, 0.0F, 0.15F, 0.15F);
      alpha *= t * t * (3.0F - 2.0F * t);
      return NoiseUtil.lerp(1.0F, erosionModifier, alpha);
   }

   private static float controlPoint(Cell cell) {
      try {
         return (float) CONTROL_POINT.invokeExact(cell);
      } catch (Throwable failure) {
         throw new IllegalStateException("Cell.controlPoint", failure);
      }
   }

   private static MethodHandle controlPoint() {
      try {
         return MethodHandles.lookup().findGetter(Cell.class, "controlPoint", float.class);
      } catch (ReflectiveOperationException missing) {
         return null;
      }
   }
}
