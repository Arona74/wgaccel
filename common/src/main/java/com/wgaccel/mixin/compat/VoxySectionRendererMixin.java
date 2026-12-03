package com.wgaccel.mixin.compat;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The LOD view ({@link com.wgaccel.gen.LodView}): its uniform and texture set each time Voxy binds its terrain buffers,
 * its program bound, just before it draws (opaque and translucent).
 */
@Pseudo
@Mixin(targets = "me.cortex.voxy.client.core.rendering.section.backend.mdic.MDICSectionRenderer")
public abstract class VoxySectionRendererMixin {
   @Inject(method = "bindRenderingBuffers", at = @At("TAIL"), remap = false, require = 0)
   private void wgaccel$lodView(CallbackInfo info) {
      com.wgaccel.client.LodViewRender.bind();
   }
}
