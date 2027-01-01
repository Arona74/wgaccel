package com.wgaccel.gen;

import com.wgaccel.WorldgenAccelerator;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantLock;

/**
 * voxyCoarseFar (prototype): the far rings' chunks put into Voxy's coarse levels only (level 1: a voxel of 2 blocks, level
 * 2: 4...), instead of every block at level 0 with Voxy working out the levels above.
 *
 * <p>Voxy's world is a tree: a world section is 32^3 voxels of 2^level blocks, with a mask of its eight children (the
 * sections one level finer) that hold blocks. Voxy itself always has the finer data, so what it draws of a refined
 * section is its children only. A <em>coarse leaf</em> is a section with blocks and no children: ours. The rules kept:
 *
 * <ul>
 *   <li>A chunk is written at the ring's level only where the sections there have no children; else it goes in block by
 *   block as before ({@link #write} returns false).
 *   <li>Before anything is inserted at level 0 (a real chunk, a near ring's, an import: all through Voxy's insertUpdate,
 *   {@link com.wgaccel.mixin.compat.VoxyCoarseInsertMixin}), the coarse leaves over it are split ({@link #split}): each
 *   of a leaf's eighths with blocks becomes a child, its voxels doubled. So a section with children has all of them, and
 *   refining it never opens a hole.
 *   <li>Both under one lock per level-4 column (32 x 32 chunks: every level of a chunk is inside one).
 * </ul>
 */
public final class CoarseSections {
   /** What is asked of Voxy's world engine and its sections ({@link VoxyAccess}). */
   public interface Engine {
      /** World section (lvl, x, y, z), a reference taken (all air when Voxy has none). */
      Object acquire(int lvl, int x, int y, int z);

      void release(Object section);

      /** Its 32^3 ids, index y << 10 | z << 5 | x. */
      long[] data(Object section);

      /** The same to read only (until this thread's next call): a section of one block all over may have no ids of its own yet. */
      default long[] read(Object section) {
         return this.data(section);
      }

      /** The mask of its children with blocks: bit x | z << 1 | y << 2. */
      int children(Object section);

      void children(Object section, int mask);

      /** Level 0: this many more blocks in it, and its mask from its count. */
      void addBlocks(Object section, int count);

      /** To be saved and drawn again: its voxels (its neighbours' faces too), its mask. */
      void changed(Object section, boolean voxels, boolean mask);
   }

   /** One chunk's columns, index z << 4 | x, as {@link VoxyWriter} has them (ids of blocks, not packed). */
   public static final class Columns {
      public int[] ground;
      public int[] surface;
      public int[] fluid;
      public int[] biome;
      public byte[] snow;
      public boolean[] ice;
      /** layers[column * depth + k]: the block k under the ground's top; below: what lies under those. */
      public int[] layers;
      public int depth;
      public int[] below;
      /** Blocks over the ground by section (y >> 4), index y << 8 | z << 4 | x, 0 none; the highest one's y. */
      public Map<Integer, int[]> above;
      public int aboveTop = Integer.MIN_VALUE;
      public int snowBlock;
      public int iceBlock;
      /** voxyStepSides. */
      public boolean stepSides;
      /** Blocks to reach down to (the lowest ground around). */
      public int bottom;
      public int minY;
      /** The first y over the world. */
      public int maxY;
   }

   public static final int TOP = 4;
   private static final long AIR = VoxyAccess.air(15);
   private static final long BLOCK_BITS = 0xFFFFFL << 27;
   private static final ReentrantLock[] LOCKS = new ReentrantLock[256];
   /** Kept once any coarse section was written on this game: Voxy's worlds may hold some from then on. */
   private static final String MARK = "wgaccel-voxy-coarse.txt";
   private static volatile Boolean used;
   /** The lock an insertUpdate holds on this thread (let go at its next one when Voxy threw). */
   private static final ThreadLocal<ReentrantLock> INSERTING = new ThreadLocal<>();
   private static volatile boolean waitLogged;
   public static final LongAdder SPLITS = new LongAdder();

   static {
      for (int i = 0; i < LOCKS.length; i++) {
         LOCKS[i] = new ReentrantLock();
      }
   }

   private CoarseSections() {
   }

   /** The level a far ring is written at: voxels a sixteenth of its sample spacing (32: 2 blocks, 64: 4, 128: 8, 256: 16). */
   public static int level(int stride) {
      return Math.clamp(Integer.numberOfTrailingZeros(stride) - 4, 1, TOP);
   }

