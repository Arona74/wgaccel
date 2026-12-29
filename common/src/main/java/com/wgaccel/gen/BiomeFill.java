package com.wgaccel.gen;

import com.wgaccel.Config;
import com.wgaccel.WorldgenAccelerator;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.HashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.core.Holder;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;

/**
 * One chunk's biome fill (made thread-local between {@link #begin} and {@link #end}): the region identities it samples
 * (measuring), and exact column/cell memos for FreeTerraForged's biome selection & decoration (config {@code fasterBiomeChoice}):
 *
 * <ul>
 *   <li>Column biome: from just under the surface up (~75% of a chunk's cells) a column has one biome, chosen once
 *       ({@link com.wgaccel.ftf.ColumnBiomes}, FreeTerraForged 1.0.0060 and later).</li>
 *   <li>Column underground background biome memo: in underground cells ({@code target.depth() > 0L}), {@code Layout.background}
 *       contains only surface biomes ({@code maxDepth <= 0}), so {@code background.findValue(target)} depends only on
 *       the column's 5 horizontal parameters. Memoizing per column reduces 850 background R-tree searches/chunk to <= 16.</li>
 *   <li>Terrain per column: read once per quart column instead of once per vertical cell.</li>
 * </ul>
 */
public final class BiomeFill {
   public static final LongAdder CHUNKS = new LongAdder();
   public static final LongAdder IDENTITIES = new LongAdder();
   public static final LongAdder DISTINCT = new LongAdder();
   public static final LongAdder ROLE_HITS = new LongAdder();
   public static final LongAdder ROLE_MISSES = new LongAdder();
   public static final LongAdder COVERAGE_HITS = new LongAdder();
   public static final LongAdder STAGE_HITS = new LongAdder();
   public static final LongAdder SKY_HITS = new LongAdder();
   public static final LongAdder CHECKS = new LongAdder();
   public static final LongAdder MISMATCHES = new LongAdder();
   private static final AtomicInteger WARNINGS = new AtomicInteger();
   private static final int CHECK_EVERY = 64;
   /** Testing: every reused answer is compared with the normal one. */
   private static final boolean CHECK_ALL = Boolean.getBoolean("wgaccel.checkAllBiomes");
   private static final java.util.concurrent.atomic.AtomicLong CELL_SAMPLE_TURN = new java.util.concurrent.atomic.AtomicLong();
   private static final ThreadLocal<State> STATE = ThreadLocal.withInitial(State::new);

   private BiomeFill() {
   }

   public static void begin(Object random, boolean plain) {
      State state = STATE.get();
      state.seen.clear();
      state.terrain.clear();
      state.lookup = null;
      state.roleLookup = null;
      java.util.Arrays.fill(state.roleHas, false);
      state.roleSubmergedLookup = null;
      state.roleSubmergedWaterLevel = Float.NaN;
      java.util.Arrays.fill(state.roleSubmergedHas, false);
      state.nonRiverBiome = null;
      state.riverBiome = null;
      state.oceanBiome = null;
      state.notOceanBiome = null;
      state.baseBiomeCandidate = null;
      state.spatialPlan = null;
      java.util.Arrays.fill(state.roleLastIn, null);
      java.util.Arrays.fill(state.roleLastOut, null);
      java.util.Arrays.fill(state.skyBiome, null);
      java.util.Arrays.fill(state.bgHas, false);
      java.util.Arrays.fill(state.bgBiome, null);
      java.util.Arrays.fill(state.bgLeaf, null);
      java.util.Arrays.fill(state.bgOtherLast, null);
      state.bgList = null;
      state.bgCheckedList = null;
      state.bgCheckedUniform = false;
      state.bgCheckedLastResult = null;
      state.coverageValid = false;
      state.stageChoices.clear();
      state.memo = Config.FASTER_BIOME_CHOICE.getAsBoolean();
      state.skyOn = plain && state.memo && com.wgaccel.ftf.FtfVersion.OWN_LOOPS && com.wgaccel.ftf.ColumnBiomes.flatClimate(random);
      state.timeCells = (CELL_SAMPLE_TURN.getAndIncrement() & 15L) == 0L;
      state.active = true;
   }

