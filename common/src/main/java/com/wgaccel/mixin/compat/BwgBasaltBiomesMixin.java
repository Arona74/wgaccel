package com.wgaccel.mixin.compat;

import com.wgaccel.gen.BwgBiomes;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** Oh The Biomes We've Gone's basalt barrera look for their biome once per biome cell ({@link BwgBiomes}). */
@Pseudo
@Mixin(targets = "net.potionstudios.biomeswevegone.world.level.levelgen.customterrain.BasaltBarreraExtension", remap = false)
public abstract class BwgBasaltBiomesMixin {
   @ModifyVariable(method = "runBasaltBarreraExtension", at = @At("HEAD"), argsOnly = true, remap = false, require = 0)
   private static Function<BlockPos, Holder<Biome>> wgaccel$cells(Function<BlockPos, Holder<Biome>> biomes) {
      return BwgBiomes.next(biomes);
   }
}
