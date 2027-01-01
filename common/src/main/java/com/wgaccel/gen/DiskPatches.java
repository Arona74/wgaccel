package com.wgaccel.gen;

import com.wgaccel.Config;
import com.wgaccel.WorldgenAccelerator;
import com.wgaccel.platform.Mc;
import com.wgaccel.platform.Names;
import it.unimi.dsi.fastutil.objects.Reference2ByteOpenHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Vec3i;
import net.minecraft.util.RandomSource;
import net.minecraft.util.valueproviders.IntProvider;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.blockpredicates.BlockPredicate;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.configurations.DiskConfiguration;
import net.minecraft.world.level.levelgen.placement.BlockPredicateFilter;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;

/**
 * Random patches of disks run as one piece of work (config fastDiskColumns). Still Life makes its slopes and cliffs of
 * them: 50 patches of 50 tries a chunk (steep_slope_*), 110 of 90 (stone_cliff), each try asking for air around it, then
 * testing a disk of up to 49 columns. Nearly all of them place nothing (in the air, or under the ground), over the same
 * few columns.
 * <p>
 * Here the patches of one placed feature share what they read: each block once, as the block lists of the feature's
 * conditions it is in, and each column's highest block. The random numbers are drawn as the game draws them (the
 * offsets x, y, z of each try, the radius of those that pass), the columns that hold a block the disk takes are placed by
 * the game's own code and in its order, and what was read of a column is forgotten when it is written. So the world is
 * the same. Nothing else writes these chunks meanwhile. About 1 answer in 256 is checked against the game's own tests.
 * <p>
 * Only patches whose conditions are lists of blocks (and all_of, any_of of them) that stay within one chunk of their
 * own are done here; the others are the game's. It runs on the Voxy LODs' stand-in level too, whose reads cost more.
 */
public final class DiskPatches {
   private static final int SIDE = 48;
   private static final int LAYER = SIDE * SIDE;
   private static final int KNOWN = 0x80;
   private static final int TARGET = 1;
   private static final int UNKNOWN_TOP = Integer.MIN_VALUE;
   /** 1 answer in this many is checked; -Dwgaccel.diskPatchCheck=1 checks all. */
   private static final int CHECK_EVERY = Math.max(1, Integer.getInteger("wgaccel.diskPatchCheck", 256));
   private static final BlockState AIR = Blocks.AIR.defaultBlockState();
   private static final ConcurrentHashMap<ConfiguredFeature<?, ?>, Optional<Plan>> PLANS = new ConcurrentHashMap<>();
   private static final ThreadLocal<Run> RUN = ThreadLocal.withInitial(Run::new);
   private static final LongAdder PATCHES = new LongAdder();
   private static final LongAdder TRIES = new LongAdder();
   private static final LongAdder DISKS = new LongAdder();
   private static final LongAdder COLUMNS = new LongAdder();
   private static final LongAdder CHECKED = new LongAdder();
   private static volatile boolean off;

   private DiskPatches() {
   }

   /** A patch's settings; bit i of a block's code: it is in sets.get(i) (the first: what the disk takes). */
   private record Plan(int tries, int xz, int ySpread, PlacedFeature inner, DiskConfiguration disk, DiskPlacer placer, List<BlockPredicate> raw,
      Test[] tests, List<Set<Block>> sets) {
      byte code(BlockState state) {
         int code = KNOWN;
         for (int i = 0; i < this.sets.size(); i++) {
            if (this.sets.get(i).contains(state.getBlock())) {
               code |= 1 << i;
            }
         }

         return (byte)code;
      }
   }

   private interface Test {
      boolean at(Run run, int x, int y, int z);
   }

   private record Blocked(int dx, int dy, int dz, int bit) implements Test {
      @Override
      public boolean at(Run run, int x, int y, int z) {
         return (run.code(x + this.dx, y + this.dy, z + this.dz) & this.bit) != 0;
      }
   }

   private record All(Test[] of) implements Test {
      @Override
      public boolean at(Run run, int x, int y, int z) {
         for (Test test : this.of) {
            if (!test.at(run, x, y, z)) {
               return false;
            }
         }

         return true;
      }
   }

   private record Any(Test[] of) implements Test {
      @Override
      public boolean at(Run run, int x, int y, int z) {
         for (Test test : this.of) {
            if (test.at(run, x, y, z)) {
               return true;
            }
         }

         return false;
      }
   }

