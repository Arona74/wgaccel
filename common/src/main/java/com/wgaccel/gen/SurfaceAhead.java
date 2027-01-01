package com.wgaccel.gen;

import com.wgaccel.Config;
import com.wgaccel.WorldgenAccelerator;
import com.wgaccel.gpu.SurfaceGpu;
import com.wgaccel.platform.Mc;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.core.Holder;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.NoiseChunk;

/**
 * GPU step G6 (config gpuSurfaceAhead, with gpuSurface ON): a chunk's surface worked out on the GPU before its surface
 * step. Each overworld chunk's final biomes are recorded at the end of its biome step ({@link #biomesDone}). When a
 * chunk's noise fill is written from the GPU ({@link #filled}), its surface inputs are made from what is known then -
 * the blocks and the world-surface heights from the fill's codes, the preliminary surface from its noise chunk, the
 * quart biomes of the chunk and its eight neighbours from the record - and, if every neighbour's biomes are known, the
 * job goes to the surface-ahead threads, which run it on the GPU. At the surface step {@link #take} gives the result
 * (waiting for it if it is still on the card); any chunk without one goes the usual way. Every 64th chunk's inputs are
 * also made the usual way and compared (GpuSurface).
 */
public final class SurfaceAhead {
   private static final int THREADS = 3;
   private static final int BIOME_BUDGET = 8192;
   private static final int RESULT_BUDGET = 4096;
   private static final int QUEUE_CAPACITY = 2048;
   /** How long a surface step waits for a result still on the card before going the usual way. */
   private static final long WAIT_NANOS = 20_000_000L;

   /** A chunk's surface made ahead: its job (the inputs as GpuSurface's would be) and the GPU's blocks, or done false (special: the CPU's). */
   static final class Result {
      final SurfaceGpu.Job job;
      final short[] out;
      final CompletableFuture<Boolean> readyFuture = new CompletableFuture<>();
      volatile boolean ready;
      volatile boolean done;

      Result(SurfaceGpu.Job job, short[] out) {
         this.job = job;
         this.out = out;
      }
   }

   private record Biomes(int quartY, int quartHeight, int[] ids) {
   }

   /** A chunk's fill as the GPU wrote it (its codes and their states), kept for its surface step's inputs. */
   record Codes(byte[] codes, BlockState[] table, int fillMinY, int fillHeight, String origin) {
   }

   private static final int CODES_BUDGET = 1024;
   private static final ConcurrentHashMap<Long, Codes> CODES = new ConcurrentHashMap<>();
   private static final ConcurrentLinkedQueue<Long> CODES_ORDER = new ConcurrentLinkedQueue<>();
   static final LongAdder FROM_CODES = new LongAdder();

   /**
    * The chunk's fill codes (removed), or null. Kept on the proto chunk itself: a shared map's remove, asked for every
    * chunk's surface, was 1.4-2.5% of the CPU (31 Oct 2026 profiles, vanilla 26.1.2 and FreeTerraForged).
    */
   static Codes takeCodes(ChunkAccess chunk) {
      if (chunk instanceof ChunkCodes kept) {
         Object codes = kept.wgaccel$codes();
         if (codes != null) {
            kept.wgaccel$codes(null);
         }

         return (Codes)codes;
      }

      return CODES.isEmpty() ? null : CODES.remove(Mc.key(chunk.getPos()));
   }

   /** The block kinds of the surface's job (air 0, fluid 1, the default block 2, other 3) from the fill's codes. */
   static void kinds(Codes codes, byte[] kinds, BlockState defaultBlock, int minY, int height) {
      kindsOnly(codes, kinds, defaultBlock, minY, height);
      FROM_CODES.increment();
   }

