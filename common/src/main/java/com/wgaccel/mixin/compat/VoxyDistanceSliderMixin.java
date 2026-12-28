package com.wgaccel.mixin.compat;

import com.wgaccel.gen.VoxyHorizon;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/** Voxy's render distance slider to 4,096 chunks instead of 2,048 with voxyHorizon past that ({@link VoxyHorizon#further}). */
@Pseudo
@Mixin(targets = "me.cortex.voxy.client.config.VoxyConfigMenu", remap = false)
public abstract class VoxyDistanceSliderMixin {
   @ModifyConstant(method = "registerConfigLate", constant = @Constant(intValue = 1024), remap = false, require = 0)
   private int wgaccel$further(int end) {
      return VoxyHorizon.further() ? end * 2 : end;
   }
}
