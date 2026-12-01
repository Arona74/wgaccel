package com.wgaccel.gen;

import com.wgaccel.Config;
import com.wgaccel.WorldgenAccelerator;
import com.wgaccel.mixin.access.NoiseBasedChunkGeneratorInvoker;
import com.wgaccel.platform.Mc;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.blending.Blender;

/**
 * The LOD columns' CPU mode (config voxyCpu): a stand-in of each chunk made by the game's own steps on the CPU (biomes,
 * noise fill, surface rules: FreeTerraForged's rivers included, as its SurfaceSystem.buildSurface places them), for when
 * the GPU fill or the GPU surface will not come (no GPU, Intel graphics where the GPU surface is off, a failed compile).
 * {@link LodBuilder} reads its columns from the stand-in. No structures, no blending, no carvers (as the GPU's stand-ins).
 *
 * <p>The stand-ins are marked while they are made ({@link #marked}): the mod's own GPU steps and checks (the fill, the
 * biomes, the surface, their look-ahead and statistics) leave them to the game's code.
 */
public final class LodCpu {
   private static final Set<ChunkAccess> MARKED = ConcurrentHashMap.newKeySet();
   private static final String FTF_GENERATOR = "etcodehome.freeterraforged.world.worldgen.runtime.TerraForgedChunkGenerator";
   private static final AtomicInteger FAILURES = new AtomicInteger();

   private LodCpu() {
   }

   /** Whether the chunk is a CPU-mode stand-in being made (the mod's GPU steps leave it alone). */
   public static boolean marked(ChunkAccess chunk) {
      return !MARKED.isEmpty() && MARKED.contains(chunk);
   }

   /** Whether the LODs are made on the CPU when there are no GPU stand-ins (ALWAYS; AUTO once the GPU fill will not come). */
   static boolean forFill() {
      Config.VoxyCpu mode = Config.VOXY_CPU.get();
      return mode == Config.VoxyCpu.ALWAYS || mode == Config.VoxyCpu.AUTO && !GpuNoiseFill.StandIns.ready() && !GpuNoiseFill.StandIns.coming();
   }

   /** Whether a launch's chunks are made on the CPU (ALWAYS; AUTO when the GPU surface will not come: the LODs would be bare). */
   static boolean forSurface() {
      Config.VoxyCpu mode = Config.VOXY_CPU.get();
      return mode == Config.VoxyCpu.ALWAYS || mode == Config.VoxyCpu.AUTO && GpuSurface.programForLods() == null && !GpuSurface.compilingForLods();
   }

   /** Whether the mode is on at all (not OFF): the generators then never wait for the GPU for ever. */
   static boolean allowed() {
      return Config.VOXY_CPU.get() != Config.VoxyCpu.OFF;
   }

