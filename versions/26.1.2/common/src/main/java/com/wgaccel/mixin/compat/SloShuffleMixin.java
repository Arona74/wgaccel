package com.wgaccel.mixin.compat;

import com.wgaccel.gen.JigsawLists;
import java.util.List;
import net.minecraft.util.RandomSource;
import net.minecraft.util.Util;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Structure Layout Optimizer's shuffle of a piece's jigsaws: it reads every jigsaw's selection priority from its NBT,
 * sorts them into one list per priority, shuffles each and copies them back (6% of the generation threads' time in a
 * Conquest world). With a single priority, which is known per template ({@link JigsawLists.Copy}), that is one plain
 * shuffle of the list as it is: the same order from the same random draws.
 */
@Pseudo
@Mixin(targets = "telepathicgrunt.structure_layout_optimizer.utils.GeneralUtils")
public abstract class SloShuffleMixin {
   @Inject(method = "shuffleAndPrioritize(Ljava/util/List;Lnet/minecraft/util/RandomSource;)V", at = @At("HEAD"), cancellable = true, require = 0)
   private static void wgaccel$samePriority(List<?> jigsaws, RandomSource random, CallbackInfo info) {
      if (jigsaws instanceof JigsawLists.Copy<?> copy && copy.samePriority) {
         Util.shuffle(jigsaws, random);
         info.cancel();
      }
   }
}
