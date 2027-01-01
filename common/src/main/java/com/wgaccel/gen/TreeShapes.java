package com.wgaccel.gen;

import com.wgaccel.Config;
import com.wgaccel.WorldgenAccelerator;
import com.wgaccel.platform.Mc;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;
import net.minecraft.core.AxisCycle;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.shapes.BitSetDiscreteVoxelShape;
import net.minecraft.world.phys.shapes.DiscreteVoxelShape;

/**
 * What the game does to a tree once it stands (config fastTrees): three quarters of the time its trees take (Still Life,
 * 1 Jan 2027), the placing itself the rest.
 * <ul>
 * <li>Its leaves' distances to the logs (TreeFeature.updateLeaves): the same walk in the same order, with the same sets
 * (a leaf reached twice keeps the last distance, so the order counts), but each block is read once into a copy of the
 * tree's box, and a leaf is written once at the end, only when its distance changed. Such a write touches nothing else:
 * the same block, so no heightmap, light or point of interest.
 * <li>The faces of its outline (DiscreteVoxelShape.forAllFaces), whose blocks are then told of their neighbours by the
 * game's own code: the same faces in the same order, from one pass over the box instead of three that turn every
 * position. Structures use it too.
 * </ul>
 * About 1 tree in 256 is compared with the game's own answers; a difference turns this off.
 */
public final class TreeShapes {
   /** 1 tree in this many is checked; -Dwgaccel.treeCheck=1 checks all. */
   private static final int CHECK_EVERY = Math.max(1, Integer.getInteger("wgaccel.treeCheck", 256));
   /** Boxes over this many blocks are left to the game. */
   private static final int MOST = 1 << 18;
   private static final Direction[] DIRECTIONS = Direction.values();
   private static final AxisCycle[] CYCLES = {AxisCycle.NONE, AxisCycle.FORWARD, AxisCycle.BACKWARD};
   private static final LongAdder TREES = new LongAdder();
   private static final LongAdder CHECKED = new LongAdder();
   private static volatile boolean off;

   private TreeShapes() {
   }

   private static boolean on() {
      return !off && Config.FAST_TREES.get();
   }

   private static boolean checkNow() {
      return CHECK_EVERY == 1 || ThreadLocalRandom.current().nextInt(CHECK_EVERY) == 0;
   }

   private static void wrong(String what, BlockPos pos) {
      if (!off) {
         off = true;
         WorldgenAccelerator.LOG.warn("WGA trees: {} near {} are not as the game's own; off, the game works them out again", what, pos);
      }
   }

   /**
    * Whether every block of the box is one the feature may write: in the chunks next to its own. The game refuses the
    * others (its "setBlock in a far chunk" errors), so a tree that reaches them is the game's.
    */
   private static boolean writable(LevelAccessor level, BoundingBox box) {
      if (!(level instanceof WorldGenRegion region)) {
         return false;
      }

      int x = Mc.x(region.getCenter());
      int z = Mc.z(region.getCenter());
      ChunkAccess own = region.getChunk(x, z);
      return !own.isUpgrading() && box.minX() >> 4 >= x - 1 && box.maxX() >> 4 <= x + 1 && box.minZ() >> 4 >= z - 1 && box.maxZ() >> 4 <= z + 1;
   }

   /** TreeFeature.updateLeaves. */
   public static DiscreteVoxelShape leaves(LevelAccessor level, BoundingBox box, Set<BlockPos> logs, Set<BlockPos> decorations, Set<BlockPos> roots,
         Supplier<DiscreteVoxelShape> game) {
      if (!on() || !DirectReads.of(level) || (long)box.getXSpan() * box.getYSpan() * box.getZSpan() > MOST || !writable(level, box)) {
         return game.get();
      }

      Box tree = new Box(level, box);
      DiscreteVoxelShape shape = tree.walk(logs, decorations, roots);
      TREES.increment();
      if (!checkNow()) {
         tree.write();
         return shape;
      }

      // Nothing is written yet: the game's own walk, then both compared.
      DiscreteVoxelShape real = game.get();
      CHECKED.increment();
      BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
      for (int x = 0; x < tree.sx; x++) {
         for (int y = 0; y < tree.sy; y++) {
            for (int z = 0; z < tree.sz; z++) {
               BlockState state = tree.states[tree.cell(x, y, z)];
               at.set(box.minX() + x, box.minY() + y, box.minZ() + z);
               if (real.isFull(x, y, z) != shape.isFull(x, y, z) || state != null && state != level.getBlockState(at)) {
                  wrong("a tree's leaves", at.immutable());
                  return real;
               }
            }
         }
      }

      return real;
   }