   /** The run for a placed feature whose feature is such a patch, or null: the game's own way. To be closed. */
   static Run begin(ConfiguredFeature<?, ?> feature, WorldGenLevel level, net.minecraft.world.level.levelgen.placement.PlacementContext context) {
      if (off || feature == null) {
         return null;
      }

      Optional<Plan> known = PLANS.get(feature);
      if (known == null) {
         if (PLANS.size() > 8192) {
            PLANS.clear();
         }

         known = Optional.ofNullable(plan(feature));
         PLANS.put(feature, known);
      }

      if (known.isEmpty() || !Config.FAST_DISK_COLUMNS.get()) {
         return null;
      }

      boolean sandbox = SandboxPlacing.active();
      if (!sandbox && !DirectReads.of(level) || PlacementStreams.ftfHooks(known.get().inner, context)) {
         return null;
      }

      Run run = RUN.get();
      if (run.level != null) {
         return null;
      }

      run.open(known.get(), level, sandbox);
      return run;
   }

   private static Plan plan(ConfiguredFeature<?, ?> feature) {
      try {
         Object[] patch = Mc.patch(feature.config());
         if (patch == null || !Names.simpleName(feature.feature().getClass()).equals("RandomPatchFeature")) {
            return null;
         }

         PlacedFeature inner = ((net.minecraft.core.Holder<PlacedFeature>)patch[2]).value();
         ConfiguredFeature<?, ?> placed = inner.feature().value();
         if (!(placed.config() instanceof DiskConfiguration disk) || !(placed.feature() instanceof DiskPlacer placer)
               || !Names.simpleName(placed.feature().getClass()).equals("DiskFeature")) {
            return null;
         }

         List<Set<Block>> sets = new ArrayList<>();
         int[] reach = {Mc.maxValue(disk.radius())};
         if (!(test(disk.target(), sets, reach) instanceof Blocked target) || target.bit != TARGET || target.dx != 0 || target.dy != 0 || target.dz != 0) {
            return null;
         }

         List<BlockPredicate> raw = new ArrayList<>();
         List<Test> tests = new ArrayList<>();
         for (PlacementModifier modifier : inner.placement()) {
            if (modifier.getClass() != BlockPredicateFilter.class) {
               return null;
            }

            BlockPredicate predicate = PlacementStreams.predicate((BlockPredicateFilter)modifier);
            Test test = test(predicate, sets, reach);
            if (test == null) {
               return null;
            }

            raw.add(predicate);
            tests.add(test);
         }

         int xz = (Integer)patch[1];
         // Within the chunks around the patch's own: what a feature may read and write.
         if (xz + reach[0] > 16 || sets.size() > 7) {
            return null;
         }

         return new Plan((Integer)patch[0], xz, (Integer)patch[3], inner, disk, placer, raw, tests.toArray(Test[]::new), sets);
      } catch (ReflectiveOperationException | RuntimeException failure) {
         WorldgenAccelerator.LOG.debug("WGA disk patches: {} left to the game: {}", feature, failure.toString());
         return null;
      }
   }

   /** The predicate over sets' bits, or null when it is more than lists of blocks; reach: the farthest column it reads. */
   @SuppressWarnings("unchecked")
   private static Test test(BlockPredicate predicate, List<Set<Block>> sets, int[] reach) throws ReflectiveOperationException {
      String kind = Names.simpleName(predicate.getClass());
      if (kind.equals("MatchingBlocksPredicate")) {
         HolderSet<Block> blocks = (HolderSet<Block>)DiskColumns.field(predicate, "blocks");
         if (blocks.unwrapKey().isPresent()) {
            // A tag's holder set follows the tag.
            return null;
         }

         Vec3i offset = (Vec3i)DiskColumns.field(predicate, "offset");
         Set<Block> set = new it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet<>();
         blocks.forEach(holder -> set.add(holder.value()));
         int at = sets.indexOf(set);
         if (at < 0) {
            at = sets.size();
            sets.add(set);
         }

         reach[0] = Math.max(reach[0], Math.max(Math.abs(offset.getX()), Math.abs(offset.getZ())));
         return new Blocked(offset.getX(), offset.getY(), offset.getZ(), at < 7 ? 1 << at : 0);
      }

      boolean all = kind.equals("AllOfPredicate");
      if (!all && !kind.equals("AnyOfPredicate")) {
         return null;
      }

      List<Test> of = new ArrayList<>();
      for (BlockPredicate child : (List<BlockPredicate>)DiskColumns.field(predicate, "predicates")) {
         Test test = test(child, sets, reach);
         if (test == null) {
            return null;
         }

         of.add(test);
      }

      return all ? new All(of.toArray(Test[]::new)) : new Any(of.toArray(Test[]::new));
   }

