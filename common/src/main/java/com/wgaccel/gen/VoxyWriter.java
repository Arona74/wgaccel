package com.wgaccel.gen;

import com.wgaccel.Config;

import com.wgaccel.platform.Mc;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BooleanSupplier;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Voxy's LOD sections made from the GPU columns ({@link LodBuilder}) and put into the level's Voxy world ({@link
 * VoxyAccess}), a tile at a time: the {@code /wgaccel lod voxy} command ({@link VoxyLodGenerator}) and the automatic
 * generator ({@link VoxyAuto}) use it.
 *
 * <p>Two kinds of tile. With a column every 1-16 blocks (stride), a tile is 8 x 8 chunks, every chunk filled (one GPU
 * launch). With 32-256, one column every stride / 16 chunks: a tile is 7 x 7 cells of a grid of samples (8 x 8 of them,
 * one GPU launch, FreeTerraForged's fast cells), and between the samples each block column's ground is interpolated
 * from the four corners (rounded up or down at random by its fraction, so even slopes have no regular contour lines),
 * its blocks (layers, water, snow, ice, biome) one corner's, picked at random by the corners' weights (grass, sand and
 * rock blend instead of forming squares).
 *
 * <p>Each chunk is written from a little under the lowest ground around it (its neighbours' too: no holes in cliff
 * faces) up to one whole air section over the highest top around it. That air section matters for Voxy's coarse levels:
 * a coarse voxel is a block when any of its 8 children is one, and a face takes the light of the voxel in front of it;
 * without it that voxel is Voxy's empty air with light 0 and far terrain draws dark. A column: air with sky light above,
 * one snow block on cold dry ground, its fluid (ice on top when cold, sky light less one a block) between the ground and
 * its surface, the ground's layers (the surface's blocks), then the generator's default block.
 */
public final class VoxyWriter {
   /** Chunks per side of a near tile: one GPU launch (LodBuilder.BATCH chunks). */
   public static final int TILE = 8;
   /** Far tiles: grid cells per side (8 x 8 samples, one GPU launch; neighbouring tiles share their edge samples). */
   public static final int CELLS = 7;
   /** Blocks written under the lowest ground around a chunk. */
   private static final int UNDER = 8;
   private static final int SKY = 15;

   /** Which of a tile's chunks to write. */
   public interface ChunkTest {
      boolean write(int chunkX, int chunkZ);
   }

   final ServerLevel level;
   final LodBuilder builder;
   /** From this stride on one chunk's trees stand for 2 x 2 chunks. */
   private static final int SHARED_FROM = 64;
   final LodTarget target;
   /** voxyTrees: the stand-in trees ({@link LodTrees}). */
   private final LodTrees trees;
   /** voxyAronaLayers: AronaLayers' own layer placement on a stand-in chunk ({@link LodLayers}). */
   private final LodLayers layers;
   /** voxyStructures: the structure starts from the seed ({@link LodStructures}). */
   private final LodStructures structures;
   final int minY;
   final int height;
   private final ThreadLocal<Work> works = new ThreadLocal<>();
   public final LongAdder chunks = new LongAdder();
   /**
    * Chunks written so far, counted one by one as each is written (the rate shown: a far tile is hundreds of chunks and
    * takes a thread many seconds, so counting whole tiles made it jump between 0 and several times the real rate).
    */
   public final LongAdder written = new LongAdder();
   /** The ring's own count this thread's chunks go into as well ({@link VoxyAuto}: each ring's rate), or none. */
   final ThreadLocal<LongAdder> writtenOf = new ThreadLocal<>();

   private void countWritten() {
      this.written.increment();
      LongAdder ring = this.writtenOf.get();
      if (ring != null) {
         ring.increment();
      }
   }

   public final LongAdder sections = new LongAdder();
   /** voxyPregen: saved chunks written as they are, their sections and thread time (apart from the GPU columns' numbers). */
   public final LongAdder realChunks = new LongAdder();
   public final LongAdder realSections = new LongAdder();
   public final LongAdder realNanos = new LongAdder();
   public final LongAdder columnNanos = new LongAdder();
   public final LongAdder writeNanos = new LongAdder();
   public final LongAdder insertNanos = new LongAdder();
   /** voxyTrees: the time working out and drawing the trees (part of writeNanos). */
   public final LongAdder treeNanos = new LongAdder();
   /**
    * At most this many threads write a chunk's sections into Voxy at once (the rest wait their turn): many threads writing
    * while Voxy meshes and unloads the same sections hit a race in Voxy 0.2.16 (WorldSection.trySetFreed: "Section freed
    * while marked as dirty or in the save queue"), after which its threads wait for that section for ever
    * (ActiveSectionTracker.acquire spins until the section is loaded).
    */
   private volatile int maxWriters = Integer.MAX_VALUE;
   private volatile boolean closed;
   private final Object gate = new Object();
   private int writing;
   /** The threads writing into Voxy now, and since when (System.nanoTime): a write that never returns shows here. */
   private final java.util.concurrent.ConcurrentHashMap<Thread, Long> writingSince = new java.util.concurrent.ConcurrentHashMap<>();

   public VoxyWriter(ServerLevel level, LodTarget target, String name) {
      this.level = level;
      this.target = target;
      this.minY = Mc.minY(level);
      this.height = level.getHeight();
      this.builder = new LodBuilder(level, this.minY, this.height, name);
      this.trees = new LodTrees(target::block, level);
      this.layers = new LodLayers(level, target::block);
      this.structures = new LodStructures(level, new FeatureSandbox(level));
      this.learnt = new LearntGround(this);
   }

   /**
    * The game's side of the server's LODs ({@link com.wgaccel.client.RemoteLodClient}): only {@link #farFromSamples}, no
    * level (no builder, no features).
    */
   /** {@link #coverable}: null until looked up. */
   private volatile java.util.Set<Integer> coverable;

   public VoxyWriter(LodTarget target, int minY, int height) {
      this.level = null;
      this.target = target;
      this.minY = minY;
      this.height = height;
      this.builder = null;
      this.trees = null;
      this.layers = null;
      this.structures = null;
      this.learnt = null;
   }

   /**
    * A far tile here (outermost ring or not) draws the terrain only, none of the features on (as {@link #features} and
    * {@link #plant} decide it): its 8 x 8 samples are all it is ({@link #farSamples}).
    */
   public static boolean bareFar(boolean lastRing) {
      return !Config.VOXY_TREES.get().on(true, lastRing) && !Config.VOXY_LITHOS.get().on(true, lastRing)
         && !Config.VOXY_PLANTS.get().on(true, lastRing) && !(Config.VOXY_ARONA_LAYERS.get().on(true, lastRing) && LodLayers.available())
         && !Config.VOXY_TERRAIN_FEATURES.get().on(true, lastRing);
   }

   /**
    * A far tile's 8 x 8 sample columns (index a * 8 + b), what its chunks are made from: ids as the writer's target gives
    * them (the server's: block state ids, its own biome ids), layers[i * GROUND_DEPTH + k] the block k under the ground.
    */
   public static final class Samples {
      public static final int COUNT = (CELLS + 1) * (CELLS + 1);
      public final int[] ground = new int[COUNT];
      public final int[] surface = new int[COUNT];
      public final int[] fluid = new int[COUNT];
      public final int[] biome = new int[COUNT];
      public final int[] below = new int[COUNT];
      public final int[] highest = new int[COUNT];
      public final boolean[] soil = new boolean[COUNT];
      /** Snow depth: 0 none, 1-7 layers, 8 a snow block. */
      public final byte[] snow = new byte[COUNT];
      public final boolean[] ice = new boolean[COUNT];
      public final boolean[] rough = new boolean[COUNT];
      public final int[] layers = new int[COUNT * LodBuilder.GROUND_DEPTH];
      /** The chunks the test took (those the game is to write). */
      public int chunks;
      /** A tile with features: what they put on each chunk made from the samples (none for most chunks; empty when bare). */
      public final List<Overlay> overlays = new ArrayList<>();
   }

   /**
    * What the features (trees, a far ring's terrain features...) put on a chunk made from a far tile's samples, as the
    * sender made it: the columns they changed and their blocks over the ground (ids as the writer's target gives them).
    */
   public static final class Overlay {
      public static final int FIELDS = 6 + LodBuilder.GROUND_DEPTH;
      public int cx;
      public int cz;
      /** The highest tree or feature block (Integer.MIN_VALUE none), and the chunk's highest column after them. */
      public int treeTop = Integer.MIN_VALUE;
      public int highest;
      /**
       * Columns changed (z << 4 | x), each FIELDS values: ground, surface, fluid, biome, below, snow 1 | ice 2 | snow depth
       * << 2, layers; and
       * which of them changed (masks: bit f for field f, bit 6 + k for layer k): only those are sent and laid on.
       */
      public int[] columns = new int[0];
      public int[] values = new int[0];
      public long[] masks = new long[0];
      /** Blocks over the ground by section y: each entry id << 12 | (y & 15) << 8 | z << 4 | x, by index. */
      public final java.util.TreeMap<Integer, long[]> sections = new java.util.TreeMap<>();

      public boolean isEmpty() {
         return this.columns.length == 0 && this.sections.isEmpty();
      }
   }

   /**
    * Far tile (tx, tz) at the stride: its samples, nothing written (null: none of its chunks to write). Features on it
    * (not {@link #bareFar}): its chunks made as {@link #farTile} makes them, but kept as overlays instead of written.
    */
   public Samples farSamples(LodBuilder.Worker worker, int tx, int tz, int stride, boolean lastRing, ChunkTest test) {
      Work settings = this.work();
      settings.lastRing = lastRing;
      settings.dither = Config.VOXY_HEIGHT_DITHER.get();
      settings.stepSidesOn = Config.VOXY_STEP_SIDES.get();
      Work work = this.launchFar(worker, tx, tz, stride, test);
      if (work == null) {
         return null;
      }

      Samples samples = new Samples();
      for (int i = 0; i < Samples.COUNT; i++) {
         ChunkColumns c = work.columns[i];
         samples.ground[i] = c.ground[0];
         samples.surface[i] = c.surface[0];
         samples.fluid[i] = c.fluid[0];
         samples.biome[i] = c.biome[0];
         samples.below[i] = c.below[0];
         samples.highest[i] = c.highest;
         samples.soil[i] = c.soil[0];
         samples.snow[i] = c.snow[0];
         samples.ice[i] = c.ice[0];
         samples.rough[i] = c.rough;
         System.arraycopy(c.layers, 0, samples.layers, i * LodBuilder.GROUND_DEPTH, LodBuilder.GROUND_DEPTH);
      }

      int chunks = unit(stride);
      if (bareFar(lastRing) && !(this.skyOn(true, lastRing) && this.trees.sky.near(tx * chunks, tz * chunks, chunks))) {
         int unit = unit(stride);
         for (int cx = tx * unit; cx < (tx + 1) * unit; cx++) {
            for (int cz = tz * unit; cz < (tz + 1) * unit; cz++) {
               samples.chunks += test.write(cx, cz) ? 1 : 0;
            }
         }

         return samples;
      }

      work.capture = samples;
      try {
         samples.chunks = this.expandFar(work, tx, tz, stride, test);
      } finally {
         work.capture = null;
      }

      return samples;
   }

   /**
    * Far tile (tx, tz)'s chunks the test takes made from its samples (ids already this writer's target's) and written, as
    * {@link #farTile} makes them, with the sender's voxyHeightDither and voxyStepSides; no features. Returns how many.
    */
   public int farFromSamples(Samples samples, int tx, int tz, int stride, Config.VoxyDither dither, boolean stepSides, ChunkTest test) {
      Work work = this.work();
      work.bare = true;
      work.lastRing = false;
      work.dither = dither;
      work.stepSidesOn = stepSides;
      work.stride = 16;
      work.farStep = stride / 16;
      try {
         for (int i = 0; i < Samples.COUNT; i++) {
            ChunkColumns c = work.columns[i];
            c.ground[0] = samples.ground[i];
            c.surface[0] = samples.surface[i];
            c.fluid[0] = samples.fluid[i];
            c.biome[0] = samples.biome[i];
            c.biomes[0] = null;
            c.below[0] = samples.below[i];
            c.soil[0] = samples.soil[i];
            c.snow[0] = samples.snow[i];
            c.ice[0] = samples.ice[i];
            c.highest = samples.highest[i];
            c.rough = samples.rough[i];
            System.arraycopy(samples.layers, i * LodBuilder.GROUND_DEPTH, c.layers, 0, LodBuilder.GROUND_DEPTH);
            Arrays.fill(c.layerStates, 0, LodBuilder.GROUND_DEPTH, null);
            c.belowState[0] = null;
            c.fluidState[0] = null;
         }

         work.count = Samples.COUNT;
         work.overlays.clear();
         for (Overlay overlay : samples.overlays) {
            work.overlays.put(Mc.key(overlay.cx, overlay.cz), overlay);
         }

         return this.expandFar(work, tx, tz, stride, test);
      } finally {
         work.bare = false;
         work.overlays.clear();
         this.unpinAll(work);
      }
   }

   public void maxWriters(int writers) {
      this.maxWriters = Math.max(1, writers);
      synchronized (this.gate) {
         this.gate.notifyAll();
      }
   }

   /** How long the oldest write into Voxy still running has taken (ns), 0 when none runs. */
   public long longestWriteNanos() {
      long now = System.nanoTime();
      long longest = 0;
      for (long since : this.writingSince.values()) {
         longest = Math.max(longest, now - since);
      }

      return longest;
   }

   /** The world is closing: threads waiting for their turn to write leave (CancellationException), none enters. */
   public void close() {
      this.closed = true;
      synchronized (this.gate) {
         this.gate.notifyAll();
      }
   }

   void enter() {
      synchronized (this.gate) {
         while (this.writing >= this.maxWriters || this.closed) {
            if (this.closed) {
               throw new java.util.concurrent.CancellationException("the world is closing");
            }

            try {
               this.gate.wait(100L);
            } catch (InterruptedException interrupted) {
               Thread.currentThread().interrupt();
               throw new java.util.concurrent.CancellationException("stopping");
            }
         }

         this.writing++;
      }

      this.writingSince.put(Thread.currentThread(), System.nanoTime());
   }

