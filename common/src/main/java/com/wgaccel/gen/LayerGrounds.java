package com.wgaccel.gen;

import com.wgaccel.Config;
import com.wgaccel.WorldgenAccelerator;
import com.wgaccel.platform.Mc;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntSupplier;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.placement.PlacementContext;

/**
 * count_on_every_layer (config {@code fastLayerPlacement}, CountOnEveryLayerMixin): its findOnGroundYPosition scans a
 * column from the top down to the n-th ground (a non-empty block under an empty one, bedrock not counting) for layer n,
 * so every layer scans the column again, and to the bottom where it has fewer grounds (No Man's Land 1.6.2's roots,
 * icicles and shelf mushrooms, 40 to 100 a layer: 40 ms a chunk in FreeTerraForged's 768-block world). While
 * getPositions runs nothing is placed, so each column's scan is kept for the call and only continued as far as a layer
 * needs: the same grounds, never more block reads than the game's. Sections all empty or without an empty block (by
 * their palette) are passed over whole when the block above them is alike. Every 256th answer is compared with the
 * game's scan; a difference turns it off.
 */
public final class LayerGrounds {
   private static final ThreadLocal<Call> CALL = new ThreadLocal<>();
   private static final AtomicLong ANSWERS = new AtomicLong();
   public static final AtomicLong CHECKS = new AtomicLong();
   private static final AtomicInteger DIFFERENCES = new AtomicInteger();
   private static volatile boolean off;

   private LayerGrounds() {
   }

   /** A column's scan so far: the grounds found, the next y to look below and the block above it. */
   private static final class Column {
      final int top;
      final IntArrayList grounds = new IntArrayList(4);
      int y;
      BlockState above;

      Column(int top, BlockState above) {
         this.top = top;
         this.y = top;
         this.above = above;
      }
   }

   /** One getPositions call: its columns, and what the sections of the chunk it asks about hold (nothing changes meanwhile). */
   private static final class Call {
      final Long2ObjectOpenHashMap<Column> columns = new Long2ObjectOpenHashMap<>();
      private int chunkX = Integer.MIN_VALUE;
      private int chunkZ;
      private ChunkAccess chunk;
      private LevelChunkSection[] sections;
      private byte[] kinds;

      /** The column's chunk when its sections can be read directly, else null. */
      ChunkAccess chunk(PlacementContext context, int x, int z) {
         if (this.chunkX != x >> 4 || this.chunkZ != z >> 4) {
            this.chunkX = x >> 4;
            this.chunkZ = z >> 4;
            ChunkAccess found = DirectReads.of(context.getLevel()) ? context.getLevel().getChunk(this.chunkX, this.chunkZ) : null;
            this.chunk = found != null && RegionSections.fits(found) ? found : null;
            this.sections = this.chunk == null ? null : this.chunk.getSections();
            this.kinds = this.chunk == null ? null : new byte[this.sections.length];
         }

         return this.chunk;
      }

      /** What a section can hold, by its palette. */
      byte kind(int index) {
         byte kind = this.kinds[index];
         if (kind == 0) {
            LevelChunkSection section = this.sections[index];
            kind = section.hasOnlyAir() || !section.maybeHas(FULL) ? ALL_EMPTY : section.maybeHas(EMPTY) ? MIXED : NO_EMPTY;
            this.kinds[index] = kind;
         }

         return kind;
      }
   }

   private static final byte ALL_EMPTY = 1;
   private static final byte NO_EMPTY = 2;
   private static final byte MIXED = 3;
   private static final Predicate<BlockState> EMPTY = LayerGrounds::empty;
   private static final Predicate<BlockState> FULL = state -> !empty(state);

   /** Around getPositions: the columns of this call (the outer call's put back after, should one nest). */
   public static Object begin() {
      if (off || !Config.FAST_LAYER_PLACEMENT.getAsBoolean()) {
         return Boolean.FALSE;
      }

      Call outer = CALL.get();
      CALL.set(new Call());
      return outer;
   }

   public static void end(Object token) {
      if (token != Boolean.FALSE) {
         CALL.set((Call)token);
      }
   }

   /** findOnGroundYPosition(context, x, y, z, layer) from the column's kept scan; game is the game's own scan. */
   public static int ground(PlacementContext context, int x, int y, int z, int layer, IntSupplier game) {
      Call call = CALL.get();
      if (call == null || off) {
         return game.getAsInt();
      }

      Long2ObjectOpenHashMap<Column> columns = call.columns;

      long key = BlockPos.asLong(x, 0, z);
      Column column = columns.get(key);
      if (column == null || column.top != y) {
         column = new Column(y, context.getBlockState(new BlockPos(x, y, z)));
         columns.put(key, column);
      }

      int bottom = Mc.minY(context.getLevel()) + 1;
      BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, y, z);
      ChunkAccess chunk = column.grounds.size() <= layer && column.y >= bottom ? call.chunk(context, x, z) : null;
      while (column.grounds.size() <= layer && column.y >= bottom) {
         BlockState state;
         int index = chunk == null ? -1 : chunk.getSectionIndex(column.y - 1);
         if (index >= 0 && index < call.sections.length) {
            byte kind = call.kind(index);
            if (kind != MIXED && empty(column.above) == (kind == ALL_EMPTY)) {
               // All of the section is like the block above it: no ground in it, and the block above the next is alike too.
               column.y = column.y - 1 & ~15;
               continue;
            }

            state = call.sections[index].getBlockState(x & 15, column.y - 1 & 15, z & 15);
         } else {
            pos.setY(column.y - 1);
            state = context.getBlockState(pos);
         }

         boolean ground = !empty(state) && empty(column.above) && !state.is(Blocks.BEDROCK);
         column.above = state;
         column.y--;
         if (ground) {
            column.grounds.add(column.y + 1);
         }
      }

      int answer = layer < column.grounds.size() ? column.grounds.getInt(layer) : Integer.MAX_VALUE;
      if (ANSWERS.incrementAndGet() % 256 == 0) {
         long checks = CHECKS.incrementAndGet();
         int normal = game.getAsInt();
         if (checks % 4096 == 0) {
            WorldgenAccelerator.LOG.info(String.format(java.util.Locale.ROOT, "WGA fast every-layer placement: %,d answers, checked %,d: %s", ANSWERS.get(),
               checks, DIFFERENCES.get() == 0 && normal == answer ? "IDENTICAL" : "DIFFER (off)"));
         }

         if (normal != answer) {
            off = true;
            if (DIFFERENCES.incrementAndGet() <= 5) {
               WorldgenAccelerator.LOG.warn("WGA fast every-layer placement: column ({}, {}) layer {} from top {}: game {}, ours {}; off, please report",
                  x, z, layer, y, normal, answer);
            }
         }

         return normal;
      }

      return answer;
   }

   /** CountOnEveryLayerPlacement.isEmpty. */
   private static boolean empty(BlockState state) {
      return state.isAir() || state.is(Blocks.WATER) || state.is(Blocks.LAVA);
   }
}
