package com.wgaccel.mixin.compat;

import com.wgaccel.gen.GpuSurface;
import java.util.Set;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Biolith's surface builders not run a second time: in a chunk whose surface came from the GPU they ran before it
 * (gen.BiolithBuilders), while Biolith's SurfaceSystem mixin still asks for them at every column of the game's emptied
 * loop. It gets none there.
 */
@Pseudo
@Mixin(targets = "com.terraformersmc.biolith.impl.surface.SurfaceBuilderCollector", remap = false)
public abstract class BiolithBuildersOnceMixin {
   @Inject(method = "getBuilders", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
   private static void wgaccel$ranBefore(CallbackInfoReturnable<Set<?>> info) {
      if (GpuSurface.hidesBuilders()) {
         info.setReturnValue(Set.of());
      }
   }
}