   void leave() {
      this.writingSince.remove(Thread.currentThread());
      synchronized (this.gate) {
         this.writing--;
         this.gate.notify();
      }
   }

   /** Chunks per side of a tile at this stride. */
   public static int unit(int stride) {
      return stride > 16 ? CELLS * (stride / 16) : TILE;
   }

   /** This thread's GPU worker (waiting for the GPU fill while it is made); null: the CPU's getBaseHeight. */
   public LodBuilder.Worker worker(BooleanSupplier stopping) {
      return this.builder.worker(stopping);
   }

   /** The builder's numbers, for reports. */
   public LodBuilder builder() {
      return this.builder;
   }

   /** The level's Voxy world given back. */
   public void release() {
      this.target.release();
   }

   private Work work() {
      Work work = this.works.get();
      if (work == null) {
         work = new Work();
         this.works.set(work);
      }

      return work;
   }

   /**
    * Tile (tx, tz) at the stride (its size {@link #unit}): the chunks the test takes made and written. Returns how many
    * were written.
    */
   public int tile(LodBuilder.Worker worker, int tx, int tz, int stride, ChunkTest test) {
      return this.tile(worker, tx, tz, stride, false, test);
   }

   /** As {@link #tile}, the tile in the outermost ring or not (voxyTrees and the others at FAR leave that one out). */
   public int tile(LodBuilder.Worker worker, int tx, int tz, int stride, boolean lastRing, ChunkTest test) {
      Work settings = this.work();
      settings.lastRing = lastRing;
      settings.dither = Config.VOXY_HEIGHT_DITHER.get();
      settings.stepSidesOn = Config.VOXY_STEP_SIDES.get();
      try {
         return stride > 16 ? this.farTile(worker, tx, tz, stride, test) : this.nearTile(worker, tx, tz, stride, test);
      } finally {
         this.unpinAll(this.work());
      }
   }

   /**
    * Voxy's world sections the chunk's sections go into (levels 0-4, as WorldUpdater.insertUpdate takes them) held by us
    * while this thread writes there: insertUpdate acquires and releases each of them for every section, and each release
    * to no reference unloads it (saved by Voxy's saving service, then freed). That churn, hundreds of times a second over
    * the same sections, is where Voxy 0.2.16's race shows ("Section freed while marked as dirty or in the save queue",
    * after which its threads and ours wait for ever). Held, they unload once, when we let go: the 64 used last per
    * thread (a level-0 world section is 32^3 ids, 256 KB), all at the end of each tile.
    */
   private void pin(Work work, int cx, int sy, int cz) {
      if (!this.target.pins()) {
         return;
      }

      for (int lvl = 0; lvl <= 4; lvl++) {
         int x = cx >> (lvl + 1);
         int y = sy >> (lvl + 1);
         int z = cz >> (lvl + 1);
         long key = (long)lvl << 60 | ((long)x & 0xFFFFFL) << 40 | ((long)y & 0xFFFL) << 28 | (long)z & 0xFFFFFL;
         if (work.pinned.get(key) == null) {
            Object section = this.target.pin(lvl, x, y, z);
            if (section != null) {
               work.pinned.put(key, section);
            }
         }
      }
   }

   private void unpinAll(Work work) {
      if (work.pinned.isEmpty()) {
         return;
      }

      this.writingSince.put(Thread.currentThread(), System.nanoTime());
      try {
         for (Object section : work.pinned.values()) {
            this.target.unpin(section);
         }

         work.pinned.clear();
      } finally {
         this.writingSince.remove(Thread.currentThread());
      }
   }

   private int nearTile(LodBuilder.Worker worker, int tx, int tz, int stride, ChunkTest test) {
      Work work = this.work();
      work.stride = stride;
      List<ChunkPos> batch = worker != null ? worker.batch : new ArrayList<>(LodBuilder.BATCH);
      batch.clear();
      for (int dx = 0; dx < TILE; dx++) {
         for (int dz = 0; dz < TILE; dz++) {
            int x = tx * TILE + dx;
            int z = tz * TILE + dz;
            if (test.write(x, z)) {
               batch.add(Mc.chunk(Mc.key(x, z)));
            }
         }
      }

      int n = batch.size();
      if (n == 0) {
         return 0;
      }

      long start = System.nanoTime();
      work.count = 0;
      work.farLaunch = false;
      if (worker != null) {
         // Every chunk: exact (FreeTerraForged's region filters; its fast cells were no faster at 1-16 blocks apart).
         this.builder.launch(worker, stride, 0, true, work);
      } else {
         LodBuilder.Column column = new LodBuilder.Column();
         for (ChunkPos pos : batch) {
            work.chunk(pos, 16 / stride, stride);
            this.builder.cpuChunk(pos, 16 / stride, stride, column, work);
         }
      }

      work.byPos.clear();
      work.around.forget();
      for (int c = 0; c < work.count; c++) {
         work.byPos.put(Mc.key(work.columns[c].pos), work.columns[c]);
      }

      if (this.trees.anyRuns()) {
         // The features run as they are read the ground around: the ring of chunks around the tile, and the tile's chunks
         // not written, worked out too (one more launch; never written).
         batch.clear();
         for (int dx = -1; dx <= TILE && batch.size() < LodBuilder.BATCH; dx++) {
            for (int dz = -1; dz <= TILE && batch.size() < LodBuilder.BATCH; dz++) {
               long key = Mc.key(tx * TILE + dx, tz * TILE + dz);
               if (!work.byPos.containsKey(key)) {
                  batch.add(Mc.chunk(key));
               }
            }
         }

         if (!batch.isEmpty()) {
            work.intoMargin = true;
            work.marginCount = 0;
            try {
               if (worker != null) {
                  this.builder.launch(worker, stride, 0, true, work);
               } else {
                  LodBuilder.Column column = new LodBuilder.Column();
                  for (ChunkPos pos : batch) {
                     work.chunk(pos, 16 / stride, stride);
                     this.builder.cpuChunk(pos, 16 / stride, stride, column, work);
                  }
               }
            } finally {
               work.intoMargin = false;
            }

            for (int c = 0; c < work.marginCount; c++) {
               work.byPos.put(Mc.key(work.margin[c].pos), work.margin[c]);
            }
         }
      }

      this.columnNanos.add(System.nanoTime() - start);

      long insertNanos = 0;
      long writeStart = System.nanoTime();
      for (int c = 0; c < work.count; c++) {
         ChunkColumns chunk = work.columns[c];
         int cx = Mc.x(chunk.pos);
         int cz = Mc.z(chunk.pos);
         // Down to the lowest ground around the chunk, up to over the highest top around it (a neighbour outside the
         // tile: 16 blocks under its own lowest, over its own highest).
         int lowest = chunk.lowest;
         int highest = chunk.highest;
         for (int d = 0; d < 4; d++) {
            ChunkColumns next = work.byPos.get(Mc.key(cx + (d == 0 ? 1 : d == 1 ? -1 : 0), cz + (d == 2 ? 1 : d == 3 ? -1 : 0)));
            lowest = Math.min(lowest, next != null ? next.lowest : chunk.lowest - 16);
            highest = Math.max(highest, next != null ? next.highest : chunk.highest + 16);
         }

         if (work.survey) {
            // /wgaccel lod trees: the trees worked out (LodTreeStats' record), nothing written into Voxy.
            this.plant(work, chunk);
            continue;
         }

         insertNanos += this.writeChunk(work, chunk, lowest, highest);
      }

      this.writeNanos.add(System.nanoTime() - writeStart - insertNanos);
      this.insertNanos.add(insertNanos);
      this.chunks.add(work.survey ? 0 : n);
      return n;
   }

   /**
    * {@code /wgaccel lod trees}: tile (tx, tz) at full detail worked out as the generator would, its trees counted
    * ({@link LodTreeStats}) for the chunks the test takes; nothing written into Voxy.
    */
   public int survey(LodBuilder.Worker worker, int tx, int tz, ChunkTest test) {
      Work work = this.work();
      work.survey = true;
      try {
         return this.nearTile(worker, tx, tz, 1, test);
      } finally {
         work.survey = false;
      }
   }

   private int farTile(LodBuilder.Worker worker, int tx, int tz, int stride, ChunkTest test) {
      Work work = this.launchFar(worker, tx, tz, stride, test);
      if (work == null) {
         return 0;
      }

      CoarseSections.Engine engine = Config.VOXY_COARSE_FAR.get() ? this.target.coarse() : null;
      if (engine == null || !CoarseSections.use()) {
         return this.expandFar(work, tx, tz, stride, test);
      }

      CoarseSections.Tile tile = new CoarseSections.Tile(engine);
      work.coarse = tile;
      work.coarseLevel = CoarseSections.level(stride);
      try {
         return this.expandFar(work, tx, tz, stride, test);
      } finally {
         work.coarse = null;
         this.writingSince.put(Thread.currentThread(), System.nanoTime());
         long finish = System.nanoTime();
         try {
            tile.finish();
         } finally {
            this.writingSince.remove(Thread.currentThread());
            this.insertNanos.add(System.nanoTime() - finish);
            this.sections.add(tile.sections);
         }
      }
   }

   /** A far tile's samples worked out into work.columns (null: none of its chunks to write). */
   private Work launchFar(LodBuilder.Worker worker, int tx, int tz, int stride, ChunkTest test) {
      int step = stride / 16;
      int unit = CELLS * step;
      boolean any = false;
      for (int cx = tx * unit; cx < (tx + 1) * unit && !any; cx++) {
         for (int cz = tz * unit; cz < (tz + 1) * unit && !any; cz++) {
            any = test.write(cx, cz);
         }
      }

      if (!any) {
         return null;
      }

      Work work = this.work();
      work.stride = 16;
      work.farStep = step;
      work.farLaunch = true;
      int sample0X = tx * CELLS;
      int sample0Z = tz * CELLS;
      List<ChunkPos> batch = worker != null ? worker.batch : new ArrayList<>(LodBuilder.BATCH);
      batch.clear();
      for (int a = 0; a <= CELLS; a++) {
         for (int b = 0; b <= CELLS; b++) {
            batch.add(Mc.chunk(Mc.key((sample0X + a) * step, (sample0Z + b) * step)));
         }
      }

      long start = System.nanoTime();
      work.count = 0;
      if (worker != null) {
         // FreeTerraForged's fast cells (FtfLodCells: its terrain for the sample columns only, without whole regions'
         // filters), whatever Distant Horizons' distantHorizonsFastFrom says: with the CLIENT preset that is 6 (64 blocks),
         // so stride 32 built whole regions per sample and ran at full detail's rate (~1,000 chunks/s, 19 Nov 2026).
         this.builder.launch(worker, 16, 16, true, work);
      } else {
         LodBuilder.Column column = new LodBuilder.Column();
         for (ChunkPos pos : batch) {
            work.chunk(pos, 1, 16);
            this.builder.cpuChunk(pos, 1, 16, column, work);
         }
      }

      this.columnNanos.add(System.nanoTime() - start);
      return work;
   }

   /**
    * A far tile's chunks the test takes interpolated from its samples (work.columns) and written; returns how many.
    * From the heights before erosion, as the samples: its trees ask Lifeforged's filters here, and exact heights had a
    * whole region eroded for them, half of the far rings' time (1 Jan 2027).
    */
   private int expandFar(Work work, int tx, int tz, int stride, ChunkTest test) {
      int[] written = new int[1];
      com.wgaccel.ftf.LifeforgedLod.withoutErosion(() -> written[0] = this.expandFarNow(work, tx, tz, stride, test));
      return written[0];
   }

   private int expandFarNow(Work work, int tx, int tz, int stride, ChunkTest test) {
      work.tileStride = stride;
      int step = stride / 16;
      int unit = CELLS * step;
      int sample0X = tx * CELLS;
      int sample0Z = tz * CELLS;
      // work.columns[a * 8 + b]: sample (a, b), its value in column 0 (the sample's whole chunk was filled with it).
      long writeStart = System.nanoTime();
      long insertNanos = 0;
      int span = step * 16;
      int originX = sample0X * span;
      int originZ = sample0Z * span;
      ChunkColumns out = work.out;
      int written = 0;
      // Coarse and without features: only the columns its voxels are made from.
      boolean few = work.coarse != null && bareFar(work.lastRing);
      for (int i = 0; i < work.count && few; i++) {
         // Lifeforged's rock rule (rockSnow) reads the columns around.
         few = work.columns[i].snow[0] == 0 || Float.isNaN(work.columns[i].slope[0]);
      }

      int voxel = few ? 1 << work.coarseLevel : 1;
      boolean sky = !work.bare && this.skyOn(true, work.lastRing);
      for (int cx = tx * unit; cx < (tx + 1) * unit; cx++) {
         for (int cz = tz * unit; cz < (tz + 1) * unit; cz++) {
            if (!test.write(cx, cz)) {
               continue;
            }

            int a = (cx * 16 - originX) / span;
            int b = (cz * 16 - originZ) / span;
            ChunkColumns c00 = work.columns[a * 8 + b];
            ChunkColumns c10 = work.columns[(a + 1) * 8 + b];
            ChunkColumns c01 = work.columns[a * 8 + b + 1];
            ChunkColumns c11 = work.columns[(a + 1) * 8 + b + 1];
            out.pos = Mc.chunk(Mc.key(cx, cz));
            out.rough = c00.rough || c10.rough || c01.rough || c11.rough;
            int lowest = Math.min(Math.min(c00.ground[0], c10.ground[0]), Math.min(c01.ground[0], c11.ground[0]));
            int cellX = originX + a * span;
            int cellZ = originZ + b * span;
            if (voxel > 1 && !(sky && this.trees.sky.near(cx, cz))) {
               interpolate(out, cx, cz, cellX, cellZ, span, voxel, c00, c10, c01, c11);
               this.learntGround(work, out, voxel);
               clearTrees(work);
               this.learntForests(work, out, voxel);
               long coarse = this.writeCoarse(work, out, lowest);
               if (coarse >= 0) {
                  insertNanos += coarse;
                  this.countWritten();
                  written++;
                  continue;
               }
            }

            interpolate(out, cx, cz, cellX, cellZ, span, 1, c00, c10, c01, c11);
            this.learntGround(work, out, 1);
            int highest = Math.max(Math.max(c00.highest, c10.highest), Math.max(c01.highest, c11.highest));
            insertNanos += this.writeChunk(work, out, lowest, highest);
            written++;
         }
      }

      this.writeNanos.add(System.nanoTime() - writeStart - insertNanos);
      this.insertNanos.add(insertNanos);
      this.chunks.add(written);
      return written;
   }

