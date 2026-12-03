package com.wgaccel.mixin.compat;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The LOD view ({@link com.wgaccel.gen.LodView}): Voxy's terrain shaders (quads3.vert, quads.frag), as its loader
 * returns them, patched to tint by each chunk's code ({@link com.wgaccel.client.LodViewRender#patch}). Left as they are
 * when their text is not the one expected.
 */
@Pseudo
@Mixin(targets = "me.cortex.voxy.client.core.gl.shader.ShaderLoader")
public abstract class VoxyShaderLoaderMixin {
   @Inject(method = "parse(Ljava/lang/String;)Ljava/lang/String;", at = @At("RETURN"), cancellable = true, remap = false, require = 0)
   private static void wgaccel$lodView(String id, CallbackInfoReturnable<String> info) {
      try {
         String patched = com.wgaccel.client.LodViewRender.patch(id, info.getReturnValue());
         if (patched != null) {
            info.setReturnValue(patched);
         }
      } catch (RuntimeException failure) {
         com.wgaccel.WorldgenAccelerator.LOG.warn("WGA LOD view: Voxy's {} could not be patched", id, failure);
      }
   }
}
