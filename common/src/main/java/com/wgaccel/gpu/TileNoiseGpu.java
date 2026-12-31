package com.wgaccel.gpu;

import com.wgaccel.WorldgenAccelerator;
import com.wgaccel.Config;
import com.wgaccel.platform.Names;
import com.wgaccel.util.ResourcePool;
import com.wgaccel.util.SingleFlight;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.LongAdder;
import org.lwjgl.system.MemoryUtil;

/**
 * GPU step T1 (config gpuTileNoise): FreeTerraForged's costliest tile work - the terrain populators' noise (in a run of
 * 0.9.67 about 75% of its tile threads' time was the mountain chains' Erosion noise module) - worked out on the GPU.
 * For each heightmap (one per world) the TerrainPopulators reachable from its terrain whose four noise trees (base,
 * height, erosion, weirdness) all have a GPU version and are costly are found; their trees are made into CUDA by
 * {@link NoiseCodegen} (bit-identical, G1) and compiled into the shared context (four consecutive rows per populator).
 *
 * <p>T1c (a column uses only one region's mountains, but making every populator for every column cost ~150 ms of GPU
 * per tile): each of FreeTerraForged's tile batches first walks its columns through Heightmap.applyTerrain with these
 * populators only noting that the column needs them ({@link #need}; they return placeholders, everything else runs as
 * usual), then {@link #fill} makes each populator's values on the GPU at exactly the columns that asked, then the
 * batch's real pass takes them ({@link #lookup}). Anything not made, unsure, or asked at other coordinates is the CPU's.
 * FreeTerraForged's classes only through reflection, so other versions only lose the speed.
 */
public final class TileNoiseGpu {
   /** A populator is put on the GPU when the summed cost of its trees is at least this share of the costliest's. */
   private static final double COST_SHARE = 0.2;
   /**
    * T2 (FreeTerraForged 1.0.0013's raw chunk blocks, {@link com.wgaccel.ftf.FtfRawBlocks}): every populator with a GPU
    * version, not only the costliest. There the others would run twice on the CPU (in the dry pass and the real one);
    * the 23 Oct 2026 profile had them at 28% of the blocks' time with only 4 of 42 on the GPU. Set before the program is made.
    */
   public static volatile boolean allPopulators;
   private static final long LAUNCH_SAMPLES = 400_000_000L;

   /** One heightmap's program: per chosen populator its number (rows 4n..4n+3: base, height, erosion, weirdness). */
   static final class Program {
      final float frequency;
      final Map<Object, Integer> numbers = new IdentityHashMap<>();
      final long[] costs;
      final Gpu gpu;
      /** The noises' seeds on the card (NoiseCodegen.seeds). */
      final long seeds;
      final long epoch;
      final ResourcePool<Evaluation> buffers;
      /** The climate's number (its four rows at raw block columns: {@link com.wgaccel.ftf.FtfClimateGpu}), or -1. */
      int climate = -1;

      Program(float frequency, List<Object> populators, long[] costs, Gpu gpu, long seeds) {
         this.frequency = frequency;
         for (Object populator : populators) {
            this.numbers.put(populator, this.numbers.size());
         }

         this.costs = costs;
         this.gpu = gpu;
         this.seeds = seeds;
         this.epoch = EPOCH.get();
         this.buffers = gpu == null ? null : new ResourcePool<>(6, 65_536, n -> new Evaluation(gpu, n), gpu::close);
      }
   }

   /** A tile's values: per populator 4 floats per column and a state per column (0 not made, 1 made, 2 made unsure). */
   public static final class Table {
      final Program program;
      final int minX;
      final int minZ;
      final int size;
      final float[][] values;
      final byte[][] state;

      Table(Program program, int minX, int minZ, int size) {
         this.program = program;
         this.minX = minX;
         this.minZ = minZ;
         this.size = size;
         this.values = new float[program.numbers.size()][];
         this.state = new byte[program.numbers.size()][];
      }

      boolean contains(int x, int z) {
         return x >= this.minX && x < this.minX + this.size && z >= this.minZ && z < this.minZ + this.size;
      }

      public boolean containsColumn(int x, int z) {
         return this.contains(x, z);
      }

      /** The populator's number, or -1. */
      public int number(Object populator) {
         Integer n = this.program.numbers.get(populator);
         return n == null ? -1 : n;
      }

