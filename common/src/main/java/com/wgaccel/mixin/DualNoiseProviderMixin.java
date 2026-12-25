package com.wgaccel.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.wgaccel.Config;
import com.wgaccel.gen.FastCheck;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.util.InclusiveRange;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.feature.stateproviders.DualNoiseProvider;
import net.minecraft.world.level.levelgen.feature.stateproviders.NoiseProvider;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * dual_noise_provider (config {@code fastLayerPlacement}): the game makes a list of 1 to 64 states, a slow noise value
 * each, then takes one of them by its other noise (CliffTree 3.3's badlands_surface patches: up to 25 slow noises a
 * block, 17 ms a chunk). Which one is known without the list, so only its slow noise is worked out. No random is used.
 * Every 256th answer is compared with the game's.
 */
@Mixin(DualNoiseProvider.class)
public abstract class DualNoiseProviderMixin extends NoiseProvider {
   @Unique
   private static final FastCheck wgaccel$CHECK = new FastCheck("fast dual noise states", 256);
   @Shadow
   @Final
   private InclusiveRange<Integer> variety;

   private DualNoiseProviderMixin(long seed, NormalNoise.NoiseParameters parameters, float scale, List<BlockState> states) {
      super(seed, parameters, scale, states);
   }

   @Shadow
   protected abstract double getSlowNoiseValue(BlockPos pos);

   @Unique
   private BlockState wgaccel$state(BlockPos pos) {
      double slow = this.getSlowNoiseValue(pos);
      int count = (int)Mth.clampedMap(slow, -1.0, 1.0, this.variety.minInclusive().intValue(), this.variety.maxInclusive() + 1);
      // NoiseProvider.getRandomState's choice from a list of count states.
      int index = (int)(Mth.clamp((1.0 + this.getNoiseValue(pos, this.scale)) / 2.0, 0.0, 0.9999) * count);
      return this.getRandomState(this.states, index == 0 ? slow : this.getSlowNoiseValue(pos.offset(index * 54545, 0, index * 34234)));
   }

   @Inject(method = "getState", at = @At("HEAD"), cancellable = true)
   private void wgaccel$fast(CallbackInfoReturnable<BlockState> result, @Local(argsOnly = true) BlockPos pos) {
      if (Config.FAST_LAYER_PLACEMENT.getAsBoolean() && wgaccel$CHECK.on() && !wgaccel$CHECK.sample()) {
         result.setReturnValue(this.wgaccel$state(pos));
      }
   }

   /** Reached only when the game made its list: a compared call, or the setting off. */
   @WrapOperation(method = "getState", at = @At(value = "INVOKE",
      target = "Lnet/minecraft/world/level/levelgen/feature/stateproviders/DualNoiseProvider;getRandomState(Ljava/util/List;Lnet/minecraft/core/BlockPos;D)Lnet/minecraft/world/level/block/state/BlockState;"))
   private BlockState wgaccel$compared(DualNoiseProvider self, List<BlockState> list, BlockPos pos, double scale, Operation<BlockState> original) {
      BlockState real = original.call(self, list, pos, scale);
      return Config.FAST_LAYER_PLACEMENT.getAsBoolean() && wgaccel$CHECK.on() ? wgaccel$CHECK.sameValue(this.wgaccel$state(pos), real, pos) : real;
   }
}
