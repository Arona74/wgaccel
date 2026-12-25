package com.wgaccel.mixin.ftf;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import org.spongepowered.asm.mixin.Mixin;

/**
 * FreeTerraForged 1.0.0060 fills its worlds' chunks with its own loop, called from its wrap of doFill without the game's
 * doFill (nor our wrap of it): wrapped here in the same way ({@link com.wgaccel.gen.NoiseFillStep}), with the cell count
 * its wrap already cut. The priority is above its mixin's (1000), whose merged method this one changes.
 */
@Mixin(value = NoiseBasedChunkGenerator.class, priority = 1500)
public abstract class FastDoFillMixin {
   @WrapMethod(method = "freeterraforged$fastDoFill", remap = false)
   private ChunkAccess wgaccel$fastDoFill(Blender blender, StructureManager structures, RandomState random, ChunkAccess chunk, int minCellY, int cellCountY,
         BlockState defaultBlock, Cell[] chunkCells, boolean perfActive, Operation<ChunkAccess> original) {
      return com.wgaccel.gen.NoiseFillStep.run((NoiseBasedChunkGenerator)(Object)this, blender, structures, random, chunk, minCellY, cellCountY,
         cells -> original.call(blender, structures, random, chunk, minCellY, cells, defaultBlock, chunkCells, perfActive));
   }
}
