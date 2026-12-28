package com.wgaccel.mixin.ftf;

import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** T1: the block column FreeTerraForged's heightmap is working on, for the populators' GPU lookups. */
@Pseudo
@Mixin(targets = "etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap")
public abstract class TileNoiseHeightmapMixin {
   /** voxyHorizon's columns: no rivers (their network is made per continent touched). */
   @Inject(method = "apply(Letcodehome/freeterraforged/world/worldgen/cell/Cell;FFZ)V", at = @At("HEAD"), cancellable = true)
   private void wgaccel$dry(Cell cell, float x, float z, boolean climate, CallbackInfo info) {
      if (com.wgaccel.ftf.FtfHorizon.dry((etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap)(Object)this, cell, x, z, climate)) {
         info.cancel();
      }
   }

   @Inject(method = "applyTerrain(Letcodehome/freeterraforged/world/worldgen/cell/Cell;FF)V", at = @At("HEAD"))
   private void wgaccel$enter(Cell cell, float x, float z, CallbackInfo info) {
      com.wgaccel.gen.TileNoise.enter(x, z);
   }

   @Inject(method = "applyTerrain(Letcodehome/freeterraforged/world/worldgen/cell/Cell;FF)V", at = @At("RETURN"))
   private void wgaccel$exit(Cell cell, float x, float z, CallbackInfo info) {
      com.wgaccel.gen.TileNoise.exit();
   }

   /** T2: a raw chunk's column takes its continent and region from the block's dry pass (FtfRawBlocks, config ftfTerrainReuse). */
   @org.spongepowered.asm.mixin.injection.Redirect(method = "applyTerrain(Letcodehome/freeterraforged/world/worldgen/cell/Cell;FF)V", require = 0,
      at = @At(value = "INVOKE", target = "Letcodehome/freeterraforged/world/worldgen/cell/continent/Continent;apply(Letcodehome/freeterraforged/world/worldgen/cell/Cell;FF)V"))
   private void wgaccel$continent(etcodehome.freeterraforged.world.worldgen.cell.continent.Continent continent, Cell cell, float x, float z) {
      if (!com.wgaccel.ftf.FtfRawBlocks.reused(cell, x, z)) {
         continent.apply(cell, x, z);
      }
   }

   @org.spongepowered.asm.mixin.injection.Redirect(method = "applyTerrain(Letcodehome/freeterraforged/world/worldgen/cell/Cell;FF)V", require = 0,
      at = @At(value = "INVOKE", target = "Letcodehome/freeterraforged/world/worldgen/cell/CellPopulator;apply(Letcodehome/freeterraforged/world/worldgen/cell/Cell;FF)V",
         ordinal = 0))
   private void wgaccel$region(etcodehome.freeterraforged.world.worldgen.cell.CellPopulator region, Cell cell, float x, float z) {
      com.wgaccel.ftf.FtfRawBlocks.region(region, cell, x, z);
   }
}
