package com.wgaccel.mixin;

import com.wgaccel.gen.SandboxPlacing;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.EmptyLevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Features and structures run for the LODs get no chunk of the real world: what they place goes on a stand-in level, but
 * a swamp hut's cat asks its real one whether it is in a hut. That made real chunks far away, and the LOD thread waited
 * for the server thread, which waits for the LOD threads when the world closes: "Saving world" for ever (2 Jan 2027).
 */
@Mixin(ServerChunkCache.class)
public abstract class ServerChunkCacheMixin {
   @Shadow
   @Final
   ServerLevel level;

   @Inject(method = "getChunk(IILnet/minecraft/world/level/chunk/status/ChunkStatus;Z)Lnet/minecraft/world/level/chunk/ChunkAccess;",
      at = @At("HEAD"), cancellable = true)
   private void wgaccel$noneForLods(int x, int z, ChunkStatus status, boolean load, CallbackInfoReturnable<ChunkAccess> result) {
      if (SandboxPlacing.active()) {
         result.setReturnValue(load ? new EmptyLevelChunk(this.level, new ChunkPos(x, z),
            this.level.getChunkSource().getGenerator().getBiomeSource().possibleBiomes().iterator().next()) : null);
      }
   }
}
