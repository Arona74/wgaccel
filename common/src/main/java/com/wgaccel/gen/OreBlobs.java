package com.wgaccel.gen;

import com.wgaccel.Config;
import com.wgaccel.WorldgenAccelerator;
import com.wgaccel.platform.Mc;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.OreFeature;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
import net.minecraft.world.level.levelgen.structure.templatesystem.AlwaysTrueTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockMatchTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockStateMatchTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.RuleTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.TagMatchTest;

/**
 * The blobs of one placed ore in one chunk share which blocks they have been through (config fastOreBlocks). Terralith
 * turns the stone of its calderas into cobbled deepslate with 256 blobs of size 64 on the surface of each chunk (31 ms a
 * chunk): they lie over each other, and nearly every block they test was tested by an earlier one.
 *
 * <p>A block need not be looked at again when the ore takes blocks whatever is around them (no discard on air exposure,
 * so no random number either), by tests of the block alone, and what it places is not itself taken: once been through, a
 * block is never the ore's again. {@link FastOreDoPlace} then goes through each blob's rows as 48 bits at once and looks
 * only at the blocks left. Nothing else writes these chunks between two blobs. Each blob still starts by the game's own
 * calls (so other mods' say in where a feature may be stays), with the same random numbers.
 *
 * <p>On the Voxy LODs' stand-in level, whose chunks are empty, such ores are placed through the level's own blocks (from
 * the chunk's columns only): without it they showed nothing there.
 */
public final class OreBlobs {
   static final int SIDE = 48;
   /** The bits of the chunk's own z. */
   private static final long OWN = 0xFFFF0000L;
   /** The first blobs of an ore go the plain way: most ores have a few, far apart. */
   private static final int PLAIN = 12;
   /** 1 blob in this many is checked block by block; -Dwgaccel.oreBlobCheck=1 checks all. */
   private static final int CHECK_EVERY = Math.max(1, Integer.getInteger("wgaccel.oreBlobCheck", 4096));
   private static final ThreadLocal<OreBlobs> RUN = ThreadLocal.withInitial(OreBlobs::new);
   private static final LongAdder BLOBS = new LongAdder();
   private static final LongAdder CHECKED = new LongAdder();
   private static volatile boolean off;

   private WorldGenLevel level;
   private OreConfiguration config;
   private boolean sandbox;
   private int seen;
   private long blobs;
   private int asked;
   private boolean placedAt;
   int x0;
   int z0;
   private int minY;
   private int height;
   /** By height, x: a bit for each z been through. Cleared where used. */
   private long[] done = new long[0];
   /** On the stand-in level: one over each column's ground (an ore leaves it where it is). */
   private final int[] tops = new int[256];
   private int low = Integer.MAX_VALUE;
   private int high = -1;

   private OreBlobs() {
   }

   /** The run for a placed feature that is such an ore, or null. To be closed. */
   static OreBlobs begin(ConfiguredFeature<?, ?> feature, WorldGenLevel level) {
      if (off || feature == null || feature.feature().getClass() != OreFeature.class || !(feature.config() instanceof OreConfiguration config)
            || config.discardChanceOnAirExposure > 0.0F || !FastOres.on() || !Config.FAST_ORE_BLOCKS.get()) {
         return null;
      }

      boolean sandbox = SandboxPlacing.active();
      if (!sandbox && !DirectReads.of(level)) {
         return null;
      }

      OreBlobs run = RUN.get();
      if (run.level != null || !once(config)) {
         return null;
      }

      run.level = level;
      run.config = config;
      run.sandbox = sandbox;
      run.seen = 0;
      run.placedAt = false;
      return run;
   }

   /** Whether a block the ore has been through is never the ore's again. */
   private static boolean once(OreConfiguration config) {
      for (OreConfiguration.TargetBlockState target : config.targetStates) {
         RuleTest rule = target.target;
         if (!(rule instanceof AlwaysTrueTest || rule instanceof BlockMatchTest || rule instanceof BlockStateMatchTest || rule instanceof TagMatchTest)) {
            return false;
         }

         for (OreConfiguration.TargetBlockState other : config.targetStates) {
            if (rule.test(other.state, null)) {
               return false;
            }
         }
      }

      return !config.targetStates.isEmpty();
   }

   void close() {
      this.level = null;
      this.config = null;
      if (this.blobs > 0L) {
         BLOBS.add(this.blobs);
         this.blobs = 0L;
      }
   }

   /** This thread's run when the blob in the box from (x, z), size wide, is one of its, or null: the plain way. */
   static OreBlobs of(WorldGenLevel level, OreConfiguration config, int x, int z, int size) {
      OreBlobs run = RUN.get();
      if (run.level != level || run.config != config || off || !run.sandbox && run.seen++ < PLAIN) {
         return null;
      }

      // The box's middle is the blob's own place.
      int cx = x + size / 2 >> 4;
      int cz = z + size / 2 >> 4;
      if (!run.placedAt) {
         run.start(cx, cz);
      }

      if (x < run.x0 || z < run.z0 || x + size > run.x0 + SIDE || z + size > run.z0 + SIDE) {
         return null;
      }

      run.blobs++;
      return run;
   }

