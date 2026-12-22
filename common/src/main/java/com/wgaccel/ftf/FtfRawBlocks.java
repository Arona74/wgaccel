package com.wgaccel.ftf;

import com.wgaccel.Config;
import com.wgaccel.WorldgenAccelerator;
import com.wgaccel.gen.TileNoise;
import com.wgaccel.gpu.TileNoiseGpu;
import com.wgaccel.platform.Names;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.lang.reflect.Field;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;

/**
 * GPU step T2 (with config gpuTileNoise): FreeTerraForged 1.0.0013's raw chunk cells (RawChunkCache.getRawChunk: its
 * Heightmap.apply over a chunk's 256 columns) with the terrain populators' noise from the GPU, as T1 does for 1.0.0010's
 * tiles. The 23 Oct 2026 profile (JFR, r1000, 1.0.0013, RX 9070 XT): making raw chunks was 24% of all CPU, the
 * populators 14% (their noise modules the top methods), rivers 12%, the rest ~5%.
 * <p>
 * The populators' values are made per block of 4 x 4 chunks, aligned to world coordinates: the first chunk asked in a
 * block runs one dry pass of Heightmap.applyTerrain over its 64 x 64 columns (the GPU's populators only note what they
 * would be asked: {@link TileNoise#record}) and one GPU job for those values ({@link TileNoiseGpu#fill}, every populator
 * with a GPU version: {@link TileNoiseGpu#allPopulators}); the block's table is kept. Each chunk is then made by the
 * thread asking for it, FreeTerraForged's own Heightmap.apply with the populators taking their values from the table
 * (every 64th checked against FreeTerraForged's own; a difference turns tile noise off), and goes into FreeTerraForged's
 * cache its own way (put if absent, the oldest dropped past its size), so a later request is its usual hit. A first try
 * (one thread making all 16 chunks, ~85 ms, others waiting for it) left the CPU 13 of 16 busy at the same speed.
 * Raw cells are the position's own (no side effects): making them early or in another order changes nothing.
 */
public final class FtfRawBlocks {
   /** Chunks per side of a block. */
   private static final int BLOCK = 4;
   /** Blocks whose table is kept at most (a block's chunks are asked close together; the oldest go first). */
   private static final int KEPT = 48;

   /** A block's table, ready once its dry pass and GPU job are done. */
   private static final class Block {
      final BlockKey blockKey;
      final CompletableFuture<TileNoiseGpu.Table> table = new CompletableFuture<>();
      final Object key = new Object();
      final AtomicInteger doneMask = new AtomicInteger();
      /** The dry pass's cells after the continent and region, by column (null: not kept); a chunk's cleared once it is made. */
      volatile Cell[] early;
      /** The same columns' region blends (FreeTerraForged 1.0.0052, {@link FtfRegionBlend}; null: a single region). */
      volatile float[][] earlyBlend;

      Block(BlockKey blockKey) {
         this.blockKey = blockKey;
      }
   }

   private record BlockKey(Heightmap heightmap, int x, int z) {
      @Override public boolean equals(Object other) {
         return other instanceof BlockKey key && key.heightmap == this.heightmap && key.x == this.x && key.z == this.z;
      }
      @Override public int hashCode() { return (31 * System.identityHashCode(this.heightmap) + this.x) * 31 + this.z; }
   }
   private static final ConcurrentHashMap<BlockKey, Block> BLOCKS_KEPT = new ConcurrentHashMap<>();
   private static final ConcurrentLinkedQueue<BlockKey> BLOCK_ORDER = new ConcurrentLinkedQueue<>();
   private static final LongAdder BLOCKS = new LongAdder();
   private static final LongAdder CHUNKS = new LongAdder();
   private static final LongAdder TABLE_NANOS = new LongAdder();
   private static final AtomicInteger NEXT_REPORT = new AtomicInteger(1024);
   private static volatile boolean off;
   private static volatile Field cacheField;
   private static volatile Field queueField;
   private static volatile Field sizeField;
   private static volatile Field contextField;
   private static volatile Field heightmapField;