   /** As {@link #kinds}, not counted (the codes check). */
   static void kindsOnly(Codes codes, byte[] kinds, BlockState defaultBlock, int minY, int height) {
      byte[] kindOf = new byte[16];
      for (int c = 0; c < codes.table.length && c < 16; c++) {
         BlockState state = codes.table[c];
         kindOf[c] = (byte)(state == null || state.isAir() ? 0 : !state.getFluidState().isEmpty() ? 1 : state == defaultBlock ? 2 : 3);
      }

      for (int y = minY; y < minY + height; y++) {
         int ly = y - codes.fillMinY;
         int at = (y - minY) * 256;
         if (ly < 0 || ly >= codes.fillHeight) {
            java.util.Arrays.fill(kinds, at, at + 256, (byte)0);
            continue;
         }

         for (int t = 0; t < 256; t++) {
            kinds[at + t] = kindOf[codes.codes[(ly * 16 + (t % 16)) * 16 + t / 16] & 15];
         }
      }
   }

   private static final ConcurrentHashMap<Long, Biomes> BIOMES = new ConcurrentHashMap<>();
   private static final ConcurrentLinkedQueue<Long> BIOME_ORDER = new ConcurrentLinkedQueue<>();
   private static final ConcurrentHashMap<Long, Result> RESULTS = new ConcurrentHashMap<>();
   private static final ConcurrentLinkedQueue<Long> RESULTS_ORDER = new ConcurrentLinkedQueue<>();
   /** Bounded pending queue so orphaned noise fills fall back gracefully instead of buffering unbounded jobs. */
   private static final LinkedBlockingQueue<Result> QUEUE = new LinkedBlockingQueue<>(QUEUE_CAPACITY);
   private static final List<Thread> THREADS_RUNNING = new ArrayList<>();
   private static final AtomicInteger FAILURES = new AtomicInteger();
   private static volatile boolean enabled;
   static final LongAdder MADE = new LongAdder();
   static final LongAdder BATCHES = new LongAdder();
   static final LongAdder NO_NEIGHBOURS = new LongAdder();
   static final LongAdder USED = new LongAdder();
   static final LongAdder WAITED = new LongAdder();
   static final LongAdder WAIT_NANOS_SUM = new LongAdder();
   static final LongAdder MISSING = new LongAdder();
   static final LongAdder INPUT_NANOS = new LongAdder();
   static final LongAdder GPU_NANOS = new LongAdder();

   private SurfaceAhead() {
   }

   /** At the overworld's load. */
   public static synchronized void start() {
      stop();
      enabled = Config.GPU_SURFACE_AHEAD.get() && Config.GPU_SURFACE.get() == Config.GpuFilterMode.ON && !com.wgaccel.gpu.OpenCl.intel()
         // FreeTerraForged 1.0.0061 carves calderas between the fill and the surface: not in a surface made right after the fill.
         && !com.wgaccel.ftf.FtfVersion.STEEP_BORDERS;
      if (enabled && THREADS_RUNNING.isEmpty()) {
         for (int i = 0; i < THREADS; i++) {
            Thread thread = new Thread(SurfaceAhead::run, "WGA GPU surface ahead " + i);
            thread.setDaemon(true);
            thread.setPriority(Thread.NORM_PRIORITY - 1);
            THREADS_RUNNING.add(thread);
            thread.start();
         }
      }
   }

   /** Stops surface look-ahead workers and clears world-scoped maps/queues on server stop or restart. */
   public static synchronized void stop() {
      enabled = false;
      for (Thread thread : THREADS_RUNNING) {
         thread.interrupt();
      }
      THREADS_RUNNING.clear();
      List<Result> queued = new ArrayList<>();
      QUEUE.drainTo(queued);
      for (Result pending : queued) {
         pending.done = false;
         pending.ready = true;
         pending.readyFuture.complete(false);
      }
      for (Result pending : RESULTS.values()) {
         pending.done = false;
         pending.ready = true;
         pending.readyFuture.complete(false);
      }
      CODES.clear();
      CODES_ORDER.clear();
      BIOMES.clear();
      BIOME_ORDER.clear();
      RESULTS.clear();
      RESULTS_ORDER.clear();
   }

   static boolean enabled() {
      return enabled;
   }

   private static final java.util.concurrent.atomic.AtomicInteger CODES_TURN = new java.util.concurrent.atomic.AtomicInteger();

