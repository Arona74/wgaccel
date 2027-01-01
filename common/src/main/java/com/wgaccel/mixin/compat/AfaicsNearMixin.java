package com.wgaccel.mixin.compat;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** AFAICS's blocks around the player, for the LOD view ({@link com.wgaccel.client.AfaicsView}): told each frame which ones are drawn. */
@Pseudo
@Mixin(targets = "com.afaics.near.Near", remap = false)
public abstract class AfaicsNearMixin {
   @Inject(method = "camera", at = @At("HEAD"), remap = false, require = 0)
   private void wgaccel$lodView(double x, double z, CallbackInfo info) {
      com.wgaccel.client.AfaicsView.near(this);
   }
}