   private FtfRawBlocks() {
   }

   /**
    * At the overworld's start: the populators' GPU program made now with the other GPU programs (on the world-loading
    * screen from the start, ready before the spawn area), when this FreeTerraForged has no tiles.
    */
   public static void prepare(net.minecraft.server.level.ServerLevel overworld) {
      if (off || !TileNoise.on() || Config.GPU_MODE.get() == Config.GpuMode.OFF || !FtfSlowPaths.tileless()) {
         return;
      }

      try {
         Object random = overworld.getChunkSource().randomState();
         if (!(random instanceof etcodehome.freeterraforged.world.worldgen.FTFRandomState ftf) || !ftf.isTerraForged()) {
            return;
         }

         Object context = ftf.generatorContext();
         if (context != null) {
            TileNoiseGpu.prepare(field(context, "heightmap").get(context), true);
         }
      } catch (Throwable failure) {
         // Made at the first raw chunk instead, as before.
         WorldgenAccelerator.LOG.info("WGA GPU raw chunk blocks: the populators' program not made ahead: {}", failure.toString());
      }
   }

   /** RawChunkCache.getRawChunk(chunkX, chunkZ) with the populators from the block's table; original is FreeTerraForged's own call. */
   @SuppressWarnings("unchecked")
   public static Cell[] get(Object rawCache, int chunkX, int chunkZ, Supplier<Cell[]> original) {
      if (off || !TileNoise.on() || Config.GPU_MODE.get() == Config.GpuMode.OFF) {
         return original.get();
      }

      try {
         Map<Long, Cell[]> cache = (Map<Long, Cell[]>)field(rawCache, "cache").get(rawCache);
         long chunkKey = pack(chunkX, chunkZ);
         if (cache.containsKey(chunkKey)) {
            return original.get();
         }

         Object context = field(rawCache, "context").get(rawCache);
         Heightmap heightmap = (Heightmap)field(context, "heightmap").get(context);
         Block block = block(heightmap, Math.floorDiv(chunkX, BLOCK), Math.floorDiv(chunkZ, BLOCK));
         TileNoiseGpu.Table table = tableOf(block);
         if (table == null) {
            return original.get();
         }

         // FreeTerraForged's own cells (RawChunkCache.getRawChunk's loop), the populators from the block's table.
         Cell[] cells = new Cell[256];
         int minX = chunkX << 4;
         int minZ = chunkZ << 4;
         TileNoise.batch(table);
         Cell[] early = block.early;
         Reuse reuse = REUSE.get();
         try {
            reuse.blends = block.earlyBlend;
            reuse.begin(early, Math.floorDiv(chunkX, BLOCK) * BLOCK * 16, Math.floorDiv(chunkZ, BLOCK) * BLOCK * 16, false);
            for (int lz = 0; lz < 16; lz++) {
               int row = lz * 16;
               for (int lx = 0; lx < 16; lx++) {
                  Cell cell = new Cell();
                  reuse.current = cell;
                  heightmap.apply(cell, minX + lx, minZ + lz, true);
                  cells[row + lx] = cell;
               }
            }
         } finally {
            reuse.end();
            TileNoise.batch(null);
         }

         if (early != null) {
            float[][] blends = block.earlyBlend;
            // This chunk's columns are done with (a second request, after FreeTerraForged's cache dropped it, computes them).
            int base = (minZ - reuse.lastMinZ) * BLOCK * 16 + (minX - reuse.lastMinX);
            for (int lz = 0; lz < 16; lz++) {
               java.util.Arrays.fill(early, base + lz * BLOCK * 16, base + lz * BLOCK * 16 + 16, null);
               if (blends != null) {
                  java.util.Arrays.fill(blends, base + lz * BLOCK * 16, base + lz * BLOCK * 16 + 16, null);
               }
            }
         }

         put(rawCache, cache, chunkKey, cells);
         int bit = 1 << (((chunkX & 3) << 2) | (chunkZ & 3));
         int prev = block.doneMask.getAndUpdate(m -> m | bit);
         if ((prev & bit) == 0 && (prev | bit) == 0xFFFF && BLOCKS_KEPT.remove(block.blockKey, block)) {
            TileNoiseGpu.end(block.key);
         }
         CHUNKS.increment();
         if (Due.due(NEXT_REPORT, CHUNKS.sum(), 2)) {
            WorldgenAccelerator.LOG.info(summary());
         }
      } catch (Throwable failure) {
         TileNoise.batch(null);
         // An interrupt (Distant Horizons stopping its threads as a world closes): this chunk from FreeTerraForged, the GPU part stays on.
         if (!com.wgaccel.util.Interrupts.only(failure)) {
            off = true;
            WorldgenAccelerator.LOG.warn("WGA GPU raw chunk blocks off (FreeTerraForged makes raw chunks alone): {}", failure.toString());
         }
      }

      // A hit now (or FreeTerraForged makes it, as before).
      return original.get();
   }

