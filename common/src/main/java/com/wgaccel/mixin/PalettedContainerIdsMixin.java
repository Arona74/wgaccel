package com.wgaccel.mixin;

import com.wgaccel.gen.SectionIds;
import net.minecraft.util.BitStorage;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/** A container's storage and palette, for {@link SectionIds}. */
@Mixin(PalettedContainer.class)
public abstract class PalettedContainerIdsMixin<T> implements SectionIds.Held<T> {
   @Shadow
   private volatile PalettedContainer.Data<T> data;

   @Override
   public BitStorage wgaccel$storage() {
      return this.data.storage();
   }

   @Override
   public Palette<T> wgaccel$palette() {
      return this.data.palette();
   }
}
