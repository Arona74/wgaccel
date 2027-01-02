package com.wgaccel.gen;

import com.wgaccel.WorldgenAccelerator;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/**
 * The large rivers of Reflowing Core (Streams Reflowing, and FreeTerraForged's own rivers where that mod shapes them). They
 * stand in the noise router as density functions of the kind streamsreflowing:river_warp, which read their input at another
 * height where a river moved the land, and are their input everywhere else. The noise fill's GPU code reads the input at that
 * height too: how far each column of a chunk is moved comes from the mod's API ({@code Hooks.landShift}, by name: the mod is
 * optional), in the job's cells after the CellSampler values ({@link #cells}).
 *
 * <p>Used from 3.0.0-pre388 on: before, landShift could answer the same chunk differently from one call to the next, and not
 * as the game's own fill moved it (one wrong block in a river chunk, which turned the GPU fill off).
 *
 * <p>With a version that does not tell that, only which chunks are moved ({@code Hooks.movesLand}), the GPU works out the
 * input alone and those chunks are filled on the CPU. Without that answer either, the kind stays unknown to the GPU, and the
 * fill of such a world on the CPU, as before.
 */
public final class ReflowingRivers {
   /** The density function's registry id. */
   public static final String ID = "streamsreflowing:river_warp";
   /** Its kind's name (its class's own says nothing: the mod is obfuscated). */
   public static final String KIND = "ReflowingRiverWarp";
   /** The first 3.0.0 pre-release whose answers stay the same. */
   private static final int FIRST_PRE = 388;
   private static final boolean STEADY = steady(com.wgaccel.platform.Platform.get().modVersion("reflowing"));
   /** (int chunkX, int chunkZ) -> boolean, or null without the mod or with one too old to say. */
   private static final MethodHandle MOVES = find("movesLand", MethodType.methodType(boolean.class, int.class, int.class));
   /** (int chunkX, int chunkZ, double[] slides) -> int[] walls, or null as above. */
   private static final MethodHandle SHIFTS = find("landShift", MethodType.methodType(int[].class, int.class, int.class, double[].class));
   /** The columns the fill reads, and the numbers kept of each: how far it moves, from what height, over what depth, its wall. */
   private static final int COLUMNS = 289;
   private static final int EACH = 4;
   private static volatile boolean failed;

   private ReflowingRivers() {
   }

   /** Whether this version of Reflowing Core (null: not installed) is 3.0.0-pre388 or later; its number compared as one, so pre1000 is later too. */
   static boolean steady(String version) {
      if (version == null) {
         return false;
      }

      java.util.regex.Matcher parts = java.util.regex.Pattern.compile("(\\d+)\\.(\\d+)\\.(\\d+)(?:-pre\\.?(\\d+))?.*").matcher(version);
      if (!parts.matches()) {
         return false;
      }

      int major = Integer.parseInt(parts.group(1));
      boolean first = major == 3 && Integer.parseInt(parts.group(2)) == 0 && Integer.parseInt(parts.group(3)) == 0;
      boolean steady = first && parts.group(4) != null ? Integer.parseInt(parts.group(4)) >= FIRST_PRE : major >= 3;
      if (!steady) {
         WorldgenAccelerator.LOG.info("WGA GPU noise fill: Reflowing Core {} is older than 3.0.0-pre{}; with its rivers in the terrain the noise fill stays on the CPU", version, FIRST_PRE);
      }

      return steady;
   }

   private static MethodHandle find(String name, MethodType type) {
      if (!STEADY) {
         return null;
      }

      try {
         Object api = Class.forName("dev.reflowing.api.v1.Reflowing").getMethod("api").invoke(null);
         Class<?> hooks = Class.forName("dev.reflowing.api.v1.Hooks");
         Object instance = Class.forName("dev.reflowing.api.v1.ReflowingApi").getMethod("hooks").invoke(api);
         return MethodHandles.publicLookup().findVirtual(hooks, name, type).bindTo(instance);
      } catch (ReflectiveOperationException | RuntimeException | LinkageError absent) {
         return null;
      }
   }

   /** Whether the mod is there and says which chunks its rivers move. */
   public static boolean known() {
      return MOVES != null;
   }

   /** Whether the mod says how far its rivers move each column, so the GPU can fill the chunks they move. */
   public static boolean shifts() {
      return MOVES != null && SHIFTS != null;
   }

   /**
    * A chunk's rivers as the GPU's dc_river reads them, in a job's cells from index at on (the CellSampler values come before,
    * filled in by the caller): 0 when no column moves, and nothing else; or 1, then per column (lx * 17 + lz) how far it moves,
    * the height it moves whole from, the depth over which that fades out and the place of its wall (from at; 0: none), then
    * the walls: column, lowest y, count, and the shift at each height. The given array when it has the right length. Null
    * when the mod cannot tell (the chunk fills on the CPU).
    */
   public static double[] cells(double[] cells, int at, int chunkX, int chunkZ) {
      if (failed) {
         return null;
      }

      // Not kept per thread: the mod may wait for its rivers, and a waiting worker runs other chunks' tasks meanwhile.
      double[] slides = new double[COLUMNS * 3];
      int[] walls;
      try {
         walls = (int[])SHIFTS.invokeExact(chunkX, chunkZ, slides);
      } catch (Throwable failure) {
         fail(failure);
         return null;
      }

      if (walls == null) {
         return null;
      }

      boolean moved = false;
      for (int i = 0; i < slides.length && !moved; i += 3) {
         moved = slides[i] != 0.0;
      }

      int wallsAt = 1 + COLUMNS * EACH;
      int length = at + (moved ? wallsAt + walls.length : 1);
      double[] out = cells != null && cells.length == length ? cells : new double[length];
      out[at] = moved ? 1.0 : 0.0;
      if (!moved) {
         return out;
      }

      for (int column = 0; column < COLUMNS; column++) {
         System.arraycopy(slides, column * 3, out, at + 1 + column * EACH, 3);
         out[at + 1 + column * EACH + 3] = 0.0;
      }

      for (int i = 0; i < walls.length; i++) {
         out[at + wallsAt + i] = walls[i];
      }

      for (int i = 0; i < walls.length; i += 3 + walls[i + 2]) {
         out[at + 1 + walls[i] * EACH + 3] = wallsAt + i + 1;
      }

      return out;
   }

   /** Whether a river moved the land of a chunk or of the columns right beside it (the fill reads 17 x 17). True when unsure. */
   public static boolean moves(int chunkX, int chunkZ) {
      if (MOVES == null) {
         return false;
      }

      if (failed) {
         return true;
      }

      try {
         return (boolean)MOVES.invokeExact(chunkX, chunkZ);
      } catch (Throwable failure) {
         fail(failure);
         return true;
      }
   }

   private static void fail(Throwable failure) {
      failed = true;
      WorldgenAccelerator.LOG.warn("WGA: Reflowing Core could not say where its rivers are; the noise fill stays on the CPU", failure);
   }
}