   /** One placed feature's patches in one chunk, on one thread: what it read of the chunks around. */
   static final class Run {
      private Plan plan;
      private WorldGenLevel level;
      private boolean sandbox;
      private int chunkX;
      private int chunkZ;
      private boolean placedAt;
      private int x0;
      private int z0;
      private int minY;
      private int height;
      /** The codes of the blocks read, by height, z, x; 0: not read. Kept between runs, cleared where used. */
      private byte[] codes = new byte[0];
      private int low = Integer.MAX_VALUE;
      private int high = -1;
      /** Each column's highest block that is not plain air. */
      private final int[] tops = new int[LAYER];
      private final LevelChunkSection[][] sections = new LevelChunkSection[9][];
      private final Reference2ByteOpenHashMap<BlockState> known = new Reference2ByteOpenHashMap<>();
      private final BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
      private byte air;
      private int asked;
      private long patches;
      private long tries;
      private long disks;
      private long columns;

      private void open(Plan plan, WorldGenLevel level, boolean sandbox) {
         if (this.plan != plan) {
            this.known.clear();
            this.air = plan.code(AIR);
         }

         this.plan = plan;
         this.level = level;
         this.sandbox = sandbox;
         this.minY = Mc.minY(level);
         this.height = level.getHeight();
         this.placedAt = false;
         if (this.codes.length < this.height * LAYER) {
            this.codes = new byte[this.height * LAYER];
            this.low = Integer.MAX_VALUE;
            this.high = -1;
         }
      }

      void close() {
         this.level = null;
         Arrays.fill(this.sections, null);
         PATCHES.add(this.patches);
         TRIES.add(this.tries);
         DISKS.add(this.disks);
         COLUMNS.add(this.columns);
         this.patches = this.tries = this.disks = this.columns = 0L;
      }

      private void around(int x, int z) {
         int cx = x >> 4;
         int cz = z >> 4;
         if (this.placedAt && cx == this.chunkX && cz == this.chunkZ) {
            return;
         }

         this.placedAt = true;
         this.chunkX = cx;
         this.chunkZ = cz;
         this.x0 = cx - 1 << 4;
         this.z0 = cz - 1 << 4;
         if (this.high >= this.low) {
            Arrays.fill(this.codes, this.low * LAYER, (this.high + 1) * LAYER, (byte)0);
         }

         this.low = Integer.MAX_VALUE;
         this.high = -1;
         Arrays.fill(this.tops, UNKNOWN_TOP);
         if (!this.sandbox) {
            for (int i = 0; i < 9; i++) {
               ChunkAccess chunk = this.level.getChunk(cx - 1 + i % 3, cz - 1 + i / 3, ChunkStatus.EMPTY, false);
               this.sections[i] = chunk == null || Mc.minY(chunk) != this.minY || chunk.getHeight() != this.height ? null : chunk.getSections();
            }
         }
      }

      private BlockState read(int x, int y, int z) {
         int row = y - this.minY;
         if (!this.sandbox && row >= 0 && row < this.height) {
            LevelChunkSection[] sections = this.sections[(z - this.z0 >> 4) * 3 + (x - this.x0 >> 4)];
            if (sections != null) {
               return sections[row >> 4].getBlockState(x & 15, row & 15, z & 15);
            }
         }

         return this.level.getBlockState(this.at.set(x, y, z));
      }

      private byte code(BlockState state) {
         byte code = this.known.getByte(state);
         if (code == 0) {
            code = this.plan.code(state);
            this.known.put(state, code);
         }

         return code;
      }

      int code(int x, int y, int z) {
         int row = y - this.minY;
         if (row < 0 || row >= this.height) {
            return this.code(this.read(x, y, z));
         }

         int column = (z - this.z0) * SIDE + x - this.x0;
         int cell = row * LAYER + column;
         byte code = this.codes[cell];
         if (code != 0) {
            return code;
         }

         if (y > this.top(column, x, z)) {
            return this.air;
         }

         code = this.code(this.read(x, y, z));
         this.codes[cell] = code;
         this.low = Math.min(this.low, row);
         this.high = Math.max(this.high, row);
         return code;
      }

      private int top(int column, int x, int z) {
         int top = this.tops[column];
         if (top == UNKNOWN_TOP) {
            top = this.findTop(x, z);
            this.tops[column] = top;
         }

         return top;
      }

      private int findTop(int x, int z) {
         if (this.sandbox) {
            return this.level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1;
         }

         LevelChunkSection[] sections = this.sections[(z - this.z0 >> 4) * 3 + (x - this.x0 >> 4)];
         if (sections == null) {
            return Integer.MAX_VALUE;
         }

         for (int i = sections.length - 1; i >= 0; i--) {
            LevelChunkSection section = sections[i];
            if (section.hasOnlyAir() && !section.maybeHas(state -> state != AIR)) {
               continue;
            }

            for (int y = 15; y >= 0; y--) {
               if (section.getBlockState(x & 15, y, z & 15) != AIR) {
                  return this.minY + (i << 4) + y;
               }
            }
         }

         return this.minY - 1;
      }

