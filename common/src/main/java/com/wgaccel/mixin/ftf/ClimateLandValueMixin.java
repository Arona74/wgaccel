package com.wgaccel.mixin.ftf;

import com.wgaccel.ftf.FtfLandValues;
import etcodehome.freeterraforged.world.worldgen.cell.continent.Continent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * FreeTerraForged's climate: the land value at the biome cell's centre kept per thread ({@link FtfLandValues}, config
 * ftfLandValues). A @Redirect (no Operation object per call: this runs for every column). The call is in apply in every
 * supported version (1.0.0010: the 6-argument one; later: the 7-argument one).
 */
@Pseudo
@Mixin(targets = "etcodehome.freeterraforged.world.worldgen.cell.climate.ClimateModule")
public abstract class ClimateLandValueMixin {
   // Both descriptors named: a bare "apply" picks the first overload only (the 5-argument one, which only passes on).
   @Redirect(method = {"apply(Letcodehome/freeterraforged/world/worldgen/cell/Cell;FFFFZ)V",
      "apply(Letcodehome/freeterraforged/world/worldgen/cell/Cell;FFFFZZ)V"}, require = 0, at = @At(value = "INVOKE",
      target = "Letcodehome/freeterraforged/world/worldgen/cell/continent/Continent;getLandValue(FF)F"))
   private float wgaccel$landValue(Continent continent, float x, float z) {
      return FtfLandValues.landValue(continent, x, z);
   }
}