   /** The blocks of a tree's box, read once. */
   private static final class Box {
      final LevelAccessor level;
      final BoundingBox box;
      final int sx;
      final int sy;
      final int sz;
      final BlockState[] states;
      /** What getOptionalDistanceAt gives for a cell read, -1 for none; the last state asked is kept. */
      private BlockState lastState;
      private int lastDistance;
      /** The cells whose state the walk changed (some twice). */
      private final List<BlockPos> changed = new ArrayList<>();
      private final int chunkX;
      private final int chunkZ;
      private final int chunksX;
      private final ChunkAccess[] chunks;
      private final BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();

      Box(LevelAccessor level, BoundingBox box) {
         this.level = level;
         this.box = box;
         this.sx = box.getXSpan();
         this.sy = box.getYSpan();
         this.sz = box.getZSpan();
         this.states = new BlockState[this.sx * this.sy * this.sz];
         this.chunkX = box.minX() >> 4;
         this.chunkZ = box.minZ() >> 4;
         this.chunksX = (box.maxX() >> 4) - this.chunkX + 1;
         this.chunks = new ChunkAccess[this.chunksX * ((box.maxZ() >> 4) - this.chunkZ + 1)];
      }

      int cell(int x, int y, int z) {
         return (x * this.sy + y) * this.sz + z;
      }

      /** The plain chunk in the making at a world column, or null: the level is asked. */
      private ChunkAccess chunk(int x, int z) {
         int i = ((z >> 4) - this.chunkZ) * this.chunksX + (x >> 4) - this.chunkX;
         ChunkAccess chunk = this.chunks[i];
         if (chunk == null) {
            chunk = this.level.getChunk(x >> 4, z >> 4, ChunkStatus.EMPTY, false);
            this.chunks[i] = chunk;
         }

         return RegionSections.fits(chunk) ? chunk : null;
      }

      private BlockState state(int cell, int x, int y, int z) {
         BlockState state = this.states[cell];
         if (state == null) {
            ChunkAccess chunk = this.chunk(x, z);
            state = chunk == null ? this.level.getBlockState(this.at.set(x, y, z))
               : RegionSections.block(chunk.getSections(), chunk.getSectionIndex(y), this.at.set(x, y, z));
            this.states[cell] = state;
         }

         return state;
      }

      private int distance(BlockState state) {
         if (state != this.lastState) {
            OptionalInt distance = LeavesBlock.getOptionalDistanceAt(state);
            this.lastState = state;
            this.lastDistance = distance.isEmpty() ? -1 : distance.getAsInt();
         }

         return this.lastDistance;
      }

      DiscreteVoxelShape walk(Set<BlockPos> logs, Set<BlockPos> decorations, Set<BlockPos> roots) {
         DiscreteVoxelShape shape = new BitSetDiscreteVoxelShape(this.sx, this.sy, this.sz);
         int x0 = this.box.minX();
         int y0 = this.box.minY();
         int z0 = this.box.minZ();
         List<Set<BlockPos>> byDistance = new ArrayList<>(7);
         for (int i = 0; i < 7; i++) {
            byDistance.add(new HashSet<>());
         }

         for (Collection<BlockPos> some : List.of(decorations, roots)) {
            for (BlockPos pos : some) {
               if (this.box.isInside(pos)) {
                  shape.fill(pos.getX() - x0, pos.getY() - y0, pos.getZ() - z0);
               }
            }
         }

         byDistance.get(0).addAll(logs);
         int now = 0;
         while (now < 7) {
            Set<BlockPos> next = byDistance.get(now);
            if (next.isEmpty()) {
               now++;
               continue;
            }

            Iterator<BlockPos> first = next.iterator();
            BlockPos pos = first.next();
            first.remove();
            if (!this.box.isInside(pos)) {
               continue;
            }

            int x = pos.getX() - x0;
            int y = pos.getY() - y0;
            int z = pos.getZ() - z0;
            if (now != 0) {
               int cell = this.cell(x, y, z);
               BlockState was = this.state(cell, pos.getX(), pos.getY(), pos.getZ());
               BlockState is = was.setValue(BlockStateProperties.DISTANCE, now);
               if (is != was) {
                  this.states[cell] = is;
                  this.changed.add(pos);
               }
            }

            shape.fill(x, y, z);
            for (Direction direction : DIRECTIONS) {
               int nx = x + direction.getStepX();
               int ny = y + direction.getStepY();
               int nz = z + direction.getStepZ();
               if (nx < 0 || ny < 0 || nz < 0 || nx >= this.sx || ny >= this.sy || nz >= this.sz || shape.isFull(nx, ny, nz)) {
                  continue;
               }

               int distance = this.distance(this.state(this.cell(nx, ny, nz), x0 + nx, y0 + ny, z0 + nz));
               if (distance >= 0) {
                  int reached = Math.min(distance, now + 1);
                  if (reached < 7) {
                     byDistance.get(reached).add(new BlockPos(x0 + nx, y0 + ny, z0 + nz));
                     now = Math.min(now, reached);
                  }
               }
            }
         }

         return shape;
      }

