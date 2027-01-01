package com.wgaccel.gen;

import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.levelgen.feature.configurations.DiskConfiguration;

/** The game's disk feature, its own column placing callable from {@link DiskPatches} (mixin/DiskFeatureMixin). */
public interface DiskPlacer {
   boolean wgaccel$placeColumn(DiskConfiguration config, WorldGenLevel level, RandomSource random, int top, int bottom, BlockPos.MutableBlockPos pos);
}
