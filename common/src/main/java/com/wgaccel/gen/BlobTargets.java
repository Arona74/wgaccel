package com.wgaccel.gen;

import com.wgaccel.Config;
import com.wgaccel.platform.Mc;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * netherrack_replace_blobs looks down from its place, block by block to the bottom of the world, for the block it
 * replaces. Nature's Spirit's chert and kaolin try it about 1,600 times a chunk on the surface of a biome that mostly
 * lacks that block (11 ms a chunk in a tall world). A section whose palette does not list the block cannot hold it, so
 * it is passed over whole; the others are read directly (config {@code fastLayerPlacement}). The same block found;
 * every 256th search is compared with the game's.
 */
public final class BlobTargets {
   private static final FastCheck CHECK = new FastCheck("fast replace-blob search", 256);

   /** The game's search, from its own copy of the position. */
   public interface Game {
      BlockPos find(BlockPos.MutableBlockPos from);
   }

   private BlobTargets() {
   }

   public static BlockPos find(LevelAccessor level, BlockPos.MutableBlockPos pos, Block target, Game game) {
      if (!CHECK.on() || !Config.FAST_LAYER_PLACEMENT.getAsBoolean() || !(level instanceof WorldGenRegion)) {
         return game.find(pos);
      }

      int x = pos.getX();
      int z = pos.getZ();
      ChunkAccess chunk = level.getChunk(x >> 4, z >> 4);
      if (!RegionSections.fits(chunk)) {
         return game.find(pos);
      }

      int top = pos.getY();
      int found = search(chunk, x & 15, top, z & 15, Mc.minY(level) + 1, target);
      if (CHECK.sample()) {
         BlockPos real = game.find(new BlockPos.MutableBlockPos(x, top, z));
         Integer there = CHECK.sameValue(found == Integer.MIN_VALUE ? null : found, real == null ? null : (Integer)real.getY(), new BlockPos(x, top, z));
         return there == null ? null : pos.setY(there);
      }

      return found == Integer.MIN_VALUE ? null : pos.setY(found);
   }

   /** The highest target from y down to just above bottom, or Integer.MIN_VALUE. */
   private static int search(ChunkAccess chunk, int x, int y, int z, int bottom, Block target) {
      LevelChunkSection[] sections = chunk.getSections();
      Predicate<BlockState> wanted = state -> state.is(target);
      while (y > bottom) {
         int index = chunk.getSectionIndex(y);
         int last = Math.max(y & ~15, bottom + 1);
         if (index >= 0 && index < sections.length && sections[index].maybeHas(wanted)) {
            LevelChunkSection section = sections[index];
            for (; y >= last; y--) {
               if (section.getBlockState(x, y & 15, z).is(target)) {
                  return y;
               }
            }
         }

         y = last - 1;
      }

      return Integer.MIN_VALUE;
   }
}