      public int populators() {
         return this.program.numbers.size();
      }

      public int cell(int worldX, int worldZ) {
         return (worldX - this.minX) + (worldZ - this.minZ) * this.size;
      }

      private synchronized void ensure(int n) {
         if (this.values[n] == null) {
            int cells = this.size * this.size;
            this.values[n] = new float[4 * cells];
            this.state[n] = new byte[cells];
         }
      }
   }

   private static final Map<Object, Object> PROGRAMS = Collections.synchronizedMap(new IdentityHashMap<>());
   private static final java.util.concurrent.atomic.AtomicLong EPOCH = new java.util.concurrent.atomic.AtomicLong();
   private record HeightmapKey(Object heightmap, long epoch) {
      @Override public boolean equals(Object other) {
         return other instanceof HeightmapKey key && key.heightmap == this.heightmap && key.epoch == this.epoch;
      }
      @Override public int hashCode() { return 31 * System.identityHashCode(this.heightmap) + Long.hashCode(this.epoch); }
   }
   private static final SingleFlight<HeightmapKey, Object> COMPILING = new SingleFlight<>();
   private static final Object FAILED = new Object();
   /** Heightmaps whose program is being made (by prepare or a begin): their tiles are made on the CPU meanwhile. */
   private static final java.util.Set<Object> BUILDING = Collections.newSetFromMap(Collections.synchronizedMap(new IdentityHashMap<>()));
   /** Tiles made on the CPU because the program was not ready yet. */
   public static final LongAdder NOT_READY = new LongAdder();
   private static final Map<Object, Table> TABLES = Collections.synchronizedMap(new IdentityHashMap<>());
   private static volatile boolean disabled;
   public static final LongAdder TILES = new LongAdder();
   public static final LongAdder BATCHES = new LongAdder();
   public static final LongAdder GPU_NANOS = new LongAdder();
   public static final LongAdder DRY_NANOS = new LongAdder();
   public static final LongAdder MADE = new LongAdder();
   public static final LongAdder USED = new LongAdder();
   public static final LongAdder CPU = new LongAdder();
   public static final LongAdder CHECKED = new LongAdder();
   public static final LongAdder DIFFERENT = new LongAdder();
   private static final java.util.Set<String> TRACED = java.util.concurrent.ConcurrentHashMap.newKeySet();

   private TileNoiseGpu() {
   }

   /** Each step's first time, once in the log (to see where a tile's GPU noise stops). */
   public static void trace(String step) {
      String key = step.replaceAll("[-0-9]+", "#");
      if (TRACED.add(key)) {
         WorldgenAccelerator.LOG.info("WGA GPU tile noise trace: {}", step);
      }
   }

   public static boolean disabled() {
      return disabled;
   }

   /** A difference found by a check: off from now on (the CPU makes everything). */
   public static void disable(String why) {
      if (Thread.currentThread().isInterrupted()) {
         // The thread's owner stopping it (Distant Horizons as a world closes), not a GPU fault.
         return;
      }

      DIFFERENT.increment();
      if (!disabled) {
         disabled = true;
         WorldgenAccelerator.LOG.warn("WGA GPU tile noise off: {}", why);
      }
   }

   /** At a tile's start: an empty table for it (filled per batch), or null (the CPU makes it as before). */
   public static Table begin(Object tile, Object heightmap, int minX, int minZ, int size) {
      if (disabled || !Lwjgl.PRESENT) {
         trace("begin: " + (disabled ? "disabled" : "no LWJGL"));
         return null;
      }

      try {
         // Never a compile on a chunk's thread: until the program is there, FreeTerraForged makes the tile on the CPU. A
         // big preset's program took 750 s on an RTX 3060 Ti through OpenCL, and every worker waited on its lock: 0.1
         // chunks a second for 13 minutes (a user's log, 24 Oct 2026).
         Object made = PROGRAMS.get(heightmap);
         if (made == null) {
            if (BUILDING.add(heightmap)) {
               Thread thread = new Thread(() -> program(heightmap, null), "WGA GPU tile noise compile");
               thread.setDaemon(true);
               thread.start();
            }

            NOT_READY.increment();
            trace("begin: the program is not ready yet (the CPU makes the tile)");
            return null;
         }

         if (!(made instanceof Program p) || p.gpu == null) {
            trace("begin: " + (made == FAILED ? "no program (failed)" : "no populators on the GPU"));
            return null;
         }

         Table table = new Table(p, minX, minZ, size);
         TABLES.put(tile, table);
         TILES.increment();
         trace("begin: a table");
         return table;
      } catch (Throwable failure) {
         if (com.wgaccel.util.Interrupts.only(failure)) {
            // The thread's owner stopping it (Distant Horizons' world-gen threads as a world closes): this tile on the CPU.
            return null;
         }

         disabled = true;
         WorldgenAccelerator.LOG.warn("WGA GPU tile noise off: {}", failure.toString());
         return null;
      }
   }