   /** Whether Voxy's worlds on this game may hold coarse leaves (this session or an earlier one). */
   public static boolean used() {
      Boolean known = used;
      if (known == null) {
         try {
            known = java.nio.file.Files.exists(com.wgaccel.platform.Platform.get().configDir().resolve(MARK));
         } catch (RuntimeException outside) {
            known = false;
         }

         used = known;
      }

      return known;
   }

   /** Before the first coarse write: from now on inserts split and Voxy's renderer takes childless sections. False: not kept. */
   public static synchronized boolean use() {
      if (used()) {
         return true;
      }

      try {
         java.nio.file.Files.writeString(com.wgaccel.platform.Platform.get().configDir().resolve(MARK),
            "Written by Worldgen Accelerator (voxyCoarseFar): some of this game's Voxy worlds hold coarse sections, which it\n"
               + "must split before finer chunks are put over them. Delete this file only together with Voxy's worlds (.voxy).\n");
      } catch (java.io.IOException | RuntimeException failure) {
         WorldgenAccelerator.LOG.warn("WGA Voxy LOD generator: coarse far rings off, their mark could not be written", failure);
         return false;
      }

      used = true;
      return true;
   }

   private static ReentrantLock lock(int chunkX, int chunkZ) {
      int h = (chunkX >> 5) * 0x9E3779B1 ^ (chunkZ >> 5) * 0x85EBCA77;
      return LOCKS[(h ^ h >>> 15) & LOCKS.length - 1];
   }

   // ---- before an insert at level 0 ----

   /** Voxy's insertUpdate begins for chunk section (x, y, z): the column's lock taken, the coarse leaves over it split. */
   public static void insertBegins(Engine engine, int x, int y, int z) {
      insertEnds();
      ReentrantLock lock = lock(x, z);
      try {
         if (!lock.tryLock(10L, TimeUnit.SECONDS)) {
            // Its holder is stuck inside Voxy (its section race): this insert goes on as without us.
            if (!waitLogged) {
               waitLogged = true;
               WorldgenAccelerator.LOG.warn("WGA Voxy LOD generator: a Voxy column stayed locked for 10 s; inserting without splitting its coarse sections");
            }

            return;
         }
      } catch (InterruptedException interrupted) {
         Thread.currentThread().interrupt();
         return;
      }

      INSERTING.set(lock);
      split(engine, x, y, z, 0);
   }

   /** Voxy's insertUpdate returned. */
   public static void insertEnds() {
      ReentrantLock held = INSERTING.get();
      if (held != null) {
         INSERTING.remove();
         held.unlock();
      }
   }

   /** The coarse leaves over chunk section (x, y, z) split down to a level. The column's lock held. */
   static void split(Engine engine, int x, int y, int z, int down) {
      for (int lvl = TOP; lvl > down; lvl--) {
         int sx = x >> lvl + 1;
         int sy = y >> lvl + 1;
         int sz = z >> lvl + 1;
         int path = bit(x >> lvl, y >> lvl, z >> lvl);
         Object section = engine.acquire(lvl, sx, sy, sz);
         try {
            int mask = engine.children(section);
            if (mask == 0) {
               mask = splitLeaf(engine, section, lvl, sx, sy, sz);
            }

            if ((mask & path) == 0) {
               // Nothing of ours there: the finer levels have nothing either.
               return;
            }
         } finally {
            engine.release(section);
         }
      }
   }

   /**
    * The highest chunk section from..to of chunk (cx, cz) Voxy has blocks in, from - 1 when none.
    */
   static int highest(Engine engine, int cx, int cz, int from, int to) {
      int sy = to;
      while (sy >= from) {
         int next = Integer.MIN_VALUE;
         for (int lvl = TOP; lvl >= 0 && next == Integer.MIN_VALUE; lvl--) {
            Object section = engine.acquire(lvl, cx >> lvl + 1, sy >> lvl + 1, cz >> lvl + 1);
            try {
               int mask = lvl == 0 ? 0 : engine.children(section);
               if (mask == 0) {
                  int base = sy >> lvl + 1 << 5;
                  int top = top(engine.read(section), lvl, cx, cz);
                  if (top >= 0 && (base + top + 1 << lvl) - 1 >> 4 >= from) {
                     return Math.min(sy, (base + top + 1 << lvl) - 1 >> 4);
                  }

                  next = (sy >> lvl + 1 << lvl + 1) - 1;
               } else if ((mask & bit(cx >> lvl, sy >> lvl, cz >> lvl)) == 0) {
                  next = (sy >> lvl << lvl) - 1;
               }
            } finally {
               engine.release(section);
            }
         }

         sy = next;
      }

      return from - 1;
   }

