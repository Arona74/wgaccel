package com.wgaccel.gen;

import com.wgaccel.WorldgenAccelerator;
import com.wgaccel.platform.Mc;
import com.wgaccel.platform.Names;
import com.wgaccel.platform.Platform;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Biolith's surface builders (Blooming Nature's, among others): code of other mods that Biolith's SurfaceSystem mixin
 * runs on a column before and after the surface rules, when the biome at the column's start is one of the builder's. The
 * blocks they set change what the rules see all the way down, and the GPU has only the rules: a chunk with such a column
 * gets its surface on the CPU.
 *
 * <p>Decided here and not by the kernels' special columns ({@link GpuSurface#specialBiomes}): the LODs run the same
 * program and get no surface at all for a special column, and Blooming Nature has builders for the plains, forests,
 * taigas, deserts and rivers. The LODs keep the rules' surface, without the builders' touches.
 */
final class BiolithBuilders {
   /** By the biomes' registry ids: whether a builder takes the biome. */
   private final boolean[] built;
   private final Registry<Biome> biomes;

   private BiolithBuilders(boolean[] built, Registry<Biome> biomes) {
      this.built = built;
      this.biomes = biomes;
   }

   /** The builders' biomes, null without Biolith or when no builder takes a biome of this world. */
   static BiolithBuilders of(Registry<Biome> biomes) {
      if (!Platform.get().isModLoaded("biolith")) {
         return null;
      }

      try {
         Class<?> collector = Names.forName("com.terraformersmc.biolith.impl.surface.SurfaceBuilderCollector");
         Collection<?> builders = (Collection<?>)collector.getMethod("getBuilders").invoke(null);
         if (builders.isEmpty()) {
            return null;
         }

         Method filter = null;
         for (Method method : Names.forName("com.terraformersmc.biolith.api.surface.BiolithSurfaceBuilder").getMethods()) {
            if (method.getName().equals("filterBiome") && method.getParameterCount() == 1) {
               filter = method;
            }
         }

         if (filter == null) {
            throw new NoSuchMethodException("BiolithSurfaceBuilder.filterBiome");
         }

         List<String> names = new ArrayList<>();
         boolean[] built = new boolean[biomes.size()];
         for (Biome biome : biomes) {
            int id = biomes.getId(biome);
            for (Object builder : builders) {
               if ((Boolean)filter.invoke(builder, biomes.wrapAsHolder(biome))) {
                  built[id] = true;
                  names.add(Mc.name(biomes, biome));
                  break;
               }
            }
         }

         if (names.isEmpty()) {
            return null;
         }

         WorldgenAccelerator.LOG.info("WGA GPU surface: chunks with one of the {} biomes of Biolith's surface builders get their surface on the CPU: {}", names.size(), names);
         return new BiolithBuilders(built, biomes);
      } catch (ReflectiveOperationException | LinkageError | ClassCastException failure) {
         Throwable cause = failure instanceof InvocationTargetException ? failure.getCause() : failure;
         WorldgenAccelerator.LOG.warn("WGA GPU surface: Biolith's surface builders cannot be read ({}); the checks decide", String.valueOf(cause));
         return null;
      }
   }

   private boolean has(int id) {
      return id >= 0 && id < this.built.length && this.built[id];
   }

   /** Whether a builder runs on a column of the chunk: the biome buildSurface asks for each column, before the surface. */
   boolean takesColumn(ChunkAccess chunk, BiomeManager manager, BlockPos.MutableBlockPos pos) {
      int minX = chunk.getPos().getMinBlockX();
      int minZ = chunk.getPos().getMinBlockZ();
      for (int t = 0; t < 256; t++) {
         int lx = t / 16;
         int lz = t % 16;
         pos.set(minX + lx, chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, lx, lz) + 1, minZ + lz);
         if (this.has(this.biomes.getId(manager.getBiome(pos).value()))) {
            return true;
         }
      }

      return false;
   }

   /** Whether any of these biome ids (a chunk's quarts and those around it) is a builder's: then a column may be. */
   boolean containsAny(int[] ids) {
      for (int id : ids) {
         if (this.has(id)) {
            return true;
         }
      }

      return false;
   }
}
