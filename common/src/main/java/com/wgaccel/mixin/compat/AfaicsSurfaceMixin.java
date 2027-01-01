package com.wgaccel.mixin.compat;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** AFAICS's surface tiles, for the LOD view ({@link com.wgaccel.client.AfaicsView}): told each frame which ones are drawn. */
@Pseudo
@Mixin(targets = "com.afaics.surface.Surface", remap = false)
public abstract class AfaicsSurfaceMixin {
   @Inject(method = "update", at = @At("HEAD"), remap = false, require = 0)
   private void wgaccel$lodView(double cameraX, double cameraZ, double lookX, double lookZ, CallbackInfo info) {
      com.wgaccel.client.AfaicsView.surface(this);
   }
}
