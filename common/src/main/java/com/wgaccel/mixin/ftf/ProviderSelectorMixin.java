package com.wgaccel.mixin.ftf;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.wgaccel.Config;
import com.wgaccel.gen.CellChoice;
import com.wgaccel.gen.FastCheck;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenPlans;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;

/**
 * FreeTerraForged's choice of the biome provider (TerraBlender region, mod or the game's own table) of a biome region
 * cell: as costly as {@link CellSelectorMixin}'s and kept the same way (config {@code fasterBiomeChoice}).
 */
@Pseudo
@Mixin(targets = "etcodehome.freeterraforged.world.worldgen.runtime.WeightedRendezvous$Selector")
public abstract class ProviderSelectorMixin {
   @Unique
   private static final FastCheck wgaccel$CHECK = new FastCheck("fast biome provider choice", 4096);
   /** Entries never change once made, so threads share them without locks: a lost one is made again. */
   @Unique
   private final CellChoice[] wgaccel$known = new CellChoice[64];

   @WrapMethod(method = "select")
   private WorldgenPlans.ProviderDomain wgaccel$select(long cellX, long cellZ, Operation<WorldgenPlans.ProviderDomain> original) {
      if (!wgaccel$CHECK.on() || !Config.FASTER_BIOME_CHOICE.getAsBoolean()) {
         return original.call(cellX, cellZ);
      }

      int at = (int)(cellX & 7L) << 3 | (int)(cellZ & 7L);
      CellChoice known = this.wgaccel$known[at];
      if (known != null && known.x() == cellX && known.z() == cellZ) {
         WorldgenPlans.ProviderDomain kept = (WorldgenPlans.ProviderDomain)known.value();
         return wgaccel$CHECK.sample() ? wgaccel$CHECK.sameValue(kept, original.call(cellX, cellZ), cellX + ", " + cellZ) : kept;
      }

      WorldgenPlans.ProviderDomain value = original.call(cellX, cellZ);
      this.wgaccel$known[at] = new CellChoice(cellX, cellZ, value);
      return value;
   }
}