   public static State state() {
      return STATE.get();
   }

   /** True on 1 in 16 biome chunk fills so per-cell System.nanoTime() telemetry adds minimal overhead. */
   public static boolean timingCells() {
      return STATE.get().timeCells;
   }

   public static void end() {
      State state = STATE.get();
      state.active = false;
      state.skyOn = false;
      state.skySampler = null;
      state.providerClimate = null;
      state.timeCells = false;
      state.terrain.clear();
      state.lookup = null;
      state.roleLookup = null;
      java.util.Arrays.fill(state.roleHas, false);
      state.roleSubmergedLookup = null;
      state.roleSubmergedWaterLevel = Float.NaN;
      java.util.Arrays.fill(state.roleSubmergedHas, false);
      state.nonRiverBiome = null;
      state.riverBiome = null;
      state.oceanBiome = null;
      state.notOceanBiome = null;
      state.baseBiomeCandidate = null;
      state.spatialPlan = null;
      java.util.Arrays.fill(state.roleLastIn, null);
      java.util.Arrays.fill(state.roleLastOut, null);
      java.util.Arrays.fill(state.skyBiome, null);
      java.util.Arrays.fill(state.bgHas, false);
      java.util.Arrays.fill(state.bgBiome, null);
      java.util.Arrays.fill(state.bgLeaf, null);
      java.util.Arrays.fill(state.bgOtherLast, null);
      state.bgList = null;
      state.bgCheckedList = null;
      state.bgCheckedUniform = false;
      state.bgCheckedLastResult = null;
      state.coverageValid = false;
      state.stageChoices.clear();
      CHUNKS.increment();
      DISTINCT.add(state.seen.size());
   }

   public static void identity(int quartX, int quartY, int quartZ) {
      IDENTITIES.increment();
      State state = STATE.get();
      if (state.active) {
         state.seen.add((quartX & 0x1FFFFFL) | (quartY & 0x1FFFFFL) << 21 | (quartZ & 0x1FFFFFL) << 42);
      }
   }

   /** The state of this thread's fill when the memos may be used, else null. */
   public static State memo() {
      State state = STATE.get();
      return state.active && state.memo ? state : null;
   }

   public static void checked(boolean same, String what) {
      CHECKS.increment();
      if (!same) {
         MISMATCHES.increment();
         if (WARNINGS.incrementAndGet() <= 20) {
            WorldgenAccelerator.LOG.warn("WGA faster biome choice: a reused {} differs from the normal one; please report", what);
         }
      }
   }

   public static final class State {
      public boolean active;
      public boolean memo;
      public boolean timeCells;
      final ClimateColumns.State climate = new ClimateColumns.State();
      final LongOpenHashSet seen = new LongOpenHashSet();
      final Long2ObjectOpenHashMap<Object> terrain = new Long2ObjectOpenHashMap<>();
      Object lookup;
      Object roleLookup;
      public final long[] roleKeys = new long[16];
      public final boolean[] roleHas = new boolean[16];
      public final Object[] roleTerrain = new Object[16];
      public final float[] roleWater = new float[16];
      public final float[] roleHeight = new float[16];
      public Object roleCell;
      Object roleSubmergedLookup;
      float roleSubmergedWaterLevel = Float.NaN;
      public final long[] roleSubmergedKeys = new long[16];
      public final boolean[] roleSubmergedHas = new boolean[16];
      public final boolean[] roleSubmerged = new boolean[16];
      Object nonRiverBiome;
      Object riverBiome;
      Object oceanBiome;
      Object notOceanBiome;
      public Holder<Biome> baseBiomeCandidate;
      public boolean baseBiomeFallback;
      public int currentQuartX;
      public int currentQuartZ;
      public Object spatialPlan;
      public long spatialCellX = Long.MIN_VALUE;
      public long spatialCellZ = Long.MIN_VALUE;
      public Object spatialCached;
      public final Object[] roleLastIn = new Object[16];
      public final Object[] roleLastOut = new Object[16];
      public final Object[] roleLastCandidates = new Object[16];
      public final long[] roleLastDepth = new long[16];