   /** The level chunk section (cx, sy, cz) is drawn from at the closest: the first one down without children. */
   static int leaf(Engine engine, int cx, int sy, int cz) {
      for (int lvl = TOP; lvl > 0; lvl--) {
         Object section = engine.acquire(lvl, cx >> lvl + 1, sy >> lvl + 1, cz >> lvl + 1);
         try {
            if (engine.children(section) == 0) {
               return lvl;
            }
         } finally {
            engine.release(section);
         }
      }

      return 0;
   }

   /** Whether a voxel of a section's has a block (not air). */
   static boolean block(long voxel) {
      return (voxel & BLOCK_BITS) != 0;
   }

   /** The highest voxel with a block over chunk (cx, cz) in a section of level lvl, -1 none. */
   private static int top(long[] data, int lvl, int cx, int cz) {
      int n = 16 >> lvl;
      int vx = (cx & (2 << lvl) - 1) * n;
      int vz = (cz & (2 << lvl) - 1) * n;
      for (int y = 31; y >= 0; y--) {
         for (int z = 0; z < n; z++) {
            for (int x = 0; x < n; x++) {
               if ((data[y << 10 | vz + z << 5 | vx + x] & BLOCK_BITS) != 0) {
                  return y;
               }
            }
         }
      }

      return -1;
   }

   private static int splitLeaf(Engine engine, Object section, int lvl, int sx, int sy, int sz) {
      long[] data = engine.read(section);
      int mask = 0;
      for (int o = 0; o < 8; o++) {
         int ox = (o & 1) * 16;
         int oz = (o >> 1 & 1) * 16;
         int oy = (o >> 2) * 16;
         if (!solid(data, ox, oy, oz)) {
            continue;
         }

         Object child = engine.acquire(lvl - 1, sx * 2 + (o & 1), sy * 2 + (o >> 2), sz * 2 + (o >> 1 & 1));
         try {
            long[] into = engine.data(child);
            int blocks = 0;
            for (int y = 0; y < 32; y += 2) {
               int layer = y << 10;
               for (int z = 0; z < 32; z += 2) {
                  int from = oy + (y >> 1) << 10 | oz + (z >> 1) << 5 | ox;
                  int row = layer | z << 5;
                  for (int i = 0; i < 16; i++) {
                     long id = data[from + i];
                     into[row + i * 2] = id;
                     into[row + i * 2 + 1] = id;
                     blocks += (id & BLOCK_BITS) != 0 ? 8 : 0;
                  }

                  System.arraycopy(into, row, into, row + 32, 32);
               }

               System.arraycopy(into, layer, into, layer + 1024, 1024);
            }

            if (lvl == 1) {
               engine.addBlocks(child, blocks);
            }

            engine.changed(child, true, lvl == 1);
         } finally {
            engine.release(child);
         }

         mask |= 1 << o;
      }

      if (mask != 0) {
         // Once all are there: Voxy asks for the children as soon as it knows of them.
         engine.children(section, mask);
         engine.changed(section, false, true);
         SPLITS.increment();
      }

      return mask;
   }

   private static boolean solid(long[] data, int ox, int oy, int oz) {
      for (int y = oy; y < oy + 16; y++) {
         for (int z = oz; z < oz + 16; z++) {
            int row = y << 10 | z << 5 | ox;
            long any = 0;
            for (int i = 0; i < 16; i++) {
               any |= data[row + i];
            }

            if ((any & BLOCK_BITS) != 0) {
               return true;
            }
         }
      }

      return false;
   }

   /**
    * The chunk section of the lowest of chunk (cx, cz)'s column tops, given their highest one ({@link #highest}): what is
    * written over them reaches down to there. Columns ending in the section under the highest's are looked for there.
    */
   static int lowestTop(Engine engine, int cx, int cz, int from, int highest) {
      int lowest = highest;
      int at = highest;
      for (int round = 0; round < 2 && at >= from; round++) {
         for (int lvl = TOP; lvl >= 0; lvl--) {
            Object section = engine.acquire(lvl, cx >> lvl + 1, at >> lvl + 1, cz >> lvl + 1);
            try {
               if (lvl > 0 && engine.children(section) != 0) {
                  continue;
               }

               long[] data = engine.read(section);
               int n = 16 >> lvl;
               int vx = (cx & (2 << lvl) - 1) * n;
               int vz = (cz & (2 << lvl) - 1) * n;
               int low = 32;
               boolean under = false;
               for (int z = 0; z < n; z++) {
                  for (int x = 0; x < n; x++) {
                     int y = 31;
                     while (y >= 0 && (data[y << 10 | vz + z << 5 | vx + x] & BLOCK_BITS) == 0) {
                        y--;
                     }

                     under |= y < 0;
                     low = y < 0 ? low : Math.min(low, y);
                  }
               }

               int base = at >> lvl + 1 << 5;
               if (low < 32) {
                  lowest = Math.min(lowest, base + low << lvl >> 4);
               }

               at = under ? (base << lvl >> 4) - 1 : from - 1;
               break;
            } finally {
               engine.release(section);
            }
         }
      }

      return Math.max(from, lowest);
   }