   /**
    * ftfTerrainReuse: a raw chunk's column runs FreeTerraForged's applyTerrain twice, once in its block's dry pass (with
    * the populators' placeholders) and once for real. The continent and region come first and do not use the populators:
    * the dry pass keeps each column's cell after them, and the real pass starts from a copy of it (Cell.copyFrom, every
    * field but preErosionHeight, which neither writes) instead of running them again. 1.0.0052's region step also leaves the
    * column's region blend for the thread: kept and put back too ({@link FtfRegionBlend}). Only for the cell our own loops
    * are on (a fresh cell, as the dry pass's reset one is): FreeTerraForged's other calls are left alone. Every 64th reused
    * column is also run FreeTerraForged's way and every field compared; a difference turns this off.
    */
   private static final class Reuse {
      Cell[] cells;
      float[][] blends;
      /** The column whose region step is skipped or checked. */
      int column;
      int minX;
      int minZ;
      int lastMinX;
      int lastMinZ;
      boolean recording;
      Cell current;
      boolean skipRegion;
      Cell checking;
      int sinceCheck;
      int reused;

      void begin(Cell[] cells, int minX, int minZ, boolean recording) {
         this.cells = cells;
         this.minX = minX;
         this.minZ = minZ;
         this.lastMinX = minX;
         this.lastMinZ = minZ;
         this.recording = recording;
         this.skipRegion = false;
         this.checking = null;
      }

      void end() {
         this.cells = null;
         this.blends = null;
         this.current = null;
         this.skipRegion = false;
         this.checking = null;
         if (this.reused > 0) {
            REUSED.add(this.reused);
            this.reused = 0;
         }
      }

      /** The column's index in the block, or -1 when (x, z) is not a column of it or the cell is not our loop's. */
      int index(Cell cell, float x, float z) {
         if (this.cells == null || cell != this.current) {
            return -1;
         }

         int dx = (int)x - this.minX;
         int dz = (int)z - this.minZ;
         int size = BLOCK * 16;
         if (dx < 0 || dz < 0 || dx >= size || dz >= size || (float)(int)x != x || (float)(int)z != z) {
            return -1;
         }

         return dz * size + dx;
      }
   }

   private static final ThreadLocal<Reuse> REUSE = ThreadLocal.withInitial(Reuse::new);
   private static final LongAdder REUSED = new LongAdder();
   private static final LongAdder REUSE_CHECKED = new LongAdder();
   private static volatile boolean reuseOff = FtfRegionBlend.BROKEN != null;
   private static volatile String reuseWhy = reuseOff ? FtfRegionBlend.BROKEN : "";
   private static volatile java.lang.reflect.Field[] cellFields;

   private static boolean reuseOn() {
      return !reuseOff && Config.FTF_TERRAIN_REUSE.getAsBoolean();
   }