   /**
    * A far chunk's columns between its cell's four samples (the cell from block (cellX, cellZ), span blocks wide): every
    * column, or (coarse) the middle one of each voxel of this many blocks.
    */
   private static void interpolate(ChunkColumns out, int cx, int cz, int cellX, int cellZ, int span, int every, ChunkColumns c00, ChunkColumns c10,
      ChunkColumns c01, ChunkColumns c11) {
      out.highest = Integer.MIN_VALUE;
      for (int x = every / 2; x < 16; x += every) {
         double fx = (cx * 16 + x - cellX) / (double)span;
         for (int z = every / 2; z < 16; z += every) {
            double fz = (cz * 16 + z - cellZ) / (double)span;
            double w00 = (1 - fx) * (1 - fz);
            double w10 = fx * (1 - fz);
            double w01 = (1 - fx) * fz;
            double w11 = fx * fz;
            // Rounded up or down at random by its fraction: even slopes' 1-block steps then have ragged edges,
            // not regular contour lines (stripes and moire far away).
            double exact = w00 * c00.ground[0] + w10 * c10.ground[0] + w01 * c01.ground[0] + w11 * c11.ground[0];
            int ground = (int)Math.floor(exact);
            ground += random(cz * 16 + z + 0x5F3759DF, cx * 16 + x) < exact - ground ? 1 : 0;
            double r = random(cx * 16 + x, cz * 16 + z);
            ChunkColumns from = r < w00 ? c00 : r < w00 + w10 ? c10 : r < w00 + w10 + w01 ? c01 : c11;
            int col = z << 4 | x;
            // Water where the ground between the samples is under the water of one of them: a shore is a line then. (Each
            // column as wet as its random sample: a coast of loose sand and water some 30 blocks wide.)
            ChunkColumns water = null;
            double most = 0;
            for (int c = 0; c < 4; c++) {
               ChunkColumns corner = c == 0 ? c00 : c == 1 ? c10 : c == 2 ? c01 : c11;
               double weight = c == 0 ? w00 : c == 1 ? w10 : c == 2 ? w01 : w11;
               if (weight > most && corner.surface[0] > corner.ground[0] && exact < corner.surface[0] - 0.5) {
                  water = corner;
                  most = weight;
               }
            }

            boolean wet = water != null;
            if (wet) {
               ground = Math.min(ground, water.surface[0] - 1);
            } else if (from.surface[0] > from.ground[0]) {
               ground = Math.max(ground, from.surface[0]);
            }

            out.ground[col] = ground;
            out.surface[col] = wet ? water.surface[0] : ground;
            out.fluid[col] = wet ? water.fluid[0] : 0;
            out.ice[col] = wet && water.ice[0];
            out.snow[col] = wet ? 0 : from.snow[0];
            out.slope[col] = from.slope[0];
            out.biome[col] = from.biome[0];
            out.biomes[col] = from.biomes[0];
            out.soil[col] = from.soil[0];
            out.below[col] = from.below[0];
            System.arraycopy(from.layerStates, 0, out.layerStates, col * LodBuilder.GROUND_DEPTH, LodBuilder.GROUND_DEPTH);
            out.belowState[col] = from.belowState[0];
            out.fluidState[col] = wet ? water.fluidState[0] : null;
            System.arraycopy(from.layers, 0, out.layers, col * LodBuilder.GROUND_DEPTH, LodBuilder.GROUND_DEPTH);
            out.highest = Math.max(out.highest, out.snow[col] > 0 ? out.surface[col] + 1 : out.surface[col]);
         }
      }
   }

   /**
    * voxyCoarseFar: the chunk's columns (and work.trees) written at Voxy's coarse levels; the time it took, or -1 when
    * finer data is there (then the chunk goes in block by block).
    */
   private long writeCoarse(Work work, ChunkColumns chunk, int lowest) {
      CoarseSections.Columns c = work.coarseColumns;
      c.ground = chunk.ground;
      c.surface = chunk.surface;
      c.fluid = chunk.fluid;
      c.biome = chunk.biome;
      c.snow = chunk.snow;
      c.ice = chunk.ice;
      c.layers = chunk.layers;
      c.depth = LodBuilder.GROUND_DEPTH;
      c.below = chunk.below;
      c.above = work.trees;
      c.aboveTop = work.treeTop;
      c.snowBlock = work.snowIds[8];
      c.iceBlock = work.iceId;
      c.stepSides = work.stepSidesOn;
      c.bottom = lowest - UNDER;
      c.minY = this.minY;
      c.maxY = this.minY + this.height;
      this.enter();
      try {
         long start = System.nanoTime();
         return work.coarse.write(Mc.x(chunk.pos), Mc.z(chunk.pos), work.coarseLevel, c) ? System.nanoTime() - start : -1;
      } finally {
         this.leave();
      }
   }

   /** One chunk's columns as Voxy block and biome ids, index z << 4 | x. */
   private static final class ChunkColumns {
      ChunkPos pos;
      final int[] ground = new int[256];
      final int[] surface = new int[256];
      final int[] fluid = new int[256];
      final int[] biome = new int[256];
      @SuppressWarnings("unchecked")
      final Holder<Biome>[] biomes = new Holder[256];
      /** The ground's top block is soil a tree grows on (dirt, grass, podzol...). */
      final boolean[] soil = new boolean[256];
      /** Snow depth: 0 none, 1-7 layers, 8 a snow block. */
      final byte[] snow = new byte[256];
      /** Lifeforged's rock rule's slope ({@link LodBuilder.Column#slope}), NaN where it does not apply. */
      final float[] slope = new float[256];
      final boolean[] ice = new boolean[256];
      /** layers[col * GROUND_DEPTH + k]: the block k under the ground. */
      final int[] layers = new int[256 * LodBuilder.GROUND_DEPTH];
      final int[] below = new int[256];
      /** Near tiles: the ground's top block and the fluid over it, for the features run as they are ({@link FeatureSandbox}). */
      final BlockState[] layerStates = new BlockState[256 * LodBuilder.GROUND_DEPTH];

      /** The ground's top block is a snow block or powder snow. */
      boolean snowGround(int col) {
         BlockState top = this.layerStates[col * LodBuilder.GROUND_DEPTH];
         return top != null && (top.is(Blocks.SNOW_BLOCK) || top.is(Blocks.POWDER_SNOW));
      }
      final BlockState[] belowState = new BlockState[256];
      final BlockState[] fluidState = new BlockState[256];
      int lowest;
      int highest;
      /** Some of its columns are rough ({@link LodBuilder.Column#rough}). */
      boolean rough;
   }

   /** One thread's buffers; the sink the builder hands a launch's columns to. */
   private final class Work implements LodBuilder.Sink {
      final ChunkColumns[] columns = new ChunkColumns[LodBuilder.BATCH];
      /**
       * The chunks around a near tile (and those in it not written), worked out but never written: the ground the
       * features run as they are read past the tile's edge (repeating its edge column instead made a false step there,
       * which Lithos took for a cliff: lines of rock along the tiles' edges).
       */
      final ChunkColumns[] margin = new ChunkColumns[LodBuilder.BATCH];
      boolean intoMargin;
      int marginCount;
      final Map<Long, ChunkColumns> byPos = new HashMap<>();
      /** Far tiles: the interpolated chunk being written. */
      final ChunkColumns out = new ChunkColumns();
      /** voxyStepSides: each column's lowest neighbour ground, and whether it is on for the chunk being written. */
      final int[] lowNeighbour = new int[256];
      boolean stepSides;
      /** Each tree's checks (its base, Integer.MIN_VALUE: it does not grow) and its blocks (x, y, z from its base, id, solid). */
      final Map<LodTrees.Tree, Integer> bases = new java.util.LinkedHashMap<>(4096, 0.75F, true) {
         @Override
         protected boolean removeEldestEntry(Map.Entry<LodTrees.Tree, Integer> eldest) {
            return this.size() > 16384;
         }
      };
      final Map<LodTrees.Tree, int[]> grown = new java.util.LinkedHashMap<>(1024, 0.75F, true) {
         @Override
         protected boolean removeEldestEntry(Map.Entry<LodTrees.Tree, int[]> eldest) {
            return this.size() > 2048;
         }
      };
      /** Voxy's world sections this thread holds while writing ({@link #pin}): the 64 used last, the eldest let go. */
      final Map<Long, Object> pinned = new java.util.LinkedHashMap<>(128, 0.75F, true) {
         @Override
         protected boolean removeEldestEntry(Map.Entry<Long, Object> eldest) {
            if (this.size() > 64) {
               VoxyWriter.this.target.unpin(eldest.getValue());
               return true;
            }

            return false;
         }
      };
      /** {@link #survey}: the trees counted, nothing written. */
      boolean survey;
      /** voxyTrees: the chunk being written's trees, per section (y >> 4): Voxy block ids, 0 none; spare arrays. */
      final Map<Integer, int[]> trees = new HashMap<>();
      final ArrayDeque<int[]> spare = new ArrayDeque<>();
      @SuppressWarnings("unchecked")
      final Holder<Biome>[] seen = new Holder[16];
      /** How many of seen, as {@link #runsOf} last found them. */
      int seenCount;
      int treeTop;
      /** The features run as they are over the chunk being written (from its biomes and its neighbours'). */
      final List<LodTrees.Run> runs = new ArrayList<>();
      /** The level a feature run as it is reads: the chunk being written's columns and the tile's around it. */
      final Around around = new Around();
      /**
       * The plants placed before the trees over the 3 x 3 chunks around the one written (48 x 48, x then z): 0 none, 1 one a
       * tree replaces (grass), 2 one it cannot (pink petals...).
       */
      final byte[] covered = new byte[48 * 48];
      final int[] topsBefore = new int[16];
      /** Each column's highest leaves (Integer.MIN_VALUE: none): snow goes on them where the ground is snowy. */
      final int[] leafTop = new int[256];
      /** Each column's highest AronaLayers layer (Integer.MIN_VALUE: none): a plant there stands on it, a block higher. */
      final int[] layerTop = new int[256];
      /**
       * The trees standing so far around the chunk being written (its 3 x 3 chunks, taken in order of x then z, the same
       * order whichever of them is written): trunk x, z and crown radius.
       */
      final int[] standing = new int[3 * 2048];
      /** Each one's {@link LodTrees.Stand#group}, 0: none. */
      final long[] standingGroup = new long[2048];
      int standingCount;
      final int snowId;
      /** The snow blocks by depth (1-8; {@link LodBuilder#snow(int)}). */
      final int[] snowIds = new int[9];
      final int iceId;
      Object section;
      int count;
      /** The launch's column spacing (a column fills stride x stride block columns). */
      int stride;
      /** The far tile's own stride (stride is 16 in all of these). */
      int tileStride;
      /** The tile is in the outermost ring (the features at FAR leave it out). */
      boolean lastRing;
      /** Far tiles: the chunks between two sample columns (the ring's stride / 16). */
      int farStep = 1;
      /** The builder's launch is a far tile's samples (voxySnowDepth's NEAR leaves them at one layer). */
      boolean farLaunch;
      /** voxyCoarseFar: the far tile's coarse sections (null: block by block), the level its chunks start at. */
      CoarseSections.Tile coarse;
      int coarseLevel;
      final CoarseSections.Columns coarseColumns = new CoarseSections.Columns();
      /** {@link #farFromSamples}: the terrain only (no features, no level), with the sender's overlays laid on. */
      boolean bare;
      /** {@link #forest}: the trees alone. */
      boolean treesOnly;
      final Map<Long, Overlay> overlays = new HashMap<>();
      /** {@link #farSamples} with features: each chunk's overlay kept here, nothing written. */
      Samples capture;
      /** The chunk's columns before the features (capture), to find what they changed. */
      final ChunkColumns before = new ChunkColumns();
      /** voxyHeightDither and voxyStepSides for this tile (the sender's for {@link #farFromSamples}). */
      Config.VoxyDither dither = Config.VoxyDither.FAR;
      boolean stepSidesOn;
      ChunkColumns current;

      Work() {
         for (int i = 0; i < this.columns.length; i++) {
            this.columns[i] = new ChunkColumns();
            this.margin[i] = new ChunkColumns();
         }

         this.snowId = VoxyWriter.this.target.block(LodBuilder.snow());
         for (int depth = 1; depth <= 8; depth++) {
            this.snowIds[depth] = VoxyWriter.this.target.block(LodBuilder.snow(depth));
         }
         this.iceId = VoxyWriter.this.target.block(Blocks.ICE.defaultBlockState());
      }

      /** The columns around the chunk being written (as {@link #groundAt}: outside the tile, its nearest edge column). */
      final class Around implements FeatureSandbox.Columns {
         ChunkColumns chunk;
         int x0;
         int z0;
         private ChunkColumns found;
         /**
          * The last neighbour asked (a feature reads the same few chunks over and over), for the chunk at (lastX0, lastZ0)
          * only: the tile's columns are reused for the next tile.
          */
         private long lastKey = Long.MIN_VALUE;
         private int lastX0 = Integer.MIN_VALUE;
         private int lastZ0 = Integer.MIN_VALUE;
         private ChunkColumns last;

         /** A new tile: its neighbours are other chunks. */
         void forget() {
            this.lastKey = Long.MIN_VALUE;
            this.last = null;
         }

         private int find(int x, int z) {
            if (x >= this.x0 && x < this.x0 + 16 && z >= this.z0 && z < this.z0 + 16) {
               this.found = this.chunk;
               return (z - this.z0) << 4 | x - this.x0;
            }

            ChunkColumns other = null;
            if (this.chunk != Work.this.out) {
               long key = Mc.key(x >> 4, z >> 4);
               if (key != this.lastKey || this.x0 != this.lastX0 || this.z0 != this.lastZ0) {
                  this.last = Work.this.byPos.get(key);
                  this.lastKey = key;
                  this.lastX0 = this.x0;
                  this.lastZ0 = this.z0;
               }

               other = this.last;
            }

            if (other != null) {
               this.found = other;
               return (z & 15) << 4 | x & 15;
            }

            this.found = this.chunk;
            return Math.clamp(z - this.z0, 0, 15) << 4 | Math.clamp(x - this.x0, 0, 15);
         }