   private static boolean any(long[] data) {
      long any = 0;
      for (long id : data) {
         any |= id;
      }

      return (any & BLOCK_BITS) != 0;
   }

   /**
    * A level-4 section's columns for the horizon, index z * side + x: 32 a side for a voxel of 16 blocks each, 64 for one of 8
    * ({@link #horizonFine}).
    */
   public static final class Horizon {
      public static final int SIDE = 32;
      public final int side;
      public final int[] ground;
      public final int[] surface;
      public final int[] biome;
      /** The block at the ground's top (snow when snowed on), what lies a voxel under it, the fluid over it (0 none). */
      public final int[] top;
      public final int[] under;
      public final int[] fluid;
      /** Leaves over the ground (0 none) and the y they reach. */
      public final int[] leaves;
      public final int[] leafTop;
      /** Blocks to reach down to. */
      public int bottom;
      public int minY;
      public int maxY;

      public Horizon(int side) {
         this.side = side;
         this.ground = new int[side * side];
         this.surface = new int[side * side];
         this.biome = new int[side * side];
         this.top = new int[side * side];
         this.under = new int[side * side];
         this.fluid = new int[side * side];
         this.leaves = new int[side * side];
         this.leafTop = new int[side * side];
      }

      /** A column (its leaves apart) as the voxels of a level: block y of the level, from the floor up. */
      private long voxel(int col, int lvl, int y) {
         int ground = this.ground[col];
         int surface = this.surface[col];
         int top = surface >> lvl;
         if (y > top) {
            return AIR;
         }

         // Water thinner than a voxel still shows: the ground a voxel under it.
         int groundTop = surface > ground ? Math.min(ground >> lvl, top - 1) : top;
         return y > groundTop ? VoxyAccess.id(Math.max(0, 15 - Math.max(0, surface - ((y + 1 << lvl) - 1))), this.fluid[col], this.biome[col])
            : VoxyAccess.id(Math.max(0, 15 - (surface - ground)), y == groundTop ? this.top[col] : this.under[col], this.biome[col]);
      }
   }