   /** Heightmap.applyTerrain's continent step: true when the cell was made from the dry pass's (continent and region both done). */
   public static boolean reused(Cell cell, float x, float z) {
      Reuse reuse = REUSE.get();
      if (reuse.recording || reuseOff) {
         return false;
      }

      int index = reuse.index(cell, x, z);
      Cell[] cells = reuse.cells;
      Cell early = index < 0 ? null : cells[index];
      if (early == null) {
         return false;
      }

      reuse.column = index;
      if (++reuse.sinceCheck >= 64) {
         // FreeTerraForged's own continent and region this time, compared after the region.
         reuse.sinceCheck = 0;
         reuse.checking = early;
         return false;
      }

      cell.copyFrom(early);
      reuse.skipRegion = true;
      reuse.reused++;
      return true;
   }

   /** Heightmap.applyTerrain's region step (after the continent's). */
   public static void region(etcodehome.freeterraforged.world.worldgen.cell.CellPopulator region, Cell cell, float x, float z) {
      Reuse reuse = REUSE.get();
      if (reuse.skipRegion) {
         reuse.skipRegion = false;
         if (cell == reuse.current) {
            FtfRegionBlend.restore(reuse.blends == null ? null : reuse.blends[reuse.column]);
            return;
         }
      }

      region.apply(cell, x, z);
      if (reuse.cells == null || cell != reuse.current) {
         return;
      }

      if (reuse.recording) {
         int index = reuse.index(cell, x, z);
         if (index >= 0) {
            Cell kept = new Cell();
            kept.copyFrom(cell);
            reuse.cells[index] = kept;
            if (reuse.blends != null) {
               reuse.blends[index] = FtfRegionBlend.save();
            }
         }
      } else if (reuse.checking != null) {
         Cell early = reuse.checking;
         reuse.checking = null;
         REUSE_CHECKED.increment();
         String difference = difference(cell, early);
         if (difference == null && reuse.blends != null
               && !java.util.Arrays.equals(FtfRegionBlend.save(), reuse.blends[reuse.column])) {
            difference = "region blend: FreeTerraForged " + java.util.Arrays.toString(FtfRegionBlend.save()) + ", dry pass "
               + java.util.Arrays.toString(reuse.blends[reuse.column]);
         }

         if (difference != null && !reuseOff) {
            reuseOff = true;
            reuseWhy = "at (" + x + ", " + z + ") " + difference;
            WorldgenAccelerator.LOG.warn("WGA GPU raw chunk blocks: terrain reuse off, a difference {}", reuseWhy);
         }
      }
   }

   /** The first field (every instance field of Cell) that differs, or null. */
   private static String difference(Cell own, Cell early) {
      java.lang.reflect.Field[] fields = cellFields;
      try {
         if (fields == null) {
            java.util.List<java.lang.reflect.Field> list = new java.util.ArrayList<>();
            for (java.lang.reflect.Field field : Cell.class.getDeclaredFields()) {
               if (!java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                  field.setAccessible(true);
                  list.add(field);
               }
            }

            fields = list.toArray(new java.lang.reflect.Field[0]);
            cellFields = fields;
         }

         for (java.lang.reflect.Field field : fields) {
            Object a = field.get(own);
            Object b = field.get(early);
            if (!java.util.Objects.equals(a, b)) {
               return field.getName() + ": FreeTerraForged " + a + ", dry pass " + b;
            }
         }
      } catch (ReflectiveOperationException | RuntimeException failure) {
         return "(fields not read: " + failure + ")";
      }

      return null;
   }

   /** The block's table holder: made by the first thread to ask (dry pass and GPU job), waited for by the others. */
   private static Block block(Heightmap heightmap, int blockX, int blockZ) {
      BlockKey blockKey = new BlockKey(heightmap, blockX, blockZ);
      Block block = BLOCKS_KEPT.get(blockKey);
      if (block == null) {
         Block mine = new Block(blockKey);
         block = BLOCKS_KEPT.putIfAbsent(blockKey, mine);
         if (block == null) {
            block = mine;
            BLOCK_ORDER.add(blockKey);
            while (BLOCKS_KEPT.size() > KEPT) {
               BlockKey oldest = BLOCK_ORDER.poll();
               if (oldest == null) {
                  break;
               }

               Block dropped = BLOCKS_KEPT.remove(oldest);
               if (dropped != null) {
                  dropped.early = null;
                  dropped.earlyBlend = null;
                  TileNoiseGpu.end(dropped.key);
               }
            }

            try {
               mine.table.complete(make(heightmap, mine, blockX, blockZ));
            } catch (Throwable failure) {
               mine.table.completeExceptionally(failure);
               throw failure;
            }
         }
      }

      return block;
   }