      /** Writes the leaves whose distance changed. */
      void write() {
         for (BlockPos pos : this.changed) {
            BlockState state = this.states[this.cell(pos.getX() - this.box.minX(), pos.getY() - this.box.minY(), pos.getZ() - this.box.minZ())];
            ChunkAccess chunk = state.getBlock() instanceof LeavesBlock ? this.chunk(pos.getX(), pos.getZ()) : null;
            int index = chunk == null ? -1 : chunk.getSectionIndex(pos.getY());
            LevelChunkSection[] sections = chunk == null ? null : chunk.getSections();
            if (index >= 0 && index < sections.length) {
               sections[index].setBlockState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15, state);
            } else {
               this.level.setBlock(pos, state, 19);
            }
         }
      }
   }

   /** DiscreteVoxelShape.forAllFaces, its faces in its order. */
   public static void faces(DiscreteVoxelShape shape, DiscreteVoxelShape.IntFaceConsumer to) {
      int sx = shape.getSize(Direction.Axis.X);
      int sy = shape.getSize(Direction.Axis.Y);
      int sz = shape.getSize(Direction.Axis.Z);
      if (!on() || sx > 62 || sy > 62 || sz > 62 || sx <= 0 || sy <= 0 || sz <= 0) {
         shape.forAllFaces(to);
         return;
      }

      // The box's rows along each axis, a bit a block.
      long[] alongX = new long[sy * sz];
      long[] alongY = new long[sx * sz];
      long[] alongZ = new long[sx * sy];
      for (int x = 0; x < sx; x++) {
         for (int y = 0; y < sy; y++) {
            long row = 0L;
            for (int z = 0; z < sz; z++) {
               if (shape.isFull(x, y, z)) {
                  row |= 1L << z;
                  alongX[y * sz + z] |= 1L << x;
                  alongY[x * sz + z] |= 1L << y;
               }
            }

            alongZ[x * sy + y] = row;
         }
      }

      if (checkNow()) {
         check(shape, alongX, alongY, alongZ, sx, sy, sz);
         shape.forAllFaces(to);
         return;
      }

      walkFaces(alongX, alongY, alongZ, sx, sy, sz, to);
   }

   private static void walkFaces(long[] alongX, long[] alongY, long[] alongZ, int sx, int sy, int sz, DiscreteVoxelShape.IntFaceConsumer to) {
      for (AxisCycle transform : CYCLES) {
         AxisCycle back = transform.inverse();
         Direction.Axis along = back.cycle(Direction.Axis.Z);
         // The outer loop's axis and the next one's, as forAllAxisFaces takes them.
         Direction.Axis outer = back.cycle(Direction.Axis.X);
         Direction.Axis inner = back.cycle(Direction.Axis.Y);
         int outers = outer.choose(sx, sy, sz);
         int inners = inner.choose(sx, sy, sz);
         Direction negative = Direction.fromAxisAndDirection(along, Direction.AxisDirection.NEGATIVE);
         Direction positive = Direction.fromAxisAndDirection(along, Direction.AxisDirection.POSITIVE);
         for (int a = 0; a < outers; a++) {
            for (int b = 0; b < inners; b++) {
               int x = outer == Direction.Axis.X ? a : inner == Direction.Axis.X ? b : 0;
               int y = outer == Direction.Axis.Y ? a : inner == Direction.Axis.Y ? b : 0;
               int z = outer == Direction.Axis.Z ? a : inner == Direction.Axis.Z ? b : 0;
               long row = along == Direction.Axis.X ? alongX[y * sz + z] : along == Direction.Axis.Y ? alongY[x * sz + z] : alongZ[x * sy + y];
               for (long turns = row ^ row << 1; turns != 0L; turns &= turns - 1L) {
                  int c = Long.numberOfTrailingZeros(turns);
                  boolean starts = (row >> c & 1L) != 0L;
                  int at = starts ? c : c - 1;
                  to.consume(starts ? negative : positive, along == Direction.Axis.X ? at : x, along == Direction.Axis.Y ? at : y,
                     along == Direction.Axis.Z ? at : z);
               }
            }
         }
      }
   }

   private static void check(DiscreteVoxelShape shape, long[] alongX, long[] alongY, long[] alongZ, int sx, int sy, int sz) {
      CHECKED.increment();
      List<String> game = new ArrayList<>();
      List<String> ours = new ArrayList<>();
      shape.forAllFaces((direction, x, y, z) -> game.add(direction + " " + x + " " + y + " " + z));
      walkFaces(alongX, alongY, alongZ, sx, sy, sz, (direction, x, y, z) -> ours.add(direction + " " + x + " " + y + " " + z));
      if (!game.equals(ours)) {
         wrong("an outline's faces", BlockPos.ZERO);
      }
   }

   public static boolean used() {
      return TREES.sum() > 0L;
   }

   public static String summary() {
      return String.format(Locale.ROOT, "WGA trees: %,d trees' leaves and outlines, checked %,d%s", TREES.sum(), CHECKED.sum(),
         off ? " (one differed: off)" : ": IDENTICAL");
   }
}
