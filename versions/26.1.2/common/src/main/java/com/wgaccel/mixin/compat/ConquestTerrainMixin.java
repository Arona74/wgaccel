package com.wgaccel.mixin.compat;

import com.wgaccel.gen.TileColumns;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Conquest ReTerraForged's terrain (obfuscated; this is EA-5's name): the last step of a column's cell, its climate, both
 * for a tile and for one column. Its landform and height are noted there ({@link TileColumns}). Optional: another
 * version, other names, nothing noted.
 */
@Pseudo
@Mixin(targets = "conquest.reterraforged.world.worldgen.a.e.a")
public abstract class ConquestTerrainMixin {
   @Inject(method = "b(Lconquest/reterraforged/world/worldgen/a/a;FFZ)V", at = @At("TAIL"), require = 0, remap = false)
   private void wgaccel$noted(@Coerce Object cell, float x, float z, boolean climate, CallbackInfo info) {
      TileColumns.cell(this, cell, x, z, climate);
   }
}
