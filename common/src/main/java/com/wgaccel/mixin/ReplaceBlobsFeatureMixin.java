package com.wgaccel.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.wgaccel.gen.BlobTargets;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.levelgen.feature.ReplaceBlobsFeature;
import org.spongepowered.asm.mixin.Mixin;

/** Replace blobs' search for their block without the sections that lack it ({@link BlobTargets}). */
@Mixin(ReplaceBlobsFeature.class)
public abstract class ReplaceBlobsFeatureMixin {
   @WrapMethod(method = "findTarget", require = 0)
   private static BlockPos wgaccel$find(LevelAccessor level, BlockPos.MutableBlockPos pos, Block target, Operation<BlockPos> original) {
      return BlobTargets.find(level, pos, target, from -> original.call(level, from, target));
   }
}
