package com.wgaccel.ftf;

import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/**
 * The noise that chooses a cell's weirdness sign on land, and its weirdness at sea (ReferenceWeirdness): Cell.macroBiomeId,
 * around 0.5, until FreeTerraForged 1.0.0078; Cell.weirdnessVariant, a noise of its own around 0, from 1.0.0079, which has no
 * macroBiomeId any more. Told by the field, not by the version.
 */
public final class FtfVariant {
   /** Cell.weirdnessVariant, or null before 1.0.0079. */
   private static final VarHandle SIGNED = find();

   private FtfVariant() {
   }

   private static VarHandle find() {
      try {
         return MethodHandles.publicLookup().findVarHandle(Cell.class, "weirdnessVariant", float.class);
      } catch (NoSuchFieldException | IllegalAccessException older) {
         return null;
      }
   }

   /** Whether land weirdness is positive (1.0.0041 and later: from the middle on). */
   public static boolean positive(Cell cell) {
      return SIGNED != null ? (float)SIGNED.get(cell) >= 0.0F : cell.macroBiomeId >= 0.5F;
   }

   /** ReferenceWeirdness.forOcean before its scale: -1 to 1. */
   public static float sea(Cell cell) {
      return SIGNED != null ? NoiseUtil.clamp((float)SIGNED.get(cell), -1.0F, 1.0F)
         : NoiseUtil.clamp((cell.macroBiomeId - 0.5F) * 3.0F, -1.0F, 1.0F);
   }
}
