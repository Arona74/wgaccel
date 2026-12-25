package com.wgaccel.mixin.compat;

import com.wgaccel.gen.VeinColumns;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.feature.stateproviders.BlockStateProvider;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;

/** No Man's Land's strata blocks in two halves, the layer (a noise per block) and its block ({@link VeinColumns}). */
@Pseudo
@Mixin(targets = "com.farcr.nomansland.common.world.blockstateproviders.StrataStateProvider")
public abstract class StrataStateProviderMixin implements VeinColumns.Strata {
   @Shadow
   @Final
   float noiseIntensity;
   @Shadow
   @Final
   BlockStateProvider[] byHeight;
   @Shadow
   @Final
   NormalNoise noise;

   @Override
   public int wgaccel$layer(BlockPos pos) {
      double offset = 0.0;
      if (this.noiseIntensity != 0.0F) {
         offset = this.noise.getValue(pos.getX(), pos.getY(), pos.getZ()) * this.noiseIntensity;
      }

      return Math.floorMod((int)Math.round(pos.getY() + offset), this.byHeight.length);
   }

   @Override
   public BlockState wgaccel$at(int layer, RandomSource random, BlockPos pos) {
      return com.wgaccel.platform.Mc.providedState(this.byHeight[layer], random, pos);
   }
}