   /**
    * Chunk pos made on the CPU up to its surface, or null (not a noise generator, or the steps failed: logged the first
    * times).
    */
   static ProtoChunk make(ServerLevel level, ChunkPos pos) {
      ChunkGenerator generator = level.getChunkSource().getGenerator();
      if (!(generator instanceof NoiseBasedChunkGenerator noise)) {
         return null;
      }

      RandomState random = level.getChunkSource().randomState();
      StructureManager structures = level.structureManager();
      ProtoChunk chunk = Mc.emptyChunk(pos, level, level.registryAccess());
      MARKED.add(chunk);
      try {
         // Its noise chunk made first, as the GPU's stand-ins make theirs (GpuNoiseFill.standIn): no structures (an empty
         // Beardifier), no blending; the steps below take it (getOrCreateNoiseChunk). Left to them, createNoiseChunk would
         // read the structure references from the live level's chunk at pos: the server would load or generate real
         // chunks for every LOD chunk, from this thread.
         com.wgaccel.ftf.FtfRegionsAhead.ensureAround(random, Mc.x(pos), Mc.z(pos));
         net.minecraft.world.level.levelgen.NoiseGeneratorSettings noiseSettings = noise.generatorSettings().value();
         java.util.function.Supplier<net.minecraft.world.level.levelgen.Aquifer.FluidPicker> fluids = fluidPicker(noise);
         chunk.getOrCreateNoiseChunk(c -> net.minecraft.world.level.levelgen.NoiseChunk.forChunk(c, random, Mc.noStructures(), noiseSettings, fluids.get(),
            Blender.empty()));

         // On this thread (the generator's voxyPerformance threads and priority) for vanilla's generator and FreeTerraForged's
         // (whose overrides only check its plan; its own steps are mixins into doCreateBiomes and doFill); another mod's
         // generator through its public steps, which may do more (on the worldgen executor then).
         Class<?> kind = generator.getClass();
         boolean here = kind == NoiseBasedChunkGenerator.class || kind.getName().equals(FTF_GENERATOR);
         // (Through Object: the compiler sees NoiseBasedChunkGenerator as final, the mixin makes it an invoker.)
         NoiseBasedChunkGeneratorInvoker self = (NoiseBasedChunkGeneratorInvoker)(Object)noise;
         if (here) {
            self.wgaccel$doCreateBiomes(Blender.empty(), random, structures, chunk);
         } else {
            generator.createBiomes(random, Blender.empty(), structures, chunk).join();
         }

         // Each step's status as the chunk system sets it after the step: ProtoChunk.getNoiseBiome throws ("Asking for
         // biomes before we have biomes") before BIOMES, and the surface asks it (ModernFix's ChunkBiomeLookup through the
         // biome manager below; LodBuilder's columns after).
         chunk.setPersistedStatus(net.minecraft.world.level.chunk.status.ChunkStatus.BIOMES);

         // As fillFromNoise works out the cells (without its section locks: nobody else holds this chunk).
         NoiseSettings settings = noise.generatorSettings().value().noiseSettings().clampToHeightAccessor(chunk.getHeightAccessorForGeneration());
         int cellHeight = settings.getCellHeight();
         int minCellY = Mth.floorDiv(settings.minY(), cellHeight);
         int cellCountY = Mth.floorDiv(settings.height(), cellHeight);
         if (cellCountY > 0) {
            if (here) {
               self.wgaccel$doFill(Blender.empty(), structures, random, chunk, minCellY, cellCountY);
            } else {
               generator.fillFromNoise(Blender.empty(), random, structures, chunk).join();
            }
         }

         chunk.setPersistedStatus(net.minecraft.world.level.chunk.status.ChunkStatus.NOISE);

         // The surface as buildSurface(WorldGenRegion...) runs it, the region's biomes from the chunk itself and the biome
         // source around it (a region's neighbours have the same ones).
         BiomeSource biomeSource = generator.getBiomeSource();
         net.minecraft.world.level.biome.Climate.Sampler sampler = random.sampler();
         int cx = pos.getMinBlockX() >> 4;
         int cz = pos.getMinBlockZ() >> 4;
         BiomeManager biomes = new BiomeManager((qx, qy, qz) -> QuartPos.toSection(qx) == cx && QuartPos.toSection(qz) == cz ? chunk.getNoiseBiome(qx, qy, qz)
            : biomeSource.getNoiseBiome(qx, qy, qz, sampler), BiomeManager.obfuscateSeed(level.getSeed()));
         noise.buildSurface(chunk, new WorldGenerationContext(generator, level), random, structures, biomes, Mc.registry(level.registryAccess(), Registries.BIOME),
            Blender.empty());
         return chunk;
      } catch (RuntimeException | ReflectiveOperationException | LinkageError failure) {
         if (failure instanceof RuntimeException runtime && com.wgaccel.util.Interrupts.only(runtime)) {
            throw new java.util.concurrent.CancellationException("interrupted");
         }

         // The cause in the line itself (a log excerpt often leaves out the trace), the trace the first times.
         int count = FAILURES.incrementAndGet();
         if (count <= 4) {
            WorldgenAccelerator.LOG.warn("WGA LOD CPU mode: chunk {} could not be made (bare heights there): {}", pos, failure.toString(), failure);
         } else if (Integer.bitCount(count) == 1) {
            WorldgenAccelerator.LOG.warn("WGA LOD CPU mode: {} chunks could not be made so far (bare heights there); last {}: {}", count, pos, failure.toString());
         }

         return null;
      } finally {
         MARKED.remove(chunk);
      }
   }

   private static volatile NoiseBasedChunkGenerator pickerOf;
   private static volatile java.util.function.Supplier<net.minecraft.world.level.levelgen.Aquifer.FluidPicker> picker;

   /** The generator's global fluid picker (its aquifer's lava and water levels), as the GPU's stand-ins take it; kept per generator. */
   private static java.util.function.Supplier<net.minecraft.world.level.levelgen.Aquifer.FluidPicker> fluidPicker(NoiseBasedChunkGenerator generator)
         throws ReflectiveOperationException {
      java.util.function.Supplier<net.minecraft.world.level.levelgen.Aquifer.FluidPicker> made = picker;
      if (made == null || pickerOf != generator) {
         made = GpuNoiseFill.fluidPicker(generator);
         picker = made;
         pickerOf = generator;
      }

      return made;
   }
}