      /**
       * FreeTerraForged worlds: each column's biome from its lowest cell just under the surface up ({@link com.wgaccel.ftf.ColumnBiomes}),
       * and that cell's height. The fill goes up each column, so the cells above it take the same biome.
       */
      public boolean skyOn;
      Object providerClimate;
      final boolean[] providerHas = new boolean[16];
      final long[] providerColumn = new long[16];
      public final long[] providerCells = new long[16];
      Object skySampler;
      final long[] skyColumn = new long[16];
      final int[] skyFrom = new int[16];
      final Object[] skyBiome = new Object[16];

      /** Column background surface biome cache for cave columns where isCaveCandidate(baseBiome) is true. */
      public boolean bgDisabled;
      public Object bgList;
      public Object bgCheckedList;
      public boolean bgCheckedUniform;
      public ThreadLocal<Object> bgCheckedLastResult;
      public final boolean[] bgHas = new boolean[16];
      public final long[] bgColKey = new long[16];
      public final long[] bgT = new long[16];
      public final long[] bgH = new long[16];
      public final long[] bgC = new long[16];
      public final long[] bgE = new long[16];
      public final long[] bgW = new long[16];
      public final Object[] bgBiome = new Object[16];
      public final Object[] bgLeaf = new Object[16];
      public final Object[] bgOtherLast = new Object[16];

      boolean coverageValid;
      Object coverageSampler;
      Object coverageTarget;
      int coverageX;
      int coverageY;
      int coverageZ;
      float coverage;
      long reuses;
      final HashMap<StageKey, Object> stageChoices = new HashMap<>();

      /** The slot of a provider cell already worked out for this column (one per column, asked again at every height), or -1. */
      public int providerCell(Object climate, int blockX, int blockZ) {
         int slot = (blockX >> 2 & 3) << 2 | blockZ >> 2 & 3;
         return climate == this.providerClimate && this.providerHas[slot] && this.providerColumn[slot] == columnKey(blockX, blockZ) ? slot : -1;
      }

      public void rememberProviderCell(Object climate, int blockX, int blockZ, long cell) {
         if (climate != this.providerClimate) {
            java.util.Arrays.fill(this.providerHas, false);
            this.providerClimate = climate;
         }

         int slot = (blockX >> 2 & 3) << 2 | blockZ >> 2 & 3;
         this.providerHas[slot] = true;
         this.providerColumn[slot] = columnKey(blockX, blockZ);
         this.providerCells[slot] = cell;
      }

      /** The column's biome for this cell when it is known, else null. */
      @SuppressWarnings("unchecked")
      public Holder<Biome> sky(Object sampler, int quartX, int quartY, int quartZ) {
         int slot = (quartX & 3) << 2 | quartZ & 3;
         return this.skyBiome[slot] != null && sampler == this.skySampler && quartY >= this.skyFrom[slot] && this.skyColumn[slot] == columnKey(quartX, quartZ)
            ? (Holder<Biome>)this.skyBiome[slot] : null;
      }

      public void rememberSky(Object sampler, int quartX, int quartY, int quartZ, Holder<Biome> biome) {
         if (sampler != this.skySampler) {
            java.util.Arrays.fill(this.skyBiome, null);
            this.skySampler = sampler;
         }

         int slot = (quartX & 3) << 2 | quartZ & 3;
         if (this.skyBiome[slot] == null) {
            this.skyColumn[slot] = columnKey(quartX, quartZ);
            this.skyFrom[slot] = quartY;
            this.skyBiome[slot] = biome;
         }
      }