   private static TileNoiseGpu.Table tableOf(Block block) {
      // Never forever (as ErosionGridBatch): past this, FreeTerraForged makes raw chunks alone (the caller turns this off).
      try {
         return block.table.get(30L, java.util.concurrent.TimeUnit.SECONDS);
      } catch (java.util.concurrent.TimeoutException late) {
         throw new IllegalStateException("a block's populator values did not come in 30 s");
      } catch (java.util.concurrent.ExecutionException failure) {
         throw new IllegalStateException(failure.getCause());
      } catch (InterruptedException interrupted) {
         Thread.currentThread().interrupt();
         throw new IllegalStateException("interrupted");
      }
   }

   /** The block's dry pass over its 64 x 64 columns and the GPU job for what they asked. */
   private static TileNoiseGpu.Table make(Heightmap heightmap, Block block, int blockX, int blockZ) {
      Object key = block.key;
      long start = System.nanoTime();
      TileNoiseGpu.allPopulators = true;
      int size = BLOCK * 16;
      int minX = blockX * size;
      int minZ = blockZ * size;
      TileNoiseGpu.Table table = TileNoiseGpu.begin(key, heightmap, minX, minZ, size);
      if (table == null) {
         return null;
      }

      // The dry pass: which populators each column asks for (placeholders let the rest of the chain run).
      TileNoise.batch(table);
      TileNoise.record(true);
      IntArrayList[] needs;
      Cell[] early = reuseOn() ? new Cell[size * size] : null;
      float[][] blends = early != null && FtfRegionBlend.PRESENT ? new float[size * size][] : null;
      Reuse reuse = REUSE.get();
      try {
         Cell scratch = new Cell();
         reuse.blends = blends;
         reuse.begin(early, minX, minZ, true);
         for (int dz = 0; dz < size; dz++) {
            for (int dx = 0; dx < size; dx++) {
               reuse.current = scratch.reset();
               heightmap.applyTerrain(scratch, minX + dx, minZ + dz);
            }
         }
      } finally {
         reuse.end();
         needs = TileNoise.record(false);
         TileNoise.batch(null);
      }

      block.earlyBlend = blends;
      block.early = early;
      // The climate's rows (ftfClimateGpu): every column of the block (the real pass samples it at each).
      int climate = TileNoiseGpu.climateNumber(table);
      if (climate >= 0 && needs != null && climate < needs.length && FtfClimateGpu.on()) {
         IntArrayList all = new IntArrayList(size * size);
         for (int i = 0; i < size * size; i++) {
            all.add(i);
         }

         needs[climate] = all;
      }

      TileNoiseGpu.fill(table, needs);
      BLOCKS.increment();
      TABLE_NANOS.add(System.nanoTime() - start);
      return table;
   }

