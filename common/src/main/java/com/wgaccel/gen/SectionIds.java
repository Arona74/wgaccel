package com.wgaccel.gen;

import net.minecraft.util.BitStorage;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.Palette;

/**
 * A section's blocks read whole: the numbers of its 4,096 blocks unpacked at once, and one question to its palette per
 * number, instead of the palette asked for each block (PalettedContainerIdsMixin). For one thread at a time.
 */
public final class SectionIds {
   private static final ThreadLocal<SectionIds> KEPT = ThreadLocal.withInitial(SectionIds::new);
   private static final int MOST = 512;

   /** By (y * 16 + z) * 16 + x. */
   public final int[] ids = new int[4096];
   private final BlockState[] states = new BlockState[MOST];
   private int size;
   private Palette<BlockState> palette;

   /** PalettedContainer: what it holds now. */
   public interface Held<T> {
      BitStorage wgaccel$storage();

      Palette<T> wgaccel$palette();
   }

   /** The section's numbers, or null when its palette is the game's whole list of blocks (more than 256 in one section). */
   @SuppressWarnings("unchecked")
   public static SectionIds of(LevelChunkSection section) {
      Held<BlockState> held = (Held<BlockState>)(Object)section.getStates();
      Palette<BlockState> palette = held.wgaccel$palette();
      int size = palette.getSize();
      if (size > MOST) {
         return null;
      }

      SectionIds read = KEPT.get();
      java.util.Arrays.fill(read.states, 0, size, null);
      read.size = size;
      read.palette = palette;
      held.wgaccel$storage().unpack(read.ids);
      return read;
   }

   public int size() {
      return this.size;
   }

   public BlockState state(int id) {
      BlockState state = this.states[id];
      if (state == null) {
         state = this.palette.valueFor(id);
         this.states[id] = state;
      }

      return state;
   }
}
