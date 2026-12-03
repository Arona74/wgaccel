package com.wgaccel.gen;

import net.minecraft.core.Holder;
import net.minecraft.util.Mth;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainerRO;

/**
 * A chunk saved finished, as its region file holds it (read by {@link com.wgaccel.platform.Mc#realChunk}): its sections'
 * blocks, biomes and light, and each column's highest block. What {@link VoxyWriter#realChunks} writes as LODs: the
 * chunk itself (trees, structures, what players built), not a stand-in.
 */
public final class RealChunk {
   public final int x;
   public final int z;
   /** The section y of index 0 in the arrays below. */
   public final int minSection;
   /** Each section's blocks (null: none saved, air). */
   public final PalettedContainerRO<BlockState>[] states;
   /** Each section's biomes (null: none saved). */
   public final PalettedContainerRO<Holder<Biome>>[] biomes;
   /** Each section's sky and block light as saved (2,048 bytes, a nibble a block; null: none saved). */
   public final byte[][] sky;
   public final byte[][] block;
   /** Each column's (x + z * 16) highest non-air block, and highest block that blocks motion (the ground under water). */
   public final int[] top = new int[256];
   public final int[] floor = new int[256];
   /** The lowest floor and highest top of the chunk's columns. */
   public int lowest;
   public int highest;

   @SuppressWarnings("unchecked")
   public RealChunk(int x, int z, int minSection, int sections) {
      this.x = x;
      this.z = z;
      this.minSection = minSection;
      this.states = new PalettedContainerRO[sections];
      this.biomes = new PalettedContainerRO[sections];
      this.sky = new byte[sections][];
      this.block = new byte[sections][];
   }

   /** A saved light nibble (index y << 8 | z << 4 | x), or -1 when the array is missing. */
   public static int nibble(byte[] light, int index) {
      return light == null || light.length < 2048 ? -1 : light[index >> 1] >> ((index & 1) << 2) & 15;
   }

   /**
    * The columns' heights from the saved heightmaps (WORLD_SURFACE, OCEAN_FLOOR: the first free y over minY, packed as
    * the game packs them); a heightmap missing or of another size: the sections scanned from the top instead.
    */
   public void heights(long[] surface, long[] oceanFloor, int minY, int height) {
      int bits = Mth.ceillog2(height + 1);
      boolean fromSurface = unpack(surface, bits, minY, this.top);
      boolean fromFloor = unpack(oceanFloor, bits, minY, this.floor);
      if (!fromSurface || !fromFloor) {
         this.scan(!fromSurface, !fromFloor);
      }

      this.lowest = Integer.MAX_VALUE;
      this.highest = Integer.MIN_VALUE;
      for (int col = 0; col < 256; col++) {
         this.lowest = Math.min(this.lowest, this.floor[col]);
         this.highest = Math.max(this.highest, this.top[col]);
      }
   }

   private static boolean unpack(long[] packed, int bits, int minY, int[] into) {
      if (packed == null || packed.length != (256 + 64 / bits - 1) / (64 / bits)) {
         return false;
      }

      SimpleBitStorage storage = new SimpleBitStorage(bits, 256, packed);
      for (int col = 0; col < 256; col++) {
         into[col] = storage.get(col) + minY - 1;
      }

      return true;
   }

   /** Heights found by looking down each column (the top: any block; the floor: one that blocks motion). */
   @SuppressWarnings("deprecation")
   private void scan(boolean top, boolean floor) {
      int bottom = this.minSection * 16 - 1;
      for (int col = 0; col < 256; col++) {
         if (top) {
            this.top[col] = bottom;
         }

         if (floor) {
            this.floor[col] = bottom;
         }
      }

      for (int col = 0; col < 256; col++) {
         int cx = col & 15;
         int cz = col >> 4;
         boolean needTop = top;
         boolean needFloor = floor;
         for (int s = this.states.length - 1; s >= 0 && (needTop || needFloor); s--) {
            PalettedContainerRO<BlockState> states = this.states[s];
            if (states == null) {
               continue;
            }

            for (int ly = 15; ly >= 0 && (needTop || needFloor); ly--) {
               BlockState state = states.get(cx, ly, cz);
               int y = (this.minSection + s) * 16 + ly;
               if (needTop && !state.isAir()) {
                  this.top[col] = y;
                  needTop = false;
               }

               if (needFloor && state.blocksMotion()) {
                  this.floor[col] = y;
                  needFloor = false;
               }
            }
         }
      }
   }
}