   /**
    * The heightmap's program, made the first time (walking its populators, generating and compiling): a task on the
    * world-loading screen's list for all of it (given by {@link #prepare}, or begun here), done once it is there.
    */
   private static Object program(Object heightmap, GpuPrepare.Task given) {
      long epoch = EPOCH.get();
      GpuPrepare.Task task = given != null ? given : GpuPrepare.begin("tile noise");
      task.here();
      try {
         Object made = PROGRAMS.get(heightmap);
         if (made == null) made = COMPILING.get(new HeightmapKey(heightmap, epoch), () -> {
            Object already = PROGRAMS.get(heightmap);
            if (already != null) return already;
            Object built;
            try { built = build(heightmap); }
            catch (Throwable failure) {
               WorldgenAccelerator.LOG.warn("WGA GPU tile noise: no program for this world's terrain: {}", failure.toString());
               built = FAILED;
            }
            synchronized (PROGRAMS) {
               if (epoch == EPOCH.get()) {
                  PROGRAMS.put(heightmap, built);
                  return built;
               }
            }
            // A compile that outlived its world was never published or used by a tile.
            if (built instanceof Program abandoned && abandoned.buffers != null) abandoned.buffers.close();
            return FAILED;
         });
         if (made == FAILED) task.failed("no program for this world (see log)"); else if (made instanceof Program none && none.gpu == null) task.failed("no populator with a GPU version"); else task.done();
         return made;
      } finally { GpuPrepare.elsewhere(); BUILDING.remove(heightmap); }
   }

   /** Release world-owned tables and buffers. Active jobs own leases until their final download/disposal finishes. */
   public static void resetWorld() {
      List<Object> old;
      synchronized (PROGRAMS) {
         EPOCH.incrementAndGet();
         old = new ArrayList<>(PROGRAMS.values());
         PROGRAMS.clear();
      }
      TABLES.clear(); BUILDING.clear();
      com.wgaccel.ftf.FtfClimateGpu.clearWorld();
      for (Object value : old) if (value instanceof Program p && p.buffers != null) {
         try { p.buffers.close(); }
         catch (RuntimeException problem) { WorldgenAccelerator.LOG.warn("WGA populator buffer cleanup: {}", problem.toString()); }
      }
   }

   /**
    * At the world's start (FreeTerraForged 1.0.0013, {@link com.wgaccel.ftf.FtfRawBlocks}): the program made now in the
    * background, with the other GPU programs, so the world-loading screen lists it from the start and the server waits
    * for it before the spawn area. Until 0.18.0 it was made at the first raw chunk, during the spawn area, and from the
    * disk cache in 2 ms: the screen only ever showed it done.
    */
   public static void prepare(Object heightmap, boolean everyPopulator) {
      if (disabled || !Lwjgl.PRESENT) {
         return;
      }

      if (everyPopulator) {
         allPopulators = true;
      }

      GpuPrepare.Task task = GpuPrepare.begin("tile noise");
      BUILDING.add(heightmap);
      Thread thread = new Thread(() -> program(heightmap, task), "WGA GPU tile noise compile");
      thread.setDaemon(true);
      thread.start();
   }

   /** The tile's table, or null. */
   public static Table tableFor(Object tile) {
      return TABLES.get(tile);
   }

   /** At a tile's end. */
   public static void end(Object tile) {
      TABLES.remove(tile);
   }