   /** RawChunkCache.getRawChunk's own insert: put if absent, then past its size (ours: config ftfRawChunkCache) the oldest dropped. */
   @SuppressWarnings("unchecked")
   private static void put(Object rawCache, Map<Long, Cell[]> cache, long key, Cell[] cells) throws ReflectiveOperationException {
      if (cache.putIfAbsent(key, cells) != null) {
         return;
      }

      ConcurrentLinkedQueue<Long> queue = (ConcurrentLinkedQueue<Long>)field(rawCache, "evictionQueue").get(rawCache);
      queue.offer(key);
      int own = ownSize(rawCache);
      int wanted = Config.FTF_RAW_CHUNK_CACHE.getAsInt();
      int max = wanted > 0 ? Math.max(own, wanted) : own;
      AtomicInteger count = null;
      if (counted) {
         try {
            count = (AtomicInteger)field(rawCache, "size").get(rawCache);
         } catch (NoSuchFieldException uncounted) {
            counted = false;
         }
      }

      if (count == null) {
         // FreeTerraForged 1.0.0023: no counter, the oldest dropped while the map is past its size.
         while (cache.size() > max) {
            Long oldest = queue.poll();
            if (oldest == null) {
               break;
            }

            cache.remove(oldest);
         }

         return;
      }

      if (count.incrementAndGet() > max) {
         Long oldest = queue.poll();
         if (oldest != null) {
            cache.remove(oldest);
            count.decrementAndGet();
         }
      }
   }

   private static volatile int ownSize;
   /** Whether the cache keeps its own count (its size field, before 1.0.0023). */
   private static volatile boolean counted = true;

   /** FreeTerraForged's own RawChunkCache.MAX_ENTRIES (1,024, 2,048 from its 740a69e3 build), as RawChunkCacheMixin raises it. */
   private static int ownSize(Object rawCache) {
      int known = ownSize;
      if (known == 0) {
         try {
            Field field = Names.declaredField(rawCache.getClass(), "MAX_ENTRIES");
            field.setAccessible(true);
            known = field.getInt(null);
         } catch (ReflectiveOperationException | RuntimeException failure) {
            known = 1024;
         }

         ownSize = known;
      }

      return known;
   }

   /** Whether FreeTerraForged's RawChunkCache holds this chunk now (its cache map read directly: 1.0.0014 has no getExistingRawCell). */
   static boolean cached(Object rawCache, int chunkX, int chunkZ) throws ReflectiveOperationException {
      return ((java.util.Map<?, ?>)field(rawCache, "cache").get(rawCache)).containsKey(pack(chunkX, chunkZ));
   }

   /** FreeTerraForged's PosUtil.pack(left, right). */
   private static long pack(int left, int right) {
      return ((long)right & 0xFFFFFFFFL) | ((long)left & 0xFFFFFFFFL) << 32;
   }

   private static Field field(Object target, String name) throws NoSuchFieldException {
      Field known = switch (name) {
         case "cache" -> cacheField;
         case "evictionQueue" -> queueField;
         case "size" -> sizeField;
         case "context" -> contextField;
         default -> heightmapField;
      };
      if (known != null) {
         return known;
      }

      Field found = null;
      for (Class<?> type = target.getClass(); type != null && found == null; type = type.getSuperclass()) {
         try {
            found = Names.declaredField(type, name);
         } catch (NoSuchFieldException ignored) {
         }
      }

      if (found == null) {
         throw new NoSuchFieldException(Names.className(target.getClass()) + "." + name);
      }

      found.setAccessible(true);
      switch (name) {
         case "cache" -> cacheField = found;
         case "evictionQueue" -> queueField = found;
         case "size" -> sizeField = found;
         case "context" -> contextField = found;
         default -> heightmapField = found;
      }

      return found;
   }

   public static String summary() {
      long blocks = Math.max(1, BLOCKS.sum());
      return String.format(Locale.ROOT, "WGA GPU raw chunk blocks: %,d chunks made from %,d block tables (dry pass and GPU %.1f ms per table); terrain reuse: %,d columns from the dry pass, checked %,d%s; %s", CHUNKS.sum(),
         BLOCKS.sum(), TABLE_NANOS.sum() / 1.0e6 / blocks, REUSED.sum(), REUSE_CHECKED.sum(), reuseOff ? " (off: " + reuseWhy + ")" : "", TileNoiseGpu.summary() + FtfClimateGpu.summary());
   }

   public static void clearWorld() {
      for (Block block : BLOCKS_KEPT.values()) { block.early = null; block.earlyBlend = null; TileNoiseGpu.end(block.key); }
      BLOCKS_KEPT.clear(); BLOCK_ORDER.clear();
   }
}
