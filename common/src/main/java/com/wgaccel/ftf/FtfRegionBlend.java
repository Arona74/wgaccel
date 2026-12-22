package com.wgaccel.ftf;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/**
 * FreeTerraForged 1.0.0052's terrain region blend: RegionModule leaves the column's neighbouring regions and their weights
 * in a per-thread scratch (RegionModule.currentBlend: count, primaryId, ids, weights) that RegionLerper reads right after.
 * A column whose region step is not run again (ftfTerrainReuse) needs it put back, or the lerper would take another
 * column's. By method handles: older versions have no such class (then there is nothing to keep).
 */
final class FtfRegionBlend {
   private static final MethodHandle CURRENT;
   private static final MethodHandle GET_COUNT;
   private static final MethodHandle SET_COUNT;
   private static final MethodHandle GET_PRIMARY;
   private static final MethodHandle SET_PRIMARY;
   private static final MethodHandle IDS;
   private static final MethodHandle WEIGHTS;
   /** Whether this FreeTerraForged has the scratch. */
   static final boolean PRESENT;
   /** Why it cannot be kept although it is there (terrain reuse must stay off then), or null. */
   static final String BROKEN;

   static {
      MethodHandle[] h = new MethodHandle[7];
      boolean present = false;
      String broken = null;
      ClassLoader loader = FtfRegionBlend.class.getClassLoader();
      String module = "etcodehome.freeterraforged.world.worldgen.cell.terrain.region.RegionModule";
      Class<?> scratch = null;
      try {
         scratch = Class.forName(module + "$BlendScratch", false, loader);
         present = true;
      } catch (ClassNotFoundException | LinkageError older) {
         // Before 1.0.0052: the blend is only the cell's own region edge.
      }

      if (present) {
         try {
            MethodHandles.Lookup lookup = MethodHandles.lookup();
            h[0] = lookup.findStatic(Class.forName(module, true, loader), "currentBlend", MethodType.methodType(scratch))
               .asType(MethodType.methodType(Object.class));
            h[1] = lookup.findGetter(scratch, "count", int.class).asType(MethodType.methodType(int.class, Object.class));
            h[2] = lookup.findSetter(scratch, "count", int.class).asType(MethodType.methodType(void.class, Object.class, int.class));
            h[3] = lookup.findGetter(scratch, "primaryId", float.class).asType(MethodType.methodType(float.class, Object.class));
            h[4] = lookup.findSetter(scratch, "primaryId", float.class).asType(MethodType.methodType(void.class, Object.class, float.class));
            h[5] = lookup.findGetter(scratch, "ids", float[].class).asType(MethodType.methodType(float[].class, Object.class));
            h[6] = lookup.findGetter(scratch, "weights", float[].class).asType(MethodType.methodType(float[].class, Object.class));
         } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            broken = "FreeTerraForged's region blend could not be read: " + failure;
         }
      }

      CURRENT = h[0];
      GET_COUNT = h[1];
      SET_COUNT = h[2];
      GET_PRIMARY = h[3];
      SET_PRIMARY = h[4];
      IDS = h[5];
      WEIGHTS = h[6];
      PRESENT = present;
      BROKEN = broken;
   }

   private FtfRegionBlend() {
   }

   /** This thread's blend after a region step: the primary id, the ids, then the weights; null for a single region. */
   static float[] save() {
      if (!PRESENT) {
         return null;
      }

      try {
         Object scratch = (Object)CURRENT.invokeExact();
         int count = (int)GET_COUNT.invokeExact(scratch);
         if (count <= 1) {
            return null;
         }

         float[] kept = new float[1 + 2 * count];
         kept[0] = (float)GET_PRIMARY.invokeExact(scratch);
         System.arraycopy((float[])IDS.invokeExact(scratch), 0, kept, 1, count);
         System.arraycopy((float[])WEIGHTS.invokeExact(scratch), 0, kept, 1 + count, count);
         return kept;
      } catch (Throwable failure) {
         throw new IllegalStateException(failure);
      }
   }

   /** Puts a kept blend back; with a single region (null) RegionLerper only reads the count. */
   static void restore(float[] kept) {
      if (!PRESENT) {
         return;
      }

      try {
         Object scratch = (Object)CURRENT.invokeExact();
         if (kept == null) {
            SET_COUNT.invokeExact(scratch, 1);
            return;
         }

         int count = kept.length >> 1;
         SET_COUNT.invokeExact(scratch, count);
         SET_PRIMARY.invokeExact(scratch, kept[0]);
         System.arraycopy(kept, 1, (float[])IDS.invokeExact(scratch), 0, count);
         System.arraycopy(kept, 1 + count, (float[])WEIGHTS.invokeExact(scratch), 0, count);
      } catch (Throwable failure) {
         throw new IllegalStateException(failure);
      }
   }
}