         @Override
         public int ground(int x, int z) {
            int col = this.find(x, z);
            return this.found.ground[col];
         }

         @Override
         public int surface(int x, int z) {
            int col = this.find(x, z);
            return this.found.surface[col];
         }

         @Override
         public BlockState layer(int x, int z, int k) {
            int col = this.find(x, z);
            return k < LodBuilder.GROUND_DEPTH ? this.found.layerStates[col * LodBuilder.GROUND_DEPTH + k] : this.found.belowState[col];
         }

         @Override
         public BlockState fluid(int x, int z) {
            int col = this.find(x, z);
            return this.found.fluidState[col];
         }

         @Override
         public Holder<Biome> biome(int x, int z) {
            int col = this.find(x, z);
            return this.found.biomes[col];
         }
      }

      @Override
      public boolean deepSnow() {
         return Config.VOXY_SNOW_DEPTH.get().on(this.farLaunch, this.lastRing);
      }

      @Override
      public boolean snowPasses() {
         return snowPassesOn(this.farLaunch, this.lastRing);
      }

      @Override
      public void chunk(ChunkPos pos, int n, int fillStride) {
         ChunkColumns chunk = this.intoMargin ? this.margin[this.marginCount++] : this.columns[this.count++];
         chunk.pos = pos;
         chunk.lowest = Integer.MAX_VALUE;
         chunk.highest = Integer.MIN_VALUE;
         chunk.rough = false;
         this.current = chunk;
      }

      @Override
      public void column(ChunkPos pos, int i, int j, LodBuilder.Column c) {
         LodTarget target = VoxyWriter.this.target;
         ChunkColumns chunk = this.current;
         int bottom = VoxyWriter.this.minY - 1;
         int ground = c.ground == LodColumns.NONE ? bottom : c.ground;
         int surface = c.surface == LodColumns.NONE ? ground : Math.max(ground, c.surface);
         int fluid = surface > ground ? target.block(c.top) : 0;
         int biome = target.biome(c.biome);
         int below = target.block(c.below);
         BlockState top = c.layers == null ? c.groundTop : c.layers[0];
         boolean soil = top != null && Mc.soil(top);
         int s = this.stride;
         int at = -1;
         for (int x = i * s; x < Math.min(16, i * s + s); x++) {
            for (int z = j * s; z < Math.min(16, j * s + s); z++) {
               int col = z << 4 | x;
               chunk.ground[col] = ground;
               chunk.surface[col] = surface;
               chunk.fluid[col] = fluid;
               chunk.biome[col] = biome;
               chunk.biomes[col] = c.biome;
               chunk.soil[col] = soil;
               chunk.snow[col] = (byte)c.snow;
               chunk.slope[col] = c.slope;
               chunk.ice[col] = c.ice;
               chunk.below[col] = below;
               for (int k = 0; k < LodBuilder.GROUND_DEPTH; k++) {
                  chunk.layerStates[col * LodBuilder.GROUND_DEPTH + k] = c.layers == null ? c.groundTop : c.layers[k];
               }

               chunk.belowState[col] = c.below;
               chunk.fluidState[col] = surface > ground ? c.top : null;
               int base = col * LodBuilder.GROUND_DEPTH;
               if (at >= 0) {
                  System.arraycopy(chunk.layers, at, chunk.layers, base, LodBuilder.GROUND_DEPTH);
               } else {
                  for (int k = 0; k < LodBuilder.GROUND_DEPTH; k++) {
                     chunk.layers[base + k] = target.block(c.layers == null ? c.groundTop : c.layers[k]);
                  }

                  at = base;
               }
            }
         }

         chunk.lowest = Math.min(chunk.lowest, ground);
         chunk.highest = Math.max(chunk.highest, c.snow > 0 ? surface + 1 : surface);
         chunk.rough |= c.rough;
      }
   }

   /** The chunk's sections from under lowest up to one whole air section over the one holding highest; returns the insert time. */
   private long writeChunk(Work work, ChunkColumns chunk, int lowest, int highest) {
      this.countWritten();
      int cx = Mc.x(chunk.pos);
      int cz = Mc.z(chunk.pos);
      shape(chunk, work);
      if (work.capture != null) {
         keep(chunk, work.before);
      }

      long trees = System.nanoTime();
      boolean learn = chunk != work.out && work.stride == 1 && !work.bare && work.capture == null && this.learnt != null;
      for (int i = 0; i < 16 && learn; i++) {
         work.topsBefore[i] = chunk.layers[((i >> 2) * 4 + 1 << 4 | (i & 3) * 4 + 2) * LodBuilder.GROUND_DEPTH];
      }

      this.plant(work, chunk);
      if (learn) {
         this.learnGround(work, chunk);
      }

      if (work.bare) {
         lay(work, chunk, work.overlays.get(Mc.key(cx, cz)));
      } else {
         if (chunk == work.out && work.coarse != null && !Config.VOXY_TREES.get().on(true, work.lastRing)) {
            this.learntForests(work, chunk, 1);
         }

         this.rockSnow(work, chunk);
         if (work.treeTop != Integer.MIN_VALUE) {
            this.coverPlants(work, chunk);
            this.snowOnTrees(work, chunk);
         }
      }

      this.treeNanos.add(System.nanoTime() - trees);
      if (work.capture != null) {
         Overlay overlay = overlay(work, chunk, cx, cz);
         if (!overlay.isEmpty()) {
            work.capture.overlays.add(overlay);
         }

         return 0;
      }

      if (work.coarse != null) {
         long coarse = this.writeCoarse(work, chunk, lowest);
         if (coarse >= 0) {
            return coarse;
         }
      }

      int topSection = (this.minY + this.height - 1) >> 4;
      int from = Math.max(this.minY, lowest - UNDER) >> 4;
      int to = Math.min(topSection, (Math.max(Math.max(highest, chunk.highest), work.treeTop) >> 4) + 1);
      if (work.section == null) {
         work.section = this.target.section(cx, from, cz);
      }

      long insertNanos = 0;
      long[] data = this.target.data(work.section);
      this.enter();
      try {
         // Taller terrain written here before (another ring's, with other samples) would be left floating over this one; and
         // this one, at its ring's edge, over lower terrain.
         CoarseSections.Engine engine = this.target.coarse();
         if (engine != null) {
            int lowest4 = this.minY >> 4;
            int old = CoarseSections.highest(engine, cx, cz, lowest4, topSection);
            if (old >= lowest4) {
               to = Math.max(to, old);
               from = Math.min(from, CoarseSections.lowestTop(engine, cx, cz, lowest4, old));
            }
         }

         for (int sy = from; sy <= to; sy++) {
            this.pin(work, cx, sy, cz);
            int nonAir = fill(chunk, work, data, sy << 4, work.trees.get(sy));
            long insert = System.nanoTime();
            this.target.insert(work.section, cx, sy, cz, nonAir);
            insertNanos += System.nanoTime() - insert;
            this.sections.increment();
         }

         long done = System.nanoTime();
         this.target.chunkDone(cx, cz, chunk.rough);
         insertNanos += System.nanoTime() - done;
      } finally {
         this.leave();
      }

      return insertNanos;
   }

   /** voxyPregen SURFACE: blocks written under the lowest floor around a saved chunk (cave mouths, cliff feet, river beds). */
   private static final int REAL_UNDER = 16;

   /**
    * voxyPregen: saved finished chunks written as they are ({@link RealChunk}: their blocks, biomes and saved light, as
    * Voxy's own import makes them). SURFACE: from {@link #REAL_UNDER} under the lowest floor around each chunk (its
    * neighbours' too, when read: no holes in cliff faces; else 16 under its own) up to one air section over the highest top
    * around it (the air Voxy's coarse levels take their light from, as {@link #writeChunk}); ALL: from the bottom of the
    * level. Returns how many were written.
    */
   public int realChunks(java.util.Collection<RealChunk> chunks, boolean surfaceOnly) {
      if (chunks.isEmpty()) {
         return 0;
      }

      Work work = this.work();
      Map<Long, RealChunk> byPos = new java.util.HashMap<>();
      for (RealChunk chunk : chunks) {
         byPos.put(Mc.key(chunk.x, chunk.z), chunk);
      }

      java.util.IdentityHashMap<BlockState, Integer> blockIds = new java.util.IdentityHashMap<>();
      java.util.IdentityHashMap<Holder<Biome>, Integer> biomeIds = new java.util.IdentityHashMap<>();
      long start = System.nanoTime();
      int topSection = (this.minY + this.height - 1) >> 4;
      try {
         for (RealChunk chunk : chunks) {
            int lowest = chunk.lowest;
            int highest = chunk.highest;
            for (int d = 0; d < 4; d++) {
               RealChunk next = byPos.get(Mc.key(chunk.x + (d == 0 ? 1 : d == 1 ? -1 : 0), chunk.z + (d == 2 ? 1 : d == 3 ? -1 : 0)));
               lowest = Math.min(lowest, next != null ? next.lowest : chunk.lowest - 16);
               highest = Math.max(highest, next != null ? next.highest : chunk.highest + 16);
            }

            int bottom = this.minY >> 4;
            int from = surfaceOnly ? Math.max(this.minY, lowest - REAL_UNDER) >> 4 : bottom;
            int to = Math.min(topSection, (highest >> 4) + 1);
            if (work.section == null) {
               work.section = this.target.section(chunk.x, from, chunk.z);
            }

            long[] data = this.target.data(work.section);
            this.enter();
            try {
               // Rougher land written here before (voxyHorizon, a far ring) may be taller.
               CoarseSections.Engine engine = this.target.coarse();
               to = engine == null ? to : Math.max(to, CoarseSections.highest(engine, chunk.x, chunk.z, bottom, topSection));
               for (int sy = from; sy <= to; sy++) {
                  this.pin(work, chunk.x, sy, chunk.z);
                  int nonAir = this.fillReal(chunk, sy, data, blockIds, biomeIds);
                  this.target.insert(work.section, chunk.x, sy, chunk.z, nonAir);
                  this.realSections.increment();
               }

               this.target.chunkDone(chunk.x, chunk.z, false);
            } finally {
               this.leave();
            }

            this.countWritten();
            RealChunks.READ.increment();
         }
      } finally {
         this.unpinAll(work);
      }

      this.realNanos.add(System.nanoTime() - start);
      this.realChunks.add(chunks.size());
      return chunks.size();
   }

   /**
    * Section sy of a saved chunk into data (index y << 8 | z << 4 | x): each block's id with its biome (the 4 x 4 x 4 cell's)
    * and light (sky | block << 4). Light not saved: sky 15 over the column's top, 0 under it; block light 0.
    */
   @SuppressWarnings("deprecation")
   private int fillReal(RealChunk chunk, int sy, long[] data, Map<BlockState, Integer> blockIds, Map<Holder<Biome>, Integer> biomeIds) {
      int s = sy - chunk.minSection;
      boolean inside = s >= 0 && s < chunk.states.length;
      net.minecraft.world.level.chunk.PalettedContainerRO<BlockState> states = inside ? chunk.states[s] : null;
      net.minecraft.world.level.chunk.PalettedContainerRO<Holder<Biome>> biomes = inside ? chunk.biomes[s] : null;
      byte[] sky = inside ? chunk.sky[s] : null;
      byte[] block = inside ? chunk.block[s] : null;
      if (states != null && !states.maybeHas(state -> !state.isAir())) {
         states = null;
      }

      int nonAir = 0;
      int baseY = sy << 4;
      int[] cellBiome = new int[64];
      if (biomes != null && states != null) {
         for (int c = 0; c < 64; c++) {
            Holder<Biome> biome = biomes.get(c & 3, c >> 4, c >> 2 & 3);
            Integer id = biomeIds.get(biome);
            if (id == null) {
               id = this.target.biome(biome);
               biomeIds.put(biome, id);
            }

            cellBiome[c] = id;
         }
      }

      for (int i = 0; i < 4096; i++) {
         int x = i & 15;
         int z = i >> 4 & 15;
         int ly = i >> 8;
         int col = x + z * 16;
         int skyLight = RealChunk.nibble(sky, i);
         if (skyLight < 0) {
            skyLight = baseY + ly > chunk.top[col] ? SKY : 0;
         }

         int light = skyLight | Math.max(0, RealChunk.nibble(block, i)) << 4;
         if (states == null) {
            data[i] = VoxyAccess.air(light);
            continue;
         }

         BlockState state = states.get(x, ly, z);
         Integer id = blockIds.get(state);
         if (id == null) {
            id = state.isAir() ? 0 : this.target.block(state);
            blockIds.put(state, id);
         }

         if (id == 0) {
            data[i] = VoxyAccess.air(light);
         } else {
            data[i] = VoxyAccess.id(light, id, cellBiome[(ly >> 2) << 4 | (z >> 2) << 2 | x >> 2]);
            nonAir++;
         }
      }

      return nonAir;
   }

   /**
    * The moire settings, before a chunk is written: voxyHeightDither moves each dry column's ground by a random -1, 0 or
    * +1 (the same for a column every time); voxyStepSides works out each column's lowest neighbour ground (inside the
    * chunk; at its edge the column's own) for {@link #fill}.
    */
   private static void shape(ChunkColumns chunk, Work work) {
      Config.VoxyDither dither = work.dither;
      if (dither == Config.VoxyDither.ALL || dither == Config.VoxyDither.FAR && work.stride >= 16 && chunk == work.out) {
         int x0 = Mc.x(chunk.pos) * 16;
         int z0 = Mc.z(chunk.pos) * 16;
         for (int col = 0; col < 256; col++) {
            if (chunk.surface[col] != chunk.ground[col]) {
               continue;
            }

            int step = (int)(random(x0 + (col & 15) + 0x2545F491, z0 + (col >> 4)) * 3.0) - 1;
            chunk.ground[col] += step;
            chunk.surface[col] += step;
         }
      }

      work.stepSides = work.stepSidesOn;
      if (work.stepSides) {
         for (int col = 0; col < 256; col++) {
            int x = col & 15;
            int z = col >> 4;
            int own = chunk.ground[col];
            int low = own;
            low = Math.min(low, x > 0 ? chunk.ground[col - 1] : own);
            low = Math.min(low, x < 15 ? chunk.ground[col + 1] : own);
            low = Math.min(low, z > 0 ? chunk.ground[col - 16] : own);
            low = Math.min(low, z < 15 ? chunk.ground[col + 16] : own);
            work.lowNeighbour[col] = low;
         }
      }
   }

