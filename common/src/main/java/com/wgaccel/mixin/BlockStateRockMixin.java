package com.wgaccel.mixin;

import com.wgaccel.gen.RockWrites;
import net.minecraft.world.level.block.state.BlockBehaviour;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** Whether a block state is a plain rock, kept on it for {@link RockWrites}. */
@Mixin(BlockBehaviour.BlockStateBase.class)
public abstract class BlockStateRockMixin implements RockWrites.Known {
   @Unique
   private byte wgaccel$rock;

   @Override
   public byte wgaccel$rock() {
      return this.wgaccel$rock;
   }

   @Override
   public void wgaccel$rock(byte rock) {
      this.wgaccel$rock = rock;
   }
}
