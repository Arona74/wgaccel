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

   /** Blocks filled under a chunk's lowest ground: the columns' layers, room for a cave that opens there, and for rules that look for the open under a block. */
   private static final int UNDER = LodBuilder.GROUND_DEPTH + 32;
   /** The stand-in being made on this thread and how far down it is filled; null: whole. */
   private static final ThreadLocal<Cut> CUT = new ThreadLocal<>();
   /** Stand-ins filled only near the ground, and those of them made again whole. */
   static final java.util.concurrent.atomic.LongAdder CUTS = new java.util.concurrent.atomic.LongAdder();
   static final java.util.concurrent.atomic.LongAdder AGAIN = new java.util.concurrent.atomic.LongAdder();

   private static final class Cut {
      final ChunkAccess chunk;
      final int bottom;
      /** The noise chunk's top: nothing of the land is over it. */
      int top;
      boolean deeper;

      Cut(ChunkAccess chunk, int bottom) {
         this.chunk = chunk;
         this.bottom = bottom;
      }
   }

   private LodCpu() {
   }

   /** The y from which up the chunk is filled, or Integer.MIN_VALUE: all of it. */
   static int bottom(ChunkAccess chunk) {
      Cut cut = CUT.get();
      return cut == null || cut.chunk != chunk ? Integer.MIN_VALUE : cut.bottom;
   }

   /** The biomes only where the chunk is filled, and a little around it; what is asked outside gets any of them (a cell is dear in some worlds). */
   public static net.minecraft.world.level.biome.BiomeResolver biomes(ChunkAccess chunk, net.minecraft.world.level.biome.BiomeResolver resolver) {
      Cut cut = CUT.get();
      if (cut == null || cut.chunk != chunk) {
         return resolver;
      }

      int low = QuartPos.fromBlock(cut.bottom) - 4;
      int high = QuartPos.fromBlock(cut.top) + 4;
      net.minecraft.core.Holder<?>[] any = new net.minecraft.core.Holder<?>[1];
      return (x, y, z, sampler) -> {
         if ((y < low || y > high) && any[0] != null) {
            @SuppressWarnings("unchecked")
            net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome> known = (net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome>)any[0];
            return known;
         }

         net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome> biome = resolver.getNoiseBiome(x, Mth.clamp(y, low, high), z, sampler);
         any[0] = biome;
         return biome;
      };
   }

   /** Something of the chunk being made on this thread lies deeper than it is filled. */
   public static void deeper() {
      Cut cut = CUT.get();
      if (cut != null) {
         cut.deeper = true;
      }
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
      try {
         ProtoChunk chunk = make(level, pos, true);
         Cut cut = CUT.get();
         if (cut == null) {
            return chunk;
         }

         CUTS.increment();
         if (chunk != null && !cut.deeper) {
            return chunk;
         }

         AGAIN.increment();
      } finally {
         CUT.remove();
      }

      return make(level, pos, false);
   }

   /**
    * cut: filled from a little under the chunk's lowest ground up, where FreeTerraForged says how high that is: the columns
    * show nothing deeper, and it is half the work and more. What turns out to lie deeper is noted ({@link #deeper}).
    */
   static ProtoChunk make(ServerLevel level, ChunkPos pos, boolean cut) {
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
         NoiseSettings settings = noiseSettings.noiseSettings().clampToHeightAccessor(chunk.getHeightAccessorForGeneration());
         int cellHeight = settings.getCellHeight();
         int lowest = cut ? com.wgaccel.ftf.FtfCellsGround.lowest(random, chunk) : com.wgaccel.ftf.FtfGround.UNKNOWN;
         int skipped = lowest == com.wgaccel.ftf.FtfGround.UNKNOWN ? 0 : Math.floorDiv(lowest - UNDER - settings.minY(), cellHeight);
         if (skipped > 0) {
            CUT.set(new Cut(chunk, settings.minY() + skipped * cellHeight));
         } else {
            skipped = 0;
         }

         net.minecraft.world.level.levelgen.NoiseChunk made = chunk.getOrCreateNoiseChunk(c -> net.minecraft.world.level.levelgen.NoiseChunk.forChunk(c, random, Mc.noStructures(), noiseSettings, fluids.get(),
            Blender.empty()));
         if (skipped > 0) {
            com.wgaccel.mixin.access.NoiseChunkAccessor size = (com.wgaccel.mixin.access.NoiseChunkAccessor)made;
            CUT.get().top = (size.wgaccel$cellNoiseMinY() + size.wgaccel$cellCountY()) * cellHeight;
         }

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
         int minCellY = Mth.floorDiv(settings.minY(), cellHeight) + skipped;
         int cellCountY = Mth.floorDiv(settings.height(), cellHeight) - skipped;
         if (cellCountY > 0) {
            if (here) {
               self.wgaccel$doFill(Blender.empty(), structures, random, chunk, minCellY, cellCountY);
            } else {
               generator.fillFromNoise(Blender.empty(), random, structures, chunk).join();
            }
         }

         chunk.setPersistedStatus(net.minecraft.world.level.chunk.status.ChunkStatus.NOISE);
         for (int column = 0; column < 256 && skipped > 0; column++) {
            if (chunk.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.OCEAN_FLOOR_WG, column & 15, column >> 4) - LodBuilder.GROUND_DEPTH < CUT.get().bottom) {
               deeper();
               return chunk;
            }
         }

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
