package com.wgaccel.mixin.ftf;

import com.wgaccel.gen.BiomeFill;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * FreeTerraForged's biome fill asks which provider cell (a noise lookup on the column's x and z) holds a column again for
 * every height of it: kept per column during one chunk's fill ({@link BiomeFill}, config {@code fasterBiomeChoice}).
 */
@Pseudo
@Mixin(targets = "etcodehome.freeterraforged.world.worldgen.cell.climate.Climate")
public abstract class ProviderCellMixin {
   @Inject(method = "resolveProviderCell(II)J", at = @At("HEAD"), cancellable = true, require = 0)
   private void wgaccel$kept(int blockX, int blockZ, CallbackInfoReturnable<Long> info) {
      BiomeFill.State fill = BiomeFill.memo();
      if (fill != null) {
         int slot = fill.providerCell(this, blockX, blockZ);
         if (slot >= 0 && !fill.checkNow()) {
            info.setReturnValue(fill.providerCells[slot]);
         }
      }
   }

   @Inject(method = "resolveProviderCell(II)J", at = @At("RETURN"), require = 0)
   private void wgaccel$made(int blockX, int blockZ, CallbackInfoReturnable<Long> info) {
      BiomeFill.State fill = BiomeFill.memo();
      if (fill != null) {
         int slot = fill.providerCell(this, blockX, blockZ);
         if (slot >= 0) {
            BiomeFill.checked(fill.providerCells[slot] == info.getReturnValueJ(), "provider cell");
         } else {
            fill.rememberProviderCell(this, blockX, blockZ, info.getReturnValueJ());
         }
      }
   }
}
