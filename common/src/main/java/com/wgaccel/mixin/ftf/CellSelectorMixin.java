package com.wgaccel.mixin.ftf;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.wgaccel.Config;
import com.wgaccel.gen.CellChoice;
import com.wgaccel.gen.FastCheck;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;

/**
 * FreeTerraForged's weighted choice per biome region cell (CellRendezvous.Selector: which mod's biome region a place
 * is in): it hashes every choice's name and takes a logarithm for each, asked again for every 4-block cell although the
 * region cells are hundreds of blocks wide (a sixth of the biome step with many biome mods). The answer depends on the
 * region cell alone, so each selector keeps its last ones (config {@code fasterBiomeChoice}); every 4096th is checked.
 */
@Pseudo
@Mixin(targets = "etcodehome.freeterraforged.world.worldgen.runtime.CellRendezvous$Selector")
public abstract class CellSelectorMixin {
   @Unique
   private static final FastCheck wgaccel$CHECK = new FastCheck("fast biome region choice", 4096);
   /** Entries never change once made, so threads share them without locks: a lost one is made again. */
   @Unique
   private final CellChoice[] wgaccel$known = new CellChoice[64];

   @WrapMethod(method = "select")
   private Object wgaccel$select(long cellX, long cellZ, Operation<Object> original) {
      if (!wgaccel$CHECK.on() || !Config.FASTER_BIOME_CHOICE.getAsBoolean()) {
         return original.call(cellX, cellZ);
      }

      int at = (int)(cellX & 7L) << 3 | (int)(cellZ & 7L);
      CellChoice known = this.wgaccel$known[at];
      if (known != null && known.x() == cellX && known.z() == cellZ) {
         return wgaccel$CHECK.sample() ? wgaccel$CHECK.sameValue(known.value(), original.call(cellX, cellZ), cellX + ", " + cellZ) : known.value();
      }

      Object value = original.call(cellX, cellZ);
      this.wgaccel$known[at] = new CellChoice(cellX, cellZ, value);
      return value;
   }
}