   /**
    * voxyTrees: the trees over the chunk (its own and its neighbours' within {@link LodTrees#REACH}) into work.trees. A
    * tree stands where its biome is the feature's and the ground is dry soil; a neighbour's column comes from the tile
    * when it is in it, else the chunk's nearest edge column.
    */
   private void plant(Work work, ChunkColumns chunk) {
      for (Map.Entry<Integer, int[]> entry : work.trees.entrySet()) {
         Arrays.fill(entry.getValue(), 0);
         work.spare.add(entry.getValue());
      }

      work.trees.clear();
      work.treeTop = Integer.MIN_VALUE;
      Arrays.fill(work.leafTop, Integer.MIN_VALUE);
      Arrays.fill(work.layerTop, Integer.MIN_VALUE);
      if (work.bare) {
         return;
      }

      Config.VoxyFeature mode = Config.VOXY_TREES.get();
      if (!mode.on(chunk == work.out, work.lastRing)) {
         // Lithos may still be on.
         this.ran(work, chunk);
         return;
      }

      int cx = Mc.x(chunk.pos);
      int cz = Mc.z(chunk.pos);
      int x0 = cx * 16;
      int z0 = cz * 16;
      work.standingCount = 0;
      Arrays.fill(work.covered, (byte)0);
      for (int dx = -1; dx <= 1; dx++) {
         for (int dz = -1; dz <= 1; dz++) {
            ChunkColumns other = dx == 0 && dz == 0 ? chunk : chunk == work.out ? null : work.byPos.get(Mc.key(cx + dx, cz + dz));
            int n = biomes(chunk, work.seen, 0);
            n = other != null && other != chunk ? biomes(other, work.seen, n) : n;
            for (int b = 0; b < n; b++) {
               this.trees.covers(work.seen[b], cx + dx, cz + dz, (x, z, dy, px, pz, blocking) -> {
                  int i = x - (x0 - 16);
                  int k = z - (z0 - 16);
                  // Takes only on free ground just under the try's height (the patch centre's ground + 1 + dy).
                  if (i >= 0 && i < 48 && k >= 0 && k < 48 && work.covered[i * 48 + k] == 0
                     && groundAt(work, chunk, x0, z0, px, pz) + dy == groundAt(work, chunk, x0, z0, x, z)) {
                     work.covered[i * 48 + k] = (byte)(blocking ? 2 : 1);
                  }
               });
            }
         }
      }

      int[] record = work.treesOnly ? null : LodTreeStats.chunk(Mc.key(cx, cz));
      if (record != null) {
         for (int col = 0; col < 256; col++) {
            if (chunk.surface[col] == chunk.ground[col]) {
               record[1]++;
               record[2] += chunk.soil[col] ? 1 : 0;
            }
         }
      }

      for (int dx = -1; dx <= 1; dx++) {
         for (int dz = -1; dz <= 1; dz++) {
            ChunkColumns other = dx == 0 && dz == 0 ? chunk : chunk == work.out ? null : work.byPos.get(Mc.key(cx + dx, cz + dz));
            int n = biomes(chunk, work.seen, 0);
            n = other != null && other != chunk ? biomes(other, work.seen, n) : n;
            // The same order whichever chunk is written: which tree stands under which depends on it.
            Arrays.sort(work.seen, 0, n, java.util.Comparator.comparingInt(System::identityHashCode));
            for (int b = 0; b < n; b++) {
               Holder<Biome> biome = work.seen[b];
               trees:
               for (LodTrees.Tree tree : this.trees.trees(biome, cx + dx, cz + dz)) {
                  int x = tree.x();
                  int z = tree.z();
                  LodTrees.Kind kind = tree.kind();
                  int height = tree.height();
                  int radius = tree.radius();
                  int crown = tree.crown();
                  LodTrees.Stand stand = tree.stand();
                  // Every tree of the 3 x 3 chunks is looked at (a far one can still stand over a near one's spot);
                  // only those within reach are drawn.
                  boolean near = x >= x0 - LodTrees.REACH && x < x0 + 16 + LodTrees.REACH && z >= z0 - LodTrees.REACH
                     && z < z0 + 16 + LodTrees.REACH;
                  if (work.treesOnly && !near) {
                     // A sample for the horizon: no neighbour has to agree with it.
                     continue trees;
                  }

                  boolean inside = x >= x0 && x < x0 + 16 && z >= z0 && z < z0 + 16;
                  // Its spot's checks, once per tree on this thread (each of the 3 x 3 chunks around asks): its base, or
                  // none when it does not grow.
                  Integer known = work.bases.get(tree);
                  int base;
                  if (known != null) {
                     base = known;
                  } else {
                     base = Integer.MIN_VALUE;
                     ChunkColumns at = inside ? chunk : chunk == work.out ? null : work.byPos.get(Mc.key(x >> 4, z >> 4));
                     int col;
                     if (at == null) {
                        at = chunk;
                        col = Math.clamp(z - z0, 0, 15) << 4 | Math.clamp(x - x0, 0, 15);
                     } else {
                        col = (z & 15) << 4 | x & 15;
                     }

                     // Ground cover a tree cannot replace on its spot (pink petals): the room check fails at its base.
                     int ci = x - (x0 - 16);
                     int ck = z - (z0 - 16);
                     boolean covered = kind.config != null && ci >= 0 && ci < 48 && ck >= 0 && ck < 48 && work.covered[ci * 48 + ck] == 2;
                     // Room to grow (TreeFeature's free height: the ground around the trunk, uphill on a slope, takes it).
                     if (at.biomes[col] == biome && (at.soil[col] || kind.onSnow && at.snowGround(col)) && at.surface[col] == at.ground[col] && !covered
                        && (stand == null || !stand.checked() || at.ground[col] + 1 == stand.y()
                           + (stand.absolute() ? 0 : groundAt(work, chunk, x0, z0, stand.fromX(), stand.fromZ()) + 1))
                        && this.trees.fits(kind, height, x, z, at.ground[col] + 1, (gx, gz) -> groundAt(work, chunk, x0, z0, gx, gz))) {
                        base = at.ground[col] + 1;
                     }

                     work.bases.put(tree, base);
                  }

                  if (base == Integer.MIN_VALUE) {
                     continue trees;
                  }

                  // A spot under an earlier tree's crown: the game's heightmap finds its leaves there, a sapling does
                  // not grow on them (dense forests lose a good share; cherry groves most: crowns 9 blocks across).
                  // Earlier: in this chunk, or in the chunks before it in x, z order.
                  // A nested tree: its parent's spot is the one the heightmap was asked at, before any of its tries grew; one
                  // with a height of its own asks none.
                  int tx = stand == null ? x : stand.fromX();
                  int tz = stand == null ? z : stand.fromZ();
                  for (int t = 0; t < work.standingCount && (stand == null || !stand.absolute()); t++) {
                     int ex = tx - work.standing[t * 3];
                     int ez = tz - work.standing[t * 3 + 1];
                     int er = work.standing[t * 3 + 2];
                     if (ex * ex + ez * ez <= er * er && (stand == null || stand.group() != work.standingGroup[t])) {
                        continue trees;
                     }
                  }

                  // Last, the dear one: Lifeforged's filters.
                  if (tree.gate() != null && !tree.gate().passes(this.trees)) {
                     work.bases.put(tree, Integer.MIN_VALUE);
                     continue trees;
                  }

                  if (work.standingCount < 2048) {
                     work.standing[work.standingCount * 3] = x;
                     work.standing[work.standingCount * 3 + 1] = z;
                     work.standing[work.standingCount * 3 + 2] = kind.mushroom != 0 ? radius : kind.footprint;
                     work.standingGroup[work.standingCount] = stand == null ? 0 : stand.group();
                     work.standingCount++;
                  }

                  if (!near) {
                     continue trees;
                  }

                  if (inside && record != null) {
                     record[0]++;
                  }

                  // Its blocks, grown once per tree on this thread (a tree over a chunk edge is drawn by each chunk it reaches).
                  int[] blocks = work.grown.get(tree);
                  if (blocks == null) {
                     int[][] list = {new int[64 * 5]};
                     int[] count = {0};
                     int bx0 = x;
                     int by0 = base;
                     int bz0 = z;
                     this.trees.grow(kind, x, base, z, height, radius, crown, tree.growth(),
                        (bx, by, bz, id, solid) -> {
                           if (count[0] + 5 > list[0].length) {
                              list[0] = Arrays.copyOf(list[0], list[0].length * 2);
                           }

                           int[] a = list[0];
                           a[count[0]++] = bx - bx0;
                           a[count[0]++] = by - by0;
                           a[count[0]++] = bz - bz0;
                           a[count[0]++] = id;
                           a[count[0]++] = solid ? 1 : 0;
                        });
                     blocks = Arrays.copyOf(list[0], count[0]);
                     work.grown.put(tree, blocks);
                  }

                  for (int i = 0; i < blocks.length; i += 5) {
                     put(work, chunk, x0, z0, x + blocks[i], base + blocks[i + 1], z + blocks[i + 2], blocks[i + 3], blocks[i + 4] != 0);
                  }
               }
            }
         }
      }

      this.ran(work, chunk);
   }

   /**
    * The features run as they are ({@link FeatureSandbox}): Conquest of Arborea's forests (voxyTrees) and Lithos (voxyLithos).
    * Near tiles: all of them together in the 3 x 3 chunks around the chunk being written (Lithos's rock under Arborea's
    * trees, as in the game), their blocks over this chunk. Far tiles (ALL): the trees of the chunk's own run only (a crown
    * over a chunk edge is cut, less than a far voxel); Lithos once per stride x stride blocks (a run costs what the game's
    * does), its rock and ground cover laid on each chunk around from its own ground up.
    */
   private void ran(Work work, ChunkColumns chunk) {
      this.features(work, chunk);
      if (chunk != work.out && Config.VOXY_STRUCTURES.get().on(false, work.lastRing)) {
         this.built(work, chunk);
      }
   }

   /**
    * voxyStructures (near tiles): the structures' blocks in the chunk ({@link LodStructures#place}), over what the features
    * put there. Their air clears the trees and plants in them (a house's inside); a column whose top block they set (a
    * path, a floor) loses the trees and plants standing on it; over the ground their blocks go in as solid, at or under it
    * into the ground's layers.
    */
   private void built(Work work, ChunkColumns chunk) {
      int cx = Mc.x(chunk.pos);
      int cz = Mc.z(chunk.pos);
      int x0 = cx * 16;
      int z0 = cz * 16;
      work.around.chunk = chunk;
      work.around.x0 = x0;
      work.around.z0 = z0;
      int lowest = Integer.MAX_VALUE;
      for (int col = 0; col < 256; col++) {
         lowest = Math.min(lowest, chunk.ground[col]);
      }

      List<long[]> blocks = new ArrayList<>();
      boolean[] paved = new boolean[256];
      this.structures.place(cx, cz, lowest, work.around, (x, y, z, state) -> {
         int col = (z - z0) << 4 | x - x0;
         int dy = y - chunk.ground[col];
         if (dy <= 0 && dy >= -1 && !state.isAir()) {
            paved[col] = true;
         }

         blocks.add(new long[]{col, y, state.isAir() ? 0 : this.target.block(state), dy});
      });
      if (blocks.isEmpty()) {
         return;
      }

      // Trees and plants on what the structures paved: gone from the ground up (as the game's would not grow there).
      for (int col = 0; col < 256; col++) {
         if (paved[col]) {
            work.leafTop[col] = Integer.MIN_VALUE;
            for (int y = chunk.ground[col] + 1; ; y++) {
               int[] section = work.trees.get(y >> 4);
               int i = (y & 15) << 8 | col;
               if (section == null || section[i] == 0) {
                  break;
               }

               section[i] = 0;
            }
         }
      }

      for (long[] b : blocks) {
         int col = (int)b[0];
         int y = (int)b[1];
         int id = (int)b[2];
         int dy = (int)b[3];
         if (dy > 0) {
            if (id != 0) {
               put(work, chunk, x0, z0, x0 + (col & 15), y, z0 + (col >> 4), id, true);
            } else {
               int[] section = work.trees.get(y >> 4);
               if (section != null) {
                  section[(y & 15) << 8 | col] = 0;
               }
            }
         } else if (id != 0 && -dy < LodBuilder.GROUND_DEPTH) {
            chunk.layers[col * LodBuilder.GROUND_DEPTH - dy] = id;
         }
      }
   }

   /** voxySkyIslands here: Sky Lands' islands on a far tile or not, in the outermost ring or not. */
   private boolean skyOn(boolean far, boolean lastRing) {
      return this.trees != null && this.trees.sky != null && Config.VOXY_SKY_ISLANDS.get().on(far, lastRing);
   }