   /**
    * The world's level-4 section column (sx, sz), 32 x 32 chunks, made whole at level 3 (h: 64 columns a side) and the level
    * over it, as {@link Tile#write} makes its chunks one by one, each down to the section {@code under} blocks under its lowest
    * ground. Returns the sections written, -1 (nothing written) when Voxy has anything in it.
    */
   public static int horizonFine(Engine engine, int sx, int sz, Horizon h, int under) {
      int chunks = Horizon.SIDE * Horizon.SIDE;
      // Each chunk's lowest and highest section at level 3, and the one its air over the top goes up to, at both levels.
      int[] low = new int[chunks];
      int[] high = new int[chunks];
      int[] air3 = new int[chunks];
      int[] air4 = new int[chunks];
      for (int chunk = 0; chunk < chunks; chunk++) {
         int lowest = Integer.MAX_VALUE;
         int highest = Integer.MIN_VALUE;
         for (int q = 0; q < 4; q++) {
            int col = column(chunk & 31, chunk >> 5, q);
            lowest = Math.min(lowest, h.ground[col]);
            highest = Math.max(highest, h.leaves[col] != 0 ? Math.max(h.surface[col], h.leafTop[col]) : h.surface[col]);
         }

         highest = Math.max(h.minY, Math.min(h.maxY - 1, highest));
         low[chunk] = Math.max(h.minY, lowest - under) >> 8;
         high[chunk] = highest >> 8;
         air3[chunk] = Math.min(h.maxY - 1, highest + 8) >> 8;
         air4[chunk] = Math.min(h.maxY - 1, highest + 16) >> 9;
      }

      int first = h.minY >> TOP + 5;
      Object[] tops = new Object[(h.maxY - 1 >> TOP + 5) - first + 1];
      java.util.List<Object> written = new java.util.ArrayList<>();
      ReentrantLock lock = lock(sx << 5, sz << 5);
      lock.lock();
      try {
         for (int i = 0; i < tops.length; i++) {
            tops[i] = engine.acquire(TOP, sx, first + i, sz);
            if (engine.children(tops[i]) != 0 || any(engine.read(tops[i]))) {
               return -1;
            }
         }

         int[] masks = new int[tops.length];
         for (int sy = h.minY >> 8; sy <= h.maxY - 1 >> 8; sy++) {
            for (int q = 0; q < 4; q++) {
               Object section = null;
               long[] data = null;
               boolean changed = false;
               for (int i = 0; i < 256; i++) {
                  int cx = (q & 1) << 4 | i & 15;
                  int cz = (q >> 1) << 4 | i >> 4;
                  int chunk = cz << 5 | cx;
                  if (sy < low[chunk] || sy > air3[chunk]) {
                     continue;
                  }

                  if (section == null) {
                     section = engine.acquire(3, sx << 1 | q & 1, sy, sz << 1 | q >> 1);
                     written.add(section);
                     data = engine.data(section);
                  }

                  if (sy <= high[chunk]) {
                     masks[(sy >> 1) - first] |= 1 << (q | (sy & 1) << 2);
                  }

                  for (int c = 0; c < 4; c++) {
                     int col = column(cx, cz, c);
                     int leaves = h.leaves[col] != 0 ? h.leafTop[col] >> 3 : Integer.MIN_VALUE;
                     int at = ((col >> 6) & 31) << 5 | col & 31;
                     for (int y = Math.max(sy << 5, h.minY >> 3); y < sy + 1 << 5; y++) {
                        long id = h.voxel(col, 3, y);
                        if (y <= leaves && y > h.surface[col] >> 3) {
                           id = VoxyAccess.id(15, h.leaves[col], h.biome[col]);
                        }

                        int to = (y & 31) << 10 | at;
                        changed |= data[to] != id;
                        data[to] = id;
                     }
                  }
               }

               if (section != null && !changed) {
                  written.remove(written.size() - 1);
                  engine.release(section);
               }
            }
         }

         int[] columns = new int[4];
         boolean[] changed = new boolean[tops.length];
         for (int s = 0; s < tops.length; s++) {
            int sy = first + s;
            long[] data = null;
            for (int chunk = 0; chunk < chunks; chunk++) {
               if (sy < low[chunk] >> 1 || sy > air4[chunk]) {
                  continue;
               }

               data = data == null ? engine.data(tops[s]) : data;
               // The highest of its four columns; the highest leaves of theirs.
               int best = column(chunk & 31, chunk >> 5, 0);
               boolean trees = false;
               for (int q = 0; q < 4; q++) {
                  int col = columns[q] = column(chunk & 31, chunk >> 5, q);
                  best = h.surface[col] > h.surface[best] ? col : best;
                  trees |= h.leaves[col] != 0;
               }

               for (int y = Math.max(sy << 5, Math.max(h.minY, low[chunk] << 8) >> TOP); y < sy + 1 << 5; y++) {
                  long id = h.voxel(best, TOP, y);
                  if (trees && y > h.surface[best] >> TOP) {
                     int over = Integer.MIN_VALUE;
                     for (int q = 3; q >= 0; q--) {
                        int col = columns[q];
                        int to = Math.min(h.leafTop[col], y << TOP | 15);
                        if (h.leaves[col] != 0 && h.ground[col] < to && to >= y << TOP && to > over) {
                           over = to;
                           id = VoxyAccess.id(15, h.leaves[col], h.biome[best]);
                        }
                     }
                  }

                  int to = (y & 31) << 10 | chunk;
                  changed[s] |= data[to] != id;
                  data[to] = id;
               }
            }
         }

         // Finest first: a section's children are there when Voxy hears of them.
         for (Object section : written) {
            engine.changed(section, true, false);
         }

         int count = written.size();
         for (int s = 0; s < tops.length; s++) {
            if (masks[s] != 0) {
               engine.children(tops[s], masks[s]);
            }

            if (changed[s] || masks[s] != 0) {
               engine.changed(tops[s], changed[s], masks[s] != 0);
               count++;
            }
         }

         return count;
      } finally {
         for (Object section : written) {
            engine.release(section);
         }

         for (Object section : tops) {
            if (section != null) {
               engine.release(section);
            }
         }

         lock.unlock();
      }
   }

   /** Column q (x | z << 1) of a tile's chunk, of 64 columns a side. */
   private static int column(int cx, int cz, int q) {
      return (cz << 1 | q >> 1) << 6 | cx << 1 | q & 1;
   }

