package com.wgaccel.gen;

import com.wgaccel.WorldgenAccelerator;
import com.wgaccel.platform.Mc;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * A feature putting one rock in place of another in its region's own chunk (fastRegionSections): straight into the
 * section. The game's setBlock looks up the chunk, updates each of its heightmaps, and asks about light, points of
 * interest and block entities; for two whole, solid blocks none of it changes (a heightmap that counts both stays where
 * it is). Lithos's strata do this for most of the stone 96 blocks down (29 Dec 2026: 7% of all generation work with
 * Conquest). A region's first write and every 4096th after it is followed by the heightmaps' own update: one that moves turns this off.
 */
public final class RockWrites {
   private static volatile boolean off;
   private static final AtomicLong CHECKED = new AtomicLong();

   /** What a block state was found to be (kept on it: BlockStateRockMixin). */
   public interface Known {
      /** 0: not looked at, 1: not a rock, 2: a rock. */
      byte wgaccel$rock();

      void wgaccel$rock(byte rock);
   }

   private RockWrites() {
   }

   public static boolean on() {
      return !off;
   }

   /** A block that counts for every heightmap and has nothing but itself: no fluid, block entity or point of interest. */
   public static boolean rock(BlockState state) {
      Known known = (Known)state;
      byte rock = known.wgaccel$rock();
      if (rock == 0) {
         boolean whole = !state.isAir() && !state.hasBlockEntity() && state.getFluidState().isEmpty() && state.canOcclude() && !PoiTypes.hasPoi(state);
         for (Heightmap.Types type : Heightmap.Types.values()) {
            whole &= type.isOpaque().test(state);
         }

         rock = (byte)(whole ? 2 : 1);
         known.wgaccel$rock(rock);
      }

      return rock == 2;
   }

   /** The heightmaps setBlock would make first are there: the features step makes them before its first feature. */
   public static boolean ready(ChunkAccess chunk) {
      for (Heightmap.Types type : chunk.getPersistedStatus().heightmapsAfter()) {
         if (!chunk.hasPrimedHeightmap(type)) {
            return false;
         }
      }

      return !chunk.isUpgrading();
   }

   /** Written when it is one rock for another; false: left to the game. */
   public static boolean write(WorldGenRegion region, ChunkAccess chunk, LevelChunkSection[] sections, int index, BlockPos pos, BlockState state, int count) {
      if (index < 0 || index >= sections.length || !rock(state)) {
         return false;
      }

      int x = pos.getX() & 15;
      int y = pos.getY();
      int z = pos.getZ() & 15;
      LevelChunkSection section = sections[index];
      if (section.hasOnlyAir() || !rock(section.getBlockState(x, y & 15, z)) || Mc.postProcessed(region, pos, state)) {
         return false;
      }

      section.setBlockState(x, y & 15, z, state, false);
      if ((count & 4095) == 0) {
         verify(chunk, x, y, z, state);
      }

      return true;
   }

   private static void verify(ChunkAccess chunk, int x, int y, int z, BlockState state) {
      boolean moved = false;
      for (Heightmap.Types type : chunk.getPersistedStatus().heightmapsAfter()) {
         moved |= chunk.getOrCreateHeightmapUnprimed(type).update(x, y, z, state);
      }

      if (moved && !off) {
         off = true;
         WorldgenAccelerator.LOG.warn("WGA rock writes: {} at {}, {}, {} moved a heightmap; off", state, x, y, z);
      }

      long checked = CHECKED.incrementAndGet();
      if (checked % 4096 == 0) {
         WorldgenAccelerator.LOG.info(String.format(Locale.ROOT, "WGA rock writes: blocks straight into sections, heightmaps checked for %,d: %s", checked, off ? "DIFFER (off)" : "IDENTICAL"));
      }
   }
}
