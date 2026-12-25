package com.wgaccel.mixin.ftf;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.wgaccel.gen.GpuSurface;
import com.wgaccel.gen.SurfaceProbe;
import com.wgaccel.gen.SurfaceTap;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.SurfaceSystem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * FreeTerraForged 1.0.0060 makes its worlds' surface with its own column loop, started and ended at buildSurface's head:
 * mixin/SurfaceSystemProbeMixin's wrap still goes around it, but its places inside the game's loop are never reached.
 * The same ones here, in FreeTerraForged's loop. The priority is above its mixin's (1000), whose merged method this changes.
 */
@Mixin(value = SurfaceSystem.class, priority = 1500)
public abstract class FastBuildSurfaceMixin {
   @WrapOperation(method = "freeterraforged$fastBuildSurface", remap = false, at = @At(value = "INVOKE", remap = true,
      target = "Lnet/minecraft/world/level/levelgen/SurfaceRules$RuleSource;apply(Ljava/lang/Object;)Ljava/lang/Object;"))
   private Object wgaccel$ruleTree(SurfaceRules.RuleSource rules, Object context, Operation<Object> original) {
      long start = SurfaceProbe.beforeRules();
      Object made = original.call(rules, context);
      SurfaceProbe.rulesMade(start);
      SurfaceTap.built(context, made);
      GpuSurface.rulesMade();
      return made;
   }

   /** In a chunk written from the GPU: the column's height from before the writes, for the eroded badlands and icebergs' tests. */
   @WrapOperation(method = "freeterraforged$fastBuildSurface", remap = false, at = @At(value = "INVOKE", remap = true, ordinal = 0,
      target = "Lnet/minecraft/world/level/chunk/ProtoChunk;getHeight(Lnet/minecraft/world/level/levelgen/Heightmap$Types;II)I"))
   private int wgaccel$columnHeight(ProtoChunk chunk, Heightmap.Types type, int x, int z, Operation<Integer> original) {
      return GpuSurface.skipping(chunk) ? GpuSurface.height(chunk, x, z, false, 0) : original.call(chunk, type, x, z);
   }

   /** And the loop's start below the world: no rows. */
   @WrapOperation(method = "freeterraforged$fastBuildSurface", remap = false, at = @At(value = "INVOKE", remap = true, ordinal = 1,
      target = "Lnet/minecraft/world/level/chunk/ProtoChunk;getHeight(Lnet/minecraft/world/level/levelgen/Heightmap$Types;II)I"))
   private int wgaccel$loopStart(ProtoChunk chunk, Heightmap.Types type, int x, int z, Operation<Integer> original) {
      return GpuSurface.skipping(chunk) ? GpuSurface.height(chunk, x, z, true, 0) : original.call(chunk, type, x, z);
   }

   /** Each rule call's result, for the surface rule check. */
   @ModifyExpressionValue(method = "freeterraforged$fastBuildSurface", remap = false, at = @At(value = "INVOKE", remap = true,
      target = "Lnet/minecraft/world/level/levelgen/SurfaceRules$SurfaceRule;tryApply(III)Lnet/minecraft/world/level/block/state/BlockState;"))
   private BlockState wgaccel$ruleResult(BlockState state) {
      return SurfaceTap.result(state);
   }
}
