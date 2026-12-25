package com.wgaccel.mixin.ftf;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.wgaccel.gen.GpuSurface;
import com.wgaccel.gen.SurfaceTap;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.SurfaceSystem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * FreeTerraForged 1.0.0062 works each column of the game's surface loop out itself, before the game's own rows (which it
 * then skips) and from the chunk's height, not the loop's start mixin/SurfaceSystemProbeMixin answers: left out here in a
 * chunk written from the GPU, and its rule calls read for the surface rule check. The priority is above its mixin's
 * (1000), whose merged method this changes.
 */
@Mixin(value = SurfaceSystem.class, priority = 1500)
public abstract class FastSurfaceColumnMixin {
   @Inject(method = "freeterraforged$runFastSurfaceColumn", remap = false, at = @At("HEAD"), cancellable = true)
   private void wgaccel$written(CallbackInfo info) {
      if (GpuSurface.skippingNow()) {
         info.cancel();
      }
   }

   /** Each rule call's result (the call is on FreeTerraForged's own class: by name only, the same on every loader). */
   @ModifyExpressionValue(method = "freeterraforged$runFastSurfaceColumn", remap = false, at = @At(value = "INVOKE", remap = false,
      target = "Letcodehome/freeterraforged/world/worldgen/surface/rule/FastStrataSequenceRule;tryApply"))
   private BlockState wgaccel$ruleResult(BlockState state) {
      return SurfaceTap.result(state);
   }
}