   /**
    * Whether this filled chunk's codes are kept ({@link #filled}): for the surface made ahead and the kinds taken from
    * the codes, every chunk; with both off (the defaults), every 16th, for the surface's codes check only (keeping all of
    * them was a 98 KB copy per chunk and a 1,024-chunk map: 1.6% of the CPU in vanilla 26.1.2, 31 Oct 2026).
    * None from FreeTerraForged 1.0.0061 on: neither use runs there, and its river step writes over more than the codes
    * check knows (since 1.0.0093 the aquifer's stone in rivers too), so the check only gave false alarms.
    */
   public static boolean wantsCodes() {
      return !com.wgaccel.ftf.FtfVersion.STEEP_BORDERS
         && (enabled || Config.GPU_SURFACE_KINDS_FROM_CODES.get() || (CODES_TURN.getAndIncrement() & 15) == 0);
   }

   /** At the end of an overworld chunk's biome step: its final quart biomes (as the region gives them to its neighbours' surfaces). */
   public static void biomesDone(ChunkAccess chunk, net.minecraft.world.level.levelgen.RandomState random) {
      GpuSurface.Program p = GpuSurface.program();
      if (!enabled || p == null || random != p.random()) {
         return;
      }

      try {
         record(chunk, p);
      } catch (Throwable failure) {
         // Never break the biome step: the chunk's neighbours then just get their surfaces the usual way.
         if (FAILURES.incrementAndGet() <= 4) {
            WorldgenAccelerator.LOG.warn("WGA GPU surface ahead: recording chunk {}'s biomes failed: {}", chunk.getPos(), failure.toString());
         }
      }
   }

   private static void record(ChunkAccess chunk, GpuSurface.Program p) {

      int quartY = Mc.minY(chunk) >> 2;
      int quartHeight = chunk.getHeight() >> 2;
      int quartX = chunk.getPos().getMinBlockX() >> 2;
      int quartZ = chunk.getPos().getMinBlockZ() >> 2;
      int[] ids = new int[16 * quartHeight];
      Holder<Biome> last = null;
      int lastId = 0;
      for (int qx = 0; qx < 4; qx++) {
         for (int qz = 0; qz < 4; qz++) {
            for (int qy = 0; qy < quartHeight; qy++) {
               // Straight from the sections, as ChunkAccess.getNoiseBiome reads them (the chunk is not marked as having
               // biomes until its biome step has returned, so getNoiseBiome itself would throw here).
               int y = quartY + qy;
               Holder<Biome> biome = chunk.getSection(chunk.getSectionIndex(y << 2)).getNoiseBiome(qx, y & 3, qz);
               if (biome != last) {
                  last = biome;
                  lastId = p.biomes().getId(biome.value());
               }

               ids[(qx * 4 + qz) * quartHeight + qy] = lastId;
            }
         }
      }

      long key = Mc.key(chunk.getPos());
      if (BIOMES.put(key, new Biomes(quartY, quartHeight, ids)) == null) {
         BIOME_ORDER.add(key);
         while (BIOMES.size() > BIOME_BUDGET) {
            Long old = BIOME_ORDER.poll();
            if (old == null) {
               break;
            }

            BIOMES.remove(old);
         }
      }
   }