      public boolean bgCached(Object list, int slot, int quartX, int quartZ, net.minecraft.world.level.biome.Climate.TargetPoint target, Object last) {
         return list == this.bgList && this.bgHas[slot] && this.bgColKey[slot] == columnKey(quartX, quartZ)
            && this.bgT[slot] == target.temperature()
            && this.bgH[slot] == target.humidity()
            && this.bgC[slot] == target.continentalness()
            && this.bgE[slot] == target.erosion()
            && this.bgW[slot] == target.weirdness()
            && (last == this.bgLeaf[slot] || last == this.bgOtherLast[slot]);
      }

      public void rememberBg(Object list, int slot, int quartX, int quartZ, net.minecraft.world.level.biome.Climate.TargetPoint target,
            Object biome, Object beforeLast, Object afterLeaf) {
         if (list != this.bgList) {
            java.util.Arrays.fill(this.bgHas, false);
            java.util.Arrays.fill(this.bgLeaf, null);
            java.util.Arrays.fill(this.bgOtherLast, null);
            this.bgList = list;
         }
         if (biome != null && afterLeaf != null) {
            long key = columnKey(quartX, quartZ);
            long t = target.temperature(), h = target.humidity(), c = target.continentalness(), e = target.erosion(), w = target.weirdness();
            if (this.bgHas[slot] && this.bgColKey[slot] == key
                  && this.bgT[slot] == t && this.bgH[slot] == h && this.bgC[slot] == c && this.bgE[slot] == e && this.bgW[slot] == w
                  && this.bgBiome[slot] == biome && this.bgLeaf[slot] == afterLeaf) {
               if (beforeLast != afterLeaf) {
                  this.bgOtherLast[slot] = beforeLast;
               }
               return;
            }
            this.bgHas[slot] = true;
            this.bgColKey[slot] = key;
            this.bgT[slot] = t;
            this.bgH[slot] = h;
            this.bgC[slot] = c;
            this.bgE[slot] = e;
            this.bgW[slot] = w;
            this.bgBiome[slot] = biome;
            this.bgLeaf[slot] = afterLeaf;
            this.bgOtherLast[slot] = beforeLast;
         }
      }

      public Object stageChoice(Object stage, Object target, long regionKey, float climateInfluence) {
         return this.stageChoices.get(new StageKey(stage, target, regionKey, Float.floatToRawIntBits(climateInfluence)));
      }

      public void rememberStageChoice(Object stage, Object target, long regionKey, float climateInfluence, Object value) {
         if (value != null) {
            this.stageChoices.put(new StageKey(stage, target, regionKey, Float.floatToRawIntBits(climateInfluence)), value);
         }
      }

      public boolean checkNow() {
         return ++this.reuses % CHECK_EVERY == 0L || CHECK_ALL;
      }

      public Object terrain(Object lookup, int blockX, int blockZ) {
         return lookup == this.lookup ? this.terrain.get(columnKey(blockX, blockZ)) : null;
      }

      public void rememberTerrain(Object lookup, int blockX, int blockZ, Object terrain) {
         if (lookup != this.lookup) {
            this.terrain.clear();
            this.lookup = lookup;
         }

         this.terrain.put(columnKey(blockX, blockZ), terrain);
      }

      public boolean roleCached(Object lookup, int slot, int blockX, int blockZ) {
         return lookup == this.roleLookup && this.roleHas[slot] && this.roleKeys[slot] == columnKey(blockX, blockZ);
      }

      public void rememberRoleCell(Object lookup, int slot, int blockX, int blockZ, Object terrain, float water, float height) {
         if (lookup != this.roleLookup) {
            java.util.Arrays.fill(this.roleHas, false);
            this.roleLookup = lookup;
         }

         this.roleKeys[slot] = columnKey(blockX, blockZ);
         this.roleTerrain[slot] = terrain;
         this.roleWater[slot] = water;
         this.roleHeight[slot] = height;
         this.roleHas[slot] = true;
      }