      private boolean checkNow() {
         return ++this.asked % CHECK_EVERY == 0;
      }

      /** RandomPatchFeature.place at (x, y, z): whether anything was placed. */
      boolean place(RandomSource random, int x, int y, int z) {
         Plan plan = this.plan;
         WorldGenLevel level = this.level;
         if (!this.sandbox && !level.ensureCanWrite(this.at.set(x, y, z))) {
            return false;
         }

         this.around(x, z);
         this.patches++;
         this.tries += plan.tries;
         int xz = plan.xz + 1;
         int ys = plan.ySpread + 1;
         boolean placed = false;
         for (int i = 0; i < plan.tries; i++) {
            int px = x + random.nextInt(xz) - random.nextInt(xz);
            int py = y + random.nextInt(ys) - random.nextInt(ys);
            int pz = z + random.nextInt(xz) - random.nextInt(xz);
            if (this.passes(px, py, pz) && (this.sandbox || level.ensureCanWrite(this.at.set(px, py, pz)))) {
               placed |= this.disk(random, px, py, pz);
            }
         }

         return placed;
      }

      private boolean passes(int x, int y, int z) {
         Test[] tests = this.plan.tests;
         for (int i = 0; i < tests.length; i++) {
            boolean pass = tests[i].at(this, x, y, z);
            if (this.checkNow()) {
               CHECKED.increment();
               boolean game = this.plan.raw.get(i).test(this.level, this.at.set(x, y, z));
               if (game != pass) {
                  this.wrong("the condition", x, y, z);
                  pass = game;
               }
            }

            if (!pass) {
               return false;
            }
         }

         return true;
      }

      /** DiskFeature.place at (x, y, z). */
      private boolean disk(RandomSource random, int x, int y, int z) {
         Plan plan = this.plan;
         DiskConfiguration disk = plan.disk;
         int top = y + disk.halfHeight();
         int bottom = y - disk.halfHeight() - 1;
         int radius = disk.radius().sample(random);
         int r2 = radius * radius;
         this.disks++;
         boolean placed = false;
         // The order of BlockPos.betweenClosed: z outside, x inside.
         for (int dz = -radius; dz <= radius; dz++) {
            for (int dx = -radius; dx <= radius; dx++) {
               if (dx * dx + dz * dz > r2) {
                  continue;
               }

               boolean takes = this.takes(x + dx, z + dz, top, bottom);
               if (!takes && this.checkNow()) {
                  CHECKED.increment();
                  for (int at = top; at > bottom && !takes; at--) {
                     takes = disk.target().test(this.level, this.at.set(x + dx, at, z + dz));
                  }

                  if (takes) {
                     this.wrong("a disk's column", x + dx, y, z + dz);
                  }
               }

               if (takes) {
                  this.columns++;
                  if (plan.placer.wgaccel$placeColumn(disk, this.level, random, top, bottom, this.at.set(x + dx, y, z + dz))) {
                     placed = true;
                     this.forget(x + dx, z + dz, top, bottom);
                  }
               }
            }
         }

         return placed;
      }

      /** Whether the column from top down to over bottom holds a block the disk takes. */
      private boolean takes(int x, int z, int top, int bottom) {
         int from = top;
         if ((this.air & TARGET) == 0) {
            from = Math.min(top, this.top((z - this.z0) * SIDE + x - this.x0, x, z));
         }

         for (int y = from; y > bottom; y--) {
            if ((this.code(x, y, z) & TARGET) != 0) {
               return true;
            }
         }

         return false;
      }

      private void forget(int x, int z, int top, int bottom) {
         int column = (z - this.z0) * SIDE + x - this.x0;
         this.tops[column] = UNKNOWN_TOP;
         for (int row = Math.max(0, bottom + 1 - this.minY); row <= Math.min(this.height - 1, top - this.minY); row++) {
            this.codes[row * LAYER + column] = 0;
         }
      }

      private void wrong(String what, int x, int y, int z) {
         if (!off) {
            off = true;
            WorldgenAccelerator.LOG.warn("WGA disk patches: {} at {} {} {} is not as the game's own test answers; off, the game runs them again", what, x, y, z);
         }
      }
   }

   public static boolean used() {
      return PATCHES.sum() > 0L;
   }

   public static String summary() {
      return String.format(Locale.ROOT, "WGA disk patches: %,d patches, %,d tries, %,d disks, %,d columns placed; checked %,d%s", PATCHES.sum(), TRIES.sum(),
         DISKS.sum(), COLUMNS.sum(), CHECKED.sum(), off ? " (one differed: off)" : ": IDENTICAL");
   }
}
