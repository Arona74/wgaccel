package com.wgaccel.ftf;

import com.wgaccel.platform.Names;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * The cell that chooses a column's biome provider from FreeTerraForged 1.0.0079 on: Climate.resolveProviderCell(blockX, blockZ),
 * packed (PosUtil.pack), in place of the biome regions of Cell.biomeRegionX/Z and WorldLookup.applyBiomeRegion, which are gone.
 */
public final class FtfProviderCells {
   /** Climate.resolveProviderCell as (Object, int, int) long, or null before 1.0.0079. */
   private static final MethodHandle RESOLVE = find();

   private FtfProviderCells() {
   }

   private static MethodHandle find() {
      try {
         Class<?> climate = Names.forName("etcodehome.freeterraforged.world.worldgen.cell.climate.Climate");
         return MethodHandles.publicLookup().unreflect(climate.getMethod("resolveProviderCell", int.class, int.class))
            .asType(java.lang.invoke.MethodType.methodType(long.class, Object.class, int.class, int.class));
      } catch (ReflectiveOperationException | LinkageError older) {
         return null;
      }
   }

   public static boolean present() {
      return RESOLVE != null;
   }

   /** The world's climate (GeneratorContext.heightmap.climate()), for {@link #resolve}. */
   public static Object climate(GeneratorContext context) throws ReflectiveOperationException {
      Field heightmap = GeneratorContext.class.getField("heightmap");
      Object owner = heightmap.get(context);
      Method climate = owner.getClass().getMethod("climate");
      return climate.invoke(owner);
   }

   public static long resolve(Object climate, int blockX, int blockZ) {
      try {
         return (long)RESOLVE.invokeExact(climate, blockX, blockZ);
      } catch (RuntimeException | Error failure) {
         throw failure;
      } catch (Throwable failure) {
         throw new IllegalStateException(failure);
      }
   }
}
