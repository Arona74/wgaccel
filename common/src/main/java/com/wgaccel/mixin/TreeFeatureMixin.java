package com.wgaccel.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.wgaccel.gen.TreeShapes;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.levelgen.feature.TreeFeature;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.shapes.DiscreteVoxelShape;
import org.spongepowered.asm.mixin.Mixin;

/** A placed tree's leaf distances from one read of its blocks ({@link TreeShapes}). */
@Mixin(TreeFeature.class)
public abstract class TreeFeatureMixin {
   @WrapMethod(method = "updateLeaves", require = 0)
   private static DiscreteVoxelShape wgaccel$leaves(LevelAccessor level, BoundingBox box, Set<BlockPos> logs, Set<BlockPos> decorations, Set<BlockPos> roots,
         Operation<DiscreteVoxelShape> original) {
      return TreeShapes.leaves(level, box, logs, decorations, roots, () -> original.call(level, box, logs, decorations, roots));
   }
}
