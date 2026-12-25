package com.wgaccel.gen;

import com.farcr.nomansland.common.world.InterpolatedNoiseField;
import com.farcr.nomansland.common.world.orevein.OreVeinSystem;
import com.farcr.nomansland.common.world.orevein.OreVeinType;
import com.wgaccel.Config;
import com.wgaccel.mixin.access.StateTestingPredicateAccessor;
import com.wgaccel.platform.Platform;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.blockpredicates.BlockPredicate;
import net.minecraft.world.level.levelgen.blockpredicates.StateTestingPredicate;
import net.minecraft.world.level.levelgen.feature.stateproviders.BlockStateProvider;

/**
 * No Man's Land 1.6.5's ore veins (OreVeinSystem.fillColumnForVein), a column at a time. Its alchemist ruins and bell
 * sanctuaries put a vein in every 16 blocks of the whole structure, up to 64 blocks wide each, so in the chunks they
 * touch some 20 veins go through the same column, and every one reads its blocks, interpolates three noises a block
 * and works out its strata noise anew (70 ms a chunk). Here a column's blocks, vein noises and strata are worked out
 * once, when first needed, and shared by its veins; the noises only for blocks the vein may replace. The random draws
 * are the mod's, in its order, so are the blocks (config {@code fastLayerPlacement}).
 *
 * Every 256th chunk is also filled by the mod's own code and compared block by block; a difference turns this off.
 */
public final class VeinColumns {
   /** Strata provider's layer at a place (its noise) and that layer's block: StrataStateProvider.getState in two halves. */
   public interface Strata {
      int wgaccel$layer(BlockPos pos);

      BlockState wgaccel$at(int layer, RandomSource random, BlockPos pos);
   }

   private static final FastCheck CHECK = new FastCheck("fast No Man's Land vein columns", Integer.getInteger("wgaccel.veinCheckEvery", 256));
   private static final boolean KNOWN = Platform.get().modAtLeast("nomansland", "1.6.5");
   private static final ThreadLocal<VeinColumns> CURRENT = ThreadLocal.withInitial(VeinColumns::new);
   private static final int STRATA = 8;

   private boolean active;
   private int column = -1;
   /** Marks the values of the column in work: another column needs no clearing. */
   private int stamp;
   private BlockState[] states = new BlockState[0];
   private int[] stateMade;
   private double[] ridge;
   private int[] ridgeMade;
   private double[] gap;
   private int[] gapMade;
   private final Object[] strata = new Object[STRATA];
   private final int[][] layers = new int[STRATA][];
   private final int[][] layerMade = new int[STRATA][];
   private OreVeinType testedType;
   private BlockState testedState;
   private boolean tested;

   private VeinColumns() {
   }

   /** The mod's OreVeinSystem.fill, with the veins' columns going through {@link #column}. */
   public static void fill(ChunkAccess chunk, Runnable original) {
      if (!KNOWN || !CHECK.on() || !Config.FAST_LAYER_PLACEMENT.getAsBoolean()) {
         original.run();
         return;
      }

      VeinColumns columns = CURRENT.get();
      if (!CHECK.sample()) {
         columns.run(chunk, original);
         return;
      }

      BlockState[] before = blocks(chunk);
      columns.run(chunk, original);
      BlockState[] fast = blocks(chunk);
      restore(chunk, before, fast);
      original.run();
      BlockState[] real = blocks(chunk);
      int at = 0;
      while (at < real.length && real[at] == fast[at]) {
         at++;
      }

      boolean same = at == real.length;
      CHECK.sameValue(same ? null : fast[at], same ? null : real[at], same ? chunk.getPos() : chunk.getPos() + " block " + at);
   }

   private void run(ChunkAccess chunk, Runnable original) {
      int height = chunk.getHeight();
      if (this.states.length != height) {
         this.states = new BlockState[height];
         this.stateMade = new int[height];
         this.ridge = new double[height];
         this.ridgeMade = new int[height];
         this.gap = new double[height];
         this.gapMade = new int[height];
         for (int i = 0; i < STRATA; i++) {
            this.layers[i] = new int[height];
            this.layerMade[i] = new int[height];
         }

         this.stamp = 0;
      }

      this.column = -1;
      this.active = true;
      try {
         original.run();
      } finally {
         this.active = false;
         // Nothing of a closed world is kept.
         this.testedType = null;
         java.util.Arrays.fill(this.strata, null);
      }
   }

   /** One vein in one column, the mod's fillColumnForVein; false: not done here, the mod's own must run. */
   public static boolean column(OreVeinSystem.OreVeinInstance vein, int localX, int localZ, int worldX, int worldZ, int chunkMinY, BlockPos.MutableBlockPos pos,
         InterpolatedNoiseField a, InterpolatedNoiseField b, InterpolatedNoiseField gaps, ChunkAccess chunk, RandomSource random) {
      VeinColumns columns = CURRENT.get();
      return columns.active && columns.fill(vein, localX, localZ, worldX, worldZ, chunkMinY, pos, a, b, gaps, chunk, random);
   }

