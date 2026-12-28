package com.wgaccel.mixin.compat;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.wgaccel.gen.CoarseSections;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/**
 * voxyCoarseFar ({@link CoarseSections}): Voxy's renderer refuses to refine a section without children unless it is a top
 * one, and is asked again every frame (it takes 50 requests a frame). Our coarse sections are such: their request is kept
 * open as a top section's, so it is asked once, and answered when the section gets children.
 */
@Pseudo
@Mixin(targets = "me.cortex.voxy.client.core.rendering.hierachical.NodeManager", remap = false)
public abstract class VoxyCoarseNodesMixin {
   @ModifyExpressionValue(method = "makeLeafChildRequest", at = @At(value = "INVOKE", target = "Lit/unimi/dsi/fastutil/longs/LongOpenHashSet;contains(J)Z"),
      remap = false, require = 0)
   private boolean wgaccel$keepOpen(boolean topLevel) {
      return topLevel || CoarseSections.used();
   }

   /** Its warning "Request result with child existence of 0", once for each coarse section drawn: silent once there are any. */
   @WrapWithCondition(method = "finishRequest(ILme/cortex/voxy/client/core/rendering/hierachical/NodeChildRequest;)V",
      at = @At(value = "INVOKE", target = "Lme/cortex/voxy/common/Logger;warn([Ljava/lang/Object;)V"), remap = false, require = 0)
   private boolean wgaccel$childless(Object[] message) {
      return !CoarseSections.used();
   }
}