   /**
    * The world's level-4 section column (sx, sz), 32 x 32 chunks, made whole at level 4 only. Returns the sections written,
    * -1 (nothing written) when finer data is in it.
    */
   public static int horizon(Engine engine, int sx, int sz, Horizon h) {
      int low = h.minY >> TOP + 5;
      int high = h.maxY - 1 >> TOP + 5;
      Object[] sections = new Object[high - low + 1];
      ReentrantLock lock = lock(sx << 5, sz << 5);
      lock.lock();
      try {
         for (int i = 0; i < sections.length; i++) {
            sections[i] = engine.acquire(TOP, sx, low + i, sz);
            if (engine.children(sections[i]) != 0) {
               return -1;
            }
         }

         int written = 0;
         int floor = Math.max(h.minY, h.bottom) >> TOP;
         int highest = Integer.MIN_VALUE;
         for (int col = 0; col < Horizon.SIDE * Horizon.SIDE; col++) {
            highest = Math.max(highest, (h.leaves[col] != 0 ? Math.max(h.surface[col], h.leafTop[col]) : h.surface[col]) >> TOP);
         }

         for (int s = 0; s < sections.length; s++) {
            boolean changed = false;
            int base = low + s << 5;
            if ((base > highest || base + 31 < floor) && !any(engine.read(sections[s]))) {
               continue;
            }

            long[] data = engine.data(sections[s]);

            for (int col = 0; col < Horizon.SIDE * Horizon.SIDE; col++) {
               int ground = h.ground[col];
               int surface = h.surface[col];
               boolean wet = surface > ground;
               int top = surface >> TOP;
               int groundTop = wet ? Math.min(ground >> TOP, top - 1) : top;
               int light = Math.max(0, 15 - (surface - ground));
               int leaves = h.leaves[col] != 0 ? h.leafTop[col] >> TOP : Integer.MIN_VALUE;
               for (int i = 0; i < 32; i++) {
                  int y = base + i;
                  long id = AIR;
                  if (y <= top && y >= floor) {
                     id = y > groundTop ? VoxyAccess.id(Math.max(0, 15 - Math.max(0, surface - ((y + 1 << TOP) - 1))), h.fluid[col], h.biome[col])
                        : VoxyAccess.id(light, y == groundTop ? h.top[col] : h.under[col], h.biome[col]);
                  } else if (y > top && y <= leaves) {
                     id = VoxyAccess.id(15, h.leaves[col], h.biome[col]);
                  }

                  int at = i << 10 | col;
                  changed |= data[at] != id;
                  data[at] = id;
               }
            }

            if (changed) {
               engine.changed(sections[s], true, false);
               written++;
            }
         }

         return written;
      } finally {
         for (Object section : sections) {
            if (section != null) {
               engine.release(section);
            }
         }

         lock.unlock();
      }
   }

   private static int bit(int x, int y, int z) {
      return 1 << (x & 1 | (z & 1) << 1 | (y & 1) << 2);
   }

   // ---- the far chunks ----

   /**
    * One thread's far tile: the sections it writes held (written by many of its chunks, given to Voxy once each at {@link
    * #finish}).
    */
   public static final class Tile {
      private record Key(int lvl, int x, int y, int z) {
      }

      private static final class Held {
         Object section;
         boolean voxels;
         boolean mask;
      }

      private final Engine engine;
      private final Map<Key, Held> held = new HashMap<>();
      private final int[][] picks = new int[TOP + 1][];
      private int[] trees = new int[0];
      /** Sections given to Voxy so far. */
      public long sections;

      public Tile(Engine engine) {
         this.engine = engine;
         for (int lvl = 1; lvl <= TOP; lvl++) {
            this.picks[lvl] = new int[(16 >> lvl) * (16 >> lvl)];
         }
      }

      /** The block column (0-15) level lvl's voxel i takes its blocks from: its middle. */
      public static int middle(int lvl, int i) {
         return (i << lvl) + (1 << lvl - 1);
      }

      private Held held(int lvl, int x, int y, int z) {
         return this.held.computeIfAbsent(new Key(lvl, x, y, z), key -> {
            Held made = new Held();
            made.section = this.engine.acquire(lvl, x, y, z);
            return made;
         });
      }