   /**
    * When a chunk's noise fill was written from the GPU's codes (codes[(ly * 16 + lz) * 16 + lx] & 15 into table, ly from
    * minCellY * cellHeight): its surface job, sent to the GPU when its neighbours' biomes are known.
    */
   public static void filled(ChunkAccess chunk, NoiseChunk noise, byte[] codes, BlockState[] fillTable, int minCellY, int cellCountY, int cellHeight, String origin) {
      GpuSurface.Program p = GpuSurface.program();
      if (p == null) {
         return;
      }

      // Kept for the surface step's inputs (the usual way too): the codes say every block's kind without reading it back.
      long codesKey = Mc.key(chunk.getPos());
      Codes made = new Codes(codes, fillTable, minCellY * cellHeight, cellCountY * cellHeight, origin);
      if (chunk instanceof ChunkCodes kept) {
         kept.wgaccel$codes(made);
      } else if (CODES.put(codesKey, made) == null) {
         CODES_ORDER.add(codesKey);
         while (CODES.size() > CODES_BUDGET) {
            Long old = CODES_ORDER.poll();
            if (old == null) {
               break;
            }

            CODES.remove(old);
         }
      }

      if (!enabled || noise == null || (p.nsPillars() != null && Config.NS_FAST_PILLARS.get() && p.nsPillars().chunkHasBiome(chunk))) {
         return;
      }

      long start = System.nanoTime();
      int minY = Mc.minY(chunk);
      int fullHeight = chunk.getHeight();
      int minX = chunk.getPos().getMinBlockX();
      int minZ = chunk.getPos().getMinBlockZ();
      int fillMinY = minCellY * cellHeight;
      int fillHeight = cellCountY * cellHeight;
      byte[] kindOf = new byte[16];
      for (int c = 0; c < fillTable.length && c < 16; c++) {
         BlockState state = fillTable[c];
         kindOf[c] = (byte)(state == null || state.isAir() ? 0 : !state.getFluidState().isEmpty() ? 1 : state == p.defaultBlock() ? 2 : 3);
      }

      SurfaceGpu.Job job = new SurfaceGpu.Job();
      int maxTop = minY;
      for (int t = 0; t < 256; t++) {
         int lx = t / 16;
         int lz = t % 16;
         int height = minY - 1;
         for (int ly = fillHeight - 1; ly >= 0; ly--) {
            int y = fillMinY + ly;
            if (y < minY || y >= minY + fullHeight) {
               continue;
            }

            if (kindOf[codes[(ly * 16 + lz) * 16 + lx] & 15] != 0) {
               height = y;
               break;
            }
         }

         job.heights[t] = height;
         job.tops[t] = height + 1;
         maxTop = Math.max(maxTop, height + 1);
      }

      int height = Math.max(1, Math.min(fullHeight, maxTop - minY + 1));
      job.minY = minY;
      job.height = height;
      job.minX = minX;
      job.minZ = minZ;
      int n = 256 * height;
      job.kinds = new byte[n];
      for (int y = minY; y < minY + height; y++) {
         int ly = y - fillMinY;
         int at = (y - minY) * 256;
         if (ly < 0 || ly >= fillHeight) {
            continue;
         }

         for (int t = 0; t < 256; t++) {
            job.kinds[at + t] = kindOf[codes[(ly * 16 + (t % 16)) * 16 + t / 16] & 15];
         }
      }

      int cellX = minX >> 4;
      int cellZ = minZ >> 4;
      double c0 = noise.preliminarySurfaceLevel(cellX << 4, cellZ << 4);
      double c1 = noise.preliminarySurfaceLevel((cellX + 1) << 4, cellZ << 4);
      double c2 = noise.preliminarySurfaceLevel(cellX << 4, (cellZ + 1) << 4);
      double c3 = noise.preliminarySurfaceLevel((cellX + 1) << 4, (cellZ + 1) << 4);
      for (int t = 0; t < 256; t++) {
         int x = minX + t / 16;
         int z = minZ + t % 16;
         job.minBase[t] = GpuSurface.columnBase(Mth.floor(Mth.lerp2((double)((float)(x & 15) / 16.0F), (double)((float)(z & 15) / 16.0F), c0, c1, c2, c3)), x, z);
      }

      int gx = (minX >> 2) - 1;
      int gz = (minZ >> 2) - 1;
      int gy = minY >> 2;
      int fullQuarts = ((Mc.maxY(chunk) - 1) >> 2) - gy + 1;
      int sy = Math.max(1, Math.min(fullQuarts, (((minY + height - 1 - 2) >> 2) + 1) - gy + 1));
      job.grid[0] = gx;
      job.grid[1] = gy;
      job.grid[2] = gz;
      job.grid[3] = 6;
      job.grid[4] = sy;
      job.grid[5] = 6;
      int quarts = 36 * sy;
      job.quarts = new int[quarts];
      job.quartCount = quarts;
      for (int qx = 0; qx < 6; qx++) {
         for (int qz = 0; qz < 6; qz++) {
            int x = gx + qx;
            int z = gz + qz;
            Biomes biomes = BIOMES.get(Mc.key(x >> 2, z >> 2));
            if (biomes == null) {
               NO_NEIGHBOURS.increment();
               return;
            }

            int column = ((x & 3) * 4 + (z & 3)) * biomes.quartHeight;
            for (int qy = 0; qy < sy; qy++) {
               // ChunkAccess.getNoiseBiome clamps y into the chunk.
               int y = Mth.clamp(gy + qy, biomes.quartY, biomes.quartY + biomes.quartHeight - 1) - biomes.quartY;
               job.quarts[(qx * 6 + qz) * sy + qy] = biomes.ids[column + y];
            }
         }
      }

      job.zoomSeed = p.zoomSeed();
      if (p.nsPillars() != null && Config.NS_FAST_PILLARS.get() && p.nsPillars().containsAnyBiomeId(job.quarts)) {
         return;
      }

      // A surface builder of Biolith's may work on a column: the surface step looks (GpuSurface.rulesMade), mostly the CPU's.
      if (p.builders() != null && p.builders().containsAny(job.quarts)) {
         return;
      }

      INPUT_NANOS.add(System.nanoTime() - start);
      long key = Mc.key(chunk.getPos());
      Result result = new Result(job, new short[n]);
      if (!QUEUE.offer(result)) {
         return;
      }

      if (RESULTS.put(key, result) == null) {
         RESULTS_ORDER.add(key);
         while (RESULTS.size() > RESULT_BUDGET) {
            Long old = RESULTS_ORDER.poll();
            if (old == null) {
               break;
            }
            RESULTS.remove(old);
         }
      }
   }

