package com.wgaccel.gpu;

import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;

/**
 * FreeTerraForged 1.0.0054's Cell.lakeRimFloor: the height the erosion and cliff filters leave a lake's dry rim at least at
 * (above 0; 0 elsewhere). It goes to the kernels in the mask buffer: 1 a masked cell, 0 an open one, else an open one with
 * this floor (its float's bits, never 1 for a height).
 */
final class LakeRim {
   /** Null before 1.0.0054 (the FreeTerraForged compiled against does not have the field). */
   private static final MethodHandle FLOOR = floor();
   static final boolean PRESENT = FLOOR != null;

   private LakeRim() {
   }

   static float floor(Cell cell) {
      if (FLOOR == null) {
         return 0.0F;
      }

      try {
         return (float) FLOOR.invokeExact(cell);
      } catch (Throwable failure) {
         throw new IllegalStateException("Cell.lakeRimFloor", failure);
      }
   }

   /** The cell's entry in the mask buffer. */
   static int mask(Cell cell) {
      if (cell.erosionMask) {
         return 1;
      }

      float floor = floor(cell);
      return floor > 0.0F ? Float.floatToRawIntBits(floor) : 0;
   }

   private static MethodHandle floor() {
      try {
         return MethodHandles.lookup().findGetter(Cell.class, "lakeRimFloor", float.class);
      } catch (ReflectiveOperationException older) {
         return null;
      }
   }
}