   private boolean fill(OreVeinSystem.OreVeinInstance vein, int localX, int localZ, int worldX, int worldZ, int chunkMinY, BlockPos.MutableBlockPos pos,
         InterpolatedNoiseField a, InterpolatedNoiseField b, InterpolatedNoiseField gaps, ChunkAccess chunk, RandomSource random) {
      double distanceSquared = Mth.lengthSquared(worldX - vein.x(), worldZ - vein.z());
      if (distanceSquared > vein.radiusSquared()) {
         return true;
      }

      OreVeinType type = vein.type();
      BlockPredicate condition = type.targetCondition();
      if (!(condition instanceof StateTestingPredicate) || !Vec3i.ZERO.equals(((StateTestingPredicateAccessor)condition).wgaccel$offset())) {
         // The mod writes to the column itself: what is known of its blocks is not to be used after that.
         this.column = -1;
         return false;
      }

      int key = localX << 4 | localZ;
      if (key != this.column) {
         this.column = key;
         this.stamp++;
      }

      StateTestingPredicateAccessor test = (StateTestingPredicateAccessor)condition;
      int now = this.stamp;
      double distance = Math.sqrt(distanceSquared);
      int minY = vein.minY();
      int maxY = vein.maxY();
      int low = Math.max(minY, chunkMinY + 1);
      int high = Math.min(chunk.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, localX, localZ), maxY);
      LevelChunkSection section = null;
      int sectionAt = Integer.MIN_VALUE;
      OreVeinType.OreBlockState filler = type.filler();
      OreVeinType.OreBlockState core = type.core();
      for (int y = high; y >= low; y--) {
         int localY = y - chunkMinY;
         BlockState state;
         if (this.stateMade[localY] == now) {
            state = this.states[localY];
         } else {
            int index = chunk.getSectionIndex(y);
            if (index != sectionAt) {
               section = chunk.getSection(index);
               sectionAt = index;
            }

            state = section.getBlockState(localX, y & 15, localZ);
            this.states[localY] = state;
            this.stateMade[localY] = now;
         }

         if (state.isAir()) {
            continue;
         }

         if (state != this.testedState || type != this.testedType) {
            this.tested = test.wgaccel$testState(state);
            this.testedState = state;
            this.testedType = type;
         }

         if (!this.tested || random.nextFloat() > filler.probability()) {
            continue;
         }

         if (this.ridgeMade[localY] != now) {
            this.ridge[localY] = Math.max(Math.abs(a.retrieve(localX, localY, localZ)), Math.abs(b.retrieve(localX, localY, localZ)));
            this.ridgeMade[localY] = now;
         }

         double ridgeNoise = this.ridge[localY];
         if (type.invert()) {
            ridgeNoise = 1.0 - ridgeNoise;
         }

         int yDist = Math.min(maxY - y, y - minY);
         int yDiff = maxY - minY;
         float veinRadius = vein.veinRadius();
         veinRadius = Mth.clampedMap(yDist, 0.0F, yDiff * 0.25F, 0.0F, veinRadius);
         veinRadius = (float)Mth.clampedMap(distance, vein.radius() * 0.75F, vein.radius(), veinRadius, 0.0);
         ridgeNoise = ridgeNoise * 64.0 - veinRadius;
         if (ridgeNoise >= random.triangle(0.0, filler.incoherence())) {
            continue;
         }

         if (this.gapMade[localY] != now) {
            this.gap[localY] = gaps.retrieve(localX, localY, localZ);
            this.gapMade[localY] = now;
         }

         pos.setY(y);
         boolean inCore = this.gap[localY] > -0.3F && random.nextFloat() <= core.probability()
            && -ridgeNoise >= random.triangle(veinRadius * 0.5, core.incoherence() * 0.5F);
         BlockState made = this.resolve(inCore ? core : filler, random, pos, localY, state);
         if (made != state) {
            int index = chunk.getSectionIndex(y);
            if (index != sectionAt) {
               section = chunk.getSection(index);
               sectionAt = index;
            }

            section.setBlockState(localX, y & 15, localZ, made, false);
            this.states[localY] = made;
         }
      }

      return true;
   }

   /** OreBlockState.resolve, a strata provider's layer worked out once per block of the column. */
   private BlockState resolve(OreVeinType.OreBlockState block, RandomSource random, BlockPos pos, int localY, BlockState current) {
      BlockStateProvider provider = block.stateProvider();
      BlockState made;
      int slot = provider instanceof Strata ? this.slot(provider) : -1;
      if (slot < 0) {
         made = com.wgaccel.platform.Mc.providedState(provider, random, pos);
      } else {
         Strata strata = (Strata)provider;
         if (this.layerMade[slot][localY] != this.stamp) {
            this.layers[slot][localY] = strata.wgaccel$layer(pos);
            this.layerMade[slot][localY] = this.stamp;
         }

         made = strata.wgaccel$at(this.layers[slot][localY], random, pos);
      }

      Map<Block, Block> mapping = block.replacements().get(made.getBlock());
      if (mapping == null) {
         return made;
      }

      Block target = mapping.get(current.getBlock());
      return target == null ? made : target.withPropertiesOf(current);
   }

   private int slot(Object provider) {
      for (int i = 0; i < STRATA; i++) {
         if (this.strata[i] == provider) {
            return i;
         }

         if (this.strata[i] == null) {
            this.strata[i] = provider;
            // Another provider's layers of this column, from an earlier fill, may bear the same mark.
            java.util.Arrays.fill(this.layerMade[i], 0);
            return i;
         }
      }

      return -1;
   }

   private static BlockState[] blocks(ChunkAccess chunk) {
      LevelChunkSection[] sections = chunk.getSections();
      BlockState[] all = new BlockState[sections.length << 12];
      for (int i = 0; i < all.length; i++) {
         all[i] = sections[i >> 12].getBlockState(i & 15, i >> 8 & 15, i >> 4 & 15);
      }

      return all;
   }

   private static void restore(ChunkAccess chunk, BlockState[] before, BlockState[] now) {
      LevelChunkSection[] sections = chunk.getSections();
      for (int i = 0; i < before.length; i++) {
         if (before[i] != now[i]) {
            sections[i >> 12].setBlockState(i & 15, i >> 8 & 15, i >> 4 & 15, before[i], false);
         }
      }
   }
}