      /**
       * Chunk (cx, cz)'s columns written at level first and the levels over it. Only the columns at {@link #middle} of the
       * first level's voxels are read. False, nothing written: finer data is there.
       */
      public boolean write(int cx, int cz, int first, Columns c) {
         this.pick(first, c);
         ReentrantLock lock = lock(cx, cz);
         lock.lock();
         try {
            // What a rougher ring (the horizon) made here before: cleared over this terrain; under it, filled up to it, or
            // the ring's edge would float over the rougher ground beside it.
            int old = CoarseSections.highest(this.engine, cx, cz, c.minY >> 4, c.maxY - 1 >> 4);
            int clear = old < c.minY >> 4 ? Integer.MIN_VALUE : Math.min(c.maxY - 1, old << 4 | 15);
            if (clear != Integer.MIN_VALUE) {
               c.bottom = Math.min(c.bottom, lowestTop(this.engine, cx, cz, c.minY >> 4, old) << 4);
            }

            int low = section(Math.max(c.minY, c.bottom), first);
            int high = Math.max(section(this.top(first, c), first), section(Math.max(c.minY, clear), first));
            for (int sy = low; sy <= high; sy++) {
               if (this.engine.children(this.held(first, cx >> first + 1, sy, cz >> first + 1).section) != 0) {
                  return false;
               }
            }

            // Over a coarser ring's leaves (the player has moved): split, so that all of their eighths get children, not ours only.
            for (int sy = low; sy <= high; sy++) {
               split(this.engine, cx, sy << first + 1, cz, first);
            }

            for (int lvl = first; lvl <= TOP; lvl++) {
               this.level(cx, cz, lvl, low << first + 5, clear, c);
               if (lvl > first) {
                  this.link(cx, cz, lvl, clear, c);
               }
            }

            return true;
         } finally {
            lock.unlock();
         }
      }

      /** Each level's column per voxel: the first's middle ones; over it, the highest of the four below (Voxy keeps any block). */
      private void pick(int first, Columns c) {
         int n = 16 >> first;
         for (int z = 0; z < n; z++) {
            for (int x = 0; x < n; x++) {
               this.picks[first][z * n + x] = middle(first, z) << 4 | middle(first, x);
            }
         }

         for (int lvl = first + 1; lvl <= TOP; lvl++) {
            int[] finer = this.picks[lvl - 1];
            int m = n;
            n >>= 1;
            for (int z = 0; z < n; z++) {
               for (int x = 0; x < n; x++) {
                  int best = finer[z * 2 * m + x * 2];
                  for (int i = 1; i < 4; i++) {
                     int other = finer[(z * 2 + (i >> 1)) * m + x * 2 + (i & 1)];
                     best = c.surface[other] > c.surface[best] ? other : best;
                  }

                  this.picks[lvl][z * n + x] = best;
               }
            }
         }
      }

      /** The y of the chunk's highest block at a level (every level's: the highest is always picked). */
      private int top(int lvl, Columns c) {
         return Math.max(c.minY, Math.min(c.maxY - 1, this.highest(lvl, c)));
      }

      private int highest(int lvl, Columns c) {
         int top = c.aboveTop;
         for (int col : this.picks[lvl]) {
            top = Math.max(top, c.surface[col]);
         }

         return top;
      }

      /** The world section of block y at a level. */
      private static int section(int y, int lvl) {
         return y >> lvl + 5;
      }

      /**
       * bottom: where the first level's lowest section starts, no level goes under it (its sections there would lack
       * children); clear: air up to there at least.
       */
      private void level(int cx, int cz, int lvl, int bottom, int clear, Columns c) {
         int n = 16 >> lvl;
         int[] picks = this.picks[lvl];
         int topY = this.top(lvl, c);
         int low = section(Math.max(c.minY, c.bottom), lvl);
         // The voxel over the highest too: faces take their light from it.
         int high = section(Math.min(c.maxY - 1, Math.max(clear, topY + (1 << lvl))), lvl);
         int floor = Math.max(c.minY, bottom) >> lvl;
         int from = Math.max(low << 5, floor);
         int height = (high + 1 << 5) - from;
         boolean trees = c.aboveTop != Integer.MIN_VALUE;
         if (trees) {
            this.trees(lvl, c, from, height);
         }

         int vx = (cx & (2 << lvl) - 1) * n;
         int vz = (cz & (2 << lvl) - 1) * n;
         for (int sy = low; sy <= high; sy++) {
            Held held = this.held(lvl, cx >> lvl + 1, sy, cz >> lvl + 1);
            long[] data = this.engine.data(held.section);
            boolean changed = false;
            for (int z = 0; z < n; z++) {
               for (int x = 0; x < n; x++) {
                  int col = picks[z * n + x];
                  int ground = c.ground[col];
                  int surface = c.surface[col];
                  boolean wet = surface > ground;
                  int top = surface >> lvl;
                  // Water thinner than a voxel still shows: the ground a voxel under it.
                  int groundTop = wet ? Math.min(ground >> lvl, top - 1) : top;
                  int side = c.stepSides && !wet ? lowest(c, picks, n, x, z) >> lvl : groundTop;
                  int biome = c.biome[col];
                  int first = c.snow[col] > 0 && !wet ? c.snowBlock : c.layers[col * c.depth];
                  int groundLight = Math.max(0, 15 - (surface - ground));
                  for (int i = 0; i < 32; i++) {
                     int y = sy << 5 | i;
                     long id;
                     if (y > top) {
                        int tree = trees ? this.trees[(z * n + x) * height + y - from] : 0;
                        id = tree != 0 ? VoxyAccess.id(15, tree, biome) : AIR;
                     } else if (y < floor) {
                        // What another ring wrote deeper stays, as in its finer sections.
                        continue;
                     } else if (y > groundTop) {
                        int depth = Math.max(0, surface - ((y + 1 << lvl) - 1));
                        id = VoxyAccess.id(Math.max(0, 15 - depth), y == top && c.ice[col] ? c.iceBlock : c.fluid[col], biome);
                     } else {
                        int k = groundTop - y << lvl;
                        int block = k == 0 || y > side ? first : k < c.depth ? c.layers[col * c.depth + k] : c.below[col];
                        id = VoxyAccess.id(groundLight, block, biome);
                     }

                     int at = i << 10 | vz + z << 5 | vx + x;
                     changed |= data[at] != id;
                     data[at] = id;
                  }
               }
            }

            held.voxels |= changed;
         }
      }