   /**
    * After a batch's dry pass: per populator number the cells that asked for it (needs[n]); each populator's four rows
    * made on the GPU at those columns.
    */
   public static void fill(Table table, IntArrayList[] needs) {
      Program p = table.program;
      if (p.epoch != EPOCH.get()) return;
      long start = System.nanoTime();
      try {
         for (int n = 0; n < needs.length; n++) {
            IntArrayList cells = needs[n];
            if (cells == null || cells.isEmpty()) {
               continue;
            }

            table.ensure(n);
            int points = cells.size();
            float[] x = new float[points];
            float[] z = new float[points];
            // The climate's rows take the block column itself (its warp and frequency are in its trees).
            float frequency = n == p.climate ? 1.0F : p.frequency;
            for (int i = 0; i < points; i++) {
               int cell = cells.getInt(i);
               x[i] = (float)(table.minX + cell % table.size) * frequency;
               z[i] = (float)(table.minZ + cell / table.size) * frequency;
            }

            float[] out = new float[4 * points];
            byte[] unsure = new byte[4 * points];
            evaluate(p, x, z, points, 4 * n, out, unsure);
            float[] values = table.values[n];
            byte[] state = table.state[n];
            for (int i = 0; i < points; i++) {
               int cell = cells.getInt(i);
               boolean sure = true;
               for (int k = 0; k < 4; k++) {
                  values[4 * cell + k] = out[k * points + i];
                  sure &= unsure[k * points + i] == 0;
               }

               state[cell] = (byte)(sure ? 1 : 2);
            }

            MADE.add(points);
         }

         BATCHES.increment();
      } catch (Throwable failure) {
         // An interrupt (Distant Horizons stopping its threads as a world closes) leaves the batch's cells to the CPU only.
         if (p.epoch == EPOCH.get() && !com.wgaccel.util.Interrupts.only(failure)) disable("GPU: " + failure);
      } finally {
         GPU_NANOS.add(System.nanoTime() - start);
      }
   }

   /**
    * The populator's four values at the column (out[0..3]: base, height, erosion, weirdness) when the GPU made them sure
    * and the coordinates are the ones the GPU used; false otherwise.
    */
   public static boolean lookup(Table table, int n, int worldX, int worldZ, float x, float z, float[] out) {
      if (table.program.epoch != EPOCH.get()) return false;
      byte[] state = table.state[n];
      if (state == null) {
         return false;
      }

      float frequency = table.program.frequency;
      if (Float.floatToRawIntBits(x) != Float.floatToRawIntBits((float)worldX * frequency)
         || Float.floatToRawIntBits(z) != Float.floatToRawIntBits((float)worldZ * frequency)) {
         return false;
      }

      int cell = table.cell(worldX, worldZ);
      if (state[cell] != 1) {
         return false;
      }

      float[] values = table.values[n];
      for (int k = 0; k < 4; k++) {
         out[k] = values[4 * cell + k];
      }

      return true;
   }

   /** The table's climate number, or -1 when the climate is not on the GPU. */
   public static int climateNumber(Table table) {
      return table.program.climate;
   }

   /** The climate's four values at the block column (macro biome or weirdness variant, moisture, temperature, erosion) when the GPU made them sure. */
   public static boolean climate(Table table, int worldX, int worldZ, float[] out) {
      int n = table.program.climate;
      if (n < 0 || table.program.epoch != EPOCH.get() || !table.contains(worldX, worldZ)) {
         return false;
      }

      byte[] state = table.state[n];
      int cell = table.cell(worldX, worldZ);
      if (state == null || state[cell] != 1) {
         return false;
      }

      float[] values = table.values[n];
      for (int k = 0; k < 4; k++) {
         out[k] = values[4 * cell + k];
      }

      return true;
   }

