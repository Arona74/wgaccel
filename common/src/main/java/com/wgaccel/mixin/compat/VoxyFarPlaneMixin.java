package com.wgaccel.mixin.compat;

import com.wgaccel.gen.VoxyHorizon;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/** Voxy cuts its land 48,000 blocks away (3,000 chunks): further when its render distance is set further (voxyHorizon). */
@Pseudo
@Mixin(targets = "me.cortex.voxy.client.core.VoxyRenderSystem", remap = false)
public abstract class VoxyFarPlaneMixin {
   @ModifyConstant(method = "computeProjectionMat", constant = @Constant(floatValue = 48000.0F), remap = false, require = 0)
   private static float wgaccel$far(float far) {
      // A section more all around (Voxy draws a circle's edge whole), and as much again for the height looked from.
      return Math.max(far, (VoxyHorizon.sections() + 2.0F) * 512.0F + 1024.0F);
   }
}
