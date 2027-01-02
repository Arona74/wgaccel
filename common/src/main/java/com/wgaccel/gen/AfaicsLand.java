package com.wgaccel.gen;

import com.afaics.api.BlockLand;
import com.afaics.api.BlockTile;
import com.afaics.api.FarLand;
import com.afaics.api.FarLands;
import com.afaics.api.GroundKind;
import com.afaics.api.SurfaceTile;
import com.wgaccel.WorldgenAccelerator;
import com.wgaccel.Config;
import com.wgaccel.platform.Mc;
import com.wgaccel.platform.Platform;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The far surface of AFAICS (its own mod; this class is only touched with it installed), in FreeTerraForged, Conquest
 * ReTerraForged and the game's own worlds ({@link NoiseLand}): heights and biomes as the horizon's ({@link VoxyHorizon}, {@link HorizonLand}), and the ground as
 * kinds of place (biome, height, slope, under water or not) whose blocks the GPU surface works out in the first places met.
 * Unlike the horizon's, a kind keeps the share of each block, and a point is a mix of the kinds around it.
 *
 * <p>Its near blocks ({@link BlockLand}) are the LOD rings' full detail ({@link VoxyWriter}, a column a block), and the
 * chunks the world has saved finished, as they are.
 */
public final class AfaicsLand implements FarLand, BlockLand {
   /** A kind's height in blocks, and the slopes (blocks up per block along) where the next kind of slope begins. */
   private static final int BAND = 32;
   private static final float[] STEEP = {0.25F, 0.75F};
   /** Blocks between the columns looked at in a place's chunk. */
   private static final int SPACING = 4;
   private static final int ASKED = 6;
   /** The same with Lifeforged, whose filters make a place's trees and plants ten times as dear (as many as Voxy's horizon asks). */
   private static final int ASKED_LIFEFORGED = 3;
   private static final int CELLS = SurfaceTile.CELLS;
   /** Places worked out at once: few, so that several threads can share a tile's. */
   private static final int TOGETHER = 8;
   /** From so many kinds not known yet the panel says that the land is being learnt. */
   private static final int LEARNING = 4;
   private static final long SAVED_EVERY = 20_000_000_000L;
   /** What was learnt while tiles show stand-ins comes in waves this far apart: each has all tiles with it painted again. */
   private static final long WAVE = 4_000_000_000L;
   /** A piece of near land made while kinds are still unknown helps with those first, for so long at most: threads must come by for new colours. */
   private static final long HELPS = 3_000_000_000L;
   /** Kinds that show a stand-in, and whose they are. AFAICS must not keep tiles with them on disk: nobody would learn them there. */
   private static final Map<GroundKind, java.lang.ref.WeakReference<AfaicsLand>> STAND_INS = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
   private static volatile AfaicsLand current;

   private record Mixed(BlockState top, BlockState side) {
   }

   private static final class Look {
      final Holder<Biome> biome;
      final boolean wet;
      /** 0 to 2: gentle, steep, a cliff. */
      final int steep;
      final GroundKind kind = new GroundKind();
      final AtomicInteger asked = new AtomicInteger();
      final CountDownLatch known = new CountDownLatch(1);
      private final Map<Mixed, Integer> votes = new HashMap<>();
      private float trees;
      private float tall;
      private int woods;
      /** Each kind's leaves, by how much of the land they covered in the places asked. */
      private final Map<BlockState, Float> leaves = new HashMap<>();
      private final Map<BlockState, Float> plants = new HashMap<>();
      private int fields;
      /** The key without the biome, for the file. */
      final int rest;
      /** Places voted. */
      private int done;
      /** Places asked and not voted yet; votes not shown. */
      private int open;
      private boolean hidden;
      /** Its parts are a stand-in, from a known kind this far away ({@link #apart}). */
      private boolean guessed;
      private int far = Integer.MAX_VALUE;
      /** Learnt, to be shown with the next wave. */
      private boolean pending;

      /** What is learnt later waits for the next wave. */
      private final boolean waves;

      Look(Holder<Biome> biome, int rest, boolean waves) {
         this.waves = waves;
         this.rest = rest;
         this.steep = rest >> 1 & 7;
         this.biome = biome;
         this.wet = (rest & 1) != 0;
      }

      synchronized void asking() {
         this.open++;
      }

      /** One place asked has been looked at, or could not be. */
      synchronized void asked() {
         this.open--;
         if (this.done == 0) {
            this.asked.decrementAndGet();
         } else if (this.open == 0 && this.hidden) {
            this.reveal();
         }
      }

      private void reveal() {
         if (this.waves) {
            this.pending = true;
         } else {
            this.show();
         }
      }

      /** The next wave: whether its own look shows from now on and did not before. */
      synchronized boolean wave() {
         if (!this.pending) {
            return false;
         }

         boolean first = this.guessed;
         this.show();
         return first;
      }

      /** Whether its own look shows. */
      synchronized boolean shown() {
         return !this.guessed && !this.kind.parts().isEmpty();
      }

      synchronized boolean guessed() {
         return this.guessed;
      }

      /** How unlike another kind of the same biome is, MAX_VALUE: no stand-in for it. Cliffs are rock: only another one will do. */
      int apart(Look other) {
         return other.wet != this.wet || (other.steep == 2) != (this.steep == 2) ? Integer.MAX_VALUE : Math.abs((other.rest >> 4) - (this.rest >> 4)) + 2 * Math.abs(other.steep - this.steep);
      }

      /** Shows the look of the nearest of these until its own is known, or simply; only if that is nearer than what it shows. */
      synchronized void guess(List<Look> known, java.util.function.Function<Look, List<GroundKind.Part>> simple) {
         if (!this.guessed && !this.kind.parts().isEmpty()) {
            return;
         }

         Look nearest = null;
         int least = this.far;
         for (Look one : known) {
            int apart = this.apart(one);
            if (apart < least) {
               least = apart;
               nearest = one;
            }
         }

         if (nearest != null || this.kind.parts().isEmpty()) {
            this.guessed = true;
            this.far = least;
            this.kind.parts(nearest != null ? nearest.kind.parts() : simple.apply(this));
         }
      }

      /** One place's columns, trees and small plants (null: not asked), then the kind's blocks again. */
      synchronized void vote(Map<Mixed, Integer> found, VoxyWriter.Forest forest, Map<BlockState, Float> plants) {
         if (plants != null) {
            this.fields++;
            plants.forEach((plant, share) -> this.plants.merge(plant, share, Float::sum));
         }

         this.done++;
         found.forEach((blocks, count) -> this.votes.merge(blocks, count, Integer::sum));
         if (forest != null) {
            this.trees = (this.trees * this.woods + forest.cover()) / ++this.woods;
            this.tall = forest.leaves().isEmpty() ? this.tall : forest.tall();
            forest.leaves().forEach((state, share) -> this.leaves.merge(state, share * forest.cover(), Float::sum));
         }

         // (Each change has the tiles with it painted again: with the last place asked only.)
         this.hidden = true;
         if (this.kind.parts().isEmpty()) {
            this.show();
         } else if (this.guessed) {
            this.reveal();
         }
      }

      private void show() {
         this.hidden = false;
         this.pending = false;
         this.guessed = false;
         // (The wood was counted on soil only.)
         float all = 0;
         float soil = 0;
         for (Map.Entry<Mixed, Integer> vote : this.votes.entrySet()) {
            all += vote.getValue();
            soil += Mc.soil(vote.getKey().side) ? vote.getValue() : 0;
         }

         float shade = this.leaves.isEmpty() ? 0 : this.trees * soil / all;

         List<GroundKind.Part> parts = new ArrayList<>();
         for (Map.Entry<Mixed, Integer> vote : this.votes.entrySet()) {
            parts.add(new GroundKind.Part(vote.getKey().top, vote.getKey().side, this.biome, vote.getValue() / all));
         }

         if (shade > 0) {
            VoxyWriter.Forest.shares(this.leaves).forEach((state, share) -> parts.add(new GroundKind.Part(state, state, this.biome, shade * share, Math.max(1, this.tall))));
         }

         this.plants.forEach((plant, share) -> parts.add(new GroundKind.Part(plant, plant, this.biome, share / this.fields, GroundKind.PLANTS)));

         this.kind.parts(parts);
      }