      /** The chunk's blocks over the ground as the level's voxels: any block makes one, the highest's kind. */
      private void trees(int lvl, Columns c, int from, int height) {
         int n = 16 >> lvl;
         int size = n * n * height;
         if (this.trees.length < size) {
            this.trees = new int[size];
         } else {
            Arrays.fill(this.trees, 0, size, 0);
         }

         for (int sy = c.aboveTop >> 4; sy >= from << lvl >> 4; sy--) {
            int[] blocks = c.above.get(sy);
            if (blocks == null) {
               continue;
            }

            for (int i = 4095; i >= 0; i--) {
               int y = (sy << 4 | i >> 8) >> lvl;
               if (blocks[i] != 0 && y >= from && y < from + height) {
                  int at = ((i >> 4 & 15) >> lvl) * n * height + ((i & 15) >> lvl) * height + y - from;
                  if (this.trees[at] == 0) {
                     this.trees[at] = blocks[i];
                  }
               }
            }
         }
      }

      private static int lowest(Columns c, int[] picks, int n, int x, int z) {
         int low = c.ground[picks[z * n + x]];
         low = Math.min(low, x > 0 ? c.ground[picks[z * n + x - 1]] : low);
         low = Math.min(low, x < n - 1 ? c.ground[picks[z * n + x + 1]] : low);
         low = Math.min(low, z > 0 ? c.ground[picks[(z - 1) * n + x]] : low);
         return Math.min(low, z < n - 1 ? c.ground[picks[(z + 1) * n + x]] : low);
      }

      /** The level's sections told of the chunk's sections one level finer. */
      private void link(int cx, int cz, int lvl, int clear, Columns c) {
         if (this.highest(lvl, c) < c.minY && clear == Integer.MIN_VALUE) {
            return;
         }

         int low = section(Math.max(c.minY, c.bottom), lvl - 1);
         int high = this.highest(lvl, c) < c.minY ? low - 1 : section(this.top(lvl - 1, c), lvl - 1);
         int cleared = section(Math.max(c.minY, clear), lvl - 1);
         for (int sy = low; sy <= Math.max(high, cleared); sy++) {
            Held held = this.held(lvl, cx >> lvl + 1, sy >> 1, cz >> lvl + 1);
            int mask = this.engine.children(held.section);
            int bit = bit(cx >> lvl, sy, cz >> lvl);
            int with = mask | bit;
            if (sy > high) {
               // Cleared: its section may hold nothing any more.
               Object child = this.held(lvl - 1, cx >> lvl, sy, cz >> lvl).section;
               with = this.engine.children(child) != 0 || any(this.engine.read(child)) ? mask | bit : mask & ~bit;
            }

            if (with != mask) {
               this.engine.children(held.section, with);
               held.mask = true;
            }
         }
      }

      /** Every section written handed to Voxy (to save, to draw), our references given back. */
      public void finish() {
         RuntimeException failure = null;
         // Finest first: a section's children are there when Voxy hears of them.
         for (int lvl = 1; lvl <= TOP; lvl++) {
            for (Map.Entry<Key, Held> entry : this.held.entrySet()) {
               if (entry.getKey().lvl != lvl) {
                  continue;
               }

               Held held = entry.getValue();
               try {
                  if (held.voxels || held.mask) {
                     this.sections++;
                     this.engine.changed(held.section, held.voxels, held.mask);
                  }
               } catch (RuntimeException error) {
                  failure = error;
               } finally {
                  this.engine.release(held.section);
               }
            }
         }

         this.held.clear();
         if (failure != null) {
            throw failure;
         }
      }
   }
}
