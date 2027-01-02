package com.wgaccel.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.wgaccel.gen.BiomeFill;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.Climate;
import org.spongepowered.asm.mixin.injection.At;
import com.wgaccel.stats.Stage;
import com.wgaccel.stats.Stats;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Times the real work of the biome and noise steps (the steps themselves run these on a background thread), and
 * counts how many noise cell layers each chunk fills against how many its highest block needs: FreeTerraForged fills
 * its whole configured height, and the difference is what filling only up to the ground would save (plan item B1).
 * Priority 500 places WGAccel inner to FreeTerraForged's {@code freeterraforged$wrapDoFill} (priority 1000) so both GPU
 * and CPU fallback receive FTF's already-trimmed {@code cellCountY}.
 */
@Mixin(value = NoiseBasedChunkGenerator.class, priority = 500)
public abstract class NoiseBasedChunkGeneratorMixin {
   /** S8 C1: the carvers' biome of each chunk within 8 read from the chunk when it holds its biomes ({@link com.wgaccel.gen.CarverBiomes}). */
   @WrapOperation(method = "applyCarvers", at = @At(value = "INVOKE",
      target = "Lnet/minecraft/world/level/chunk/ChunkAccess;carverBiome(Ljava/util/function/Supplier;)Lnet/minecraft/world/level/biome/BiomeGenerationSettings;"))
   private net.minecraft.world.level.biome.BiomeGenerationSettings wgaccel$carverBiome(ChunkAccess chunk,
         java.util.function.Supplier<net.minecraft.world.level.biome.BiomeGenerationSettings> supplier,
         Operation<net.minecraft.world.level.biome.BiomeGenerationSettings> original) {
      return original.call(chunk, com.wgaccel.gen.CarverBiomes.supplier((NoiseBasedChunkGenerator)(Object)this, chunk, supplier));
   }

   /** The fill itself: {@link com.wgaccel.gen.NoiseFillStep} (from FreeTerraForged 1.0.0060 its worlds' chunks come through mixin/ftf/FastDoFillMixin). */
   @WrapMethod(method = "doFill")
   private ChunkAccess wgaccel$doFill(Blender blender, StructureManager structures, RandomState random, ChunkAccess chunk, int minCellY, int cellCountY, Operation<ChunkAccess> original) {
      return com.wgaccel.gen.NoiseFillStep.run((NoiseBasedChunkGenerator)(Object)this, blender, structures, random, chunk, minCellY, cellCountY,
         cells -> original.call(blender, structures, random, chunk, minCellY, cells));
   }

   @WrapMethod(method = "doCreateBiomes")
   private void wgaccel$doCreateBiomes(Blender blender, RandomState random, StructureManager structures, ChunkAccess chunk, Operation<Void> original) {
      if (com.wgaccel.gen.LodCpu.marked(chunk)) {
         // A LOD stand-in made on the CPU (gen.LodCpu): the game's biomes, no GPU, no look-ahead for it.
         original.call(blender, random, structures, chunk);
         return;
      }

      long start = System.nanoTime();
      com.wgaccel.gpu.BiomeCheck.maybeStart(random);
      com.wgaccel.gen.BiomeTap.begin(chunk, random);
      com.wgaccel.gen.GpuBiomes.begin(chunk, random);
      try {
         original.call(blender, random, structures, chunk);
      } finally {
         com.wgaccel.gen.GpuBiomes.end();
         com.wgaccel.gen.BiomeTap.end();
      }

      com.wgaccel.gen.SurfaceAhead.biomesDone(chunk, random);
      com.wgaccel.gen.GpuNoiseFill.afterBiomes(chunk, random);

      Stats.record(Stage.BIOME_FILL, System.nanoTime() - start);
   }

   /** Marks one chunk's biome fill: BiomeFill's memos live only inside it (and it counts the region identities sampled). */
   @WrapOperation(method = "doCreateBiomes", at = @At(value = "INVOKE",
      target = "Lnet/minecraft/world/level/chunk/ChunkAccess;fillBiomesFromNoise(Lnet/minecraft/world/level/biome/BiomeResolver;Lnet/minecraft/world/level/biome/Climate$Sampler;)V"))
   private void wgaccel$biomeFill(ChunkAccess chunk, BiomeResolver resolver, Climate.Sampler sampler, Operation<Void> original,
         @com.llamalad7.mixinextras.sugar.Local(argsOnly = true) RandomState random) {
      BiomeFill.begin(random, !com.wgaccel.gen.BiomeTap.active() && !com.wgaccel.gen.GpuBiomes.checking() && !com.wgaccel.gen.GpuBiomes.decorationChecking());
      try {
         original.call(chunk, com.wgaccel.gen.LodCpu.biomes(chunk, resolver), sampler);
      } finally {
         BiomeFill.end();
      }
   }
}
