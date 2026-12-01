package com.wgaccel.mixin.access;

import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(NoiseBasedChunkGenerator.class)
public interface NoiseBasedChunkGeneratorInvoker {
   @Invoker("createNoiseChunk")
   NoiseChunk wgaccel$createNoiseChunk(ChunkAccess chunk, StructureManager structures, Blender blender, RandomState random);

   /** The biomes step on this thread (createBiomes hands it to the worldgen executor): gen.LodCpu. */
   @Invoker("doCreateBiomes")
   void wgaccel$doCreateBiomes(Blender blender, RandomState random, StructureManager structures, ChunkAccess chunk);

   /** The noise fill on this thread (fillFromNoise hands it to the worldgen executor): gen.LodCpu. */
   @Invoker("doFill")
   ChunkAccess wgaccel$doFill(Blender blender, StructureManager structures, RandomState random, ChunkAccess chunk, int minCellY, int cellCountY);
}
