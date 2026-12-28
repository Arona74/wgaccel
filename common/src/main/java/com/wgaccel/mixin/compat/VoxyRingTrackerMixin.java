package com.wgaccel.mixin.compat;

import com.wgaccel.gen.VoxyAuto;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Voxy takes up a few of its far tiles (32 x 32 chunks) a frame: with a far horizon thousands wait after joining or a
 * teleport, and land already made shows late. With a long list it takes more of them. From Farland's VoxyRingMixin (MIT:
 * META-INF/licenses/Farland.txt).
 */
@Pseudo
@Mixin(targets = "me.cortex.voxy.client.core.util.RingTracker", remap = false)
public abstract class VoxyRingTrackerMixin {
   private static final int MANY = 1000;
   private static final int A_FRAME = 500;

   @Shadow(remap = false)
   @Final
   private Long2ByteOpenHashMap operations;

   @ModifyVariable(method = "process", at = @At("HEAD"), argsOnly = true, ordinal = 0, remap = false, require = 0)
   private int wgaccel$more(int aFrame) {
      return this.operations.size() < MANY || !VoxyAuto.on() ? aFrame : Math.max(aFrame, A_FRAME);
   }
}
