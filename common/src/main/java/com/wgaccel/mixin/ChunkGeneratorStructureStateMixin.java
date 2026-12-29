package com.wgaccel.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.wgaccel.gen.StrongholdRings;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import net.minecraft.core.Holder;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Strongholds placed when they are asked for ({@link StrongholdRings}). */
@Mixin(ChunkGeneratorStructureState.class)
public abstract class ChunkGeneratorStructureStateMixin implements StrongholdRings.State {
   @Shadow @Final private long concentricRingsSeed;
   @Unique private final Map<ConcentricRingsStructurePlacement, StrongholdRings> wgaccel$rings = new ConcurrentHashMap<>();

   @Shadow public abstract void ensureStructuresGenerated();

   @WrapMethod(method = "generateRingPositions", require = 0)
   private CompletableFuture<List<ChunkPos>> wgaccel$rings(Holder<StructureSet> set, ConcentricRingsStructurePlacement placement,
         Operation<CompletableFuture<List<ChunkPos>>> original) {
      StrongholdRings rings = placement.count() == 0 ? null : StrongholdRings.begin();
      CompletableFuture<List<ChunkPos>> made;
      try {
         made = original.call(set, placement);
      } finally {
         StrongholdRings.abandon();
      }

      if (rings != null) {
         this.wgaccel$rings.put(placement, rings);
         rings.end(placement, this.concentricRingsSeed);
      }

      return made.whenComplete((positions, failure) -> StrongholdRings.report(positions));
   }

   @WrapOperation(method = "generateRingPositions", require = 0, at = @At(value = "INVOKE",
      target = "Ljava/util/concurrent/CompletableFuture;supplyAsync(Ljava/util/function/Supplier;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;"))
   private CompletableFuture<ChunkPos> wgaccel$keep(Supplier<ChunkPos> work, Executor executor, Operation<CompletableFuture<ChunkPos>> original) {
      CompletableFuture<ChunkPos> kept = StrongholdRings.keep(work, executor);
      return kept != null ? kept : original.call(work, executor);
   }

   @Inject(method = "getRingPositionsFor", at = @At("HEAD"))
   private void wgaccel$wholeList(ConcentricRingsStructurePlacement placement, CallbackInfoReturnable<List<ChunkPos>> done) {
      this.ensureStructuresGenerated();
      StrongholdRings rings = this.wgaccel$rings.get(placement);
      if (rings != null) {
         rings.startAll();
      }
   }

   @Override
   public Boolean wgaccel$holds(ConcentricRingsStructurePlacement placement, int x, int z) {
      this.ensureStructuresGenerated();
      StrongholdRings rings = this.wgaccel$rings.get(placement);
      return rings == null ? null : rings.holds(x, z);
   }
}