   /** Rows first..first+3 at these points into out[k * points + i] (and unsure), in launches of at most LAUNCH_SAMPLES samples. */
   private static void evaluate(Program p, float[] x, float[] z, int points, int first, float[] out, byte[] unsure) {
      try (var lease = p.buffers.borrow(points)) {
         if (!Config.GPU_REUSE_POPULATOR_BUFFERS.get()) lease.discard();
         Evaluation b = lease.get();
         FloatBuffer xs = b.xs.clear().limit(points);
         FloatBuffer zs = b.zs.clear().limit(points);
         IntBuffer seeds = b.seeds.clear().limit(points);
         FloatBuffer values = b.values.clear().limit(4 * points);
         IntBuffer flags = b.flags.clear().limit(4 * points);
         try {
         xs.put(0, x, 0, points);
         zs.put(0, z, 0, points);
         if (GpuBackend.OPENCL) {
            b.gpu.enqueueCopyIn(b.dx, xs);
            b.gpu.enqueueCopyIn(b.dz, zs);
            b.gpu.enqueueCopyIn(b.dseeds, seeds);
         } else {
            b.gpu.copyIn(b.dx, xs);
            b.gpu.copyIn(b.dz, zs);
            b.gpu.copyIn(b.dseeds, seeds);
         }
         for (int i = 0; i < 4; ) {
            int run = 1;
            long samples = p.costs[first + i] * points;
            while (i + run < 4 && samples + p.costs[first + i + run] * points <= LAUNCH_SAMPLES) {
               samples += p.costs[first + i + run] * points;
               run++;
            }

            int slice = run > 1 || samples <= LAUNCH_SAMPLES ? points : (int)Math.max(256, LAUNCH_SAMPLES / Math.max(1, samples / points) / 256 * 256);
            for (int offset = 0; offset < points; offset += slice) {
               int width = Math.min(slice, points - offset);
               b.gpu.enqueue("treeCheck", (width + 255) / 256, run, b.dx, b.dz, b.dseeds, points, first + i, offset,
                  b.dout + 4L * points * i, b.dflags + 4L * points * i, p.seeds);
            }

            i += run;
         }

         b.gpu.download(b.dout, values);
         b.gpu.download(b.dflags, flags);
         values.get(0, out, 0, 4 * points);
         for (int i = 0; i < 4 * points; i++) {
            unsure[i] = (byte)(flags.get(i) != 0 ? 1 : 0);
         }
         } catch (Throwable failure) {
            lease.discard(); // A failed asynchronous job must drain/free, never return writable buffers to the pool.
            throw failure;
         }
      }
   }

   private static final class Evaluation implements ResourcePool.Entry {
      final Gpu gpu;
      final int capacity;
      FloatBuffer xs, zs, values;
      IntBuffer seeds, flags;
      long dx, dz, dseeds, dout, dflags;

      Evaluation(Gpu parent, int needed) {
         this.gpu = parent.lane();
         this.capacity = needed <= 65_536 ? Math.max(256, Integer.highestOneBit(needed - 1) << 1) : needed;
         try {
            int outputs = Math.multiplyExact(4, this.capacity);
            this.xs = MemoryUtil.memAllocFloat(this.capacity);
            this.zs = MemoryUtil.memAllocFloat(this.capacity);
            this.seeds = MemoryUtil.memCallocInt(this.capacity); // Kernels read this zero-seed input; they never write it.
            this.values = MemoryUtil.memAllocFloat(outputs);
            this.flags = MemoryUtil.memAllocInt(outputs);
            this.dx = this.gpu.allocate(4L * this.capacity);
            this.dz = this.gpu.allocate(4L * this.capacity);
            this.dseeds = this.gpu.allocate(4L * this.capacity);
            this.dout = this.gpu.allocate(16L * this.capacity);
            this.dflags = this.gpu.allocate(16L * this.capacity);
         } catch (Throwable failure) {
            try { this.close(); } catch (Throwable cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
         }
      }
      @Override public int capacity() { return this.capacity; }
      @Override public void close() {
         try { this.gpu.close(); } // The backend drains uses before freeing device allocations, including exceptional jobs.
         finally {
            MemoryUtil.memFree(this.xs); MemoryUtil.memFree(this.zs); MemoryUtil.memFree(this.seeds);
            MemoryUtil.memFree(this.values); MemoryUtil.memFree(this.flags);
            this.xs = null; this.zs = null; this.seeds = null; this.values = null; this.flags = null;
         }
      }
   }

