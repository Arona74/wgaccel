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

/**
 * Lifeforged's talus window for its terrain filter (which tree spots pass) in the fast LOD columns: from the ground before
 * erosion ({@link LifeforgedLod#talusCells}). The erosion pass's own window reads the stand-in chunks and stays as it is.
 */
@Pseudo
@Mixin(targets = "stilllife.ftfbridge.GroundCover", remap = false)
public abstract class LifeforgedTalusMixin {
   @WrapOperation(
      method = "fill",
      at = @At(
         value = "INVOKE",
         target = "Lstilllife/ftfbridge/GroundCover$CellSource;cells(II)[Letcodehome/freeterraforged/world/worldgen/cell/Cell;"
      ),
      require = 0
   )
   private static Cell[] wgaccel$fast(@Coerce Object source, int chunkX, int chunkZ, Operation<Cell[]> original, @Local(argsOnly = true) GeneratorContext context) {
      Cell[] fast = LifeforgedLod.talusCells(source, context, chunkX, chunkZ);
      return fast != null ? fast : original.call(source, chunkX, chunkZ);
   }
}