      /** Its line in the file, null: nothing known. */
      synchronized String line() {
         return this.done == 0 || this.votes.isEmpty() ? null : String.join("|", this.biome.getRegisteredName(), String.valueOf(this.rest), String.valueOf(this.done),
            this.votes.entrySet().stream().map(e -> text(e.getKey().top) + ">" + text(e.getKey().side) + "*" + e.getValue()).collect(java.util.stream.Collectors.joining(";")),
            String.valueOf(this.trees), String.valueOf(this.tall), String.valueOf(this.woods), text(this.leaves), String.valueOf(this.fields), text(this.plants));
      }

      /** From such a line; most: places asked of a kind at most. */
      static Look read(Holder<Biome> biome, String[] part, int most, boolean waves) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
         Look look = new Look(biome, Integer.parseInt(part[1]), waves);
         look.done = Integer.parseInt(part[2]);
         look.asked.set(Math.min(most, look.done));
         for (String vote : part[3].split(";")) {
            int star = vote.lastIndexOf('*');
            int side = vote.indexOf('>');
            look.votes.put(new Mixed(state(vote.substring(0, side)), state(vote.substring(side + 1, star))), Integer.parseInt(vote.substring(star + 1)));
         }

         look.trees = Float.parseFloat(part[4]);
         look.tall = Float.parseFloat(part[5]);
         look.woods = Integer.parseInt(part[6]);
         shares(part[7], look.leaves);
         look.fields = Integer.parseInt(part[8]);
         shares(part[9], look.plants);
         look.show();
         look.known.countDown();
         return look;
      }

      private static String text(BlockState state) {
         return net.minecraft.commands.arguments.blocks.BlockStateParser.serialize(state);
      }

      private static String text(Map<BlockState, Float> shares) {
         return shares.entrySet().stream().map(e -> text(e.getKey()) + "*" + e.getValue()).collect(java.util.stream.Collectors.joining(";"));
      }

