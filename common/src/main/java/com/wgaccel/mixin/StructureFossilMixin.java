package com.wgaccel.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.wgaccel.gen.FossilBiomes;
import java.util.Optional;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.structures.NetherFossilStructure;
import org.spongepowered.asm.mixin.Mixin;

/** Whether a compared fossil try started ({@link FossilBiomes}). */
@Mixin(Structure.class)
public abstract class StructureFossilMixin {
   @WrapMethod(method = "findValidGenerationPoint")
   private Optional<Structure.GenerationStub> wgaccel$found(Structure.GenerationContext context, Operation<Optional<Structure.GenerationStub>> original) {
      Optional<Structure.GenerationStub> found = original.call(context);
      if ((Object)this instanceof NetherFossilStructure) {
         FossilBiomes.done(found.isPresent(), context.chunkPos());
      }

      return found;
   }
}
