package com.wgaccel.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.wgaccel.gen.FossilBiomes;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.structures.NetherFossilStructure;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Nether fossils' terrain column only where a biome may have one ({@link FossilBiomes}). */
@Mixin(NetherFossilStructure.class)
public abstract class NetherFossilStructureMixin {
   // The method's int variables: x, z, sea level, the random height.
   @WrapOperation(method = "findGenerationPoint", require = 0, at = @At(value = "INVOKE",
      target = "Lnet/minecraft/world/level/chunk/ChunkGenerator;getBaseColumn(IILnet/minecraft/world/level/LevelHeightAccessor;Lnet/minecraft/world/level/levelgen/RandomState;)Lnet/minecraft/world/level/NoiseColumn;"))
   private NoiseColumn wgaccel$column(ChunkGenerator generator, int x, int z, LevelHeightAccessor heights, RandomState random, Operation<NoiseColumn> original,
         @Local(argsOnly = true) Structure.GenerationContext context, @Local(ordinal = 3) int y) {
      NoiseColumn empty = FossilBiomes.column(context, x, z, y);
      return empty != null ? empty : original.call(generator, x, z, heights, random);
   }
}
