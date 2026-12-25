package com.wgaccel.mixin.compat;

import com.farcr.nomansland.common.world.InterpolatedNoiseField;
import com.farcr.nomansland.common.world.orevein.OreVeinSystem;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.wgaccel.gen.VeinColumns;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.RandomState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

/** No Man's Land's ore veins with each column's blocks and noises shared by its veins ({@link VeinColumns}). */
@Pseudo
@Mixin(targets = "com.farcr.nomansland.common.world.orevein.OreVeinSystem")
public abstract class OreVeinColumnsMixin {
   @WrapMethod(method = "fill")
   private static void wgaccel$fill(List<OreVeinSystem.OreVeinInstance> veins, WorldGenLevel level, ChunkAccess chunk, RandomState random, Operation<Void> original) {
      VeinColumns.fill(chunk, () -> original.call(veins, level, chunk, random));
   }

   @WrapMethod(method = "fillColumnForVein")
   private static void wgaccel$column(OreVeinSystem.OreVeinInstance vein, int localX, int localZ, int worldX, int worldZ, int chunkMinY,
         BlockPos.MutableBlockPos pos, InterpolatedNoiseField a, InterpolatedNoiseField b, InterpolatedNoiseField gap, WorldGenLevel level, ChunkAccess chunk,
         RandomSource random, Operation<Void> original) {
      if (!VeinColumns.column(vein, localX, localZ, worldX, worldZ, chunkMinY, pos, a, b, gap, chunk, random)) {
         original.call(vein, localX, localZ, worldX, worldZ, chunkMinY, pos, a, b, gap, level, chunk, random);
      }
   }
}
