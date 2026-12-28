package com.wgaccel.mixin.ftf;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.wgaccel.ftf.LifeforgedLod;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;

/** Lifeforged's snow field for the fast LOD columns: from the heights before erosion ({@link LifeforgedLod#snowCells}). */
@Pseudo
@Mixin(targets = "stilllife.ftfbridge.SnowField", remap = false)
public abstract class LifeforgedSnowFieldMixin {
   @WrapOperation(
      method = "compute",
      at = @At(
         value = "INVOKE",
         target = "Letcodehome/freeterraforged/world/worldgen/cell/heightmap/FilteredChunkCache;getFilteredChunk(II)[Letcodehome/freeterraforged/world/worldgen/cell/Cell;"
      ),
      require = 0
   )
   private static Cell[] wgaccel$fast(@Coerce Object cache, int chunkX, int chunkZ, Operation<Cell[]> original, @Local(argsOnly = true) GeneratorContext context) {
      Cell[] fast = LifeforgedLod.snowCells(context, chunkX, chunkZ);
      return fast != null ? fast : original.call(cache, chunkX, chunkZ);
   }
}
