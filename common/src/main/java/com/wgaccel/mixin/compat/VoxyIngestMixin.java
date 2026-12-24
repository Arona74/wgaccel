package com.wgaccel.mixin.compat;

import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The server's chunks Voxy takes without a player seeing them, for the Voxy LOD generator (it leaves them alone): those
 * Chunky generates (Voxy's own Chunky hook on Fabric, Roxy's on NeoForge) and Voxy World Gen V2's all come through here.
 */
@Pseudo
@Mixin(targets = "me.cortex.voxy.common.world.service.VoxelIngestService", remap = false)
public abstract class VoxyIngestMixin {
   @Inject(method = "tryAutoIngestChunk", at = @At("RETURN"), remap = false, require = 0)
   private static void wgaccel$ingested(LevelChunk chunk, CallbackInfoReturnable<Boolean> info) {
      if (info.getReturnValueZ()) {
         com.wgaccel.gen.VoxyAuto.ingested(chunk);
      }
   }
}
