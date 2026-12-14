package com.wgaccel.mixin.ftf;

import com.wgaccel.ftf.UndergroundSearch;
import etcodehome.freeterraforged.world.worldgen.biome.DeterministicParameterIndex;
import net.minecraft.world.level.biome.Climate;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * FreeTerraForged 1.0.0036+'s underground layout: its original and background tables searched once per quart column
 * ({@link UndergroundSearch}, config ftfColumnSearch). A @Redirect (no Operation object per call: this runs for every
 * underground cell). Applied only from 1.0.0036 (FtfMixinPlugin), where these indexes exist.
 */
@Pseudo
@Mixin(targets = "etcodehome.freeterraforged.world.worldgen.biome.UndergroundBiomeBanding$Layout")
public abstract class UndergroundSearchMixin {
   @Shadow
   @Final
   private Climate.ParameterList<?> original;

   @Shadow
   @Final
   private Climate.ParameterList<?> background;

   @Shadow
   @Final
   private DeterministicParameterIndex<?> originalIndex;

   @Shadow
   @Final
   private DeterministicParameterIndex<?> backgroundIndex;

   @Redirect(method = "findValue(Lnet/minecraft/world/level/biome/Climate$TargetPoint;IIIFLetcodehome/freeterraforged/world/worldgen/biome/UndergroundBiomeBanding$TargetSampler;)Ljava/lang/Object;",
      require = 0, at = @At(value = "INVOKE",
         target = "Letcodehome/freeterraforged/world/worldgen/biome/DeterministicParameterIndex;findValue(Lnet/minecraft/world/level/biome/Climate$TargetPoint;)Ljava/lang/Object;"))
   private Object wgaccel$columnSearch(DeterministicParameterIndex<?> index, Climate.TargetPoint target) {
      Climate.ParameterList<?> list = index == this.originalIndex ? this.original : index == this.backgroundIndex ? this.background : null;
      return UndergroundSearch.find(index, target, list);
   }
}
