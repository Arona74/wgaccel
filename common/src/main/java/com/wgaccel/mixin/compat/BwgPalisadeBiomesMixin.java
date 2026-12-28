package com.wgaccel.mixin.compat;

import com.llamalad7.mixinextras.sugar.Local;
import com.wgaccel.gen.BwgBiomes;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** Oh The Biomes We've Gone 2.7.0's palisade grove, its first step, look for their biome once per biome cell ({@link BwgBiomes}). */
@Pseudo
@Mixin(targets = "net.potionstudios.biomeswevegone.world.level.levelgen.customterrain.PalisadeGroveExtension", remap = false)
public abstract class BwgPalisadeBiomesMixin {
   @ModifyVariable(method = "runPalisadeGroveExtension", at = @At("HEAD"), argsOnly = true, remap = false, require = 0)
   private static Function<BlockPos, Holder<Biome>> wgaccel$cells(Function<BlockPos, Holder<Biome>> biomes, @Local(argsOnly = true) long worldSeed) {
      return BwgBiomes.begin(biomes, worldSeed);
   }
}