      private static BlockState state(String text) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
         return net.minecraft.commands.arguments.blocks.BlockStateParser.parseForBlock(Mc.blocks(), text, false).blockState();
      }

      private static void shares(String text, Map<BlockState, Float> into) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
         for (String one : text.isEmpty() ? new String[0] : text.split(";")) {
            int star = one.lastIndexOf('*');
            into.put(state(one.substring(0, star)), Float.parseFloat(one.substring(star + 1)));
         }
      }
   }

   /** Some places of a tile (its first point and spacing) to look at, by chunk, and the kinds asked there. */
   private record Places(int x, int z, int spacing, Map<Long, Look> looks) {
   }

   /** Places of kinds not met before, which tiles wait for; then second and third places, for when nothing waits. Any thread takes them. */
   private final java.util.concurrent.ConcurrentLinkedQueue<Places> first = new java.util.concurrent.ConcurrentLinkedQueue<>();
   private final java.util.concurrent.ConcurrentLinkedQueue<Places> more = new java.util.concurrent.ConcurrentLinkedQueue<>();
   /** Kinds in {@link #first} or being looked at from it. */
   private final AtomicInteger unknown = new AtomicInteger();
   /** The kinds kept on disk from one world to the next ({@link HorizonLooks}); null: none. */
   private java.nio.file.Path file;
   private volatile boolean read;
   private int fromDisk;
   private volatile boolean unsaved;
   private volatile long savedAt = System.nanoTime();

   private final ServerLevel level;
   private final HorizonLand land;
   private final Ids ids = new Ids();
   private final VoxyWriter writer;
   private final java.nio.file.Path regions;
   private final int sea;
   private final int asks;
   /** Tiles show before all of their kinds are known, with the look of others meanwhile. */
   private final boolean standIns;
   /** Kinds whose own look shows, by biome, as of the last wave. */
   private volatile Map<Holder<Biome>, List<Look>> shown = Map.of();
   private volatile long waved = System.nanoTime();
   /** Places being looked at now. */
   private final AtomicInteger looking = new AtomicInteger();
   private final java.util.concurrent.atomic.AtomicBoolean learner = new java.util.concurrent.atomic.AtomicBoolean();
   /** Tiles for AFAICS's disk, by level and place, once all of their kinds show their own look. */
   private final Map<List<Integer>, Held> held = new ConcurrentHashMap<>();

   private record Held(SurfaceTile tile, Runnable write) {
   }

   private final Map<Holder<Biome>, Integer> biomes = new ConcurrentHashMap<>();
   private final AtomicInteger nextBiome = new AtomicInteger();
   private final Map<Long, Look> looks = new ConcurrentHashMap<>();
   private final Map<Holder<Biome>, GroundKind> waters = new ConcurrentHashMap<>();
   private final ThreadLocal<Buffers> buffers = ThreadLocal.withInitial(Buffers::new);
   /** Held for reading while a tile is made; for writing once, to stop. */
   private final ReentrantReadWriteLock working = new ReentrantReadWriteLock();
   private volatile boolean stopped;
   private final LongAdder tiles = new LongAdder();
   private final LongAdder heightNanos = new LongAdder();
   private final LongAdder biomeNanos = new LongAdder();
   private final LongAdder lookNanos = new LongAdder();
   private final LongAdder places = new LongAdder();
   private final LongAdder chunks = new LongAdder();
   private final LongAdder chunkNanos = new LongAdder();

   private AfaicsLand(ServerLevel level, HorizonLand land) {
      this.level = level;
      this.land = land;
      this.writer = new VoxyWriter(level, this.ids, "AFAICS");
      this.regions = RegionHeaders.folder(level);
      this.sea = level.getChunkSource().getGenerator().getSeaLevel() - 1;
      // (A server sends a kind's blocks once; land made in a sweep forgets what the tiles were made from.)
      this.standIns = !level.getServer().isDedicatedServer() && !land.sweep() && keepsApart();
      this.asks = land.asked() == 1 ? 1 : com.wgaccel.ftf.LifeforgedLod.available() ? ASKED_LIFEFORGED : ASKED;
   }

   /** At the mod's start, with AFAICS installed. */
   public static void hook() {
      FarLands.register(level -> {
         HorizonLand found = HorizonLand.of(level);
         HorizonLand land = found != null ? found : NoiseLand.of(level);
         if (land == null) {
            return null;
         }

         // The game fills these tables at their first use, without a lock: two threads placing villages could meet one half full.
         for (var group : com.mojang.math.OctahedralGroup.values()) {
            group.rotate(net.minecraft.core.Direction.UP);
         }

         WorldgenAccelerator.LOG.info("WGA makes the far land of {} for AFAICS", Mc.id(level.dimension()));
         return current = new AfaicsLand(level, land);
      });
   }

   /** The server stops: nothing of ours uses the GPU or the level after this. */
   public static void stop() {
      AfaicsLand land = current;
      current = null;
      if (land != null) {
         land.close();
      }
   }

   /**
    * Waits until no thread of AFAICS's is in here. Should one wait for a chunk of the real world (another mod's code in a
    * feature), only the server thread can hand it out: it goes on doing so meanwhile, or both would wait for ever.
    */
   private void quiet() {
      boolean server = this.level.getServer().isSameThread();
      boolean interrupted = false;
      while (true) {
         try {
            if (this.working.writeLock().tryLock(server ? 5L : 1000L, java.util.concurrent.TimeUnit.MILLISECONDS)) {
               this.working.writeLock().unlock();
               break;
            }
         } catch (InterruptedException asked) {
            interrupted = true;
         }

         while (server && this.level.getChunkSource().pollTask()) {
            // The next one.
         }
      }

      if (interrupted) {
         Thread.currentThread().interrupt();
      }
   }

   @Override
   public void close() {
      this.stopped = true;
      this.quiet();
      // (An interrupted thread cannot write a file.)
      boolean interrupted = Thread.interrupted();
      this.wave();
      this.writeHeld();
      this.held.clear();
      this.save();
      if (interrupted) {
         Thread.currentThread().interrupt();
      }
   }

   @Override
   public boolean ready() {
      return !GpuSurface.compilingForLods();
   }

   @Override
   public boolean sweep() {
      return this.land.sweep();
   }

   private final java.util.concurrent.locks.ReentrantLock scouting = new java.util.concurrent.locks.ReentrantLock();

   /** One thread at a time: what the land works out first is ready when all get there. */
   @Override
   public void ahead(int x, int z) {
      if (this.scouting.tryLock()) {
         this.working.readLock().lock();
         try {
            if (!this.stopped) {
               this.land.with(() -> this.land.ground(x & -4, z & -4));
            }
         } finally {
            this.working.readLock().unlock();
            this.scouting.unlock();
         }
      }
   }

   @Override
   public void make(SurfaceTile tile) {
      this.working.readLock().lock();
      try {
         if (this.stopped) {
            throw new java.util.concurrent.CancellationException("the world is closing");
         }

         LodBuilder.Worker worker = this.writer.worker(() -> this.stopped);
         if (worker == null) {
            throw new IllegalStateException("no LOD worker");
         }

         this.read();
         this.land.with(() -> this.make(worker, tile));
         this.tiles.increment();
      } finally {
         this.working.readLock().unlock();
      }
   }

   @Override
   public boolean exact(SurfaceTile tile) {
      return this.exact(tile, null);
   }

   /** blocks: null, only the surface is wanted. */
   @Override
   public boolean exact(SurfaceTile tile, BlockTile blocks) {
      this.working.readLock().lock();
      try {
         if (this.stopped) {
            throw new java.util.concurrent.CancellationException("the world is closing");
         }

         LodBuilder.Worker worker = this.writer.worker(() -> this.stopped);
         if (worker == null) {
            throw new IllegalStateException("no LOD worker");
         }

         this.help(worker);
         // The first look at all the land is over: what it left out, a little with each tile.
         if (!this.more.isEmpty() && this.first.isEmpty()) {
            this.land.with(() -> {
               this.learn(worker, this.buffers.get(), this.more.poll(), false);
               this.land.squared(null);
            });
         }

         this.exact(worker, tile, blocks);
         return true;
      } finally {
         this.working.readLock().unlock();
      }
   }

   private record Ground(BlockState top, BlockState side, Holder<Biome> biome) {
   }

   private final Map<Ground, GroundKind> grounds = new ConcurrentHashMap<>();
   private final Map<Ground, GroundKind> crowns = new ConcurrentHashMap<>();
   private final Map<Ground, GroundKind> plants = new ConcurrentHashMap<>();
   private final LongAdder exact = new LongAdder();
   private final LongAdder exactNanos = new LongAdder();

   /** A finest tile (8 x 8 chunks) from the rings' columns, 4 blocks apart or, with the blocks, all of them, with the trees that stand there. */
   private void exact(LodBuilder.Worker worker, SurfaceTile tile, BlockTile blocks) {
      long start = System.nanoTime();
      Columns columns = new Columns(tile, blocks == null ? null : new BlockFilling(blocks));
      this.ids.filling.set(columns);
      try {
         if (blocks != null) {
            this.saved(blocks, columns.blocks);
         }

         this.writer.tile(worker, Math.floorDiv(tile.x, 128), Math.floorDiv(tile.z, 128), blocks == null ? SPACING : 1, blocks == null ? (x, z) -> true : blocks::wanted);
      } finally {
         this.ids.filling.remove();
      }

      columns.finish();
      this.exact.increment();
      this.exactNanos.add(System.nanoTime() - start);
   }

   /** What a block is for the surface. */
   private static final byte UNKNOWN = 0;
   private static final byte NOTHING = 1;
   private static final byte GROUND = 2;
   private static final byte TREE = 3;
   private static final byte LIQUID = 4;
   private final byte[] known = new byte[Block.BLOCK_STATE_REGISTRY.size() + 1];

   private byte kind(int block) {
      byte kind = this.known[block];
      if (kind == UNKNOWN) {
         BlockState state = Block.BLOCK_STATE_REGISTRY.byId(block);
         kind = state.isAir() ? NOTHING : GroundKind.tree(state) ? TREE
            : state.getBlock() instanceof net.minecraft.world.level.block.LiquidBlock ? LIQUID : GROUND;
         if (kind == GROUND && !(state.getBlock() instanceof net.minecraft.world.level.block.SnowLayerBlock)) {
            try {
               if (state.getCollisionShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty()) {
                  kind = state.getFluidState().isEmpty() ? NOTHING : LIQUID;
               }
            } catch (RuntimeException needsAWorld) {
               kind = state.canOcclude() ? GROUND : NOTHING;
            }
         }

         this.known[block] = kind;
      }

      return kind;
   }

   /** This much air under something: it floats. */
   private static final int GAP = 40;

   /** Sections written for a finest tile, a chunk at a time, and what each square of 4 x 4 columns comes to. */
   private final class Columns implements Filling {
      private final SurfaceTile tile;
      /** Gets the same sections, or null. */
      private final BlockFilling blocks;
      /** The chunk's sections by y; from the lowest. */
      private final java.util.TreeMap<Integer, long[]> sections = new java.util.TreeMap<>(java.util.Comparator.reverseOrder());
      /** The ground's top less the land's smooth height, before the blocks are cut from it. */
      private final float[] apart = new float[CELLS * CELLS];
      private final boolean[] wet = new boolean[CELLS * CELLS];
      /** Small plants in a square, by block. */
      private final Map<Integer, Integer> grown = new HashMap<>();
      private final java.util.ArrayDeque<long[]> spare = new java.util.ArrayDeque<>();

      Columns(SurfaceTile tile, BlockFilling blocks) {
         this.tile = tile;
         this.blocks = blocks;
         Arrays.fill(tile.water, Float.NaN);
      }

      @Override
      public void insert(Object section, int x, int y, int z) {
         // (The writer uses its section again.)
         long[] kept = this.spare.isEmpty() ? new long[4096] : this.spare.pop();
         System.arraycopy((long[])section, 0, kept, 0, 4096);
         this.sections.put(y, kept);
         if (this.blocks != null) {
            this.blocks.insert(section, x, y, z);
         }
      }

      @Override
      public void done(int x, int z) {
         int i0 = (x * 16 - this.tile.x) / SPACING;
         int j0 = (z * 16 - this.tile.z) / SPACING;
         for (int square = 0; square < 16 && i0 >= 0 && j0 >= 0 && i0 < CELLS && j0 < CELLS; square++) {
            this.square(i0 + (square & 3), j0 + (square >> 2), (square & 3) * 4, (square >> 2) * 4);
         }

         this.spare.addAll(this.sections.values());
         this.sections.clear();
         if (this.blocks != null) {
            this.blocks.done(x, z);
         }
      }

      private void square(int i, int j, int x0, int z0) {
         int p = j * CELLS + i;
         float ground = 0;
         long top = 0;
         float surface = Float.NaN;
         long liquid = 0;
         int covered = 0;
         float raised = 0;
         this.grown.clear();
         long leaf = 0;
         long side = 0;
         for (int c = 0; c < 16; c++) {
            int x = x0 + (c & 3);
            int z = z0 + (c >> 2);
            int crown = Integer.MIN_VALUE;
            float height = Float.NaN;
            float level = Float.NaN;
            int from = this.land(x, z);
            find:
            for (Map.Entry<Integer, long[]> section : this.sections.entrySet()) {
               long[] data = section.getValue();
               for (int y = Math.min(15, from - section.getKey() * 16); y >= 0; y--) {
                  long id = data[y << 8 | z << 4 | x];
                  int block = (int)(id >>> 27) & 0xFFFFF;
                  if (block == 0) {
                     continue;
                  }

                  byte kind = AfaicsLand.this.kind(block);
                  if (kind == NOTHING) {
                     if (Float.isNaN(level)) {
                        this.grown.merge(block, 1, Integer::sum);
                     }

                     continue;
                  }

                  int at = section.getKey() * 16 + y;
                  if (kind == TREE) {
                     if (crown == Integer.MIN_VALUE && Float.isNaN(level)) {
                        crown = at + 1;
                        leaf = id;
                        side = id;
                     }
                  } else if (kind == LIQUID) {
                     if (Float.isNaN(level)) {
                        level = at + 0.89F;
                        liquid = id;
                     }
                  } else {
                     BlockState state = Block.BLOCK_STATE_REGISTRY.byId(block);
                     long under = state.canOcclude() ? 0 : this.block(x, at - 1, z);
                     if (AfaicsLand.this.kind((int)(under >>> 27) & 0xFFFFF) == TREE) {
                        // Snow on a tree is its top.
                        if (crown == Integer.MIN_VALUE && Float.isNaN(level)) {
                           crown = at;
                           leaf = id;
                           side = under;
                        }

                        continue;
                     }

                     height = at + (state.getBlock() instanceof net.minecraft.world.level.block.SnowLayerBlock ? state.getValue(net.minecraft.world.level.block.SnowLayerBlock.LAYERS) / 8.0F : 1);
                     // The point's own column says what the ground is.
                     if (c == 0) {
                        top = id;
                     }

                     break find;
                  }
               }
            }

            if (c == 0) {
               ground = height;
               surface = level;
            }

            if (crown != Integer.MIN_VALUE && crown > height) {
               covered++;
               raised += crown - height;
            }
         }

         if (top == 0) {
            // (A column of nothing but air, water or trees: not in land with a ground.)
            this.apart[p] = Float.NaN;
            return;
         }

         this.apart[p] = ground;
         this.wet[p] = !Float.isNaN(surface);
         this.tile.water[p] = surface;
         Holder<Biome> biome = AfaicsLand.this.ids.byNumber.get((int)(top >>> 47) & 0x1FF);
         BlockState state = Block.BLOCK_STATE_REGISTRY.byId((int)(top >>> 27) & 0xFFFFF);
         boolean trees = covered > 0 && !this.wet[p];
         this.tile.add(i, j, AfaicsLand.this.grounds.computeIfAbsent(new Ground(state, state, biome), key -> made(key, 0)), trees ? 0.5F : 1);
         this.tile.trees(i, j, trees ? covered / 16.0F : 0, trees ? raised / 16 : 0);
         if (trees) {
            BlockState crown = Block.BLOCK_STATE_REGISTRY.byId((int)(leaf >>> 27) & 0xFFFFF);
            BlockState beside = Block.BLOCK_STATE_REGISTRY.byId((int)(side >>> 27) & 0xFFFFF);
            this.tile.add(i, j, AfaicsLand.this.crowns.computeIfAbsent(new Ground(crown, beside, biome), key -> made(key, 1)), 0.5F);
         }

         if (!this.wet[p] && !this.grown.isEmpty()) {
            // The two commonest stand for all.
            List<Map.Entry<Integer, Integer>> most = this.grown.entrySet().stream().sorted(Map.Entry.<Integer, Integer>comparingByValue().reversed()).limit(trees ? 1 : 2).toList();
            int all = this.grown.values().stream().mapToInt(Integer::intValue).sum();
            int kept = most.stream().mapToInt(Map.Entry::getValue).sum();
            for (Map.Entry<Integer, Integer> one : most) {
               BlockState plant = Block.BLOCK_STATE_REGISTRY.byId(one.getKey());
               GroundKind kind = AfaicsLand.this.plants.computeIfAbsent(new Ground(plant, plant, biome), key -> {
                  GroundKind some = new GroundKind();
                  some.parts(List.of(new GroundKind.Part(plant, plant, biome, GroundKind.MOST_PLANTS, GroundKind.PLANTS)));
                  return some;
               });
               this.tile.add(i, j, kind, Math.min(1, one.getValue() / 16.0F * all / kept / GroundKind.MOST_PLANTS));
            }
         }

         if (this.wet[p]) {
            BlockState water = Block.BLOCK_STATE_REGISTRY.byId((int)(liquid >>> 27) & 0xFFFFF);
            this.tile.liquid(i, j, AfaicsLand.this.grounds.computeIfAbsent(new Ground(water, water, biome), key -> made(key, 0)));
         }
      }

      /**
       * From where down a column is land: under what floats there, like an island in the sky. The surface has one height a
       * place, so an island would be a spike on it; the blocks have it. The air under it reaches down to land no lower
       * than the shore (caves are smaller, or deeper); giant trees do not float.
       */
      private int land(int x, int z) {
         int from = Integer.MAX_VALUE / 2;
         if (this.sections.isEmpty() || (this.sections.firstKey() - this.sections.lastKey() + 1) * 16 <= GAP) {
            return from;
         }

         int last = Integer.MAX_VALUE;
         boolean tree = true;
         for (Map.Entry<Integer, long[]> section : this.sections.entrySet()) {
            long[] data = section.getValue();
            for (int y = 15; y >= 0; y--) {
               int block = (int)(data[y << 8 | z << 4 | x] >>> 27) & 0xFFFFF;
               byte kind = block == 0 ? NOTHING : AfaicsLand.this.kind(block);
               if (kind == NOTHING) {
                  continue;
               }

               int at = section.getKey() * 16 + y;
               if (at < AfaicsLand.this.sea - 8) {
                  return from;
               }

               if (last != Integer.MAX_VALUE && last - at > (tree ? 2 * GAP : GAP)) {
                  from = at;
                  tree = true;
               }

               tree &= kind == TREE;
               last = at;
            }
         }

         return from;
      }

      private long block(int x, int y, int z) {
         long[] data = this.sections.get(y >> 4);
         return data == null ? 0 : data[(y & 15) << 8 | z << 4 | x];
      }

      private static GroundKind made(Ground ground, float tall) {
         GroundKind kind = new GroundKind();
         kind.parts(List.of(new GroundKind.Part(ground.top, ground.side, ground.biome, 1, tall)));
         return kind;
      }

      /** The heights, with what the land's own smooth height says between two blocks, and the water beside the banks. */
      void finish() {
         float[] smooth = this.tile.ground;
         for (int j = -1; j <= CELLS; j++) {
            for (int i = -1; i <= CELLS; i++) {
               smooth[SurfaceTile.at(i, j)] = AfaicsLand.this.land.top(this.tile.x + i * SPACING, this.tile.z + j * SPACING);
            }
         }

         for (int p = 0; p < this.apart.length; p++) {
            this.apart[p] = Float.isNaN(this.apart[p]) ? 0 : this.apart[p] - smooth[SurfaceTile.at(p % CELLS, p / CELLS)];
         }

         for (int j = -1; j <= CELLS; j++) {
            for (int i = -1; i <= CELLS; i++) {
               float own = this.apart(i, j);
               float least = own;
               float most = own;
               float sum = 0;
               for (int n = 0; n < 9; n++) {
                  float there = this.apart(i + n % 3 - 1, j + n / 3 - 1);
                  least = Math.min(least, there);
                  most = Math.max(most, there);
                  sum += there;
               }

               smooth[SurfaceTile.at(i, j)] += most - least < 1.6F ? sum / 9 : own;
            }
         }

         float[] water = this.tile.water;
         for (int j = 0; j < CELLS; j++) {
            for (int i = 0; i < CELLS; i++) {
               int p = j * CELLS + i;
               if (this.wet[p]) {
                  continue;
               }

               float level = AfaicsLand.this.sea + 0.89F;
               for (int n = 0; n < 9; n++) {
                  int oi = Math.clamp(i + n % 3 - 1, 0, CELLS - 1);
                  int oj = Math.clamp(j + n / 3 - 1, 0, CELLS - 1);
                  if (this.wet[oj * CELLS + oi]) {
                     level = Math.max(level, water[oj * CELLS + oi]);
                  }
               }

               water[p] = Math.min(level, smooth[SurfaceTile.at(i, j)] - 0.2F);
            }
         }
      }

      private float apart(int i, int j) {
         return this.apart[Math.clamp(j, 0, CELLS - 1) * CELLS + Math.clamp(i, 0, CELLS - 1)];
      }
   }

   @Override
   public BlockLand blocks() {
      return this;
   }

   /** The settings that change the land's blocks: another value of one, and AFAICS makes what it kept again. */
   private static final List<com.wgaccel.Setting<?>> SETTINGS = List.of(Config.VOXY_TREES, Config.VOXY_LITHOS, Config.VOXY_PLANTS, Config.VOXY_ARONA_LAYERS,
      Config.VOXY_STRUCTURES, Config.VOXY_TERRAIN_FEATURES, Config.VOXY_SKY_ISLANDS, Config.VOXY_SNOW_DEPTH, Config.VOXY_CPU, Config.VOXY_TERRAIN_COST_LIMIT, Config.VOXY_HEIGHT_DITHER,
      Config.VOXY_STEP_SIDES, Config.VOXY_ARBOREA_FORESTS, Config.VOXY_LITHOS_STRATA, Config.VOXY_LITHOS_LAYERED_STONE, Config.VOXY_LITHOS_CLIFF_STONE,
      Config.VOXY_LITHOS_GROUND_COVER, Config.VOXY_LITHOS_VEGETATION_FILL);

   /** The mods and settings the blocks come from. */
   @Override
   public String version() {
      StringBuilder all = new StringBuilder();
      for (String mod : new String[]{WorldgenAccelerator.MOD_ID, "freeterraforged", "conquest-reterraforged", "stilllife_ftf_bridge"}) {
         all.append(Platform.get().modVersion(mod)).append(' ');
      }

      for (var setting : SETTINGS) {
         all.append(setting.get()).append(' ');
      }

      return all.append(this.land.signature()).toString();
   }

   @Override
   public void make(BlockTile tile) {
      this.working.readLock().lock();
      try {
         if (this.stopped) {
            throw new java.util.concurrent.CancellationException("the world is closing");
         }

         LodBuilder.Worker worker = this.writer.worker(() -> this.stopped);
         if (worker == null) {
            throw new IllegalStateException("no LOD worker");
         }

         this.help(worker);
         long start = System.nanoTime();
         BlockFilling filling = new BlockFilling(tile);
         this.ids.filling.set(filling);
         try {
            this.saved(tile, filling);
            this.chunks.add(this.writer.tile(worker, tile.x(), tile.z(), 1, tile::wanted));
         } finally {
            this.ids.filling.remove();
         }

         this.chunkNanos.add(System.nanoTime() - start);
      } finally {
         this.working.readLock().unlock();
      }
   }

   /** The tile's chunks that the world has saved finished: seen before AFAICS was there, or made in advance. */
   private void saved(BlockTile tile, BlockFilling filling) {
      RegionHeaders regions = new RegionHeaders(this.regions);
      List<java.util.concurrent.CompletableFuture<RealChunks.Saved>> reads = new ArrayList<>();
      for (int x = tile.x() * BlockTile.SIZE; x < (tile.x() + 1) * BlockTile.SIZE; x++) {
         for (int z = tile.z() * BlockTile.SIZE; z < (tile.z() + 1) * BlockTile.SIZE; z++) {
            if (tile.wanted(x, z) && regions.exists(x, z)) {
               reads.add(RealChunks.read(this.level, x, z));
            }
         }
      }

      List<RealChunk> chunks = new ArrayList<>();
      for (java.util.concurrent.CompletableFuture<RealChunks.Saved> read : reads) {
         RealChunk chunk = read.join().chunk();
         if (chunk != null) {
            chunks.add(chunk);
         }
      }

      if (!chunks.isEmpty()) {
         filling.real = true;
         this.writer.realChunks(chunks, true);
         filling.real = false;
      }
   }

   /** One thread's tile: places every second point (every fourth in the finest tiles), the far edge included. */
   private final class Buffers implements LodBuilder.Sink {
      final Look[][] looks = new Look[17 * 17][4];
      final float[][] shares = new float[17 * 17][4];
      final boolean[] wet = new boolean[17 * 17];
      @SuppressWarnings("unchecked")
      final Holder<Biome>[] biomes = new Holder[17 * 17];
      final Slot slot = new Slot();
      Map<Long, Look> asking = Map.of();
      /** The tile's own: chunks asked for, those of new kinds and of known ones. */
      final java.util.Set<Long> met = new java.util.HashSet<>();
      final Map<Long, Look> first = new java.util.LinkedHashMap<>();
      final Map<Long, Look> more = new java.util.LinkedHashMap<>();
      final Map<Look, Float> mix = new HashMap<>();
      final Map<Mixed, Integer> found = new HashMap<>();
      /** The chunk's columns, i * 4 + j. */
      final Mixed[] blocks = new Mixed[16];
      final int[] grounds = new int[16];
      final boolean[] waters = new boolean[16];
      private int left;
      private VoxyWriter.Forest forest;
      private Map<BlockState, Float> plants;

      @Override
      public void chunk(ChunkPos pos, int n, int fillStride) {
         this.forest = null;
         this.plants = null;
         this.left = n * n;
      }

      @Override
      public void column(ChunkPos pos, int i, int j, LodBuilder.Column c) {
         Look look = this.asking.get(Mc.key(pos));
         if (look == null) {
            return;
         }

         BlockState top = c.layers == null ? c.groundTop : c.layers[0];
         boolean wet = c.surface > c.ground;
         this.blocks[i * 4 + j] = new Mixed(c.snow > 0 ? LodBuilder.snow() : top, top);
         this.grounds[i * 4 + j] = c.ground;
         this.waters[i * 4 + j] = wet;
         if (this.forest == null && !wet && !look.wet && Mc.soil(top)) {
            this.forest = AfaicsLand.this.writer.forest(pos, c, look.biome, AfaicsLand.this.asks == 1 ? 6 : 2);
         }

         if (this.plants == null && !wet && !look.wet) {
            this.plants = AfaicsLand.this.writer.plants(pos, c, look.biome, 1);
         }

         if (--this.left == 0) {
            this.found.clear();
            for (int at = 0; at < 16; at++) {
               // The chunk's other places (a river, the flat above a cliff) only count where it has none of this kind.
               int steep = this.steep(at);
               this.found.merge(this.blocks[at], this.waters[at] != look.wet ? 1 : steep == look.steep ? 10_000 : 100, Integer::sum);
            }

            look.vote(this.found, this.forest, this.plants);
            AfaicsLand.this.places.increment();
         }
      }

      /** As {@link Look#steep}, from the columns beside this one, 4 blocks away. */
      private int steep(int at) {
         int most = 0;
         for (int d = 0; d < 4; d++) {
            int i = (at >> 2) + (d == 0 ? 1 : d == 1 ? -1 : 0);
            int j = (at & 3) + (d == 2 ? 1 : d == 3 ? -1 : 0);
            if (i >= 0 && i < 4 && j >= 0 && j < 4) {
               most = Math.max(most, Math.abs(this.grounds[i * 4 + j] - this.grounds[at]));
            }
         }

         return most <= 1 ? 0 : most <= 3 ? 1 : 2;
      }
   }

   private void make(LodBuilder.Worker worker, SurfaceTile tile) {
      Buffers b = this.buffers.get();
      long start = System.nanoTime();
      this.land.square(tile.x - 2 * tile.spacing, tile.z - 2 * tile.spacing, tile.spacing, CELLS + 4);
      for (int j = -1; j <= CELLS; j++) {
         for (int i = -1; i <= CELLS; i++) {
            tile.ground[SurfaceTile.at(i, j)] = this.land.top(tile.x + i * tile.spacing, tile.z + j * tile.spacing);
         }
      }

      long heights = System.nanoTime();
      this.heightNanos.add(heights - start);
      // A full block of water ends an eighth below its top.
      float water = this.sea + 0.89F;
      Arrays.fill(tile.water, water);
      int every = tile.spacing == 4 ? 4 : 2;
      int side = CELLS / every + 1;
      b.met.clear();
      for (int pj = 0; pj < side; pj++) {
         for (int pi = 0; pi < side; pi++) {
            this.place(b, tile, pi * every, pj * every, pj * side + pi, water);
         }
      }

      this.ask(b.first, tile, this.first);
      this.ask(b.more, tile, this.more);

      long sampled = System.nanoTime();
      this.biomeNanos.add(sampled - heights);
      if (this.standIns) {
         if (!this.first.isEmpty() && this.learner.compareAndSet(false, true)) {
            this.startLearner();
         }
      } else {
         this.learnAll(worker, b, side * side);
      }

      for (int j = 0; j < CELLS; j++) {
         for (int i = 0; i < CELLS; i++) {
            this.mix(b, tile, i, j, every, side, tile.ground[SurfaceTile.at(i, j)] < water);
         }
      }

      this.lookNanos.add(System.nanoTime() - sampled);
   }

   /** A height and slope among the kinds': the first of two bands and slopes, and how much of the second. */
   private static final class Slot {
      int band;
      float up;
      int steep;
      float more;

      /** The share of kind n: 1, the next band; 2, the next slope. */
      float share(int n) {
         return ((n & 1) == 0 ? 1 - this.up : this.up) * ((n & 2) == 0 ? 1 - this.more : this.more);
      }
   }

   /** Point (i, j)'s height and slope, those of the points beside it asked (this thread's slot, used again). */
   private Slot slot(Buffers b, SurfaceTile tile, int i, int j, float ground) {
      Slot slot = b.slot;
      float slope = 0;
      for (int d = 0; d < 4; d++) {
         int oi = i + (d == 0 ? 1 : d == 1 ? -1 : 0);
         int oj = j + (d == 2 ? 1 : d == 3 ? -1 : 0);
         // Past the tile's own heights they are asked: the tile beside it must find the same kind of ground on their edge.
         float there = oi > CELLS || oj > CELLS ? this.land.top(tile.x + oi * tile.spacing, tile.z + oj * tile.spacing) : tile.ground[SurfaceTile.at(oi, oj)];
         slope = Math.max(slope, Math.abs(there - ground) / tile.spacing);
      }

      float height = (ground - this.writer.builder().minY) / BAND - 0.5F;
      slot.band = (int)Math.floor(height);
      slot.up = height - slot.band;
      // The steeper kind comes in over the last quarter before it begins and the first after.
      slot.steep = 0;
      slot.more = 0;
      for (int s = 0; s < STEEP.length; s++) {
         float into = Math.clamp((slope / STEEP[s] - 0.75F) * 2, 0, 1);
         if (into > 0) {
            slot.steep = s;
            slot.more = into;
         }
      }

      return slot;
   }

   private long kind(Holder<Biome> biome, Slot slot, int n, boolean wet) {
      int rest = (Math.max(0, slot.band + (n & 1)) & 0xFFF) << 4 | slot.steep + (n >> 1) << 1 | (wet ? 1 : 0);
      return this.key(biome, rest);
   }

   private long key(Holder<Biome> biome, int rest) {
      return (long)this.biomes.computeIfAbsent(biome, key -> this.nextBiome.getAndIncrement()) << 16 | rest;
   }

   /** The kinds of ground at point (i, j): those of its height and slope, shared with the next ones where it is near them. */
   private void place(Buffers b, SurfaceTile tile, int i, int j, int at, float water) {
      int x = tile.x + i * tile.spacing;
      int z = tile.z + j * tile.spacing;
      float ground = tile.ground[SurfaceTile.at(i, j)];
      boolean wet = ground < water;
      Holder<Biome> biome = this.land.biome(x, Math.max((int)Math.floor(ground) - 1, this.sea), z);
      Slot slot = this.slot(b, tile, i, j, ground);
      Look[] looks = b.looks[at];
      float[] shares = b.shares[at];
      b.wet[at] = wet;
      b.biomes[at] = biome;
      for (int n = 0; n < 4; n++) {
         shares[n] = slot.share(n);
         looks[n] = null;
         if (shares[n] < 0.02F) {
            shares[n] = 0;
            continue;
         }

         Look look = this.looks.computeIfAbsent(this.kind(biome, slot, n, wet), key -> new Look(biome, (int)(key & 0xFFFF), this.standIns));
         looks[n] = look;
         // Asked where it is the main kind, or it would learn from its neighbour's ground; alone, any place will do.
         int most = shares[n] >= 0.4F ? this.asks : 1;
         if (b.met.size() < LodBuilder.BATCH && look.asked.get() < most) {
            long chunk = Mc.key(x >> 4, z >> 4);
            if (!b.met.contains(chunk)) {
               int before = look.asked.getAndIncrement();
               if (before < most) {
                  b.met.add(chunk);
                  look.asking();
                  (before == 0 ? b.first : b.more).put(chunk, look);
               } else {
                  look.asked.decrementAndGet();
               }
            }
         }
      }

      if (wet && i < CELLS && j < CELLS) {
         GroundKind liquid = this.waters.computeIfAbsent(biome, key -> {
            boolean ice = Mc.coldEnoughToSnow(key.value(), new BlockPos(x, this.sea, z), this.sea + 1);
            BlockState state = (ice ? Blocks.ICE : Blocks.WATER).defaultBlockState();
            GroundKind made = new GroundKind();
            made.parts(List.of(new GroundKind.Part(state, state, key, 1)));
            return made;
         });
         int every = tile.spacing == 4 ? 4 : 2;
         for (int dj = 0; dj < every; dj++) {
            for (int di = 0; di < every; di++) {
               tile.liquid(i + di, j + dj, liquid);
            }
         }
      }
   }

   /** Point (i, j)'s ground: the kinds of the places around it, the nearer the more, those as wet as it is. */
   private void mix(Buffers b, SurfaceTile tile, int i, int j, int every, int side, boolean wet) {
      int pi = i / every;
      int pj = j / every;
      float fx = (i - pi * every) / (float)every;
      float fz = (j - pj * every) / (float)every;
      b.mix.clear();
      // Its own height and slope, the biomes of the places around.
      Slot slot = this.slot(b, tile, i, j, tile.ground[SurfaceTile.at(i, j)]);
      for (int pass = 0; pass < 2 && b.mix.isEmpty(); pass++) {
         for (int c = 0; c < 4; c++) {
            float near = ((c & 1) == 0 ? 1 - fx : fx) * (c < 2 ? 1 - fz : fz);
            int at = (pj + (c >> 1)) * side + pi + (c & 1);
            // (The last pass: no place around is as wet.)
            if (near <= 0 || pass == 0 && b.wet[at] != wet) {
               continue;
            }

            float found = 0;
            for (int n = 0; n < 4 && b.wet[at] == wet; n++) {
               float share = slot.share(n);
               Look look = share < 0.02F ? null : this.looks.get(this.kind(b.biomes[at], slot, n, wet));
               if (look != null && this.known(look)) {
                  b.mix.merge(look, near * share, Float::sum);
                  found += share;
               }
            }

            // (Never met at a place yet: the place's own.)
            for (int n = 0; n < 4 && found < 0.3F; n++) {
               Look look = b.looks[at][n];
               if (look != null && this.known(look)) {
                  b.mix.merge(look, near * b.shares[at][n], Float::sum);
               }
            }
         }
      }

      // The heaviest: a point keeps four.
      List<Map.Entry<Look, Float>> all = new ArrayList<>(b.mix.entrySet());
      all.sort(Map.Entry.<Look, Float>comparingByValue().reversed());
      float total = 0;
      for (Map.Entry<Look, Float> one : all) {
         total += one.getValue();
      }

      for (int n = 0; n < Math.min(SurfaceTile.MIX, all.size()); n++) {
         tile.add(i, j, all.get(n).getKey().kind, all.get(n).getValue() / total);
      }
   }

   /** Whether its blocks are there (another thread may be working them out). */
   private boolean known(Look look) {
      if (this.standIns) {
         if (look.asked.get() > 0 && look.kind.parts().isEmpty()) {
            // (Said first: a tile must not be written in between.)
            STAND_INS.put(look.kind, new java.lang.ref.WeakReference<>(this));
            look.guess(this.shown.getOrDefault(look.biome, List.of()), this::simple);
            if (look.shown()) {
               STAND_INS.remove(look.kind);
            }
         }
      } else if (waited(look)) {
         try {
            look.known.await(20L, TimeUnit.SECONDS);
         } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
         }
      }

      return !look.kind.parts().isEmpty();
   }

   private static boolean waited(Look look) {
      return look.kind.parts().isEmpty() && look.asked.get() > 0 && look.known.getCount() > 0;
   }

   /** A stand-in with nothing known of the biome: what most of its kind are. */
   private List<GroundKind.Part> simple(Look look) {
      int y = this.writer.builder().minY + (look.rest >> 4) * BAND;
      BlockState ground;
      if (this.level.dimension() == net.minecraft.world.level.Level.END) {
         ground = Blocks.END_STONE.defaultBlockState();
      } else if (look.steep == 2) {
         ground = Blocks.STONE.defaultBlockState();
      } else if (look.biome.is(net.minecraft.tags.BiomeTags.IS_BADLANDS)) {
         ground = Blocks.TERRACOTTA.defaultBlockState();
      } else if (look.wet || look.biome.is(net.minecraft.tags.BiomeTags.IS_BEACH) || look.biome.value().getBaseTemperature() >= 2.0F && !look.biome.value().hasPrecipitation()) {
         ground = Blocks.SAND.defaultBlockState();
      } else if (Mc.coldEnoughToSnow(look.biome.value(), new BlockPos(0, y, 0), this.sea + 1)) {
         ground = LodBuilder.snow();
      } else {
         return List.of(new GroundKind.Part(Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.DIRT.defaultBlockState(), look.biome, 1));
      }

      return List.of(new GroundKind.Part(ground, ground, look.biome, 1));
   }

   /** What was learnt since the last wave shows, and stand-ins for what is still unknown get nearer. */
   private synchronized void wave() {
      if (!this.standIns) {
         return;
      }

      this.waved = System.nanoTime();
      for (Look look : this.looks.values()) {
         if (look.wave()) {
            STAND_INS.remove(look.kind);
         }
      }

      this.index();
      for (Look look : this.looks.values()) {
         List<Look> known = look.guessed() ? this.shown.get(look.biome) : null;
         if (known != null) {
            look.guess(known, this::simple);
         }
      }
   }

   private void index() {
      Map<Holder<Biome>, List<Look>> all = new HashMap<>();
      for (Look look : this.looks.values()) {
         if (look.shown()) {
            all.computeIfAbsent(look.biome, key -> new ArrayList<>()).add(look);
         }
      }

      this.shown = all;
   }

   /** Near land is asked for, all of the far land is there: its unknown kinds first. */
   private void help(LodBuilder.Worker worker) {
      long until = System.nanoTime() + HELPS;
      for (Places next; this.standIns && !this.stopped && System.nanoTime() < until && (next = this.first.poll()) != null;) {
         this.learnApart(worker, next, true);
      }

      if (this.stopped) {
         throw new java.util.concurrent.CancellationException("the world is closing");
      }
   }

   private void learnApart(LodBuilder.Worker worker, Places places, boolean isFirst) {
      this.land.with(() -> {
         try {
            this.learn(worker, this.buffers.get(), places, isFirst);
         } finally {
            this.land.squared(null);
         }
      });
   }

   /** With stand-ins nobody waits for the kinds: a thread that sees to them, whatever AFAICS's do, and to what waits for them. */
   private void startLearner() {
      Thread thread = new Thread(() -> {
         long looked = System.nanoTime();
         while (!this.stopped) {
            boolean any = false;
            this.working.readLock().lock();
            try {
               LodBuilder.Worker worker = this.stopped ? null : this.writer.worker(() -> this.stopped);
               Places next = worker == null ? null : this.first.poll();
               boolean isFirst = next != null;
               next = isFirst || worker == null ? next : this.more.poll();
               if (next != null) {
                  any = true;
                  this.learnApart(worker, next, isFirst);
               }

               if (!this.stopped && System.nanoTime() - looked > 1_000_000_000L) {
                  looked = System.nanoTime();
                  this.writeHeld();
               }
            } catch (java.util.concurrent.CancellationException closing) {
               // Looked at again above.
            } catch (RuntimeException | LinkageError failure) {
               WorldgenAccelerator.LOG.warn("WGA far land: some kinds of ground could not be learnt", failure);
            } finally {
               this.working.readLock().unlock();
            }

            if (!any) {
               java.util.concurrent.locks.LockSupport.parkNanos(100_000_000L);
            }
         }
      }, "WGA far land");
      thread.setDaemon(true);
      thread.setPriority(Thread.MIN_PRIORITY + 1);
      thread.start();
   }

   /** Whether AFAICS's far tiles ask {@link #hold} before they are written. */
   private static boolean keepsApart() {
      try {
         return Keeps.class.isAssignableFrom(Class.forName("com.afaics.near.FarTiles"));
      } catch (ClassNotFoundException | LinkageError other) {
         return false;
      }
   }

   /** What a mixin makes AFAICS's far tiles. */
   public interface Keeps {
   }

   /**
    * AFAICS is about to keep this tile on disk. True: not yet, some of its kinds show a stand-in; write is run once they do not.
    * A world left before that has the tile made again the next time.
    */
   public static boolean hold(int level, int x, int z, SurfaceTile tile, Runnable write) {
      AfaicsLand land = null;
      boolean waits = false;
      for (GroundKind kind : tile.kinds()) {
         java.lang.ref.WeakReference<AfaicsLand> of = STAND_INS.get(kind);
         if (of != null) {
            waits = true;
            land = of.get();
            break;
         }
      }

      List<Integer> key = List.of(level, x, z);
      if (waits) {
         if (land != null && !land.stopped) {
            land.held.put(key, new Held(tile, write));
         }
      } else if (current != null) {
         // A better one than what waits.
         current.held.remove(key);
      }

      return waits;
   }

   private void writeHeld() {
      for (Map.Entry<List<Integer>, Held> one : this.held.entrySet()) {
         if (one.getValue().tile.kinds().stream().noneMatch(STAND_INS::containsKey) && this.held.remove(one.getKey(), one.getValue())) {
            one.getValue().write.run();
         }
      }
   }

   /** A tile's places put in the queue, a few together; the map is empty after. */
   private void ask(Map<Long, Look> asked, SurfaceTile tile, java.util.Queue<Places> queue) {
      if (queue == this.first) {
         this.unknown.addAndGet(asked.size());
      }

      Map<Long, Look> some = new java.util.LinkedHashMap<>();
      for (Map.Entry<Long, Look> one : asked.entrySet()) {
         some.put(one.getKey(), one.getValue());
         if (some.size() == TOGETHER) {
            queue.add(new Places(tile.x, tile.z, tile.spacing, some));
            some = new java.util.LinkedHashMap<>();
         }
      }

      if (!some.isEmpty()) {
         queue.add(new Places(tile.x, tile.z, tile.spacing, some));
      }

      asked.clear();
   }

   /**
    * Until the kinds of this thread's tile are known. Those another thread is at are not waited for with empty hands: any
    * tile's places are taken from the queues meanwhile (a third of the threads' time went into waiting, 1 Jan 2027).
    */
   private void learnAll(LodBuilder.Worker worker, Buffers b, int places) {
      Object own = this.land.squared();
      boolean moved = false;
      for (int p = 0; p < places; p++) {
         for (Look look : b.looks[p]) {
            for (int idle = 0; look != null && waited(look) && idle < 400;) {
               if (this.stopped) {
                  throw new java.util.concurrent.CancellationException("the world is closing");
               }

               Places next = this.first.poll();
               boolean isFirst = next != null;
               next = isFirst ? next : this.more.poll();
               if (next != null) {
                  moved = true;
                  this.learn(worker, b, next, isFirst);
                  continue;
               }

               try {
                  look.known.await(50L, TimeUnit.MILLISECONDS);
                  idle++;
               } catch (InterruptedException interrupted) {
                  Thread.currentThread().interrupt();
                  throw new java.util.concurrent.CancellationException("interrupted");
               }
            }
         }
      }

      if (moved) {
         this.land.squared(own);
      }
   }

   /** Looks at these places, with the land around them as their own tile has it. */
   private void learn(LodBuilder.Worker worker, Buffers b, Places places, boolean isFirst) {
      if (places == null) {
         return;
      }

      this.looking.incrementAndGet();
      try {
         this.land.square(places.x - 2 * places.spacing, places.z - 2 * places.spacing, places.spacing, CELLS + 4);
         b.asking = places.looks;
         worker.batch.clear();
         places.looks.keySet().forEach(chunk -> worker.batch.add(Mc.chunk(chunk)));
         this.writer.builder().launch(worker, SPACING, SPACING, true, b);
         this.unsaved = true;
      } finally {
         b.asking = Map.of();
         for (Look look : places.looks.values()) {
            look.asked();
            look.known.countDown();
         }

         if (isFirst) {
            this.unknown.addAndGet(-places.looks.size());
         }

         boolean last = this.looking.decrementAndGet() == 0 && this.first.isEmpty() && this.more.isEmpty();
         if (this.standIns && (last || System.nanoTime() - this.waved > WAVE)) {
            this.wave();
         }
      }

      if (System.nanoTime() - this.savedAt > SAVED_EVERY) {
         this.save();
      }
   }

   /** How many kinds of ground are known while many others are being learnt (the far land then comes slowly), else -1. */
   public static int learning() {
      AfaicsLand land = current;
      return land == null || land.stopped || land.unknown.get() < LEARNING ? -1 : Math.max(0, land.looks.size() - land.unknown.get());
   }

   /** The kinds other worlds with the same mods, settings and packs learnt. */
   private void read() {
      if (this.read) {
         return;
      }

      synchronized (this) {
         if (this.read) {
            return;
         }

         try {
            this.file = HorizonLooks.afaics(this.level, "1 " + this.version());
            if (this.file != null) {
               Map<String, Holder<Biome>> biomes = new HashMap<>();
               for (Holder<Biome> biome : this.level.getChunkSource().getGenerator().getBiomeSource().possibleBiomes()) {
                  biomes.put(biome.getRegisteredName(), biome);
               }

               for (String line : HorizonLooks.read(this.file)) {
                  try {
                     String[] part = line.split("\\|", -1);
                     Holder<Biome> biome = biomes.get(part[0]);
                     if (biome != null) {
                        Look look = Look.read(biome, part, this.asks, this.standIns);
                        this.looks.put(this.key(biome, look.rest), look);
                        this.fromDisk++;
                     }
                  } catch (RuntimeException | com.mojang.brigadier.exceptions.CommandSyntaxException odd) {
                     // A block gone, a line cut short: learnt again.
                  }
               }
            }
         } catch (RuntimeException | LinkageError failure) {
            WorldgenAccelerator.LOG.warn("WGA far land: the kinds of ground on disk could not be read, learnt again", failure);
         } finally {
            this.index();
            this.read = true;
            WorldgenAccelerator.LOG.info("WGA far land: {} kinds of ground known from other worlds", this.fromDisk);
         }
      }
   }

   private synchronized void save() {
      if (this.file == null || !this.unsaved) {
         return;
      }

      this.unsaved = false;
      this.savedAt = System.nanoTime();
      HorizonLooks.write(this.file, this.looks.values().stream().map(Look::line).filter(java.util.Objects::nonNull).sorted().toList());
   }

   @Override
   public String report() {
      double tiles = Math.max(1L, this.tiles.sum()) * 1e6;
      return String.format(java.util.Locale.ROOT, "%,d tiles, per tile (ms of thread time): heights %.2f, biomes %.2f, blocks %.2f; %,d kinds of ground (%,d from other worlds) from %,d places; %,d chunks of blocks, %.2f ms of thread time each; %,d tiles from their columns, %.2f ms each",
         this.tiles.sum(), this.heightNanos.sum() / tiles, this.biomeNanos.sum() / tiles, this.lookNanos.sum() / tiles, this.looks.size(), this.fromDisk, this.places.sum(),
         this.chunks.sum(), this.chunkNanos.sum() / 1e6 / Math.max(1L, this.chunks.sum()), this.exact.sum(), this.exactNanos.sum() / 1e6 / Math.max(1L, this.exact.sum()));
   }

   /** Where a thread's written sections go. */
   private interface Filling {
      void insert(Object section, int x, int y, int z);

      void done(int x, int z);
   }

   /** A tile of blocks being filled by one thread. */
   private final class BlockFilling implements Filling {
      final BlockTile tile;
      final int[] blocks = new int[4096];
      final byte[] sky = new byte[4096];
      final int[] cells = new int[64];
      boolean real;

      BlockFilling(BlockTile tile) {
         this.tile = tile;
      }

      @Override
      public void insert(Object section, int x, int y, int z) {
         AfaicsLand.this.ids.insert(this, (long[])section, x, y, z);
      }

      @Override
      public void done(int x, int z) {
         this.tile.done(x, z, this.real);
      }
   }

   /** What the writer needs of a target: numbers for blocks and biomes, and where its sections go: this thread's tile. */
   private static final class Ids implements LodTarget {
      final ThreadLocal<Filling> filling = new ThreadLocal<>();
      private final Map<Holder<Biome>, Integer> biomes = new ConcurrentHashMap<>();
      private final List<Holder<Biome>> byNumber = new java.util.concurrent.CopyOnWriteArrayList<>();
      /** AFAICS's numbers less one by ours, 0: not asked yet. */
      private volatile int[] blocks = new int[1 << 12];

      @Override
      public int block(BlockState state) {
         return state.isAir() ? 0 : Block.BLOCK_STATE_REGISTRY.getId(state);
      }

      @Override
      public int biome(Holder<Biome> biome) {
         return this.biomes.computeIfAbsent(biome, key -> {
            synchronized (this.byNumber) {
               this.byNumber.add(key);
               return this.byNumber.size() - 1;
            }
         });
      }

      @Override
      public Object section(int x, int y, int z) {
         return new long[4096];
      }

      @Override
      public long[] data(Object section) {
         return (long[])section;
      }

      @Override
      public void insert(Object section, int x, int y, int z, int nonAir) {
         this.filling.get().insert(section, x, y, z);
      }

      private void insert(BlockFilling to, long[] data, int x, int y, int z) {
         for (int i = 0; i < 4096; i++) {
            long id = data[i];
            int block = (int)(id >>> 27) & 0xFFFFF;
            to.blocks[i] = block == 0 ? 0 : this.block(to.tile, block);
            to.sky[i] = (byte)(id >>> 56 & 15);
         }

         for (int c = 0; c < 64; c++) {
            // The cell's first block with a biome: air has none.
            int biome = 0;
            for (int n = 0; n < 64; n++) {
               long id = data[((c >> 4) * 4 + (n >> 4)) << 8 | ((c >> 2 & 3) * 4 + (n >> 2 & 3)) << 4 | (c & 3) * 4 + (n & 3)];
               if ((id >>> 27 & 0xFFFFF) != 0) {
                  biome = to.tile.biome(this.byNumber.get((int)(id >>> 47) & 0x1FF));
                  break;
               }
            }

            to.cells[c] = biome;
         }

         to.tile.section(x, y, z, to.blocks, to.sky, to.cells);
      }

      private int block(BlockTile tile, int block) {
         int[] blocks = this.blocks;
         if (block >= blocks.length) {
            synchronized (this) {
               this.blocks = blocks = Arrays.copyOf(this.blocks, Math.max(block + 1, this.blocks.length * 2));
            }
         }

         int known = blocks[block];
         if (known == 0) {
            known = tile.block(Block.BLOCK_STATE_REGISTRY.byId(block)) + 1;
            blocks[block] = known;
         }

         return known - 1;
      }

      @Override
      public void chunkDone(int x, int z, boolean rough) {
         this.filling.get().done(x, z);
      }
   }
}