   private static Program build(Object heightmap) throws Exception {
      float frequency = (Float)NoiseCodegen.invoke(heightmap, "terrainFrequency");
      Object terrain = NoiseCodegen.invoke(heightmap, "terrain");
      List<Object> found = new ArrayList<>();
      walk(terrain, Collections.newSetFromMap(new IdentityHashMap<>()), found, 0);
      NoiseCodegen codegen = new NoiseCodegen(TreeCheck.pairs(NoiseUtil.GRAD_2D_24), TreeCheck.pairs(NoiseUtil.CELL_2D), (float[])TreeCheck.field("SIN"),
         (Float)TreeCheck.field("radToIndex"));
      String[] parts = {"base", "height", "erosion", "weirdness"};
      List<Object> supported = new ArrayList<>();
      List<long[]> costs = new ArrayList<>();
      long maxCost = 0;
      int unsupported = 0;
      Map<String, Integer> missingKinds = new java.util.TreeMap<>();
      // FreeTerraForged 1.0.0025 to 1.0.0053 never works the populators' erosion noise out (the climate sets a cell's
      // erosion): its row is a constant 0, not the mountains' costly Erosion module made for nothing.
      Object unusedErosion = com.wgaccel.ftf.FtfVersion.POPULATOR_EROSION ? null : etcodehome.freeterraforged.world.worldgen.noise.module.Noises.zero();
      // The world seed shuffles the terrain types: in an order of their own, so the program's text is every seed's (it
      // is kept compiled on disk by its text).
      Map<Object, String> shapes = new IdentityHashMap<>();
      for (Object populator : found) {
         List<Object> noises = new ArrayList<>();
         for (String part : parts) {
            noises.add(part(populator, part, unusedErosion));
         }

         shapes.put(populator, codegen.shape(noises));
      }

      found.sort(java.util.Comparator.comparing(shapes::get));
      for (Object populator : found) {
         long[] cost = new long[4];
         try {
            for (int k = 0; k < 4; k++) {
               Object noise = part(populator, parts[k], unusedErosion);
               codegen.function(noise);
               cost[k] = Math.max(1, codegen.cost(noise));
            }
         } catch (NoiseCodegen.Unsupported missing) {
            unsupported++;
            missingKinds.merge(missing.kind, 1, Integer::sum);
            continue;
         }

         supported.add(populator);
         costs.add(cost);
         maxCost = Math.max(maxCost, cost[0] + cost[1] + cost[2] + cost[3]);
      }

      List<Object> chosen = new ArrayList<>();
      List<Long> rowCosts = new ArrayList<>();
      List<String> names = new ArrayList<>();
      for (int i = 0; i < supported.size(); i++) {
         long[] cost = costs.get(i);
         if (!allPopulators && cost[0] + cost[1] + cost[2] + cost[3] < COST_SHARE * maxCost) {
            continue;
         }

         Object populator = supported.get(i);
         chosen.add(populator);
         for (int k = 0; k < 4; k++) {
            names.add(codegen.root(part(populator, parts[k], unusedErosion), "x", "z", "seed"));
            rowCosts.add(cost[k]);
         }
      }

      // The climate's noises (ftfClimateGpu): one more entry of four rows, made at every block column.
      Object climateKey = null;
      if (Config.FTF_CLIMATE_GPU.getAsBoolean()) {
         try {
            Object module = NoiseCodegen.invoke(NoiseCodegen.invoke(heightmap, "climate"), "biomeNoise");
            Object[] rows = com.wgaccel.ftf.FtfClimateGpu.rows(module);
            long[] cost = new long[4];
            for (int k = 0; k < 4; k++) {
               codegen.function(rows[k]);
               cost[k] = Math.max(1, codegen.cost(rows[k]));
            }

            for (int k = 0; k < 4; k++) {
               names.add(codegen.root(rows[k], "x", "z", "seed"));
               rowCosts.add(cost[k]);
            }

            chosen.add(module);
            climateKey = module;
         } catch (NoiseCodegen.Unsupported missing) {
            WorldgenAccelerator.LOG.info("WGA GPU tile noise: the climate stays on the CPU (no GPU version of {})", missing.kind);
         } catch (Exception failure) {
            WorldgenAccelerator.LOG.info("WGA GPU tile noise: the climate stays on the CPU ({})", failure.toString());
         }
      }

      if (chosen.isEmpty()) {
         WorldgenAccelerator.LOG.info("WGA GPU tile noise: none of the {} terrain populators found has a GPU version ({} unsupported; kinds without one: {})",
            found.size(), unsupported, missingKinds);
         return new Program(frequency, List.of(), new long[0], null, 0L);
      }

      String source = codegen.source(names);
      try {
         java.nio.file.Files.writeString(com.wgaccel.platform.Platform.logs().resolve("wgaccel-tile-noise.cu"), source,
            java.nio.charset.StandardCharsets.UTF_8);
      } catch (Exception ignored) {
      }

      long compileStart = System.nanoTime();
      Gpu gpu = new Gpu(GpuService.context(), source, "tile_noise.cu");
      IntBuffer nodeSeeds = MemoryUtil.memAllocInt(codegen.seeds().length).put(0, codegen.seeds());
      long seeds;
      try {
         seeds = gpu.upload(nodeSeeds);
      } catch (Throwable failure) {
         gpu.close();
         throw failure;
      } finally {
         MemoryUtil.memFree(nodeSeeds);
      }

      WorldgenAccelerator.LOG.info(String.format(Locale.ROOT,
         "WGA GPU tile noise: %d of %d terrain populators on the GPU (%d without a GPU version: %s; the rest cheap), costliest %,d noise samples per column; compiled in %.0f ms",
         chosen.size(), found.size(), unsupported, missingKinds, maxCost, (System.nanoTime() - compileStart) / 1.0e6));
      Program made = new Program(frequency, chosen, rowCosts.stream().mapToLong(Long::longValue).toArray(), gpu, seeds);
      if (climateKey != null) {
         made.climate = made.numbers.get(climateKey);
         com.wgaccel.ftf.FtfClimateGpu.ready(climateKey);
         WorldgenAccelerator.LOG.info("WGA GPU tile noise: the climate's noises on the GPU too (every block column)");
      }

      return made;
   }