   /** At the surface step: the chunk's result, waited for if it is still being made, or null (the usual way). */
   static Result take(ChunkAccess chunk) {
      Result result = RESULTS.remove(Mc.key(chunk.getPos()));
      if (result == null) {
         MISSING.increment();
         return null;
      }

      if (!result.ready) {
         long start = System.nanoTime();
         WAITED.increment();
         try {
            result.readyFuture.get(WAIT_NANOS, TimeUnit.NANOSECONDS);
         } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
         } catch (TimeoutException | ExecutionException | RuntimeException ignored) {
         }

         WAIT_NANOS_SUM.add(System.nanoTime() - start);
         if (!result.ready) {
            MISSING.increment();
            return null;
         }
      }

      USED.increment();
      return result;
   }

   /** At most this many chunks in one launch. */
   private static final int BATCH = 32;

   private static void run() {
      // The highest GPU priority (not the look-ahead's lowest): a chunk's surface step comes soon after its fill, and
      // a worker waits for a result still on the card.
      List<Result> keys = new ArrayList<>();
      List<Result> results = new ArrayList<>();
      List<SurfaceGpu.Job> jobs = new ArrayList<>();
      List<short[]> outs = new ArrayList<>();
      while (true) {
         keys.clear();
         try {
            keys.add(QUEUE.take());
            QUEUE.drainTo(keys, BATCH - 1);
            if (keys.size() < BATCH) {
               // A moment for more chunks to gather into the launch.
               Result more = QUEUE.poll(2, java.util.concurrent.TimeUnit.MILLISECONDS);
               if (more != null) {
                  keys.add(more);
                  QUEUE.drainTo(keys, BATCH - keys.size());
               }
            }
         } catch (InterruptedException interrupted) {
            return;
         }

         GpuSurface.Program p = GpuSurface.program();
         results.clear();
         jobs.clear();
         outs.clear();
         for (Result result : keys) {
            if (!result.ready) {
               results.add(result);
               jobs.add(result.job);
               outs.add(result.out);
            }
         }

         if (results.isEmpty()) {
            continue;
         }

         long start = System.nanoTime();
         boolean[] done = null;
         if (p != null && enabled) {
            try {
               done = p.gpu().runBatch(jobs, outs);
               MADE.add(results.size());
            } catch (Throwable failure) {
               if (FAILURES.incrementAndGet() <= 4) {
                  WorldgenAccelerator.LOG.warn("WGA GPU surface ahead: a batch of {} failed: {}", results.size(), failure.toString());
               }
            }
         }

         GPU_NANOS.add(System.nanoTime() - start);
         BATCHES.increment();
         for (int i = 0; i < results.size(); i++) {
            Result result = results.get(i);
            boolean usable = done != null && done[i];
            result.done = usable;
            result.ready = true;
            result.readyFuture.complete(usable);
         }
      }
   }

   /** A checked chunk: the inputs made ahead against the usual ones; null when the same, else the first difference. */
   static String compare(SurfaceGpu.Job ahead, SurfaceGpu.Job real) {
      if (ahead.minY != real.minY || ahead.height != real.height || ahead.minX != real.minX || ahead.minZ != real.minZ || ahead.zoomSeed != real.zoomSeed) {
         return String.format(Locale.ROOT, "range: ahead y %d + %d, real y %d + %d", ahead.minY, ahead.height, real.minY, real.height);
      }

      for (int t = 0; t < 256; t++) {
         if (ahead.heights[t] != real.heights[t] || ahead.tops[t] != real.tops[t] || ahead.minBase[t] != real.minBase[t]) {
            return String.format(Locale.ROOT, "column %d: ahead height %d base %d, real height %d base %d", t, ahead.heights[t], ahead.minBase[t], real.heights[t],
               real.minBase[t]);
         }
      }

      for (int i = 0; i < 256 * real.height; i++) {
         if (ahead.kinds[i] != real.kinds[i]) {
            return String.format(Locale.ROOT, "block %d (y %d, column %d): ahead kind %d, real %d", i, real.minY + i / 256, i % 256, ahead.kinds[i], real.kinds[i]);
         }
      }

      for (int k = 0; k < 6; k++) {
         if (ahead.grid[k] != real.grid[k]) {
            return "quart grid differs";
         }
      }

      for (int i = 0; i < real.quartCount; i++) {
         if (ahead.quarts[i] != real.quarts[i]) {
            return String.format(Locale.ROOT, "quart %d: ahead biome %d, real %d", i, ahead.quarts[i], real.quarts[i]);
         }
      }

      return null;
   }

   static void failed(ChunkAccess chunk, Throwable failure) {
      RESULTS.remove(Mc.key(chunk.getPos()));
      if (FAILURES.incrementAndGet() <= 4) {
         WorldgenAccelerator.LOG.warn("WGA GPU surface ahead: chunk {}'s inputs failed: {}", chunk.getPos(), failure.toString());
      }
   }

   static String summary() {
      if (!enabled) {
         return "";
      }

      long made = Math.max(1, MADE.sum());
      return String.format(Locale.ROOT,
         "; ahead: %,d made in %,d launches (inputs %.2f ms on the noise step, GPU %.2f ms per chunk on its own threads), %,d without a neighbour's biomes, %,d used (%,d waited, %.2f ms on average), %,d without one",
         MADE.sum(), BATCHES.sum(), INPUT_NANOS.sum() / 1.0e6 / made, GPU_NANOS.sum() / 1.0e6 / made, NO_NEIGHBOURS.sum(), USED.sum(), WAITED.sum(),
         WAIT_NANOS_SUM.sum() / 1.0e6 / Math.max(1, WAITED.sum()), MISSING.sum());
   }

   /** For the memory report: what the surface look-ahead holds now. */
   public static String memorySummary() {
      return String.format(java.util.Locale.ROOT, "surface codes %,d, surface biomes %,d, surface results %,d, surface queue %,d", CODES.size(), BIOMES.size(),
         RESULTS.size(), QUEUE.size());
   }
}
