package com.wgaccel.mixin.compat;

import com.afaics.api.SurfaceTile;
import com.wgaccel.gen.AfaicsLand;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * AFAICS's far tiles on disk: one whose kinds of ground still show a stand-in is written once they are learnt ({@link
 * AfaicsLand#hold}), or the stand-ins would stay for good in a world left too early.
 */
@Pseudo
@Mixin(targets = "com.afaics.near.FarTiles", remap = false)
public abstract class AfaicsFarTilesMixin implements AfaicsLand.Keeps {
   @Shadow(remap = false)
   public abstract void write(int level, int x, int z, SurfaceTile tile);

   @Inject(method = "write", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
   private void wgaccel$standIns(int level, int x, int z, SurfaceTile tile, CallbackInfo info) {
      if (AfaicsLand.hold(level, x, z, tile, () -> this.write(level, x, z, tile))) {
         info.cancel();
      }
   }
}
