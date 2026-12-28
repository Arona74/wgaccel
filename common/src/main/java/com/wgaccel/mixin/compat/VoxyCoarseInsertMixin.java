package com.wgaccel.mixin.compat;

import com.wgaccel.Config;
import com.wgaccel.gen.CoarseSections;
import com.wgaccel.gen.VoxyAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * voxyCoarseFar ({@link CoarseSections}): every chunk section put into Voxy's world (its ingest, imports, ours) comes
 * through here; the coarse sections of ours over it are split first, or the land around it would vanish close up. Snow
 * layers are kept in its coarser levels too (voxyKeepSnow, {@link com.wgaccel.gen.VoxyAccess#keepSnow}).
 */
@Pseudo
@Mixin(targets = "me.cortex.voxy.common.world.WorldUpdater", remap = false)
public abstract class VoxyCoarseInsertMixin {
   @Inject(method = "insertUpdate", at = @At("HEAD"), remap = false, require = 0)
   private static void wgaccel$splitCoarse(@Coerce Object into, @Coerce Object section, CallbackInfo info) {
      if (Config.VOXY_KEEP_SNOW.get()) {
         VoxyAccess.keepSnow(into, section);
      }

      if (CoarseSections.used()) {
         VoxyAccess.insertBegins(into, section);
      }
   }

   @Inject(method = "insertUpdate", at = @At("RETURN"), remap = false, require = 0)
   private static void wgaccel$inserted(@Coerce Object into, @Coerce Object section, CallbackInfo info) {
      CoarseSections.insertEnds();
   }
}
