package com.wgaccel.mixin;

import com.wgaccel.Config;
import net.minecraft.util.BitStorage;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.SingleValuePalette;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A section of one block getting its second one: the game copies the first block into the new storage 4,096 times (2.8% of
 * the generation threads' time in a FreeTerraForged world). Its number in the new palette is asked once, and when that is
 * 0 the new storage, still all zeros, already holds it. (Growing from a palette of more blocks the same way: tried 29 Dec
 * 2026, no gain.)
 */
@Mixin(targets = "net.minecraft.world.level.chunk.PalettedContainer$Data")
public abstract class PalettedContainerDataMixin<T> {
   @Shadow
   @Final
   private BitStorage storage;
   @Shadow
   @Final
   private Palette<T> palette;

   @Inject(method = "copyFrom", at = @At("HEAD"), cancellable = true)
   private void wgaccel$oneValue(Palette<T> from, BitStorage fromStorage, CallbackInfo info) {
      if (!(from instanceof SingleValuePalette) || fromStorage == this.storage || this.palette instanceof SingleValuePalette || !Config.FAST_REGION_SECTIONS.get()) {
         return;
      }

      for (long word : this.storage.getRaw()) {
         if (word != 0L) {
            return;
         }
      }

      // The game's loop would ask this first as well, and get the same answer for every block.
      if (this.palette.idFor(from.valueFor(0), net.minecraft.world.level.chunk.PaletteResize.noResizeExpected()) == 0) {
         info.cancel();
      }
   }
}
