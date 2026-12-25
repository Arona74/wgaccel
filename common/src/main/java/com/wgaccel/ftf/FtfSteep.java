package com.wgaccel.ftf;

import etcodehome.freeterraforged.world.worldgen.FTFRandomState;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.IChunkCellsHolder;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * FreeTerraForged 1.0.0061's steep surface condition (ChunkBoundarySafeSteepCondition.evaluate), a bit per column
 * (t = lx * 16 + lz): inside the chunk vanilla's test, on its border columns the neighbour outside the chunk from the
 * chunk's padded cells (the ground's height difference between the two cells added to the column's own height), or over
 * the three columns at the border when the chunk has no cells.
 */
public final class FtfSteep {
   /** 18 x 18 padded cells (-1 to 16) after the 256 interior ones (ChunkFilterGrid's holder layout). */
   private static final int PADDED_OFFSET = 256;
   private static final int PADDED = 18;
   private static final int HOLDER_LENGTH = PADDED_OFFSET + PADDED * PADDED;

   private FtfSteep() {
   }

   /** Fills the 8 ints from the columns' WORLD_SURFACE_WG heights (raised: how much of them the loop adds, south and east later); false when this is no FreeTerraForged world (vanilla's test). */
   public static boolean fill(ChunkAccess chunk, RandomState random, int[] heights, int[] raised, int[] bits) {
      if (!((Object)random instanceof FTFRandomState ftf)) {
         return false;
      }

      GeneratorContext context = ftf.generatorContext();
      if (context == null) {
         return false;
      }

      Cell[] cells = chunk instanceof IChunkCellsHolder holder ? holder.freeterraforged$getOrCreateChunkCells(context) : null;
      if (cells != null && cells.length < HOLDER_LENGTH) {
         cells = null;
      }

      java.util.Arrays.fill(bits, 0, 8, 0);
      for (int t = 0; t < 256; t++) {
         int lx = t >> 4;
         int lz = t & 15;
         int north;
         int south;
         if (lz > 0 && lz < 15) {
            north = heights[t - 1];
            south = heights[t + 1] - raised[t + 1];
         } else if (cells != null) {
            north = lz == 0 ? outside(context, cells, heights[t], lx, lz, lx, -1) : heights[t - 1];
            south = lz == 15 ? outside(context, cells, heights[t], lx, lz, lx, 16) : heights[t + 1] - raised[t + 1];
         } else {
            north = heights[lx * 16 + (lz == 0 ? 0 : 13)];
            south = lz == 0 ? heights[t + 2] - raised[t + 2] : heights[t];
         }

         boolean steep = south >= north + 4;
         if (!steep) {
            int west;
            int east;
            if (lx > 0 && lx < 15) {
               west = heights[t - 16];
               east = heights[t + 16] - raised[t + 16];
            } else if (cells != null) {
               west = lx == 0 ? outside(context, cells, heights[t], lx, lz, -1, lz) : heights[t - 16];
               east = lx == 15 ? outside(context, cells, heights[t], lx, lz, 16, lz) : heights[t + 16] - raised[t + 16];
            } else {
               west = heights[(lx == 0 ? 0 : 13) * 16 + lz];
               east = lx == 0 ? heights[t + 32] - raised[t + 32] : heights[t];
            }

            steep = west >= east + 4;
         }

         if (steep) {
            bits[t >> 5] |= 1 << (t & 31);
         }
      }

      return true;
   }

   private static int outside(GeneratorContext context, Cell[] cells, int height, int lx, int lz, int nx, int nz) {
      return height + (context.levels.scale(padded(cells, nx, nz).height) - context.levels.scale(padded(cells, lx, lz).height));
   }

   private static Cell padded(Cell[] cells, int x, int z) {
      return cells[PADDED_OFFSET + (z + 1) * PADDED + x + 1];
   }
}
