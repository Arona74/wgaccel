package com.wgaccel.mixin.ftf;

import com.wgaccel.ftf.FtfClimateGpu;
import com.wgaccel.ftf.FtfLandValues;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.continent.Continent;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * FreeTerraForged's climate (ClimateModule.apply): the land value at the biome cell's centre kept per thread
 * ({@link FtfLandValues}, config ftfLandValues), and the column's four climate noises from the GPU ({@link FtfClimateGpu},
 * config ftfClimateGpu). @Redirects (no Operation object per call: this runs for every column). The calls are in apply
 * in every supported version (1.0.0010: the 6-argument one; later: the 7-argument one); both descriptors are named, as a
 * bare "apply" picks the first overload only (the 5-argument one, which only passes on). From 1.0.0079 there is one apply, of
 * the column alone (no biome regions, no land value).
 */
@Pseudo
@Mixin(targets = "etcodehome.freeterraforged.world.worldgen.cell.climate.ClimateModule")
public abstract class ClimateLandValueMixin {
   @Redirect(method = {"apply(Letcodehome/freeterraforged/world/worldgen/cell/Cell;FFFFZ)V",
      "apply(Letcodehome/freeterraforged/world/worldgen/cell/Cell;FFFFZZ)V"}, require = 0, at = @At(value = "INVOKE",
      target = "Letcodehome/freeterraforged/world/worldgen/cell/continent/Continent;getLandValue(FF)F"))
   private float wgaccel$landValue(Continent continent, float x, float z) {
      return FtfLandValues.landValue(continent, x, z);
   }

   /** 1.0.0010's apply (it always samples the climate); later ones pass on to the 7-argument one. */
   @Inject(method = "apply(Letcodehome/freeterraforged/world/worldgen/cell/Cell;FFFFZ)V", require = 0, at = @At("HEAD"))
   private void wgaccel$enter6(Cell cell, float x, float z, float originalX, float originalZ, boolean mask, CallbackInfo info) {
      FtfClimateGpu.enter(this, x, z, true);
   }

   @Inject(method = "apply(Letcodehome/freeterraforged/world/worldgen/cell/Cell;FFFFZZ)V", require = 0, at = @At("HEAD"))
   private void wgaccel$enter7(Cell cell, float x, float z, float originalX, float originalZ, boolean mask, boolean sampleClimate, CallbackInfo info) {
      FtfClimateGpu.enter(this, x, z, sampleClimate);
   }

   /** 1.0.0079 and later. */
   @Inject(method = "apply(Letcodehome/freeterraforged/world/worldgen/cell/Cell;FFZ)V", require = 0, at = @At("HEAD"))
   private void wgaccel$enter79(Cell cell, float x, float z, boolean sampleClimate, CallbackInfo info) {
      FtfClimateGpu.enter(this, x, z, sampleClimate);
   }

   @Redirect(method = {"apply(Letcodehome/freeterraforged/world/worldgen/cell/Cell;FFFFZ)V",
      "apply(Letcodehome/freeterraforged/world/worldgen/cell/Cell;FFFFZZ)V",
      "apply(Letcodehome/freeterraforged/world/worldgen/cell/Cell;FFZ)V"}, require = 0, at = @At(value = "INVOKE",
      target = "Letcodehome/freeterraforged/world/worldgen/noise/module/Noise;compute(FFI)F"))
   private float wgaccel$noise(Noise noise, float x, float z, int seed) {
      return FtfClimateGpu.compute(this, noise, x, z, seed);
   }
}