   private void features(Work work, ChunkColumns chunk) {
      boolean far = chunk == work.out;
      Config.VoxyFeature treeMode = Config.VOXY_TREES.get();
      Config.VoxyFeature lithosMode = Config.VOXY_LITHOS.get();
      boolean trees = treeMode.on(far, work.lastRing);
      boolean lithos = lithosMode.on(far, work.lastRing);
      Config.VoxyFeature plantMode = Config.VOXY_PLANTS.get();
      boolean plants = plantMode.on(far, work.lastRing);
      Config.VoxyFeature layerMode = Config.VOXY_ARONA_LAYERS.get();
      boolean layers = layerMode.on(far, work.lastRing) && LodLayers.available();
      boolean terrain = Config.VOXY_TERRAIN_FEATURES.get().on(far, work.lastRing);
      boolean sky = this.skyOn(far, work.lastRing) && (!far || this.trees.sky.near(Mc.x(chunk.pos), Mc.z(chunk.pos)));
      if (work.treesOnly) {
         lithos = false;
         plants = false;
         layers = false;
         terrain = false;
         sky = false;
      }

      if (!trees && !lithos && !plants && !layers && !terrain && !sky) {
         return;
      }

      int cx = Mc.x(chunk.pos);
      int cz = Mc.z(chunk.pos);
      int x0 = cx * 16;
      int z0 = cz * 16;
      work.around.chunk = chunk;
      work.around.x0 = x0;
      work.around.z0 = z0;
      if (layers) {
         // AronaLayers' layers on this chunk's own columns (from the ground the LODs have, before Lithos's rock goes into
         // its layers); into empty cells only, under any tree.
         this.layered(work, chunk, x0, z0, this.layers.run(cx, cz, work.around));
      }

      if (!trees && !lithos && !plants && !terrain && !sky) {
         return;
      }
      if (!far) {
         for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
               ChunkColumns other = dx == 0 && dz == 0 ? chunk : work.byPos.get(Mc.key(cx + dx, cz + dz));
               // The chunk's own biomes (a neighbour outside the tile: this chunk's, as for the trees above).
               this.runsOf(work, other != null ? other : chunk, trees, lithos, plants, terrain);
               if (sky) {
                  this.skyRuns(work, cx + dx, cz + dz, plants);
               }

               if (!work.runs.isEmpty()) {
                  int[] blocks = this.trees.ran(List.copyOf(work.runs), cx + dx, cz + dz, Mc.key(cx + dx, cz + dz),
                     known(work, cx + dx, cz + dz) ? LodTrees.COMPLETE : LodTrees.PARTIAL, work.around);
                  this.lay(work, chunk, (cx + dx) * 16, (cz + dz) * 16, blocks);
               }
            }
         }

