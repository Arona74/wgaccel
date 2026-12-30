package com.wgaccel.mixin.compat;

import com.wgaccel.Config;
import com.wgaccel.gen.Continents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/**
 * Conquest ReTerraForged's rivers and relief (obfuscated; this is EA-5's name) are worked out a whole continent at once,
 * some 5 s each, and only the last 16 are kept, islands of a few ms among them: more of them here ({@link Continents}).
 * Optional: another version keeps its own.
 */
@Pseudo
@Mixin(targets = "conquest.reterraforged.world.worldgen.a.c.h")
public abstract class ConquestContinentsMixin {
   @ModifyConstant(method = "a(Ljava/util/Map;Ljava/lang/ThreadLocal;IILjava/util/function/Supplier;)Ljava/lang/Object;", constant = @Constant(intValue = 16), require = 0, remap = false)
   private int wgaccel$kept(int kept) {
      return Config.FAST_CONQUEST_LANDFORMS.get() ? Continents.kept(kept) : kept;
   }
}
