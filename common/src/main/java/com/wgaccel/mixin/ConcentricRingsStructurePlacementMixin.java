package com.wgaccel.mixin;

import com.wgaccel.gen.StrongholdRings;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Whether a chunk holds a stronghold, answered without waiting for all of them ({@link StrongholdRings}). */
@Mixin(ConcentricRingsStructurePlacement.class)
public abstract class ConcentricRingsStructurePlacementMixin {
   @Inject(method = "isPlacementChunk", at = @At("HEAD"), cancellable = true)
   private void wgaccel$holds(ChunkGeneratorStructureState state, int x, int z, CallbackInfoReturnable<Boolean> answer) {
      Boolean holds = ((StrongholdRings.State)state).wgaccel$holds((ConcentricRingsStructurePlacement)(Object)this, x, z);
      if (holds != null) {
         answer.setReturnValue(holds);
      }
   }
}