   /** The populator's noise tree for this part (base, height, erosion, weirdness); the erosion one replaced when unused is given. */
   private static Object part(Object populator, String part, Object unusedErosion) throws Exception {
      return unusedErosion != null && part.equals("erosion") ? unusedErosion : NoiseCodegen.invoke(populator, part);
   }

   /** Every TerrainPopulator reachable from the terrain's populators (fields, arrays, lambdas' captured values); noise trees are not entered. */
   private static void walk(Object node, Set<Object> seen, List<Object> found, int depth) throws IllegalAccessException {
      if (node == null || depth > 40 || !seen.add(node)) {
         return;
      }

      Class<?> type = node.getClass();
      if (type.isArray()) {
         if (!type.getComponentType().isPrimitive()) {
            for (int i = 0; i < java.lang.reflect.Array.getLength(node); i++) {
               walk(java.lang.reflect.Array.get(node, i), seen, found, depth + 1);
            }
         }

         return;
      }

      String name = Names.className(type);
      if (name.endsWith(".TerrainPopulator")) {
         found.add(node);
         return;
      }

      boolean ftf = name.startsWith("etcodehome.freeterraforged.world.worldgen.cell") || type.isSynthetic() || name.contains("$$Lambda");
      if (!ftf) {
         return;
      }

      for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
         for (Field field : c.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) {
               continue;
            }

            try {
               field.setAccessible(true);
            } catch (RuntimeException inaccessible) {
               continue;
            }

            walk(field.get(node), seen, found, depth + 1);
         }
      }
   }

   public static String summary() {
      long batches = Math.max(1, BATCHES.sum());
      long allocated = 0, reused = 0;
      synchronized (PROGRAMS) {
         for (Object value : PROGRAMS.values()) if (value instanceof Program p && p.buffers != null) {
            allocated += p.buffers.made.sum(); reused += p.buffers.reused.sum();
         }
      }
      return String.format(Locale.ROOT,
         "WGA GPU tile noise: %,d tiles, %,d batches (dry pass %.1f ms, GPU %.1f ms per batch; %,d populator columns made); populator columns from the GPU %,d, on the CPU %,d; checked %,d: %s; buffer sets allocated %,d, reused %,d",
         TILES.sum(), BATCHES.sum(), DRY_NANOS.sum() / 1.0e6 / batches, GPU_NANOS.sum() / 1.0e6 / batches, MADE.sum(), USED.sum(), CPU.sum(), CHECKED.sum(),
         DIFFERENT.sum() == 0 ? "IDENTICAL" : DIFFERENT.sum() + " DIFFER", allocated, reused);
   }

   /** For the memory report: tiles whose GPU table is still held. */
   public static String memorySummary() {
      return "tile noise tables " + TABLES.size();
   }
}
