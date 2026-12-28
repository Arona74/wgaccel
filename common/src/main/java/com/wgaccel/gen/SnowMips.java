package com.wgaccel.gen;

import java.lang.ref.WeakReference;
import java.util.function.IntFunction;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.state.BlockState;

/**
 * voxyKeepSnow: snow layers kept in Voxy's coarser levels. Voxy makes a voxel of a level from the eight under it and keeps
 * the most opaque: the ground, not the thin snow on it, so land under a layer or two of snow turns green or brown a few
 * hundred blocks away. Here a voxel whose top is mostly snow becomes a snow block, once Voxy has made a chunk section's
 * levels and before they go into its world; snowed trees stay leaves. Level 0 (every block) is left as it is.
 */
final class SnowMips {
   private static final int LAYER = 1;
   private static final int FULL = 2;
   private static final int LEAVES = 3;
   private static final int OTHER = 4;
   /** Of a voxel: something in it; its highest block is snow in at least half its columns; something but snow layers in it. */
   private static final int SOME = 1;
   private static final int SNOWY = 2;
   private static final int GROUND = 4;
   /** Its bottom layer has a block in most of its columns (3 of 4 at each level): the voxel under it is ground too. */
   private static final int COVERED = 8;
   private static final long BLOCK_BITS = 0xFFFFFL << 27;
   /** Neo-Voxy: a flat surface kept apart (its block in the low 20 bits, none in its own) until the voxel under it is known. */
   private static final long CARRIER = 1L << 20;
   private static final long CARRIER_BITS = CARRIER << 1;
   private static final ThreadLocal<byte[]> FLAGS = ThreadLocal.withInitial(() -> new byte[4096 + 512 + 64 + 8 + 1]);

   private final WeakReference<Object> engine;
   private final IntFunction<BlockState> states;
   /** Each block id's kind, 0 not asked yet. */
   private volatile byte[] kinds;
   private final long full;
   private final long carried;
   private final boolean on;

   /**
    * ids: the block ids of 1 to 7 snow layers, 8: a snow block, 0: 8 layers; on: false when snow is kept already; states:
    * a block id's state.
    */
   SnowMips(Object engine, int[] ids, boolean on, IntFunction<BlockState> states) {
      this.states = states;
      this.engine = new WeakReference<>(engine);
      int highest = 0;
      for (int id : ids) {
         highest = Math.max(highest, id);
      }

      byte[] kinds = new byte[Math.max(1024, highest + 1)];
      for (int i = 0; i < ids.length; i++) {
         kinds[ids[i]] = (byte)(i == 8 ? FULL : LAYER);
      }

      kinds[0] = OTHER;
      this.kinds = kinds;

      this.full = (long)ids[8] << 27;
      this.carried = CARRIER | ids[8];
      this.on = on;
   }

   boolean of(Object engine) {
      return this.engine.refersTo(engine);
   }

   static int block(long id) {
      return (int)(id >>> 27) & 0xFFFFF;
   }

   private int kind(int block) {
      byte[] kinds = this.kinds;
      int kind = block < kinds.length ? kinds[block] : 0;
      return kind != 0 ? kind : this.ask(block);
   }

   private synchronized int ask(int block) {
      byte[] kinds = this.kinds;
      if (block >= kinds.length) {
         kinds = java.util.Arrays.copyOf(kinds, Math.max(block + 1, kinds.length * 2));
      }

      BlockState state = this.states.apply(block);
      kinds[block] = (byte)(state != null && state.is(BlockTags.LEAVES) ? LEAVES : OTHER);
      this.kinds = kinds;
      return kinds[block];
   }

   /** A chunk section's ids, its 4,096 blocks (y << 8 | z << 4 | x) then its levels 1 to 4 in the same order. */
   void keep(long[] data) {
      if (!this.on) {
         return;
      }

      int first = 0;
      while (first < 4096 && this.kind(block(data[first])) != LAYER) {
         first++;
      }

      if (first == 4096) {
         return;
      }

      byte[] flags = FLAGS.get();
      for (int i = 0; i < 4096; i++) {
         int block = block(data[i]);
         int kind = this.kind(block);
         flags[i] = (byte)(block == 0 ? 0 : kind == LAYER ? SOME | SNOWY | COVERED : kind == FULL ? SOME | SNOWY | GROUND | COVERED
            : kind == LEAVES ? SOME : SOME | GROUND | COVERED);
      }

      int from = 0;
      int to = 4096;
      for (int lvl = 1; lvl <= 4; lvl++) {
         int bits = 4 - lvl;
         int side = 1 << bits;
         int below = bits + 1;
         for (int y = 0; y < side; y++) {
            for (int z = 0; z < side; z++) {
               for (int x = 0; x < side; x++) {
                  int child = from + (y << 1 << 2 * below | z << 1 << below | x << 1);
                  int any = 0;
                  int columns = 0;
                  int snowy = 0;
                  int covered = 0;
                  for (int c = 0; c < 4; c++) {
                     int low = child + ((c >> 1) << below) + (c & 1);
                     int bottom = flags[low];
                     int top = flags[low + (1 << 2 * below)];
                     int highest = (top & SOME) != 0 ? top : bottom;
                     any |= bottom | top;
                     covered += bottom >> 3 & 1;
                     columns += highest & SOME;
                     snowy += highest >> 1 & 1;
                  }

                  boolean snow = columns > 0 && snowy * 2 >= columns;
                  int at = y << 2 * bits | z << bits | x;
                  flags[to + at] = (byte)(any & (SOME | GROUND) | (snow ? SNOWY : 0) | (covered >= 3 ? COVERED : 0));
                  this.voxel(data, to + at, y > 0 ? to + at - (1 << 2 * bits) : -1, flags[to + at]);
               }
            }
         }

         from = to;
         to += 1 << 3 * bits;
      }
   }

   /** The voxel at (the one under it at under, -1: in another section), as Voxy made it, from what is in it. */
   private void voxel(long[] data, int at, int under, int flags) {
      long id = data[at];
      if ((id & CARRIER) != 0) {
         // It goes on the voxel under it, in another section.
         if ((flags & SNOWY) != 0) {
            data[at] = id & -CARRIER_BITS | this.carried;
         }

         return;
      }

      int block = block(id);
      int kind = this.kind(block);
      if (block != 0) {
         if ((flags & GROUND) != 0 && (kind == LAYER || kind == OTHER && (flags & SNOWY) != 0)) {
            data[at] = id & ~BLOCK_BITS | this.full;
         }
      } else if ((flags & SNOWY) != 0) {
         // Left out though something is in it (Neo-Voxy, under half its blocks): what shows is the ground under it.
         if (under < 0) {
            // Only where the section below ends in ground: Neo-Voxy draws a surface over air as a whole voxel (white
            // plates in the air beside snowy slopes, 16 blocks wide at level 4).
            if ((flags & COVERED) != 0) {
               data[at] = id | this.carried;
            }
         } else if (this.kind(block(data[under])) == OTHER && block(data[under]) != 0) {
            data[under] = data[under] & ~BLOCK_BITS | this.full;
         }
      }
   }
}
