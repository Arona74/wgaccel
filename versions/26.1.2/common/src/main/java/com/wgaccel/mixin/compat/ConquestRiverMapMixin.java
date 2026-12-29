package com.wgaccel.mixin.compat;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.wgaccel.Config;
import com.wgaccel.gen.RiverReach;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;

/**
 * Conquest ReTerraForged's map of a continent's rivers (obfuscated; this is EA-5's name): its search of the rivers near
 * a column, over those of the column's square only ({@link RiverReach}). Optional: another version keeps its own.
 */
@Pseudo
@Mixin(targets = "conquest.reterraforged.world.worldgen.a.c.k")
public abstract class ConquestRiverMapMixin {
   @Unique
   private volatile RiverReach wgaccel$reach;

   @WrapMethod(method = "a(FF[F[F[F[F)Z", require = 0, remap = false)
   private boolean wgaccel$near(float x, float z, float[] first, float[] second, float[] scratch, float[] all, Operation<Boolean> original) {
      if (!RiverReach.on() || !Config.FAST_CONQUEST_LANDFORMS.get()) {
         return original.call(x, z, first, second, scratch, all);
      }

      RiverReach reach = this.wgaccel$reach;
      if (reach == null) {
         reach = RiverReach.of(this);
         if (reach == null) {
            return original.call(x, z, first, second, scratch, all);
         }

         this.wgaccel$reach = reach;
      }

      return reach.near(x, z, first, second, scratch, all, original::call);
   }
}
