package com.wgaccel.gpu;

import com.wgaccel.ftf.FtfVersion;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;

/**
 * FreeTerraForged 1.0.0054's Cell.lakeRimFloor: the height the erosion and cliff filters leave a lake's dry rim at least at
 * (above 0; 0 elsewhere). It goes to the kernels in the mask buffer: 1 a masked cell, 0 an open one, else an open one with
 * this floor (its float's bits, never 1 for a height). From 1.0.0073 the floor is at most the height the filter starts from.
 * The erosion filter's entries also carry 1.0.0065's Cell.postCeilingHeight, in the sign bit ({@link #erosionMask}).
 */
final class LakeRim {
   /** Null before 1.0.0054 (the FreeTerraForged compiled against does not have the field). */
   private static final MethodHandle FLOOR = getter("lakeRimFloor", float.class);
   static final boolean PRESENT = FLOOR != null;

   private LakeRim() {
   }

   /** The entry's bit for a cell a volcano raised after the terrain ceiling (Cell.postCeilingHeight). */
   static final int POST_CEILING = 0x80000000;
   /** Null before 1.0.0065. */
   private static final MethodHandle AFTER_CEILING = getter("postCeilingHeight", boolean.class);

   /** The cell's floor (0: none) for a filter that starts from this height. */
   static float floor(Cell cell, float height) {
      if (FLOOR == null) {
         return 0.0F;
      }

      float floor;
      try {
         floor = (float) FLOOR.invokeExact(cell);
      } catch (Throwable failure) {
         throw new IllegalStateException("Cell.lakeRimFloor", failure);
      }

      if (FtfVersion.RIM_NEVER_LIFTS && floor > 0.0F) {
         return Float.isFinite(height) ? Math.max(0.0F, Math.min(height, floor)) : 0.0F;
      }

      return floor;
   }

   static boolean afterCeiling(Cell cell) {
      if (AFTER_CEILING == null) {
         return false;
      }

      try {
         return (boolean) AFTER_CEILING.invokeExact(cell);
      } catch (Throwable failure) {
         throw new IllegalStateException("Cell.postCeilingHeight", failure);
      }
   }

   /** The cell's entry in the mask buffer (its height the one the filter starts from). */
   static int mask(Cell cell) {
      if (cell.erosionMask) {
         return 1;
      }

      float floor = floor(cell, cell.height);
      return floor > 0.0F ? Float.floatToRawIntBits(floor) : 0;
   }

   /** The erosion filter's entry: {@link #mask}, with {@link #POST_CEILING} on an open cell raised after the ceiling. */
   static int erosionMask(Cell cell) {
      int mask = mask(cell);
      return mask != 1 && afterCeiling(cell) ? mask | POST_CEILING : mask;
   }

   private static MethodHandle getter(String field, Class<?> type) {
      try {
         return MethodHandles.lookup().findGetter(Cell.class, field, type);
      } catch (ReflectiveOperationException older) {
         return null;
      }
   }
}