   private void start(int cx, int cz) {
      this.placedAt = true;
      this.x0 = cx - 1 << 4;
      this.z0 = cz - 1 << 4;
      if (this.high >= this.low) {
         Arrays.fill(this.done, this.low * SIDE, (this.high + 1) * SIDE, 0L);
      }

      this.low = Integer.MAX_VALUE;
      this.high = -1;
      this.minY = Mc.minY(this.level);
      Arrays.fill(this.tops, Integer.MIN_VALUE);
      this.height = this.level.getHeight();
      if (this.done.length < this.height * SIDE) {
         this.done = new long[this.height * SIDE];
      }
   }

   /** On the stand-in level: whether (x, z), a column of its chunk, is air or water at y. */
   boolean over(int x, int y, int z) {
      int column = (x & 15) << 4 | z & 15;
      if (this.tops[column] == Integer.MIN_VALUE) {
         this.tops[column] = this.level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.OCEAN_FLOOR_WG, x, z);
      }

      return y >= this.tops[column];
   }

   boolean sandbox() {
      return this.sandbox;
   }

   /** The bits of z from a to b. */
   long span(int a, int b) {
      return (-1L >>> 63 - (b - a)) << a - this.z0;
   }

   /** Those of a row's bits not been through yet (y within the level). */
   long left(int x, int y, long bits) {
      if (this.sandbox) {
         if (x - this.x0 >> 4 != 1) {
            return 0L;
         }

         bits &= OWN;
      }

      return bits & ~this.done[(y - this.minY) * SIDE + x - this.x0];
   }

   void through(int x, int y, long bits) {
      int row = y - this.minY;
      this.done[row * SIDE + x - this.x0] |= bits;
      this.low = Math.min(this.low, row);
      this.high = Math.max(this.high, row);
   }

   /** The first y from y to y1 whose row has bits left (any y outside the level is given too), or y1 + 1. */
   int next(int x, int y, int y1, long bits) {
      if (this.sandbox) {
         bits &= OWN;
         if (bits == 0L || x - this.x0 >> 4 != 1) {
            return y1 + 1;
         }
      }

      long[] done = this.done;
      int at = (y - this.minY) * SIDE + x - this.x0;
      for (; y <= y1; y++, at += SIDE) {
         if (at < 0 || at >= done.length || (bits & ~done[at]) != 0L) {
            return y;
         }
      }

      return y;
   }

   boolean checkNow() {
      return !this.sandbox && ++this.asked % CHECK_EVERY == 0;
   }

   /** What the game's own loops would leave in the blob's box, by x, y, z: worked out before the blob is placed. */
   BlockState[] expected(double[] spheres, int size, int x0, int y0, int z0, int sizeXZ, int sizeY) {
      BlockState[] box = this.box(x0, y0, z0, sizeXZ, sizeY);
      boolean[] been = new boolean[box.length];
      BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
      for (int i = 0; i < size; i++) {
         double radius = spheres[i * 4 + 3];
         if (radius < 0.0D) {
            continue;
         }

         for (int x = x0; x < x0 + sizeXZ; x++) {
            double dx = ((double)x + 0.5D - spheres[i * 4]) / radius;
            for (int y = y0; y < y0 + sizeY; y++) {
               double dy = ((double)y + 0.5D - spheres[i * 4 + 1]) / radius;
               if (!(dx * dx + dy * dy < 1.0D)) {
                  continue;
               }

               for (int z = z0; z < z0 + sizeXZ; z++) {
                  double dz = ((double)z + 0.5D - spheres[i * 4 + 2]) / radius;
                  int at = ((x - x0) * sizeY + y - y0) * sizeXZ + z - z0;
                  if (!(dx * dx + dy * dy + dz * dz < 1.0D) || been[at] || box[at] == null || !this.level.ensureCanWrite(pos.set(x, y, z))) {
                     continue;
                  }

                  been[at] = true;
                  for (OreConfiguration.TargetBlockState target : this.config.targetStates) {
                     if (target.target.test(box[at], null)) {
                        box[at] = target.state;
                        break;
                     }
                  }
               }
            }
         }
      }

      return box;
   }

   /** The blocks of the box, null outside the level. */
   private BlockState[] box(int x0, int y0, int z0, int sizeXZ, int sizeY) {
      BlockState[] box = new BlockState[sizeXZ * sizeXZ * sizeY];
      BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
      int at = 0;
      for (int x = x0; x < x0 + sizeXZ; x++) {
         for (int y = y0; y < y0 + sizeY; y++) {
            for (int z = z0; z < z0 + sizeXZ; z++) {
               box[at++] = y < this.minY || y >= this.minY + this.height ? null : this.level.getBlockState(pos.set(x, y, z));
            }
         }
      }

      return box;
   }

   void check(BlockState[] expected, int x0, int y0, int z0, int sizeXZ, int sizeY) {
      BlockState[] now = this.box(x0, y0, z0, sizeXZ, sizeY);
      CHECKED.increment();
      for (int i = 0; i < now.length; i++) {
         if (now[i] != expected[i]) {
            if (!off) {
               off = true;
               WorldgenAccelerator.LOG.warn("WGA ore blobs: the blob in the box at {} {} {} DIFFERS from the game's ({} for {}); off, the plain way from here on",
                  x0, y0, z0, now[i], expected[i]);
            }

            return;
         }
      }
   }

   public static boolean used() {
      return BLOBS.sum() > 0L;
   }

   public static String summary() {
      return String.format(Locale.ROOT, "WGA ore blobs: %,d blobs, checked %,d%s", BLOBS.sum(), CHECKED.sum(), off ? " (one differed: off)" : ": IDENTICAL");
   }
}
