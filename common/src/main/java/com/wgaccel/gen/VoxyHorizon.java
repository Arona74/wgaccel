package com.wgaccel.gen;

import com.wgaccel.Config;
import com.wgaccel.platform.Mc;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * voxyHorizon: a very rough far land written before the rings, straight at Voxy's top level (a voxel of 16 blocks). A tile
 * is one level-4 section column, 32 x 32 chunks:
 *
 * <ul>
 *   <li>FreeTerraForged's heights every 64 blocks and biomes every 128, without rivers ({@link com.wgaccel.ftf.FtfHorizon}: a river network
 *   per continent costs far more than the rest), the heights between interpolated; Conquest ReTerraForged's with its rivers,
 *   and not as far ({@link ConquestLand});
 *   <li>the blocks from <em>looks</em>: each kind of place (biome, height band, slope, under water or not) has its surface
 *   worked out by the GPU for the first places met ({@link HorizonLand#asked}), and the commonest is used for all of them.
 * </ul>
 *
 * A second quality, voxyHorizonFine: the same twice as dense, each chunk at level 3 (a voxel of 8 blocks), made first
 * out to there, the rough one only past it (the only one where the land is slow: {@link HorizonLand#fine}).
 *
 * <p>The rings, and the real chunks, replace it later as they do each other ({@link CoarseSections}).
 */
public final class VoxyHorizon {
   /** Chunks per side of a tile. */
   static final int UNIT = 32;
   /** The two qualities among the rings' strides (theirs go to 256). */
   static final int FINE_STRIDE = 512;
   public static final int STRIDE = 1024;
   /** Blocks between the heights (the biomes: twice that). */
   private static final int ROUGH = 64;
   private static final int FINE = 32;
   /** Blocks kept under a tile's lowest ground: the land beside it may be lower. */
   private static final int UNDER = 48;

   private record Blocks3(int top, int under, int fluid) {
   }

   /** A kind of place's blocks. */
   private static final class Look {
      final Holder<Biome> biome;
      /** The rest of the kind: height band << 4 | slope << 1 | under water. */
      final int rest;
      final AtomicInteger asked = new AtomicInteger();
      final CountDownLatch known = new CountDownLatch(1);
      final Map<Blocks3, Integer> votes = new HashMap<>();
      volatile Blocks3 blocks;
      /** Its trees, the average of the places asked. */
      volatile VoxyWriter.Forest forest = VoxyWriter.Forest.NONE;
      private int forests;

      Look(Holder<Biome> biome, int rest) {
         this.biome = biome;
         this.rest = rest;
      }

      synchronized void vote(VoxyWriter.Forest found) {
         VoxyWriter.Forest old = this.forest;
         float n = ++this.forests;
         if (old.leaves().isEmpty() && found.leaves().isEmpty()) {
            return;
         }

         // The shares over the places, the heights over their trees.
         float was8 = old.share8() * (n - 1);
         float was16 = old.share16() * (n - 1);
         Map<BlockState, Float> leaves = new HashMap<>();
         old.leaves().forEach((state, share) -> leaves.merge(state, share * was8, Float::sum));
         found.leaves().forEach((state, share) -> leaves.merge(state, share * found.share8(), Float::sum));
         this.forest = new VoxyWriter.Forest((was8 + found.share8()) / n, (was16 + found.share16()) / n,
            (old.height8() * was8 + found.height8() * found.share8()) / (was8 + found.share8()),
            (old.height16() * was16 + found.height16() * found.share16()) / (was16 + found.share16()),
            VoxyWriter.Forest.shares(leaves));
      }

      synchronized void vote(Blocks3 found, int weight) {
         int count = this.votes.merge(found, weight, Integer::sum);
         if (this.blocks == null || count > this.votes.get(this.blocks)) {
            this.blocks = found;
         }
      }
   }

   private final VoxyWriter writer;
   private final HorizonLand land;
   private final int sea;
   private final Blocks3 plain;
   private final int water;
   private final Map<Long, Look> looks = new ConcurrentHashMap<>();
   /** The state of each block id in a look. */
   private final Map<Integer, BlockState> states = new ConcurrentHashMap<>();
   /** The looks' file ({@link HorizonLooks}), null: none; read before the first tile. */
   private java.nio.file.Path file;
   private volatile boolean read;
   private int kept;
   private volatile boolean unsaved;
   private final Map<Holder<Biome>, Integer> biomeNumbers = new ConcurrentHashMap<>();
   private final AtomicInteger nextBiome = new AtomicInteger();
   private final ThreadLocal<Buffers> buffers = ThreadLocal.withInitial(() -> new Buffers(ROUGH));
   private final ThreadLocal<Buffers> fineBuffers = ThreadLocal.withInitial(() -> new Buffers(FINE));
   final LongAdder tiles = new LongAdder();
   final LongAdder fineTiles = new LongAdder();
   final LongAdder landNanos = new LongAdder();
   final LongAdder lookNanos = new LongAdder();
   /** Of the looks' time, the trees'. */
   final LongAdder forestNanos = new LongAdder();
   final LongAdder writeNanos = new LongAdder();
   final LongAdder asked = new LongAdder();
   /** Our heights against the ground the GPU fill gives at the same column: the sum of the differences. */
   final LongAdder offBy = new LongAdder();
   /** Chunks written one by one: finer land was in their tile. */
   final LongAdder chunks = new LongAdder();

   private VoxyHorizon(VoxyWriter writer, HorizonLand land) {
      this.writer = writer;
      this.land = land;
      this.sea = writer.level.getChunkSource().getGenerator().getSeaLevel() - 1;
      this.water = this.block(Blocks.WATER.defaultBlockState());
      writer.horizon = this;
      this.plain = new Blocks3(writer.target.block(Blocks.STONE.defaultBlockState()), writer.target.block(Blocks.STONE.defaultBlockState()), this.water);
   }

   /** Null: not a FreeTerraForged or Conquest ReTerraForged world, or Voxy's sections cannot be written directly. */
   static VoxyHorizon of(VoxyWriter writer) {
      HorizonLand land = writer.target.coarse() == null ? null : HorizonLand.of(writer.level);
      return land == null ? null : new VoxyHorizon(writer, land);
   }

   private int block(BlockState state) {
      int id = this.writer.target.block(state);
      this.states.putIfAbsent(id, state);
      return id;
   }

   private long kind(Holder<Biome> biome, int rest) {
      return (long)this.biomeNumbers.computeIfAbsent(biome, key -> this.nextBiome.getAndIncrement()) << 16 | rest;
   }

   private int band(int ground) {
      return (ground - this.writer.minY >> 5 & 0xFFF) << 4;
   }

   /** The trees on dry ground of this biome at this height: those of the gentlest slope known. */
   VoxyWriter.Forest forest(Holder<Biome> biome, int ground) {
      if (this.biomeNumbers.containsKey(biome)) {
         for (int slope = 0; slope < 3; slope++) {
            Look look = this.looks.get(this.kind(biome, this.band(ground) | slope << 1));
            if (look != null && look.known.getCount() == 0L) {
               return look.forest;
            }
         }
      }

      return VoxyWriter.Forest.NONE;
   }

   /** The looks other worlds with the same mods, settings and packs worked out. */
   private synchronized void read() {
      if (this.read) {
         return;
      }

      try {
         this.file = HorizonLooks.file(this.writer.level);
         if (this.file != null) {
            Map<String, Holder<Biome>> biomes = new HashMap<>();
            for (Holder<Biome> biome : this.writer.level.getChunkSource().getGenerator().getBiomeSource().possibleBiomes()) {
               biomes.put(biome.getRegisteredName(), biome);
            }

            for (String line : HorizonLooks.read(this.file)) {
               try {
                  String[] part = line.split("\\|", -1);
                  Holder<Biome> biome = biomes.get(part[0]);
                  if (biome == null) {
                     continue;
                  }

                  int rest = Integer.parseInt(part[1]);
                  Look look = new Look(biome, rest);
                  look.asked.set(Integer.parseInt(part[2]));
                  look.blocks = new Blocks3(this.block(state(part[3])), this.block(state(part[4])), this.block(state(part[5])));
                  look.votes.put(look.blocks, Integer.parseInt(part[6]));
                  look.forests = look.asked.get();
                  if (!part[11].isEmpty()) {
                     look.forest = new VoxyWriter.Forest(Float.parseFloat(part[7]), Float.parseFloat(part[8]), Float.parseFloat(part[9]), Float.parseFloat(part[10]),
                        leaves(part[11]));
                  }

                  look.known.countDown();
                  if (this.looks.putIfAbsent(this.kind(biome, rest), look) == null) {
                     this.kept++;
                  }
               } catch (RuntimeException | com.mojang.brigadier.exceptions.CommandSyntaxException odd) {
                  // A block gone, a line cut short: worked out again.
               }
            }
         }
      } catch (RuntimeException | LinkageError failure) {
         com.wgaccel.WorldgenAccelerator.LOG.warn("WGA Voxy LOD generator: the horizon's looks on disk could not be read, made again", failure);
      } finally {
         this.read = true;
      }
   }

   private static BlockState state(String text) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
      return net.minecraft.commands.arguments.blocks.BlockStateParser.parseForBlock(Mc.blocks(), text, false).blockState();
   }

   /** A forest's leaves in the file: state*share;state*share... */
   private static Map<BlockState, Float> leaves(String text) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
      Map<BlockState, Float> leaves = new HashMap<>();
      for (String kind : text.split(";")) {
         int star = kind.lastIndexOf('*');
         leaves.put(state(kind.substring(0, star)), Float.parseFloat(kind.substring(star + 1)));
      }

      return VoxyWriter.Forest.shares(leaves);
   }

   private static String text(Map<BlockState, Float> leaves) {
      return leaves.entrySet().stream()
         .map(e -> net.minecraft.commands.arguments.blocks.BlockStateParser.serialize(e.getKey()) + "*" + e.getValue())
         .collect(java.util.stream.Collectors.joining(";"));
   }

   private String text(int id) {
      return net.minecraft.commands.arguments.blocks.BlockStateParser.serialize(this.states.getOrDefault(id, Blocks.AIR.defaultBlockState()));
   }

   /** The looks worked out so far put on disk with those read from it. */
   synchronized void save() {
      if (this.file == null || !this.unsaved) {
         return;
      }

      this.unsaved = false;
      List<String> lines = new java.util.ArrayList<>();
      for (Look look : this.looks.values()) {
         synchronized (look) {
            Blocks3 blocks = look.blocks;
            VoxyWriter.Forest forest = look.forest;
            if (blocks != null && look.known.getCount() == 0L) {
               lines.add(String.join("|", look.biome.getRegisteredName(), String.valueOf(look.rest), String.valueOf(Math.min(look.asked.get(), this.land.asked())),
                  this.text(blocks.top), this.text(blocks.under), this.text(blocks.fluid), String.valueOf(look.votes.get(blocks)), String.valueOf(forest.share8()),
                  String.valueOf(forest.share16()), String.valueOf(forest.height8()), String.valueOf(forest.height16()),
                  text(forest.leaves())));
            }
         }
      }

      lines.sort(null);
      HorizonLooks.write(this.file, lines);
   }

   /** Everything known forgotten, on disk too: worked out again. */
   synchronized void forget() {
      this.looks.clear();
      this.kept = 0;
      this.unsaved = false;
      if (this.file != null) {
         HorizonLooks.delete(this.file);
      }
   }

   /** How far this world's horizon goes at most, in chunks. */
   int reach() {
      return this.land.reach();
   }

   /** The quality of the whole horizon: {@link #STRIDE}, or {@link #FINE_STRIDE} ({@link HorizonLand#fine}). */
   int stride() {
      return this.land.fine() ? FINE_STRIDE : STRIDE;
   }

   /** Chunks around the player always made nearest in view first. */
   private static final int NEAR = 256;

   /** {@link #order(long, long, double)} with no direction looked in. */
   double order(long dx, long dz) {
      return this.order(dx, dz, Math.sqrt(dx * dx + dz * dz));
   }

   /**
    * The order of a tile whose middle is (dx, dz) chunks from the player, among those as important (smallest first): the
    * distance it counts as ({@link ViewOrder}), or with a {@link HorizonLand#sweep} its direction past the nearest ones.
    */
   double order(long dx, long dz, double seen) {
      double distance = Math.sqrt(dx * dx + dz * dz);
      return !this.land.sweep() || distance <= NEAR ? seen : 1.0e6 + Math.atan2(dz, dx);
   }

   private static volatile java.lang.reflect.Field drawnField;
   private static volatile Object drawnConfig;
   private static volatile boolean drawnMissing;

   /** Voxy's render distance in level-4 sections (32 chunks each), its setting; 64 (its slider's end) when it cannot be read. */
   public static float sections() {
      if (!drawnMissing) {
         try {
            java.lang.reflect.Field field = drawnField;
            if (field == null) {
               Class<?> type = Class.forName("me.cortex.voxy.client.config.VoxyConfig");
               drawnConfig = type.getField("CONFIG").get(null);
               field = type.getField("sectionRenderDistance");
               drawnField = field;
            }

            return field.getFloat(drawnConfig);
         } catch (ReflectiveOperationException | LinkageError | RuntimeException other) {
            drawnMissing = true;
         }
      }

      return 64.0F;
   }

   /** How far Voxy draws, in chunks. */
   static int drawn() {
      return (int)Math.ceil(sections() * UNIT);
   }

   /** Whether Voxy may be asked to draw past its own 2,048 chunks. */
   public static boolean further() {
      try {
         return Config.VOXY_COARSE_FAR.get() && Config.VOXY_HORIZON.get() > 2048 || sections() > 64.0F;
      } catch (RuntimeException early) {
         // Our config is not read yet.
         return sections() > 64.0F;
      }
   }

   /** Whether a thread's LOD columns come from the GPU, surface too (the CPU's are far too slow for this many). */
   static boolean possible(LodBuilder.Worker worker) {
      return worker.standIns != null && !LodCpu.forSurface();
   }

   /** The GPU surface program is still on its way: the looks would be bare stone. */
   static boolean early() {
      return GpuSurface.compilingForLods();
   }

   /** Tiles ahead that {@link #scout} asks. */
   static final int AHEAD = 256;
   private final java.util.concurrent.locks.ReentrantLock scouting = new java.util.concurrent.locks.ReentrantLock();

   /** A column of a tile further on asked by one thread at a time: what its land works out first is ready when all get there. */
   void scout(int sx, int sz) {
      if (this.land.sweep() && this.scouting.tryLock()) {
         try {
            this.land.ground(sx * UNIT * 16 + UNIT * 8, sz * UNIT * 16 + UNIT * 8);
         } finally {
            this.scouting.unlock();
         }
      }
   }

   /** One thread's tile. */
   private final class Buffers implements LodBuilder.Sink {
      /** Blocks between the heights; heights and biomes a side, the tile's far edge included. */
      final int step;
      final int side;
      final int places;
      final int[] heights;
      final Holder<Biome>[] biomes;
      final boolean[] wet;
      final Look[] looks;
      final CoarseSections.Horizon voxels;
      final Map<Long, Integer> asking = new HashMap<>();
      CoarseSections.Columns columns;
      /** A chunk's leaves (by section y) for {@link CoarseSections.Tile}, and spare sections. */
      final Map<Integer, int[]> leaves = new HashMap<>();
      final java.util.ArrayDeque<int[]> spare = new java.util.ArrayDeque<>();
      Object section;

      @SuppressWarnings("unchecked")
      Buffers(int step) {
         this.step = step;
         // A voxel's blocks: a quarter of the heights'.
         this.voxels = new CoarseSections.Horizon(UNIT * 16 / (step / 4));
         this.side = UNIT * 16 / step + 1;
         this.places = UNIT * 8 / step + 1;
         this.heights = new int[this.side * this.side];
         this.biomes = new Holder[this.places * this.places];
         this.wet = new boolean[this.places * this.places];
         this.looks = new Look[this.places * this.places];
      }

      @Override
      public void column(ChunkPos pos, int i, int j, LodBuilder.Column c) {
         Integer at = this.asking.get(Mc.key(pos));
         if (at == null) {
            return;
         }

         BlockState top = c.layers == null ? c.groundTop : c.layers[0];
         BlockState under = c.layers == null ? c.below : c.layers[Math.min(16, c.layers.length - 1)];
         boolean wet = c.surface > c.ground;
         BlockState shown = c.snow > 0 ? LodBuilder.snow() : top;
         int fluid = !wet ? VoxyHorizon.this.water : c.ice ? VoxyHorizon.this.block(Blocks.ICE.defaultBlockState()) : VoxyHorizon.this.block(c.top);
         int topId = VoxyHorizon.this.block(shown);
         // A river through a dry place (or a rock out of the sea) only counts where there is nothing else.
         this.looks[at].vote(new Blocks3(topId, Config.VOXY_STEP_SIDES.get() ? topId : VoxyHorizon.this.block(under), fluid), wet == this.wet[at] ? 1000 : 1);
         if (i != 0 || j != 0) {
            return;
         }

         if (!wet && !this.wet[at]) {
            long start = System.nanoTime();
            // As many chunks for a kind of place whether three of it are asked or one.
            this.looks[at].vote(VoxyHorizon.this.writer.forest(pos, c, this.biomes[at], VoxyHorizon.this.land.asked() == 1 ? 6 : 2));
            VoxyHorizon.this.forestNanos.add(System.nanoTime() - start);
         }

         VoxyHorizon.this.unsaved = true;
         VoxyHorizon.this.asked.increment();
         VoxyHorizon.this.offBy.add(Math.abs(c.ground - this.heights[at / this.places * 2 * this.side + at % this.places * 2]));
      }
   }

   /**
    * Tile (sx, sz) made and written: whole when Voxy has nothing finer in it, else its chunks Voxy has nothing of, those
    * the test takes. Returns how many chunks were written.
    */
   int tile(LodBuilder.Worker worker, int sx, int sz, VoxyWriter.ChunkTest test) {
      Buffers b = this.buffers.get();
      int x0 = sx * UNIT * 16;
      int z0 = sz * UNIT * 16;
      this.land.with(() -> this.sample(worker, b, x0, z0));
      this.voxels(b, x0, z0);
      long start = System.nanoTime();
      this.writer.enter();
      int written;
      try {
         written = CoarseSections.horizon(this.writer.target.coarse(), sx, sz, b.voxels);
      } finally {
         this.writer.leave();
      }

      if (written < 0) {
         written = this.fill(b, sx, sz, false, test);
      } else {
         this.writer.sections.add(written);
         written = UNIT * UNIT;
      }

      this.writeNanos.add(System.nanoTime() - start);
      this.tiles.increment();
      return written;
   }

   /**
    * Tile (sx, sz) at voxyHorizonFine's quality: whole when Voxy has nothing in it yet, else over what is rougher there, the
    * chunks the test takes one by one.
    */
   int fineTile(LodBuilder.Worker worker, int sx, int sz, VoxyWriter.ChunkTest test) {
      Buffers b = this.fineBuffers.get();
      this.land.with(() -> this.sample(worker, b, sx * UNIT * 16, sz * UNIT * 16));
      this.voxels(b, sx * UNIT * 16, sz * UNIT * 16);
      long start = System.nanoTime();
      this.writer.enter();
      int written;
      try {
         written = CoarseSections.horizonFine(this.writer.target.coarse(), sx, sz, b.voxels, UNDER);
      } finally {
         this.writer.leave();
      }

      if (written < 0) {
         written = this.fill(b, sx, sz, true, test);
      } else {
         this.writer.sections.add(written);
         written = UNIT * UNIT;
      }

      this.writeNanos.add(System.nanoTime() - start);
      this.fineTiles.increment();
      return written;
   }

   /** The tile's heights, biomes and looks. */
   private void sample(LodBuilder.Worker worker, Buffers b, int x0, int z0) {
      if (!this.read) {
         this.read();
      }

      long start = System.nanoTime();
      for (int j = 0; j < b.side; j++) {
         for (int i = 0; i < b.side; i++) {
            b.heights[j * b.side + i] = this.land.ground(x0 + i * b.step, z0 + j * b.step);
         }
      }

      b.asking.clear();
      worker.batch.clear();
      // The slope over the same distance in both qualities.
      int next = ROUGH / b.step;
      for (int at = 0; at < b.places * b.places; at++) {
         int x = x0 + at % b.places * b.step * 2;
         int z = z0 + at / b.places * b.step * 2;
         int hi = at % b.places * 2;
         int hj = at / b.places * 2;
         int ground = b.heights[hj * b.side + hi];
         b.wet[at] = ground < this.sea;
         b.biomes[at] = this.land.biome(x, Math.max(ground, this.sea), z);
         int slope = 0;
         for (int d = 0; d < 4; d++) {
            int i = Math.clamp(hi + (d == 0 ? next : d == 1 ? -next : 0), 0, b.side - 1);
            int j = Math.clamp(hj + (d == 2 ? next : d == 3 ? -next : 0), 0, b.side - 1);
            slope = Math.max(slope, Math.abs(b.heights[j * b.side + i] - ground));
         }

         int rest = this.band(ground) | (slope < 16 ? 0 : slope < 48 ? 1 : 2) << 1 | (b.wet[at] ? 1 : 0);
         Holder<Biome> biome = b.biomes[at];
         b.looks[at] = this.looks.computeIfAbsent(this.kind(biome, rest), key -> new Look(biome, rest));
         if (worker.batch.size() < LodBuilder.BATCH && b.looks[at].asked.get() < this.land.asked() && b.looks[at].asked.getAndIncrement() < this.land.asked()) {
            long chunk = Mc.key(x >> 4, z >> 4);
            b.asking.put(chunk, at);
            worker.batch.add(Mc.chunk(chunk));
         }
      }

      long sampled = System.nanoTime();
      this.landNanos.add(sampled - start);
      if (!worker.batch.isEmpty()) {
         try {
            this.writer.builder.launch(worker, this.land.spacing(), 16, true, b);
         } finally {
            // One that failed: whoever waits for it goes on with plain stone, another place is asked next time.
            for (int at : b.asking.values()) {
               if (b.looks[at].blocks == null) {
                  b.looks[at].asked.decrementAndGet();
               }

               b.looks[at].known.countDown();
            }
         }

         this.lookNanos.add(System.nanoTime() - sampled);
      }
   }

   /** A look's blocks (another thread may be working them out). */
   private Blocks3 blocks(Look look) {
      if (look.known.getCount() != 0L) {
         try {
            look.known.await(20L, TimeUnit.SECONDS);
         } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
         }
      }

      Blocks3 blocks = look.blocks;
      return blocks == null ? this.plain : blocks;
   }

   private static int height(Buffers b, int x, int z) {
      int i = Math.min(b.side - 2, x / b.step);
      int j = Math.min(b.side - 2, z / b.step);
      float fx = (x - i * b.step) / (float)b.step;
      float fz = (z - j * b.step) / (float)b.step;
      int at = j * b.side + i;
      float north = b.heights[at] + (b.heights[at + 1] - b.heights[at]) * fx;
      float south = b.heights[at + b.side] + (b.heights[at + b.side + 1] - b.heights[at + b.side]) * fx;
      return Math.round(north + (south - north) * fz);
   }

   /** The place whose biome and blocks a voxel takes: one of the four around it, the nearer the likelier, as wet as it is. */
   private static int place(Buffers b, int x, int z, boolean wet, double r) {
      int i = Math.min(b.places - 2, x / (b.step * 2));
      int j = Math.min(b.places - 2, z / (b.step * 2));
      double fx = (x - i * (b.step * 2)) / (double)(b.step * 2);
      double fz = (z - j * (b.step * 2)) / (double)(b.step * 2);
      double total = 0;
      for (int pass = 0; pass < 3; pass++) {
         // The weights' sum of those as wet as it; then the choice; none: whatever is there.
         double left = r * total;
         for (int c = 0; c < 4; c++) {
            int at = (j + (c >> 1)) * b.places + i + (c & 1);
            double weight = ((c & 1) == 0 ? 1 - fx : fx) * (c < 2 ? 1 - fz : fz);
            if (pass < 2 && b.wet[at] != wet) {
               continue;
            }

            if (pass == 0) {
               total += weight;
            } else {
               left -= weight;
               if (left < 0) {
                  return at;
               }
            }
         }

         total = pass == 1 ? 1.0 : total;
      }

      return (j + (fz >= 0.5 ? 1 : 0)) * b.places + i + (fx >= 0.5 ? 1 : 0);
   }

   private void voxels(Buffers b, int x0, int z0) {
      CoarseSections.Horizon h = b.voxels;
      int lowest = Integer.MAX_VALUE;
      for (int height : b.heights) {
         lowest = Math.min(lowest, height);
      }

      h.minY = this.writer.minY;
      h.maxY = this.writer.minY + this.writer.height;
      h.bottom = lowest - UNDER;
      int size = UNIT * 16 / h.side;
      boolean fine = size == 8;
      for (int vz = 0; vz < h.side; vz++) {
         for (int vx = 0; vx < h.side; vx++) {
            int x = vx * size + size / 2;
            int z = vz * size + size / 2;
            int ground = Math.clamp(height(b, x, z), h.minY, h.maxY - 1);
            boolean wet = ground < this.sea;
            int at = place(b, x, z, wet, VoxyWriter.random(x0 + x, z0 + z));
            Blocks3 blocks = this.blocks(b.looks[at]);
            int col = vz * h.side + vx;
            h.ground[col] = ground;
            h.surface[col] = wet ? this.sea : ground;
            h.top[col] = wet ? blocks.top : this.writer.learnt.shown(b.biomes[at], ground, blocks.top, VoxyWriter.random(x0 + x + 0x1B873593, z0 + z));
            h.under[col] = blocks.under;
            h.fluid[col] = wet ? blocks.fluid : 0;
            h.biome[col] = this.writer.target.biome(b.biomes[at]);
            // Of 8 blocks: each from its corner, as leaves() takes them chunk by chunk.
            int over = wet ? 0 : fine ? b.looks[at].forest.over(true, x0 + x - 4, z0 + z - 4) : b.looks[at].forest.over(false, x0 + x, z0 + z);
            h.leaves[col] = over == 0 ? 0 : this.writer.target.block(b.looks[at].forest.leaves(x0 + x, z0 + z));
            h.leafTop[col] = Math.min(h.maxY - 1, ground + over);
         }
      }
   }

   // ---- a tile with finer land in it ----

   /**
    * The tile's chunks one by one, each at level 3 or what finer level its neighbours leave: those Voxy has nothing of, and
    * (over) those it has something coarse of.
    */
   private int fill(Buffers b, int sx, int sz, boolean over, VoxyWriter.ChunkTest test) {
      CoarseSections.Engine engine = this.writer.target.coarse();
      CoarseSections.Tile tile = new CoarseSections.Tile(engine);
      CoarseSections.Columns c = b.columns;
      if (c == null) {
         c = b.columns = new CoarseSections.Columns();
         c.ground = new int[256];
         c.surface = new int[256];
         c.fluid = new int[256];
         c.biome = new int[256];
         c.snow = new byte[256];
         c.ice = new boolean[256];
         c.depth = 16;
         c.layers = new int[256 * c.depth];
         c.below = new int[256];
         c.above = b.leaves;
      }

      c.minY = this.writer.minY;
      c.maxY = this.writer.minY + this.writer.height;
      int low = c.minY >> 4;
      int high = c.maxY - 1 >> 4;
      int written = 0;
      // Waited for here, not with Voxy's writing held and between a chunk's test and its write.
      for (Look look : b.looks) {
         this.blocks(look);
      }

      this.writer.enter();
      try {
         for (int chunk = 0; chunk < UNIT * UNIT; chunk++) {
            int cx = sx * UNIT + (chunk & 31);
            int cz = sz * UNIT + (chunk >> 5);
            if (!test.write(cx, cz)) {
               continue;
            }

            int old = CoarseSections.highest(engine, cx, cz, low, high);
            // At level 0 it may be a real chunk's.
            if (old >= low && (!over || CoarseSections.leaf(engine, cx, old, cz) == 0)) {
               continue;
            }

            boolean done = false;
            this.leaves(b, c, cx & 31, cz & 31, cx, cz);
            for (int lvl = 3; lvl > 0 && !done; lvl--) {
               this.columns(b, c, cx & 31, cz & 31, cx, cz, 1 << lvl);
               done = tile.write(cx, cz, lvl, c);
            }

            if (!done) {
               // Finer land there: perhaps a ring's tile begun since the test.
               if (!test.write(cx, cz)) {
                  continue;
               }

               this.blockByBlock(b, cx, cz, c, this.columns(b, c, cx & 31, cz & 31, cx, cz, 1));
            }

            written++;
         }
      } finally {
         try {
            tile.finish();
         } finally {
            this.writer.leave();
         }
      }

      this.writer.sections.add(tile.sections);
      this.chunks.add(written);
      return written;
   }

   /** A chunk's trees: in each square of 8 blocks, leaves over all of it or none. */
   private void leaves(Buffers b, CoarseSections.Columns c, int inX, int inZ, int cx, int cz) {
      for (int[] section : b.leaves.values()) {
         Arrays.fill(section, 0);
         b.spare.add(section);
      }

      b.leaves.clear();
      c.aboveTop = Integer.MIN_VALUE;
      for (int q = 0; q < 4; q++) {
         int x = (q & 1) * 8;
         int z = (q >> 1) * 8;
         int ground = Math.clamp(height(b, inX * 16 + x + 4, inZ * 16 + z + 4), c.minY, c.maxY - 1);
         if (ground < this.sea) {
            continue;
         }

         int at = place(b, inX * 16 + x + 4, inZ * 16 + z + 4, false, VoxyWriter.random(cx * 16 + x + 4, cz * 16 + z + 4));
         VoxyWriter.Forest forest = b.looks[at].forest;
         int over = forest.over(true, cx * 16 + x, cz * 16 + z);
         if (over == 0) {
            continue;
         }

         int id = this.writer.target.block(forest.leaves(cx * 16 + x, cz * 16 + z));
         int top = Math.min(c.maxY - 1, ground + over);
         for (int y = ground + 1; y <= top; y++) {
            int[] section = b.leaves.computeIfAbsent(y >> 4, key -> b.spare.isEmpty() ? new int[4096] : b.spare.poll());
            for (int i = 0; i < 64; i++) {
               section[(y & 15) << 8 | z + (i >> 3) << 4 | x + (i & 7)] = id;
            }
         }

         c.aboveTop = Math.max(c.aboveTop, top);
      }
   }

   /** A chunk's columns, the middle one of each voxel of this many blocks (as CoarseSections.Tile reads them); its highest top. */
   private int columns(Buffers b, CoarseSections.Columns c, int inX, int inZ, int cx, int cz, int every) {
      int lowest = Integer.MAX_VALUE;
      int highest = Integer.MIN_VALUE;
      for (int z = every / 2; z < 16; z += every) {
         for (int x = every / 2; x < 16; x += every) {
            int i = z << 4 | x;
            int ground = Math.clamp(height(b, inX * 16 + x, inZ * 16 + z), c.minY, c.maxY - 1);
            boolean wet = ground < this.sea;
            int at = place(b, inX * 16 + x, inZ * 16 + z, wet, VoxyWriter.random(cx * 16 + x, cz * 16 + z));
            Blocks3 blocks = this.blocks(b.looks[at]);
            c.ground[i] = ground;
            c.surface[i] = wet ? this.sea : ground;
            c.fluid[i] = wet ? blocks.fluid : 0;
            c.biome[i] = this.writer.target.biome(b.biomes[at]);
            c.below[i] = blocks.under;
            Arrays.fill(c.layers, i * c.depth, (i + 1) * c.depth, blocks.under);
            c.layers[i * c.depth] = wet ? blocks.top : this.writer.learnt.shown(b.biomes[at], ground, blocks.top, VoxyWriter.random(cx * 16 + x + 0x1B873593, cz * 16 + z));
            lowest = Math.min(lowest, ground);
            highest = Math.max(highest, c.surface[i]);
         }
      }

      c.bottom = lowest - UNDER;
      return highest;
   }

   private void blockByBlock(Buffers b, int cx, int cz, CoarseSections.Columns c, int highest) {
      LodTarget target = this.writer.target;
      if (b.section == null) {
         b.section = target.section(cx, 0, cz);
      }

      long[] data = target.data(b.section);
      int bottom = Math.max(c.minY, c.bottom);
      for (int sy = bottom >> 4; sy <= Math.min(c.maxY - 1 >> 4, (highest >> 4) + 1); sy++) {
         int solid = 0;
         for (int i = 0; i < 4096; i++) {
            int y = sy << 4 | i >> 8;
            int col = i & 255;
            int block = y > c.surface[col] ? 0 : y > c.ground[col] ? c.fluid[col] : y == c.ground[col] ? c.layers[col * c.depth] : c.below[col];
            data[i] = VoxyAccess.id(Math.max(0, 15 - Math.max(0, c.surface[col] - y)), block, c.biome[col]);
            solid += block != 0 ? 1 : 0;
         }

         target.insert(b.section, cx, sy, cz, solid);
      }
   }

   String report() {
      long tiles = Math.max(1L, this.tiles.sum() + this.fineTiles.sum());
      return String.format(java.util.Locale.ROOT,
         "%,d tiles of 32x32 chunks in blocks of 16, %,d in blocks of 8; per tile (ms of thread time): land %.2f, looks %.2f (trees %.2f), writing %.2f; %,d kinds of places, %,d of them from disk, %,d worked out (ground off by %.1f blocks on average); %,d chunks one by one",
         this.tiles.sum(), this.fineTiles.sum(), this.landNanos.sum() / 1e6 / tiles, this.lookNanos.sum() / 1e6 / tiles, this.forestNanos.sum() / 1e6 / tiles, this.writeNanos.sum() / 1e6 / tiles,
         this.looks.size(), this.kept,
         this.asked.sum(), this.offBy.sum() / (double)Math.max(1L, this.asked.sum()), this.chunks.sum());
   }

   // ---- /wgaccel lod horizon: without Voxy, onto a picture ----

   /** A square of radius chunks made on some threads, its sections thrown away after their tops went into a picture. */
   public static void bench(net.minecraft.server.level.ServerLevel level, int radius, int threads, boolean fine, Consumer<String> report) {
      Picture picture = new Picture(level, Math.max(1, radius / UNIT));
      VoxyWriter writer = new VoxyWriter(level, picture, "horizon bench");
      VoxyHorizon horizon = of(writer);
      if (horizon == null) {
         report.accept("WGA horizon bench: not a FreeTerraForged or Conquest ReTerraForged world");
         return;
      }

      int side = picture.side;
      // As the generator orders them.
      List<Integer> order = new java.util.ArrayList<>();
      for (int n = 0; n < side * side; n++) {
         order.add(n);
      }

      order.sort(java.util.Comparator.comparingDouble(n -> horizon.order((n % side - side / 2) * UNIT + UNIT / 2, (n / side - side / 2) * UNIT + UNIT / 2)));
      AtomicInteger next = new AtomicInteger();
      Thread[] all = new Thread[threads];
      long[] first = {Long.MAX_VALUE};
      for (int t = 0; t < threads; t++) {
         all[t] = new Thread(() -> {
            LodBuilder.Worker worker = writer.worker(() -> false);
            if (worker == null || !possible(worker)) {
               report.accept("WGA horizon bench: no GPU surface");
               return;
            }

            while (early()) {
               java.util.concurrent.locks.LockSupport.parkNanos(100_000_000L);
            }

            synchronized (first) {
               first[0] = Math.min(first[0], System.nanoTime());
            }

            for (int i; (i = next.getAndIncrement()) < side * side;) {
               int n = order.get(i);
               int ahead = order.get(Math.min(i + AHEAD, side * side - 1));
               horizon.scout(ahead % side - side / 2, ahead / side - side / 2);
               if (fine) {
                  horizon.fineTile(worker, n % side - side / 2, n / side - side / 2, (x, z) -> true);
               } else {
                  horizon.tile(worker, n % side - side / 2, n / side - side / 2, (x, z) -> true);
               }
            }
         }, "WGA horizon bench " + t);
         all[t].start();
      }

      try {
         for (Thread thread : all) {
            thread.join();
         }

         horizon.save();
         report.accept(String.format(java.util.Locale.ROOT, "WGA horizon bench: radius %d, %d threads: %.1f s; %s", radius, threads,
            (System.nanoTime() - first[0]) / 1e9, horizon.report()));
         java.io.File file = new java.io.File("wgaccel-horizon.png");
         javax.imageio.ImageIO.write(picture.image, "png", file);
         report.accept("WGA horizon bench: picture " + file.getAbsolutePath());
      } catch (InterruptedException interrupted) {
         Thread.currentThread().interrupt();
      } catch (java.io.IOException failure) {
         report.accept("WGA horizon bench: " + failure);
      }
   }

   /** Level-4 sections that only live while a tile is written; four pixels a side of a tile per 16 voxels. */
   private static final class Picture implements LodTarget, CoarseSections.Engine {
      private static final int PIXELS = 8;
      final int side;
      final java.awt.image.BufferedImage image;
      private final net.minecraft.server.level.ServerLevel level;
      private final Map<Holder<Biome>, Integer> biomes = new ConcurrentHashMap<>();
      private final AtomicInteger nextBiome = new AtomicInteger();
      private final ThreadLocal<List<Section>> spare = ThreadLocal.withInitial(java.util.ArrayList::new);
      private final int[] tops;

      private static final class Section {
         final long[] data = new long[32768];
         int lvl;
         int x;
         int y;
         int z;
      }

      Picture(net.minecraft.server.level.ServerLevel level, int radius) {
         this.level = level;
         this.side = radius * 2;
         this.image = new java.awt.image.BufferedImage(this.side * PIXELS, this.side * PIXELS, java.awt.image.BufferedImage.TYPE_INT_RGB);
         this.tops = new int[this.side * PIXELS * this.side * PIXELS];
         Arrays.fill(this.tops, Integer.MIN_VALUE);
      }

      @Override
      public int block(BlockState state) {
         return state.isAir() ? 0 : net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY.getId(state);
      }

      @Override
      public int biome(Holder<Biome> biome) {
         return this.biomes.computeIfAbsent(biome, key -> this.nextBiome.getAndIncrement());
      }

      @Override
      public Object section(int x, int y, int z) {
         return new long[4096];
      }

      @Override
      public long[] data(Object section) {
         return section instanceof Section own ? own.data : (long[])section;
      }

      @Override
      public void insert(Object section, int x, int y, int z, int nonAir) {
      }

      @Override
      public CoarseSections.Engine coarse() {
         return this;
      }

      @Override
      public Object acquire(int lvl, int x, int y, int z) {
         List<Section> spare = this.spare.get();
         Section section = spare.isEmpty() ? new Section() : spare.remove(spare.size() - 1);
         Arrays.fill(section.data, 0L);
         section.lvl = lvl;
         section.x = x;
         section.y = y;
         section.z = z;
         return section;
      }

      @Override
      public void release(Object section) {
         this.spare.get().add((Section)section);
      }

      @Override
      public int children(Object section) {
         return 0;
      }

      @Override
      public void children(Object section, int mask) {
      }

      @Override
      public void addBlocks(Object section, int count) {
      }

      /** The middle column of each pixel's voxels: its top block's map colour, darker the lower it is. */
      @Override
      public void changed(Object given, boolean voxels, boolean mask) {
         Section s = (Section)given;
         if (s.lvl != CoarseSections.TOP) {
            return;
         }

         int step = 32 / PIXELS;
         for (int pz = 0; pz < PIXELS; pz++) {
            for (int px = 0; px < PIXELS; px++) {
               for (int y = 31; y >= 0; y--) {
                  int block = (int)(s.data[y << 10 | pz * step + step / 2 << 5 | px * step + step / 2] >>> 27 & 0xFFFFF);
                  if (block == 0) {
                     continue;
                  }

                  int height = s.y * 32 + y;
                  int ix = (s.x + this.side / 2) * PIXELS + px;
                  int iz = (s.z + this.side / 2) * PIXELS + pz;
                  if (height > this.tops[iz * this.side * PIXELS + ix]) {
                     this.tops[iz * this.side * PIXELS + ix] = height;
                     int color = net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY.byId(block).getMapColor(this.level, BlockPos.ZERO).col;
                     double shade = Math.clamp(0.7 + (height * 16 - 64) / 1000.0, 0.4, 1.25);
                     this.image.setRGB(ix, iz, (int)Math.min(255, (color >> 16 & 255) * shade) << 16 | (int)Math.min(255, (color >> 8 & 255) * shade) << 8
                        | (int)Math.min(255, (color & 255) * shade));
                  }

                  break;
               }
            }
         }
      }
   }
}