         return;
      }

      if (sky) {
         this.farSky(work, chunk, cx, cz);
      }

      if (terrain) {
         // Terrain features (ice spikes, boulders: each its own, not a sample's) on the chunk's own run.
         this.runsOf(work, chunk, false, false, false, true);
         if (!work.runs.isEmpty()) {
            this.lay(work, chunk, x0, z0, this.trees.ran(List.copyOf(work.runs), cx, cz, Mc.key(cx, cz), LodTrees.PARTIAL, work.around));
         }
      }

      if (trees) {
         this.runsOf(work, chunk, true, false, false, false);
         if (!work.runs.isEmpty() && work.treesOnly) {
            this.lay(work, chunk, x0, z0, this.trees.ran(List.copyOf(work.runs), cx, cz, Mc.key(cx, cz), LodTrees.FLAT, work.around));
         } else if (!work.runs.isEmpty() && work.tileStride < SHARED_FROM) {
            this.lay(work, chunk, x0, z0, this.trees.ran(List.copyOf(work.runs), cx, cz, Mc.key(cx, cz), LodTrees.PARTIAL, work.around));
         } else if (!work.runs.isEmpty()) {
            // A forest run (Arborea's) costs milliseconds a chunk: one stands for 2 x 2, mirrored in the odd ones, so that a
            // crown cut at a chunk's edge goes on over it. A wood's edge turns square with it: only where that is small.
            this.mirrored(work, chunk, this.trees.ran(List.copyOf(work.runs), cx, cz, Mc.key(cx >> 1, cz >> 1), LodTrees.SHARED, work.around), (cx & 1) != 0,
               (cz & 1) != 0);
         }
      }

      if (lithos || plants) {
         // Lithos's rock and the plants on it, once per sample.
         this.runsOf(work, chunk, false, lithos, plants, false);
         if (!work.runs.isEmpty()) {
            // One run per stride x stride blocks (its first chunk written on this thread stands for the others).
            int every = Math.max(1, work.farStep);
            long key = Mc.key(Math.floorDiv(cx, every), Math.floorDiv(cz, every));
            this.lay(work, chunk, x0, z0, this.trees.ran(List.copyOf(work.runs), cx, cz, key, LodTrees.SAMPLED, work.around));
         }
      }
   }

   /** AronaLayers' blocks ({@link LodLayers#run}) on the chunk: over the ground into empty cells, at or under it into its layers. */
   private void layered(Work work, ChunkColumns chunk, int x0, int z0, int[] blocks) {
      for (int i = 0; i < blocks.length; i += 5) {
         int col = blocks[i + 2] << 4 | blocks[i];
         int dy = blocks[i + 1];
         int id = blocks[i + 3];
         if (dy <= 0) {
            if (-dy < LodBuilder.GROUND_DEPTH) {
               chunk.layers[col * LodBuilder.GROUND_DEPTH - dy] = id;
            }

            continue;
         }

         empty(work, chunk, col, chunk.ground[col] + dy, id);
         work.layerTop[col] = Math.max(work.layerTop[col], chunk.ground[col] + dy);
      }
   }

   /** A block over the column's surface into an empty cell only (AronaLayers' layers, plants: under trees and rock; no snow on them). */
   private static void empty(Work work, ChunkColumns chunk, int col, int y, int id) {
      if (y <= chunk.surface[col]) {
         return;
      }

      int[] section = work.trees.get(y >> 4);
      if (section == null) {
         section = work.spare.isEmpty() ? new int[4096] : work.spare.poll();
         work.trees.put(y >> 4, section);
      }

      int at = (y & 15) << 8 | col;
      if (section[at] == 0) {
         section[at] = id;
         work.treeTop = Math.max(work.treeTop, y);
      }
   }

   /** Chunk (cx, cz) and the 8 around it all worked out on this tile (its run then reads no guessed ground). */
   private static boolean known(Work work, int cx, int cz) {
      for (int dx = -1; dx <= 1; dx++) {
         for (int dz = -1; dz <= 1; dz++) {
            if (!work.byPos.containsKey(Mc.key(cx + dx, cz + dz))) {
               return false;
            }
         }
      }

      return true;
   }

   /** The chunk's biomes' runs into work.runs (those of the kinds asked), in the game's order. */
   private void runsOf(Work work, ChunkColumns chunk, boolean trees, boolean lithos, boolean plants, boolean terrain) {
      int n = biomes(chunk, work.seen, 0);
      work.seenCount = n;
      work.runs.clear();
      for (int b = 0; b < n; b++) {
         for (LodTrees.Run run : this.trees.runs(work.seen[b])) {
            boolean on = switch (run.kind()) {
               case LodTrees.LITHOS -> lithos;
               case LodTrees.PLANTS -> plants;
               case LodTrees.TERRAIN -> terrain;
               default -> trees;
            };
            if (on && !SkyIslands.is(run) && LodTrees.enabled(run) && !work.runs.contains(run)) {
               work.runs.add(run);
            }
         }
      }

      work.runs.sort(LodTrees.ORDER);
   }

   /**
    * Sky Lands' islands over chunk (cx, cz) added to work.runs: its features of the biomes seen ({@link #runsOf} was just
    * called), the big islands' only near a region of them, and the sky biome's own (its plants when asked).
    */
   private void skyRuns(Work work, int cx, int cz, boolean plants) {
      boolean near = this.trees.sky.near(cx, cz);
      Holder<Biome> over = near ? this.trees.sky.over(cx, cz) : null;
      int before = work.runs.size();
      for (int b = 0; b < work.seenCount; b++) {
         for (LodTrees.Run run : this.trees.runs(work.seen[b])) {
            if (SkyIslands.is(run) && (near || !SkyIslands.big(run)) && !work.runs.contains(run)) {
               work.runs.add(run);
            }
         }
      }

      if (over != null) {
         for (LodTrees.Run run : this.trees.runs(over)) {
            if ((SkyIslands.is(run) || plants && run.kind() == LodTrees.PLANTS) && !work.runs.contains(run)) {
               work.runs.add(run);
            }
         }
      }

      if (work.runs.size() > before) {
         work.runs.sort(LodTrees.ORDER);
      }
   }

   /**
    * Sky Lands' islands on a far chunk near one of its regions: the big ones' and the sky biome's features of the 3 x 3
    * chunks around (small islands go over chunk edges), each run over a flat ground and its blocks laid at their own height.
    */
   private void farSky(Work work, ChunkColumns chunk, int cx, int cz) {
      int n = biomes(chunk, work.seen, 0);
      LodTrees.Run big = null;
      for (int b = 0; b < n && big == null; b++) {
         for (LodTrees.Run run : this.trees.runs(work.seen[b])) {
            if (SkyIslands.is(run) && SkyIslands.big(run)) {
               big = run;
               break;
            }
         }
      }

      int x0 = cx * 16;
      int z0 = cz * 16;
      for (int dx = -1; dx <= 1; dx++) {
         for (int dz = -1; dz <= 1; dz++) {
            work.runs.clear();
            if (big != null && dx == 0 && dz == 0) {
               // Stays in its chunk.
               work.runs.add(big);
            }

            Holder<Biome> over = this.trees.sky.over(cx + dx, cz + dz);
            if (over != null) {
               for (LodTrees.Run run : this.trees.runs(over)) {
                  if (SkyIslands.is(run) && !SkyIslands.big(run)) {
                     work.runs.add(run);
                  }
               }
            }

            if (work.runs.isEmpty()) {
               continue;
            }

            work.runs.sort(LodTrees.ORDER);
            int[] blocks = this.trees.ran(List.copyOf(work.runs), cx + dx, cz + dz, Mc.key(cx + dx, cz + dz), LodTrees.SKY,
               SkyIslands.flat(over != null ? over : work.seen[0]));
            for (int i = 0; i < blocks.length; i += 5) {
               int lx = dx * 16 + blocks[i];
               int lz = dz * 16 + blocks[i + 2];
               int y = SkyIslands.GROUND + blocks[i + 1];
               if ((lx | lz) >> 4 == 0 && blocks[i + 1] > 0 && y > chunk.surface[lz << 4 | lx]) {
                  put(work, chunk, x0, z0, x0 + lx, y, z0 + lz, blocks[i + 3], blocks[i + 4] != 0);
               }
            }
         }
      }
   }

   /**
    * A run's blocks ({@link LodTrees#ran}: from the corner (ox, oz), y from each column's ground) on this chunk: over the
    * ground as trees are; at or under it into the ground's layers (Lithos's rock).
    */
   private void lay(Work work, ChunkColumns chunk, int ox, int oz, int[] blocks) {
      int x0 = Mc.x(chunk.pos) * 16;
      int z0 = Mc.z(chunk.pos) * 16;
      for (int i = 0; i < blocks.length; i += 5) {
         int lx = ox + blocks[i] - x0;
         int lz = oz + blocks[i + 2] - z0;
         if (lx < 0 || lx > 15 || lz < 0 || lz > 15) {
            continue;
         }

         int col = lz << 4 | lx;
         int dy = blocks[i + 1];
         if (dy > 0 && blocks[i + 4] == 2) {
            // On an AronaLayers layer: a block higher, as AronaLayers keeps the plant (LSL lowers it onto the layer).
            int y = chunk.ground[col] + dy;
            empty(work, chunk, col, y <= work.layerTop[col] ? y + 1 : y, blocks[i + 3]);
         } else if (dy > 0) {
            put(work, chunk, x0, z0, x0 + lx, chunk.ground[col] + dy, z0 + lz, blocks[i + 3], blocks[i + 4] != 0);
         } else if (-dy < LodBuilder.GROUND_DEPTH) {
            chunk.layers[col * LodBuilder.GROUND_DEPTH - dy] = blocks[i + 3];
         }
      }
   }

   /** Another chunk's trees ({@link #lay}) on this one's dry columns, mirrored. */
   private void mirrored(Work work, ChunkColumns chunk, int[] blocks, boolean alongX, boolean alongZ) {
      int x0 = Mc.x(chunk.pos) * 16;
      int z0 = Mc.z(chunk.pos) * 16;
      for (int i = 0; i < blocks.length; i += 5) {
         int bx = blocks[i];
         int bz = blocks[i + 2];
         if ((bx | bz) >> 4 != 0) {
            continue;
         }

         int lx = alongX ? 15 - bx : bx;
         int lz = alongZ ? 15 - bz : bz;
         int col = lz << 4 | lx;
         int dy = blocks[i + 1];
         if (dy > 0 && chunk.surface[col] == chunk.ground[col]) {
            put(work, chunk, x0, z0, x0 + lx, chunk.ground[col] + dy, z0 + lz, blocks[i + 3], blocks[i + 4] != 0);
         }
      }
   }

   /**
    * How a kind of place's trees show from afar, learnt from some of its chunks ({@link #forest}): the share of 8 and of 16
    * block squares with leaves over them, how high over the ground these reach (blocks, on average), the kinds of leaves and
    * each one's share of them (commonest first, adding up to 1; empty: no trees),
    * the share of all columns under leaves (cover) and how high over the ground these leaves are on average (tall).
    */
   record Forest(float share8, float share16, float height8, float height16, Map<BlockState, Float> leaves, float cover, float tall) {
      static final Forest NONE = new Forest(0, 0, 0, 0, Map.of(), 0, 0);

      Forest(float share8, float share16, float height8, float height16, Map<BlockState, Float> leaves) {
         this(share8, share16, height8, height16, leaves, share8, height8);
      }

      /** These counts as shares, commonest first; kinds under 1 in 50 left out. */
      static Map<BlockState, Float> shares(Map<BlockState, Float> counts) {
         float all = 0;
         for (float count : counts.values()) {
            all += count;
         }

         float least = all / 50;
         float kept = 0;
         for (float count : counts.values()) {
            kept += count >= least ? count : 0;
         }

         Map<BlockState, Float> shares = new java.util.LinkedHashMap<>();
         float total = kept;
         counts.entrySet().stream().filter(e -> e.getValue() >= least)
            .sorted(Map.Entry.<BlockState, Float>comparingByValue().reversed().thenComparing(e -> e.getKey().toString()))
            .forEach(e -> shares.put(e.getKey(), e.getValue() / total));
         return java.util.Collections.unmodifiableMap(shares);
      }

      /** The leaves of the trees in the square at (x, z), each kind as often as its share; null: no trees. */
      BlockState leaves(int x, int z) {
         double at = random(x + 0x2545F491, z);
         BlockState last = null;
         for (Map.Entry<BlockState, Float> kind : this.leaves.entrySet()) {
            last = kind.getKey();
            at -= kind.getValue();
            if (at < 0) {
               break;
            }
         }

         return last;
      }

      /** The leaves' top over the ground in the square of 8 or 16 blocks at (x, z), 0: none there. */
      int over(boolean eight, int x, int z) {
         if (this.leaves.isEmpty()) {
            return 0;
         }

         boolean here;
         if (this.share16 < 0.95F && this.share8 > this.share16 * 0.6F) {
            // Its chunks are full of trees or without any (Arborea's woods): woods, not trees all over.
            here = Woods.at(x, z) < this.share16 && (!eight || random(x + 0x3C6EF372, z) * this.share16 < this.share8);
         } else {
            here = random(x + 0x3C6EF372, z) < (eight ? this.share8 : this.share16);
         }

         return here ? Math.max(1, Math.round(eight ? this.height8 : this.height16)) : 0;
      }
   }

   /** Where the woods are in land partly wooded: a smooth noise (patches of some 10 chunks) with every value from 0 to 1 as likely. */
   private static final class Woods {
      private static final float[] SORTED = new float[4096];

      static {
         for (int i = 0; i < SORTED.length; i++) {
            SORTED[i] = noise((i & 63) * 377, (i >> 6) * 377);
         }

         Arrays.sort(SORTED);
      }

      static float at(int x, int z) {
         int i = Arrays.binarySearch(SORTED, noise(x, z));
         return (i < 0 ? -i - 1 : i) / (float)SORTED.length;
      }

      private static float noise(int x, int z) {
         return lattice(x, z, 192) + 0.35F * lattice(x + 0x5A3C1, z, 48);
      }

      private static float lattice(int x, int z, int cell) {
         int i = Math.floorDiv(x, cell);
         int j = Math.floorDiv(z, cell);
         float fx = Math.floorMod(x, cell) / (float)cell;
         float fz = Math.floorMod(z, cell) / (float)cell;
         fx = fx * fx * (3 - 2 * fx);
         fz = fz * fz * (3 - 2 * fz);
         float north = (float)(random(i, j) * (1 - fx) + random(i + 1, j) * fx);
         float south = (float)(random(i, j + 1) * (1 - fx) + random(i + 1, j + 1) * fx);
         return north + (south - north) * fz;
      }
   }

   /**
    * The trees of a place: those of `chunks` chunks from chunk pos on, all of them flat ground like column c, of this biome.
    * NONE: no trees there, under water, or no trees that far (voxyTrees).
    */
   Forest forest(ChunkPos pos, LodBuilder.Column c, Holder<Biome> biome, int chunks) {
      if (!HorizonLooks.forests() || c.surface > c.ground || this.trees == null) {
         return Forest.NONE;
      }

      Work work = this.work();
      ChunkColumns out = work.out;
      ChunkColumns current = work.current;
      int stride = work.stride;
      boolean lastRing = work.lastRing;
      int eights = 0;
      int sixteens = 0;
      long high8 = 0;
      long high16 = 0;
      int covered = 0;
      long tall = 0;
      Map<Integer, Integer> kinds = new HashMap<>();
      try {
         work.stride = 16;
         work.current = out;
         work.lastRing = false;
         work.treesOnly = true;
         for (int n = 0; n < chunks; n++) {
            work.column(pos, 0, 0, c);
            Arrays.fill(out.biomes, biome);
            // Not next to each other: a wood is seldom one chunk wide.
            out.pos = Mc.chunk(Mc.key(Mc.x(pos) + n * 5, Mc.z(pos) + n * 3));
            this.plant(work, out);
            this.snowOnTrees(work, out);
            int all = Integer.MIN_VALUE;
            for (int q = 0; q < 4; q++) {
               int top = Integer.MIN_VALUE;
               for (int i = 0; i < 64; i++) {
                  int col = ((q >> 1) * 8 + (i >> 3)) << 4 | (q & 1) * 8 + (i & 7);
                  int leaf = work.leafTop[col];
                  if (leaf != Integer.MIN_VALUE) {
                     top = Math.max(top, leaf);
                     covered++;
                     tall += leaf - out.ground[0];
                     int[] section = work.trees.get(leaf >> 4);
                     kinds.merge(section[(leaf & 15) << 8 | col], 1, Integer::sum);
                  }
               }

               if (top != Integer.MIN_VALUE) {
                  eights++;
                  high8 += top - out.ground[0];
                  all = Math.max(all, top);
               }
            }

            if (all != Integer.MIN_VALUE) {
               sixteens++;
               high16 += all - out.ground[0];
            }
         }
      } finally {
         work.stride = stride;
         work.current = current;
         work.lastRing = lastRing;
         work.treesOnly = false;
         // Spots judged on this flat ground: not a ring's.
         work.bases.clear();
         work.around.forget();
      }

      if (sixteens == 0) {
         return Forest.NONE;
      }

      // By block: one tree's leaves may have several states (distances). Snow on them: all of it or none, as on the ground.
      int commonest = kinds.entrySet().stream().max(Map.Entry.comparingByValue()).get().getKey();
      Map<BlockState, Float> leaves = new HashMap<>();
      if (commonest == work.snowId) {
         leaves.put(LodBuilder.snow(), 1.0F);
      } else {
         Map<net.minecraft.world.level.block.Block, BlockState> states = new HashMap<>();
         kinds.entrySet().stream().sorted(Map.Entry.<Integer, Integer>comparingByValue().reversed()).forEach(e -> {
            BlockState state = e.getKey() == work.snowId ? null : this.trees.state(e.getKey());
            if (state != null && !state.isAir()) {
               leaves.merge(states.computeIfAbsent(state.getBlock(), block -> state), (float)e.getValue(), Float::sum);
            }
         });
      }

      return new Forest(eights / (4.0F * chunks), sixteens / (float)chunks, high8 / (float)eights, high16 / (float)sixteens,
         Forest.shares(leaves), covered / (256.0F * chunks), tall / (float)covered);
   }

   /**
    * The small plants of a place ({@link LodTrees#PLANTS}), on flat ground like column c: how many blocks of each stand on a
    * block of ground on average, from `chunks` chunks. Empty: none, under water, or plants are off (voxyPlants).
    */
   Map<BlockState, Float> plants(ChunkPos pos, LodBuilder.Column c, Holder<Biome> biome, int chunks) {
      Map<BlockState, Float> found = new HashMap<>();
      if (c.surface > c.ground || this.trees == null || !Config.VOXY_PLANTS.get().on(false, false)) {
         return found;
      }

      Work work = this.work();
      ChunkColumns out = work.out;
      ChunkColumns current = work.current;
      int stride = work.stride;
      boolean lastRing = work.lastRing;
      try {
         work.stride = 16;
         work.current = out;
         work.lastRing = false;
         for (int n = 0; n < chunks; n++) {
            work.column(pos, 0, 0, c);
            Arrays.fill(out.biomes, biome);
            int cx = Mc.x(pos) + n * 5;
            int cz = Mc.z(pos) + n * 3;
            out.pos = Mc.chunk(Mc.key(cx, cz));
            work.around.chunk = out;
            work.around.x0 = cx * 16;
            work.around.z0 = cz * 16;
            this.runsOf(work, out, false, false, true, false);
            if (work.runs.isEmpty()) {
               return found;
            }

            int[] blocks = this.trees.ran(List.copyOf(work.runs), cx, cz, Mc.key(cx, cz), LodTrees.FLAT, work.around);
            for (int i = 0; i < blocks.length; i += 5) {
               if (blocks[i + 1] > 0 && (blocks[i] | blocks[i + 2]) >> 4 == 0) {
                  BlockState state = this.trees.state(blocks[i + 3]);
                  if (state != null) {
                     found.merge(state, 1 / (256.0F * chunks), Float::sum);
                  }
               }
            }
         }
      } finally {
         work.stride = stride;
         work.current = current;
         work.lastRing = lastRing;
         work.bases.clear();
         work.around.forget();
      }

      return found;
   }

   /** What the features make of the ground, learnt in full detail for the far rings; null without a level. */
   final LearntGround learnt;

   /** 16 of the chunk's columns: their top block before ({@link Work#topsBefore}) and after the features. */
   private void learnGround(Work work, ChunkColumns chunk) {
      for (int i = 0; i < 16; i++) {
         int col = (i >> 2) * 4 + 1 << 4 | (i & 3) * 4 + 2;
         int before = work.topsBefore[i];
         int after = chunk.layers[col * LodBuilder.GROUND_DEPTH];
         BlockState state = this.stateOf(before, chunk.layerStates[col * LodBuilder.GROUND_DEPTH]);
         this.learnt.learn(chunk.biomes[col], chunk.ground[col], before, state, after, after == before ? state : this.stateOf(after, null));
      }
   }

   private BlockState stateOf(int id, BlockState likely) {
      if (likely != null && this.target.block(likely) == id) {
         return likely;
      }

      BlockState state = this.learnt.state(id);
      return state != null ? state : this.trees.state(id);
   }

   /** The far chunk's columns (one per voxel of `every` blocks) with the ground block the near ring's features leave there. */
   private void learntGround(Work work, ChunkColumns chunk, int every) {
      if (work.bare || this.learnt == null || Config.VOXY_LITHOS.get().on(true, work.lastRing)) {
         return;
      }

      int x0 = Mc.x(chunk.pos) * 16;
      int z0 = Mc.z(chunk.pos) * 16;
      for (int z = every / 2; z < 16; z += every) {
         for (int x = every / 2; x < 16; x += every) {
            int col = z << 4 | x;
            int base = col * LodBuilder.GROUND_DEPTH;
            int block = chunk.layers[base];
            if (chunk.biomes[col] == null) {
               continue;
            }

            int shown = this.learnt.shown(chunk.biomes[col], chunk.ground[col], block, random(x0 + x + 0x1B873593, z0 + z));
            for (int k = 0; k < 4 && shown != block && chunk.layers[base + k] == block; k++) {
               chunk.layers[base + k] = shown;
            }
         }
      }
   }

   /** The horizon's learnt forests for the outermost ring (voxyTrees FAR leaves its trees out), or null. */
   volatile VoxyHorizon horizon;

   /** The learnt forests' leaves over the chunk's columns that are read (one per voxel of `every` blocks), into work.trees. */
   private void learntForests(Work work, ChunkColumns chunk, int every) {
      VoxyHorizon horizon = this.horizon;
      if (horizon == null || !HorizonLooks.forests()) {
         return;
      }

      int cx = Mc.x(chunk.pos);
      int cz = Mc.z(chunk.pos);
      for (int q = 0; q < 4; q++) {
         int x = (q & 1) * 8;
         int z = (q >> 1) * 8;
         // One of the columns read: a voxel's middle (at most 8 blocks).
         int col = z + every / 2 << 4 | x + every / 2;
         if (chunk.surface[col] > chunk.ground[col] || chunk.biomes[col] == null) {
            continue;
         }

         Forest forest = horizon.forest(chunk.biomes[col], chunk.ground[col]);
         int over = forest.over(true, cx * 16 + x, cz * 16 + z);
         if (over == 0) {
            continue;
         }

         int leaves = this.target.block(forest.leaves(cx * 16 + x, cz * 16 + z));
         for (int i = every / 2; i < 8; i += every) {
            for (int j = every / 2; j < 8; j += every) {
               int at = z + i << 4 | x + j;
               if (chunk.surface[at] == chunk.ground[at]) {
                  for (int y = chunk.ground[at] + 1; y <= chunk.ground[at] + over; y++) {
                     put(work, chunk, cx * 16, cz * 16, cx * 16 + x + j, y, cz * 16 + z + i, leaves, false);
                  }
               }
            }
         }
      }
   }

   private static void clearTrees(Work work) {
      for (int[] section : work.trees.values()) {
         Arrays.fill(section, 0);
         work.spare.add(section);
      }

      work.trees.clear();
      work.treeTop = Integer.MIN_VALUE;
   }

   /**
    * FreeTerraForged's cover_plants: a small plant on dry ground whose snow is 2 layers deep or more is replaced by the
    * snow (fill then draws the snow there); under one layer it stays, as the game leaves it.
    */
   private void coverPlants(Work work, ChunkColumns chunk) {
      java.util.Set<Integer> coverable = null;
      for (int col = 0; col < 256; col++) {
         if (chunk.snow[col] < com.wgaccel.ftf.FtfLodDecor.COVER_DEPTH || chunk.surface[col] != chunk.ground[col]) {
            continue;
         }

         int y = chunk.surface[col] + 1;
         int[] section = work.trees.get(y >> 4);
         int i = (y & 15) << 8 | col;
         if (section == null || section[i] == 0) {
            continue;
         }

         if (coverable == null) {
            coverable = this.coverable();
         }

         if (coverable.contains(section[i])) {
            section[i] = 0;
            com.wgaccel.ftf.FtfLodDecor.SNOW_COVERED.increment();
         }
      }
   }

   /** NaturalSnow's blur weights (B = 2). */
   private static final float[] ROCK_WEIGHTS = new float[25];

   static {
      for (int dz = -2; dz <= 2; dz++) {
         for (int dx = -2; dx <= 2; dx++) {
            ROCK_WEIGHTS[(dz + 2) * 5 + dx + 2] = (float)Math.exp(-(dx * dx + dz * dz) / 2.5);
         }
      }
   }

   /** Bare rock and gravel, as Lifeforged's NaturalSnow.ROCK has them. */
   private static final net.minecraft.world.level.block.Block[] ROCK = {Blocks.GRAVEL, Blocks.STONE, Blocks.ANDESITE, Blocks.DIORITE,
      Blocks.GRANITE, Blocks.TUFF, Blocks.CALCITE, Blocks.DEEPSLATE, Blocks.BLACKSTONE, Blocks.BASALT, Blocks.SMOOTH_BASALT, Blocks.COBBLESTONE,
      Blocks.MOSSY_COBBLESTONE, Blocks.SANDSTONE, Blocks.RED_SANDSTONE, Blocks.TERRACOTTA};
   private volatile java.util.Set<Integer> rockIds;

   /**
    * Lifeforged's natural snow layers' rock rule (without its mountain snow) redone over the LOD terrain features' rock:
    * in the game Still Life's steep-slope and cliff rock comes before the snow, which then stays on bare rock and gravel
    * only on gentle ground in a hollow (2 layers at least there); in the LODs the features run after it.
    */
   private void rockSnow(Work work, ChunkColumns chunk) {
      java.util.Set<Integer> rock = null;
      int x0 = Mc.x(chunk.pos) * 16;
      int z0 = Mc.z(chunk.pos) * 16;
      for (int col = 0; col < 256; col++) {
         float slope = chunk.slope[col];
         if (chunk.snow[col] == 0 || Float.isNaN(slope) || chunk.surface[col] != chunk.ground[col]) {
            continue;
         }

         if (rock == null) {
            rock = this.rockIds();
         }

         if (!rock.contains(chunk.layers[col * LodBuilder.GROUND_DEPTH])) {
            continue;
         }

         int top = chunk.ground[col];
         int x = x0 + (col & 15);
         int z = z0 + (col >> 4);
         float plain = 0.0F;
         float weights = 0.0F;
         for (int dz = -2; dz <= 2; dz++) {
            for (int dx = -2; dx <= 2; dx++) {
               float w = ROCK_WEIGHTS[(dz + 2) * 5 + dx + 2];
               plain += Math.min(top + 3, groundAt(work, chunk, x0, z0, x + dx, z + dz)) * w;
               weights += w;
            }
         }

         if (slope > 0.35F || plain / weights - top < 0.35F) {
            chunk.snow[col] = 0;
            com.wgaccel.ftf.FtfLodDecor.SNOW_ROCK_CLEARED.increment();
         } else if (chunk.snow[col] < 2) {
            chunk.snow[col] = 2;
         }
      }
   }

   private java.util.Set<Integer> rockIds() {
      java.util.Set<Integer> ids = this.rockIds;
      if (ids == null) {
         ids = new java.util.HashSet<>();
         for (net.minecraft.world.level.block.Block block : ROCK) {
            for (BlockState state : block.getStateDefinition().getPossibleStates()) {
               ids.add(this.target.block(state));
            }
         }

         this.rockIds = ids;
      }

      return ids;
   }

   /** The ids of the plants FreeTerraForged's cover_plants replaces (empty when off or without it); looked up once. */
   private java.util.Set<Integer> coverable() {
      java.util.Set<Integer> ids = this.coverable;
      if (ids == null) {
         ids = new java.util.HashSet<>();
         com.wgaccel.ftf.FtfLodDecor decor = this.builder == null ? null : this.builder.decor();
         if (decor != null) {
            for (BlockState state : decor.coverablePlants()) {
               ids.add(this.target.block(state));
            }
         }

         this.coverable = ids;
      }

      return ids;
   }

   /** Lifeforged's snow passes on a tile's launch (voxySnowDepth: its near rings; the far ones at ALL). */
   static boolean snowPassesOn(boolean far, boolean lastRing) {
      Config.VoxyFeature mode = Config.VOXY_SNOW_DEPTH.get();
      return mode.on(far, lastRing) && (!far || mode == Config.VoxyFeature.ALL);
   }

   /**
    * Snow on the highest leaves of each column whose ground is snowy (the game's freeze step puts it on the top block).
    * Where Lifeforged's snow passes ran, as its natural snow layers leave it: only over a snowfield (the ground under the
    * tree snow ground or 2 layers deep and more; Lifeforged's own test, its model around the tree, is its own).
    */
   private void snowOnTrees(Work work, ChunkColumns chunk) {
      int x0 = Mc.x(chunk.pos) * 16;
      int z0 = Mc.z(chunk.pos) * 16;
      boolean snowfield = snowPassesOn(chunk == work.out, work.lastRing) && this.builder != null && this.builder.decor() != null
         && com.wgaccel.ftf.LifeforgedLod.naturalSnowLayers();
      for (int col = 0; col < 256; col++) {
         int top = work.leafTop[col];
         if (top != Integer.MIN_VALUE && chunk.snow[col] > 0
               && (!snowfield || chunk.snow[col] >= 2 || chunk.layers[col * LodBuilder.GROUND_DEPTH] == work.snowIds[8])) {
            put(work, chunk, x0, z0, x0 + (col & 15), top + 1, z0 + (col >> 4), work.snowId, false);
         }
      }
   }

   /** The ground at block column (x, z): the chunk's, a tile neighbour's, else the chunk's nearest edge column. */
   private static int groundAt(Work work, ChunkColumns chunk, int x0, int z0, int x, int z) {
      if (x >= x0 && x < x0 + 16 && z >= z0 && z < z0 + 16) {
         return chunk.ground[(z - z0) << 4 | x - x0];
      }

      ChunkColumns other = chunk == work.out ? null : work.byPos.get(Mc.key(x >> 4, z >> 4));
      return other != null ? other.ground[(z & 15) << 4 | x & 15]
         : chunk.ground[Math.clamp(z - z0, 0, 15) << 4 | Math.clamp(x - x0, 0, 15)];
   }

   /** The distinct biomes of the chunk's columns added to seen (at most its length); returns the count. */
   private static int biomes(ChunkColumns chunk, Holder<Biome>[] seen, int n) {
      outer:
      for (int col = 0; col < 256 && n < seen.length; col++) {
         Holder<Biome> biome = chunk.biomes[col];
         if (biome == null) {
            continue;
         }

         for (int i = 0; i < n; i++) {
            if (seen[i] == biome) {
               continue outer;
            }
         }

         seen[n++] = biome;
      }

      return n;
   }

   private static void put(Work work, ChunkColumns chunk, int x0, int z0, int x, int y, int z, int block, boolean over) {
      int lx = x - x0;
      int lz = z - z0;
      if (lx < 0 || lx > 15 || lz < 0 || lz > 15) {
         return;
      }

      int col = lz << 4 | lx;
      if (y <= chunk.surface[col]) {
         return;
      }

      int[] section = work.trees.get(y >> 4);
      if (section == null) {
         section = work.spare.isEmpty() ? new int[4096] : work.spare.poll();
         work.trees.put(y >> 4, section);
      }

      int i = (y & 15) << 8 | col;
      if (over || section[i] == 0) {
         section[i] = block;
         work.treeTop = Math.max(work.treeTop, y);
         if (!over) {
            work.leafTop[col] = Math.max(work.leafTop[col], y);
         }
      }
   }

   /** The section at block y baseY: its 4,096 ids (trees: voxyTrees' blocks, null none); returns its non-air count. */
   private static int fill(ChunkColumns chunk, Work work, long[] data, int baseY, int[] trees) {
      int nonAir = 0;
      long sky = VoxyAccess.air(SKY);
      for (int col = 0; col < 256; col++) {
         int ground = chunk.ground[col];
         int surface = chunk.surface[col];
         int biome = chunk.biome[col];
         int snow = chunk.snow[col];
         boolean ice = chunk.ice[col];
         int base = col * LodBuilder.GROUND_DEPTH;
         // The ground with its column's sky light, as Voxy World Gen V2's own no-chunk path writes it (Voxy lights an
         // opaque block's faces from the voxel in front, so it does not show).
         int groundLight = Math.max(0, SKY - (surface - ground));
         for (int ly = 0; ly < 16; ly++) {
            int y = baseY + ly;
            long id;
            int tree = y > surface && trees != null ? trees[ly << 8 | col] : 0;
            if (tree != 0) {
               id = VoxyAccess.id(SKY, tree, biome);
            } else if (y > surface) {
               id = snow > 0 && y == surface + 1 ? VoxyAccess.id(SKY, work.snowIds[Math.min(8, snow)], biome) : sky;
            } else if (y > ground) {
               // Water dims sky light by one a block.
               id = VoxyAccess.id(Math.max(0, SKY - (surface - y)), ice && y == surface ? work.iceId : chunk.fluid[col], biome);
            } else {
               int k = ground - y;
               int block = k < LodBuilder.GROUND_DEPTH ? chunk.layers[base + k] : chunk.below[col];
               if (k > 0 && work.stepSides && surface == ground && y > work.lowNeighbour[col]) {
                  // A block a step shows on its side: the surface's (snow when snowed on).
                  block = snow > 0 ? work.snowId : chunk.layers[base];
               }

               id = VoxyAccess.id(groundLight, block, biome);
            }

            data[ly << 8 | col] = id;
            nonAir += (id & 0xFFFFFL << 27) != 0 ? 1 : 0;
         }
      }

      return nonAir;
   }

   /** The columns fill reads, copied (before the features: {@link #overlay} finds what they changed). */
   private static void keep(ChunkColumns from, ChunkColumns into) {
      System.arraycopy(from.ground, 0, into.ground, 0, 256);
      System.arraycopy(from.surface, 0, into.surface, 0, 256);
      System.arraycopy(from.fluid, 0, into.fluid, 0, 256);
      System.arraycopy(from.biome, 0, into.biome, 0, 256);
      System.arraycopy(from.below, 0, into.below, 0, 256);
      System.arraycopy(from.snow, 0, into.snow, 0, 256);
      System.arraycopy(from.ice, 0, into.ice, 0, 256);
      System.arraycopy(from.layers, 0, into.layers, 0, from.layers.length);
   }

   /** What the features put on the chunk: the columns they changed, their blocks over the ground. */
   private static Overlay overlay(Work work, ChunkColumns chunk, int cx, int cz) {
      Overlay overlay = new Overlay();
      overlay.cx = cx;
      overlay.cz = cz;
      overlay.treeTop = work.treeTop;
      overlay.highest = chunk.highest;
      ChunkColumns before = work.before;
      int depth = LodBuilder.GROUND_DEPTH;
      int changed = 0;
      int[] columns = new int[256];
      long[] masks = new long[256];
      for (int col = 0; col < 256; col++) {
         long mask = (chunk.ground[col] != before.ground[col] ? 1L : 0L) | (chunk.surface[col] != before.surface[col] ? 2L : 0L)
            | (chunk.fluid[col] != before.fluid[col] ? 4L : 0L) | (chunk.biome[col] != before.biome[col] ? 8L : 0L)
            | (chunk.below[col] != before.below[col] ? 16L : 0L)
            | (chunk.snow[col] != before.snow[col] || chunk.ice[col] != before.ice[col] ? 32L : 0L);
         for (int k = 0; k < depth; k++) {
            if (chunk.layers[col * depth + k] != before.layers[col * depth + k]) {
               mask |= 1L << (6 + k);
            }
         }

         if (mask != 0) {
            masks[changed] = mask;
            columns[changed++] = col;
         }
      }

      if (changed > 0) {
         overlay.columns = Arrays.copyOf(columns, changed);
         overlay.masks = Arrays.copyOf(masks, changed);
         overlay.values = new int[changed * Overlay.FIELDS];
         for (int i = 0; i < changed; i++) {
            int col = overlay.columns[i];
            int at = i * Overlay.FIELDS;
            overlay.values[at] = chunk.ground[col];
            overlay.values[at + 1] = chunk.surface[col];
            overlay.values[at + 2] = chunk.fluid[col];
            overlay.values[at + 3] = chunk.biome[col];
            overlay.values[at + 4] = chunk.below[col];
            overlay.values[at + 5] = (chunk.snow[col] > 0 ? 1 : 0) | (chunk.ice[col] ? 2 : 0) | chunk.snow[col] << 2;
            System.arraycopy(chunk.layers, col * depth, overlay.values, at + 6, depth);
         }
      }

      for (Map.Entry<Integer, int[]> entry : work.trees.entrySet()) {
         int[] blocks = entry.getValue();
         int count = 0;
         for (int id : blocks) {
            count += id != 0 ? 1 : 0;
         }

         if (count == 0) {
            continue;
         }

         long[] entries = new long[count];
         int n = 0;
         for (int i = 0; i < blocks.length; i++) {
            if (blocks[i] != 0) {
               entries[n++] = (long)blocks[i] << 12 | i;
            }
         }

         overlay.sections.put(entry.getKey(), entries);
      }

      return overlay;
   }

   /** The sender's overlay (null none) laid on a chunk made from samples: its changed columns, its blocks over the ground. */
   private static void lay(Work work, ChunkColumns chunk, Overlay overlay) {
      if (overlay == null) {
         return;
      }

      int depth = LodBuilder.GROUND_DEPTH;
      for (int i = 0; i < overlay.columns.length; i++) {
         int col = overlay.columns[i];
         int at = i * Overlay.FIELDS;
         long mask = overlay.masks[i];
         if ((mask & 1L) != 0) {
            chunk.ground[col] = overlay.values[at];
         }

         if ((mask & 2L) != 0) {
            chunk.surface[col] = overlay.values[at + 1];
         }

         if ((mask & 4L) != 0) {
            chunk.fluid[col] = overlay.values[at + 2];
         }

         if ((mask & 8L) != 0) {
            chunk.biome[col] = overlay.values[at + 3];
         }

         if ((mask & 16L) != 0) {
            chunk.below[col] = overlay.values[at + 4];
         }

         if ((mask & 32L) != 0) {
            // The depth (a sender before voxySnowDepth: none, one layer).
            int snow = overlay.values[at + 5];
            chunk.snow[col] = (byte)((snow & 1) == 0 ? 0 : Math.max(1, Math.min(8, snow >> 2 & 15)));
            chunk.ice[col] = (overlay.values[at + 5] & 2) != 0;
         }

         for (int k = 0; k < depth; k++) {
            if ((mask & 1L << (6 + k)) != 0) {
               chunk.layers[col * depth + k] = overlay.values[at + 6 + k];
            }
         }
      }

      for (Map.Entry<Integer, long[]> entry : overlay.sections.entrySet()) {
         int[] section = work.spare.isEmpty() ? new int[4096] : work.spare.poll();
         for (long packed : entry.getValue()) {
            section[(int)(packed & 0xFFF)] = (int)(packed >>> 12);
         }

         work.trees.put(entry.getKey(), section);
      }

      work.treeTop = overlay.treeTop;
      chunk.highest = Math.max(chunk.highest, overlay.highest);
   }

   /** A number in [0, 1) from the block column (the same each run). */
   static double random(int x, int z) {
      long h = x * 0x9E3779B97F4A7C15L ^ z * 0xC2B2AE3D27D4EB4FL;
      h ^= h >>> 31;
      h *= 0xBF58476D1CE4E5B9L;
      h ^= h >>> 29;
      return (h >>> 11) * 0x1.0p-53;
   }
}
