package com.wgaccel.gen;

import com.wgaccel.mixin.access.NoiseBasedChunkGeneratorInvoker;
import com.wgaccel.mixin.access.NoiseChunkAccessor;
import com.wgaccel.stats.Stage;
import com.wgaccel.stats.Stats;
import java.util.function.IntFunction;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;

/**
 * One chunk's noise fill: from the GPU, by the game, or both and compared. Called around the game's own doFill
 * (mixin/NoiseBasedChunkGeneratorMixin) and around FreeTerraForged 1.0.0060's, which its worlds use in place of the
 * game's (mixin/ftf/FastDoFillMixin); fill runs it, up to the cell count it is given.
 */
public final class NoiseFillStep {
   private NoiseFillStep() {
   }

   public static ChunkAccess run(NoiseBasedChunkGenerator selfGen, Blender blender, StructureManager structures, RandomState random, ChunkAccess chunk, int minCellY,
         int cellCountY, IntFunction<ChunkAccess> fill) {
      long start = System.nanoTime();
      // The noise chunk (usually made in the biomes step) may be cut to the ground (B1): fill only its cells.
      // Clamp to FTF's wrapDoFill cell range even if chunk.freeterraforged$getChunkCells() was null on reload.
      NoiseBasedChunkGeneratorInvoker self = (NoiseBasedChunkGeneratorInvoker)(Object)selfGen;
      NoiseSettings full = selfGen.generatorSettings().value().noiseSettings().clampToHeightAccessor(chunk);
      NoiseChunk noise = chunk.getOrCreateNoiseChunk(c -> self.wgaccel$createNoiseChunk(c, structures, blender, random));
      // FTF's own trim, kept apart: a chunk reaching its top is FTF's cut, not fill-to-ground's (FillToGround.check).
      int ftfCells = com.wgaccel.ftf.FtfCellsGround.wrapCells(random, chunk, selfGen.getSeaLevel(), full);
      int cells = Math.min(Math.min(cellCountY, ((NoiseChunkAccessor)noise).wgaccel$cellCountY()), ftfCells);
      if (com.wgaccel.gen.LodCpu.marked(chunk)) {
         // A LOD stand-in made on the CPU (gen.LodCpu): the game's fill, no GPU, no checks or statistics.
         return fill.apply(cells);
      }

      // Blocks before the fill: Distant Horizons filling again a chunk it read from the save, trees and all.
      boolean prefilled = chunk.getHighestFilledSectionIndex() >= 0;
      // GPU step G2.5: the chunk from the GPU (ON), or worked out on the GPU and compared with the CPU's fill (CHECK).
      GpuNoiseFill.Pending gpu = GpuNoiseFill.prepare(noise, chunk, random, minCellY, cells);
      ChunkAccess filled;
      if (gpu != null && !gpu.check()) {
         GpuNoiseFill.write(gpu);
         filled = chunk;
      } else {
         long cpuStart = System.nanoTime();
         DensityTap.begin(noise, chunk);
         if (gpu != null) {
            GpuNoiseFill.fillBegins(chunk);
         }

         // Other threads' marks are traced until the check has read the chunk's own (writing the GPU's copy first takes
         // milliseconds: 142 marks of Still Life's patches landed then, 25 Oct 2026).
         try {
            try {
               filled = fill.apply(cells);
            } finally {
               DensityTap.end();
            }

            if (gpu != null) {
               GpuNoiseFill.compare(gpu, System.nanoTime() - cpuStart);
            }
         } finally {
            if (gpu != null) {
               GpuNoiseFill.fillEnds(chunk);
            }
         }
      }

      Stats.record(Stage.NOISE_FILL, System.nanoTime() - start);

      int cellHeight = full.getCellHeight();
      int needed = neededLayers(filled, minCellY * cellHeight, cellHeight, cellCountY);
      Stats.noiseLayers(cells, needed);
      FillToGround.check(chunk.getPos(), cells, cellCountY, needed, ftfCells, prefilled);
      return filled;
   }

   /** Layers from the bottom up to one cell above the chunk's highest block, water included. */
   private static int neededLayers(ChunkAccess chunk, int minY, int cellHeight, int filled) {
      int top = minY;
      for (int x = 0; x < 16; x++) {
         for (int z = 0; z < 16; z++) {
            top = Math.max(top, chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z));
         }
      }

      int layers = Math.floorDiv(top - minY + cellHeight - 1, cellHeight) + 1;
      return Math.max(0, Math.min(filled, layers));
   }
}