      public boolean roleSubmergedCached(Object lookup, float waterLevel, int slot, int blockX, int blockZ) {
         return lookup == this.roleSubmergedLookup
            && Float.compare(this.roleSubmergedWaterLevel, waterLevel) == 0
            && this.roleSubmergedHas[slot]
            && this.roleSubmergedKeys[slot] == columnKey(blockX, blockZ);
      }

      public void rememberRoleSubmerged(Object lookup, float waterLevel, int slot, int blockX, int blockZ, boolean submerged) {
         if (lookup != this.roleSubmergedLookup || Float.compare(this.roleSubmergedWaterLevel, waterLevel) != 0) {
            java.util.Arrays.fill(this.roleSubmergedHas, false);
            java.util.Arrays.fill(this.roleLastIn, null);
            java.util.Arrays.fill(this.roleLastOut, null);
            java.util.Arrays.fill(this.roleLastCandidates, null);
            this.roleSubmergedLookup = lookup;
            this.roleSubmergedWaterLevel = waterLevel;
         }

         this.roleLastIn[slot] = null;
         this.roleLastOut[slot] = null;
         this.roleLastCandidates[slot] = null;
         this.roleSubmergedKeys[slot] = columnKey(blockX, blockZ);
         this.roleSubmerged[slot] = submerged;
         this.roleSubmergedHas[slot] = true;
      }

      public boolean isNonRiver(Holder<Biome> resolved) {
         if (resolved == this.nonRiverBiome) {
            return true;
         }
         if (resolved == this.riverBiome || resolved == null) {
            return false;
         }
         if (!resolved.is(BiomeTags.IS_RIVER)) {
            this.nonRiverBiome = resolved;
            return true;
         }
         this.riverBiome = resolved;
         return false;
      }

      /**
       * TerrainBiomeRoleSelection.isOceanBiome (FreeTerraForged 1.0.0046: an ocean cell touching dry shore takes the shore's
       * biome); always false before it, where the roles leave ocean biomes alone.
       */
      public boolean isCoastalOcean(Holder<Biome> resolved) {
         if (!com.wgaccel.ftf.FtfVersion.COASTAL_BIOMES || resolved == null || resolved == this.notOceanBiome) {
            return false;
         }
         if (resolved == this.oceanBiome) {
            return true;
         }
         if (resolved.is(BiomeTags.IS_OCEAN) || resolved.unwrapKey().map(key -> com.wgaccel.platform.Mc.path(key).contains("ocean")).orElse(false)) {
            this.oceanBiome = resolved;
            return true;
         }
         this.notOceanBiome = resolved;
         return false;
      }

      public boolean coverageMatches(Object sampler, Object target, int quartX, int quartY, int quartZ) {
         return this.coverageValid && sampler == this.coverageSampler && target == this.coverageTarget && quartX == this.coverageX
            && quartY == this.coverageY && quartZ == this.coverageZ;
      }

      public float coverage() {
         return this.coverage;
      }

      public void rememberCoverage(Object sampler, Object target, int quartX, int quartY, int quartZ, float coverage) {
         this.coverageValid = true;
         this.coverageSampler = sampler;
         this.coverageTarget = target;
         this.coverageX = quartX;
         this.coverageY = quartY;
         this.coverageZ = quartZ;
         this.coverage = coverage;
      }

      private static long columnKey(int x, int z) {
         return (long)x << 32 | z & 0xFFFFFFFFL;
      }
   }

   private record StageKey(Object stage, Object target, long regionKey, int climateInfluenceBits) {
      @Override
      public boolean equals(Object other) {
         return other instanceof StageKey key && key.stage == this.stage && key.regionKey == this.regionKey
            && key.climateInfluenceBits == this.climateInfluenceBits && key.target.equals(this.target);
      }

      @Override
      public int hashCode() {
         return (System.identityHashCode(this.stage) * 31 + this.target.hashCode()) * 31 + Long.hashCode(this.regionKey) * 31 + this.climateInfluenceBits;
      }
   }
}
