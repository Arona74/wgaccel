package com.wgaccel.gen;

import com.wgaccel.Config;
import com.wgaccel.WorldgenAccelerator;
import java.util.Locale;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/**
 * S8 C1: the carvers' biome for each chunk within 8 (vanilla's applyCarvers asks the biome source for the biome at the
 * chunk's corner, y 0, once per chunk: 30% of the carvers' time with FreeTerraForged, 0.9.65's profile). A chunk past
 * the biome step already holds that biome (the biome step stores the biome source's answer for every quart, the GPU's
 * checked identical), so it is read from the chunk; other chunks ask the biome source as before. Every 64th read is
 * compared with the biome source's answer. FreeTerraForged gives another biome there for some chunks when asked outside
 * their own biome step (2-4% of the reads in seed 0 with 1.0.0052, with this mod's biome shortcuts and GPU off as well,
 * 22 Dec 2026). The carving step only reads the biome's carvers, so this turns off only when those differ, and the biome
 * source's answer is used from then on.
 *
 * Not with Lifeforged 6.1.2 and later: it answers the carvers' question from the ground before erosion
 * (StillLifeClimateBridge.withoutErosion), which is not always the biome the chunk holds, and Still Life's beaches have
 * no carvers while its other biomes do, so caves on coasts would differ from the game's.
 *
 * FreeTerraForged worlds only. In vanilla 26.1.2 (seed 0, with and without C2ME, every read compared, 28 Oct 2026) about
 * 0.04% of chunks held another biome at that corner than the biome source gives there, at the same chunks run after
 * run: most likely climate ties, which vanilla's search settles by the last answer its thread found (the GPU biomes
 * count ~0.02% of cells as tied). Vanilla's carvers are cheap (0.5 ms a chunk), so there the biome source is asked.
 */
public final class CarverBiomes {
   private static volatile boolean disabled;
   /** Whether the generator is FreeTerraForged's (the only worlds this is on in). */
   private static final ClassValue<Boolean> TERRAFORGED = new ClassValue<>() {
      @Override
      protected Boolean computeValue(Class<?> type) {
         // As GpuNoiseFill tells FreeTerraForged's generator (Conquest ReTerraForged's is vanilla's NoiseBasedChunkGenerator).
         return com.wgaccel.platform.Names.className(type).contains("TerraForged");
      }
   };
   /** Whether Lifeforged asks the carvers' biome its own way (6.1.2 and later). */
   private static final boolean LIFEFORGED = lifeforgedAsks();
   private static final LongAdder FROM_CHUNK = new LongAdder();
   private static final LongAdder ASKED = new LongAdder();
   private static final LongAdder CHECKED = new LongAdder();
   private static final LongAdder DIFFERENT = new LongAdder();
   /** Checked reads where the biome source gave another biome with the same carvers. */
   private static final LongAdder SAME_CARVERS = new LongAdder();
   private static final LongAdder ALL = new LongAdder();

   private CarverBiomes() {
   }

   private static boolean lifeforgedAsks() {
      if (!com.wgaccel.platform.Platform.get().isModLoaded("stilllife_ftf_bridge")) {
         return false;
      }

      try {
         com.wgaccel.platform.Names.forName("stilllife.ftfbridge.StillLifeClimateBridge").getMethod("withoutErosion", Supplier.class);
         WorldgenAccelerator.LOG.info("WGA carver biomes: off (Lifeforged works out the carvers' biomes its own way)");
         return true;
      } catch (ReflectiveOperationException | LinkageError older) {
         return false;
      }
   }

   /** The supplier applyCarvers hands to carverBiome for this chunk, or the original when off. */
   public static Supplier<BiomeGenerationSettings> supplier(ChunkGenerator generator, ChunkAccess chunk, Supplier<BiomeGenerationSettings> original) {
      if (disabled || LIFEFORGED || !Config.GPU_CARVER_BIOMES.get() || !TERRAFORGED.get(generator.getClass())) {
         return original;
      }

      return () -> {
         ALL.increment();
         if (!chunk.getPersistedStatus().isOrAfter(ChunkStatus.BIOMES)) {
            ASKED.increment();
            return original.get();
         }

         int x = chunk.getPos().getMinBlockX();
         int z = chunk.getPos().getMinBlockZ();
         Holder<Biome> biome = chunk.getNoiseBiome(QuartPos.fromBlock(x), 0, QuartPos.fromBlock(z));
         BiomeGenerationSettings settings = generator.getBiomeGenerationSettings(biome);
         FROM_CHUNK.increment();
         if (FROM_CHUNK.sum() % 64 == 1) {
            BiomeGenerationSettings asked = original.get();
            CHECKED.increment();
            if (asked != settings && com.wgaccel.platform.Mc.sameCarvers(asked, settings)) {
               SAME_CARVERS.increment();
            } else if (asked != settings) {
               DIFFERENT.increment();
               disabled = true;
               WorldgenAccelerator.LOG.warn("WGA carver biomes: chunk {} holds {} at its corner, y 0, but the biome source's biome there has other carvers; off, the biome source is asked again",
                  chunk.getPos(), biome.getRegisteredName());
               return asked;
            }
         }

         long all = ALL.sum();
         if (all % 2048 == 0) {
            WorldgenAccelerator.LOG.info(summary());
         }

         return settings;
      };
   }

   /**
    * Whether two carvers, or parts of their settings, are the same by content: FreeTerraForged 1.0.0097 and later make
    * each biome its own copy of the game's carvers (PresetConfiguredCarvers.applyCaveSettings), all with the same
    * settings. Unreadable settings count as different.
    */
   public static boolean same(Object a, Object b, int depth) {
      if (a == b || a != null && a.equals(b)) {
         return true;
      }

      if (a == null || b == null || a.getClass() != b.getClass() || depth > 8 || a.getClass().isArray() || a.getClass().getName().startsWith("java.")) {
         return false;
      }

      try {
         int compared = 0;
         for (Class<?> type = a.getClass(); type != Object.class; type = type.getSuperclass()) {
            for (java.lang.reflect.Field field : type.getDeclaredFields()) {
               if (!java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                  field.setAccessible(true);
                  compared++;
                  if (!same(field.get(a), field.get(b), depth + 1)) {
                     return false;
                  }
               }
            }
         }

         return compared > 0;
      } catch (ReflectiveOperationException | RuntimeException unreadable) {
         return false;
      }
   }

   public static String summary() {
      return String.format(Locale.ROOT, "WGA carver biomes: %,d chunks' carver biomes, %,d read from the chunk, %,d asked from the biome source; checked %,d: %s%s",
         ALL.sum(), FROM_CHUNK.sum(), ASKED.sum(), CHECKED.sum(), DIFFERENT.sum() == 0 ? "IDENTICAL" : DIFFERENT.sum() + " DIFFER (off)",
         SAME_CARVERS.sum() == 0 ? "" : " carvers (" + SAME_CARVERS.sum() + " with another biome)");
   }
}
