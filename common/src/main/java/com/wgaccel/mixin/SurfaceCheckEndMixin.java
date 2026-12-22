package com.wgaccel.mixin;

import com.wgaccel.gen.GpuSurface;
import net.minecraft.core.Registry;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.SurfaceSystem;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A checked chunk's surface compared with the GPU's before other mods' code at the end of buildSurface (Let's Do Meadow
 * paints its cliffs there): that code runs on the chunks written from the GPU too, over the same blocks, so its blocks
 * are no difference. The low priority puts this handler before theirs.
 */
@Mixin(value = SurfaceSystem.class, priority = 100)
public abstract class SurfaceCheckEndMixin {
   @Inject(method = "buildSurface(Lnet/minecraft/world/level/levelgen/RandomState;Lnet/minecraft/world/level/biome/BiomeManager;Lnet/minecraft/core/Registry;ZLnet/minecraft/world/level/levelgen/WorldGenerationContext;Lnet/minecraft/world/level/chunk/ChunkAccess;Lnet/minecraft/world/level/levelgen/NoiseChunk;Lnet/minecraft/world/level/levelgen/SurfaceRules$RuleSource;)V",
      at = @At("TAIL"), require = 0)
   private void wgaccel$compare(RandomState random, BiomeManager biomes, Registry<Biome> registry, boolean legacy, WorldGenerationContext context, ChunkAccess chunk,
         NoiseChunk noise, SurfaceRules.RuleSource rules, CallbackInfo info) {
      // The other chunks end in SurfaceSystemProbeMixin's wrap, as this one does again (nothing left to do then).
      if (GpuSurface.checking(chunk)) {
         GpuSurface.end(chunk);
      }
   }
}
