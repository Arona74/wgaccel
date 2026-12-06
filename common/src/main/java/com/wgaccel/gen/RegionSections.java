package com.wgaccel.gen;

import com.wgaccel.Config;
import com.wgaccel.WorldgenAccelerator;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;

/**
 * A features region's own chunk read straight from its sections (fastRegionSections). Features read and write most
 * blocks in the chunk their region generates (Lithos's strata: its whole chunk, 96 blocks deep per column); each read
 * went through the region's chunk look-up and then ProtoChunk.getBlockState (height checks, section index and section
 * through the chunk's height accessor). The centre is a plain ProtoChunk that its own step cannot finish or swap, and
 * its sections array never changes, so the region keeps both: the same answers as ProtoChunk.getBlockState (a section
 * index outside the array is outside the build height: heights are whole sections). Every 256th read is compared with
 * the chunk's own answer; a difference turns this off.
 */
public final class RegionSections {
   private static volatile boolean disabled;
   private static final LongAdder READS = new LongAdder();
   private static final LongAdder CHECKED = new LongAdder();
   private static final AtomicLong CHECK_COUNT = new AtomicLong();
   private static final LongAdder DIFFERENT = new LongAdder();

   private RegionSections() {
   }

   /** Whether a region made now reads its chunk's sections (checked once per region). */
   public static boolean on() {
      return !disabled && Config.FAST_REGION_SECTIONS.getAsBoolean();
   }

   /** Turned off by a difference: regions already made stop at their next read. */
   public static boolean off() {
      return disabled;
   }

   /** Only a plain ProtoChunk (not the imposter around a finished chunk, nor another mod's subclass). */
   public static boolean fits(ChunkAccess chunk) {
      return chunk != null && chunk.getClass() == ProtoChunk.class;
   }

   /** ProtoChunk.getBlockState from the kept sections; index = section index of y. */
   public static BlockState block(LevelChunkSection[] sections, int index, BlockPos pos) {
      if (index < 0 || index >= sections.length) {
         return Blocks.VOID_AIR.defaultBlockState();
      }

      LevelChunkSection section = sections[index];
      return section.hasOnlyAir() ? Blocks.AIR.defaultBlockState() : section.getBlockState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15);
   }

   /** ProtoChunk.getFluidState from the kept sections. */
   public static FluidState fluid(LevelChunkSection[] sections, int index, BlockPos pos) {
      if (index < 0 || index >= sections.length) {
         return Fluids.EMPTY.defaultFluidState();
      }

      LevelChunkSection section = sections[index];
      return section.hasOnlyAir() ? Fluids.EMPTY.defaultFluidState() : section.getFluidState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15);
   }

   /** A compared read: the chunk's own answer is used; a different one turns this off. */
   public static <T> T verify(T kept, T real, BlockPos pos) {
      READS.add(256);
      CHECKED.increment();
      if (kept != real) {
         DIFFERENT.increment();
         if (!disabled) {
            disabled = true;
            WorldgenAccelerator.LOG.warn("WGA region sections: {} read {} from the sections but the chunk gives {}; off", pos, kept, real);
         }
      }

      if (CHECK_COUNT.incrementAndGet() % 65536 == 0) {
         WorldgenAccelerator.LOG.info(summary());
      }

      return real;
   }

   public static String summary() {
      return String.format(Locale.ROOT, "WGA region sections: %,d reads from sections, checked %,d: %s", READS.sum(), CHECKED.sum(),
         DIFFERENT.sum() == 0 ? "IDENTICAL" : DIFFERENT.sum() + " DIFFER (off)");
   }
}
