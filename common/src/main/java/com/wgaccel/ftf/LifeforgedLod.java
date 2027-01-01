package com.wgaccel.ftf;

import com.wgaccel.WorldgenAccelerator;
import com.wgaccel.platform.Platform;
import etcodehome.freeterraforged.world.worldgen.FTFRandomState;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ProtoChunk;

/**
 * Lifeforged (the Still Life x FreeTerraForged bridge, 6.0 and later) on the LOD columns, through its public BridgeHooks:
 * <ul>
 *   <li>at the head of FreeTerraForged's erodeColumn (the LOD scree, {@link FtfLodDecor#scree}): its snow caps (with their
 *       fade to bare rock) and its ground cover, which takes the column over from FTF's own erosion (talus, scree fields,
 *       risers, the regional rock on bare ground);</li>
 *   <li>at the start of the light step: its deep rock (rock_strata=deep: the regional rock through the land's body and
 *       under Still Life's geology skin), over the whole chunk once its columns are made.</li>
 * </ul>
 * Both run on a stand-in chunk holding the LOD columns' ground ({@link com.wgaccel.platform.Mc#columnChunk}: their
 * GROUND_DEPTH layers and the default block under them, a fluid block over wet ground, the stand-in's FreeTerraForged cells,
 * the columns' own biomes), and the columns are read back from it. Left out (FreeTerraForged's own erosion, without deep
 * rock, as before) for a bridge without these hooks (5.x: {@link StillLifeSnow}) or once a hook fails.
 *
 * <p>With voxySnowDepth (its near rings; far ones at ALL): its mountain snow (the whole chunk, at the end of the erosion
 * decorator: snow ground, bare rock, risers) and its natural snow layers (each column's depth from the real ground, in
 * place of FreeTerraForged's smoothing), on the same chunk filled across each column's stride block, through a stand-in
 * level reading that chunk's blocks ({@link #snowPasses}).
 *
 * <p>Its painted country (6.1 and later: terracotta bands in Still Life's painted deserts) too, in chunks near it, on the
 * chunk filled across each column's stride block ({@link Chunk#paint}).
 *
 * <p>Not followed: its shores pass, and deep rock on blocks the LOD terrain features set (they come after it in the LODs,
 * before it in the game).
 */
public final class LifeforgedLod {
   /** The ground under a column's layers the chunk holds: Lifeforged's deep rock reworks Still Life's skin 40 deep. */
   private static final int DEPTH = 40;
   /** The blocks a column's copies across its stride block get (its top: the snow passes look a few blocks down). */
   private static final int REPLICA_DEPTH = 8;
   private static final Method EROSION_PASS;
   private static final Method KEEP_SNOW;
   private static final Method GROUND_COVER;
   private static final Method BEGIN;
   private static final Method END;
   private static final Method DEEP_ROCK;
   private static final Method SET_CELLS;
   /** BridgeHooks.naturalSnowLayers(), mountainSnowChunk(level, origin), naturalSnow(level, origin, coverPlants, config). */
   private static final Method NATURAL_ON;
   private static final Method MOUNTAIN_SNOW;
   private static final Method NATURAL_SNOW;
   /** BridgeHooks.paintedChunk(level, origin), DeepRock.paintedNear(seed, x, z) (private): 6.1 and later, else null. */
   private static final Method PAINTED_CHUNK;
   private static final Method PAINTED_NEAR;
   private static volatile boolean paintBroken;
   private static volatile boolean broken;
   private static final ThreadLocal<Chunk> CURRENT = new ThreadLocal<>();

   private static final AtomicLong CHUNKS = new AtomicLong();
   private static final LongAdder COLUMNS = new LongAdder();
   private static final LongAdder COVERED = new LongAdder();
   private static final LongAdder SNOW_KEPT = new LongAdder();
   private static final LongAdder COVER_NANOS = new LongAdder();
   private static final LongAdder DEEP_NANOS = new LongAdder();
   private static final LongAdder CHANGED = new LongAdder();
   private static final LongAdder SNOW_NANOS = new LongAdder();
   private static final LongAdder SNOW_CHUNKS = new LongAdder();
   private static final LongAdder PAINTED_CHUNKS = new LongAdder();

   static {
      Method erosionPass = null;
      Method keepSnow = null;
      Method groundCover = null;
      Method begin = null;
      Method end = null;
      Method deepRock = null;
      Method setCells = null;
      Method naturalOn = null;
      Method mountainSnow = null;
      Method naturalSnow = null;
      Method paintedChunk = null;
      Method paintedNear = null;
      if (Platform.get().isModLoaded("stilllife_ftf_bridge") && Platform.get().isModLoaded("freeterraforged")) {
         try {
            Class<?> hooks = Class.forName("stilllife.ftfbridge.BridgeHooks", false, LifeforgedLod.class.getClassLoader());
            for (Method method : hooks.getMethods()) {
               int n = method.getParameterCount();
               switch (method.getName()) {
                  case "erosionPass" -> erosionPass = n == 3 ? method : erosionPass;
                  case "keepSnow" -> keepSnow = n == 6 ? method : keepSnow;
                  case "groundCover" -> groundCover = n == 7 ? method : groundCover;
                  case "groundCoverBegin" -> begin = n == 1 ? method : begin;
                  case "groundCoverEnd" -> end = n == 0 ? method : end;
                  case "deepRock" -> deepRock = n == 2 ? method : deepRock;
                  case "naturalSnowLayers" -> naturalOn = n == 0 ? method : naturalOn;
                  case "mountainSnowChunk" -> mountainSnow = n == 2 ? method : mountainSnow;
                  case "naturalSnow" -> naturalSnow = n == 4 ? method : naturalSnow;
                  case "paintedChunk" -> paintedChunk = n == 2 ? method : paintedChunk;
                  default -> {
                  }
               }
            }

            if (paintedChunk != null) {
               try {
                  paintedNear = Class.forName("stilllife.ftfbridge.DeepRock", false, LifeforgedLod.class.getClassLoader())
                     .getDeclaredMethod("paintedNear", long.class, int.class, int.class);
                  paintedNear.setAccessible(true);
               } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                  paintedNear = null;
                  WorldgenAccelerator.LOG.info("WGA LOD columns: Lifeforged's painted country not followed in the LODs ({})", failure.toString());
               }
            }

            if (erosionPass == null || keepSnow == null || groundCover == null || begin == null || end == null || deepRock == null) {
               // 5.x: package-private hooks, snow caps only (StillLifeSnow).
               throw new NoSuchMethodException("BridgeHooks: no public erosionPass / keepSnow / groundCover / deepRock (a bridge before 6.0)");
            }

            // IChunkCellsHolder.freeterraforged$setChunkCells (FreeTerraForged 1.0.0013 and later; the build compiles
            // against 1.0.0010's interface).
            Class<?> holder = Class.forName("etcodehome.freeterraforged.world.worldgen.IChunkCellsHolder", false, FTFRandomState.class.getClassLoader());
            setCells = holder.getMethod("freeterraforged$setChunkCells", Cell[].class);
            WorldgenAccelerator.LOG.info("WGA LOD columns: Lifeforged's ground cover, snow caps and deep rock followed in the LODs (its BridgeHooks)");
         } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            erosionPass = null;
            WorldgenAccelerator.LOG.info("WGA LOD columns: Lifeforged's ground cover and deep rock not followed in the LODs ({})", failure.toString());
         }
      }

      EROSION_PASS = erosionPass;
      KEEP_SNOW = keepSnow;
      GROUND_COVER = groundCover;
      BEGIN = begin;
      END = end;
      DEEP_ROCK = deepRock;
      SET_CELLS = setCells;
      PAINTED_CHUNK = paintedNear == null ? null : paintedChunk;
      PAINTED_NEAR = paintedNear;
      boolean snow = erosionPass != null && naturalOn != null && mountainSnow != null && naturalSnow != null;
      NATURAL_ON = snow ? naturalOn : null;
      MOUNTAIN_SNOW = snow ? mountainSnow : null;
      NATURAL_SNOW = snow ? naturalSnow : null;
   }

   private LifeforgedLod() {
   }

   /** StillLifeClimateBridge.exactly(Supplier): 6.1.3 and later, else null. */
   private static final Method EXACTLY = findBridge("exactly");
   /** StillLifeClimateBridge.withoutErosion(Supplier): 6.1.3 and later, else null. */
   private static final Method WITHOUT_EROSION = findBridge("withoutErosion");

   private static Method findBridge(String name) {
      if (!Platform.get().isModLoaded("stilllife_ftf_bridge")) {
         return null;
      }

      try {
         return Class.forName("stilllife.ftfbridge.StillLifeClimateBridge", false, LifeforgedLod.class.getClassLoader())
            .getMethod(name, java.util.function.Supplier.class);
      } catch (ReflectiveOperationException | LinkageError older) {
         return null;
      }
   }

   /**
    * Runs the work with Lifeforged's biomes as a generated chunk has them. From 6.1.3 it answers every biome question
    * outside a chunk's own biome step from the ground before erosion, which can differ at the edge of two biomes. Before
    * it (or without it) the work just runs.
    */
   public static void exactBiomes(Runnable work) {
      runIn(EXACTLY, work);
   }

   /**
    * Runs the work with Lifeforged's terrain heights from the ground before erosion. Its ground cover asks for the heights
    * around each column (the snow line); with exact ones each chunk of the horizon's looks and the far rings, far from any
    * other, had whole regions eroded: 128 ms per horizon tile (28 Dec 2026).
    */
   public static void withoutErosion(Runnable work) {
      if (WITHOUT_EROSION == null && EROSION_PASS == null) {
         // No Lifeforged: nothing asks for heights. FreeTerraForged may be missing too (Conquest's worlds), Heights needs it.
         work.run();
         return;
      }

      boolean outer = FAST.get() != null;
      if (!outer) {
         FAST.set(new Heights());
      }

      try {
         runIn(WITHOUT_EROSION, work);
      } finally {
         if (!outer) {
            FAST.remove();
         }
      }
   }

   /** Set on a thread inside {@link #withoutErosion}. */
   private static final ThreadLocal<Heights> FAST = new ThreadLocal<>();

   /** Whether this thread is inside {@link #withoutErosion}. */
   public static boolean fast() {
      return FAST.get() != null;
   }

   /** A launch's terrain heights before erosion, every {@link #STEP} blocks, and the chunk of cells handed out. */
   private static final class Heights {
      static final int STEP = 8;
      final java.util.HashMap<Long, Float> known = new java.util.HashMap<>();
      final Cell scratch = new Cell();
      final Cell[] cells = new Cell[256];
      /** Whole cells for {@link #talusCells}: the points, and the chunk handed out. */
      final java.util.HashMap<Long, Cell> points = new java.util.HashMap<>();
      final Cell[] full = new Cell[256];

      Cell point(GeneratorContext context, int x, int z) {
         return this.points.computeIfAbsent((long)x << 32 | z & 0xFFFFFFFFL, key -> {
            Cell cell = new Cell();
            if (!FtfHorizon.fill(cell, x, z)) {
               context.lookup.applyCell(cell, x, z, false, true);
            }

            return cell;
         });
      }

      float at(GeneratorContext context, int x, int z) {
         return this.known.computeIfAbsent((long)x << 32 | z & 0xFFFFFFFFL, key -> {
            if (!FtfHorizon.fill(this.scratch.reset(), x, z)) {
               context.lookup.getHeightmap().apply(this.scratch, x, z, false);
            }

            return this.scratch.height;
         });
      }
   }

   /**
    * Inside {@link #withoutErosion}, the chunk's cells for Lifeforged's snow field, which reads only their heights (5 x 5
    * chunks around each chunk; exact ones are four eroded regions): the heights before erosion, between points 8 blocks
    * apart. Good until the thread's next call. Null: not inside.
    */
   public static Cell[] snowCells(GeneratorContext context, int chunkX, int chunkZ) {
      Heights heights = FAST.get();
      if (heights == null || context.lookup == null) {
         return null;
      }

      int step = Heights.STEP;
      for (int j = 0; j < 16; j += step) {
         for (int i = 0; i < 16; i += step) {
            int x = (chunkX << 4) + i;
            int z = (chunkZ << 4) + j;
            float a = heights.at(context, x, z);
            float b = heights.at(context, x + step, z);
            float c = heights.at(context, x, z + step);
            float d = heights.at(context, x + step, z + step);
            for (int dz = 0; dz < step; dz++) {
               for (int dx = 0; dx < step; dx++) {
                  float north = a + (b - a) * dx / step;
                  float south = c + (d - c) * dx / step;
                  int at = (j + dz) * 16 + i + dx;
                  Cell cell = heights.cells[at];
                  if (cell == null) {
                     cell = heights.cells[at] = new Cell();
                  }

                  cell.height = north + (south - north) * dz / step;
               }
            }
         }
      }

      return heights.cells;
   }

   /**
    * Inside {@link #withoutErosion}, the chunk's cells for the talus window of Lifeforged's terrain filter (heights, water
    * and rivers of 3 x 3 chunks, straight from FreeTerraForged's filtered chunks: a whole region eroded for each tree spot's
    * chunk, four fifths of the horizon's time, 31 Dec 2026): heights between points 8 blocks apart, the rest the nearest
    * point's. Good until the thread's next call. Null: not inside, or another reader (source: who gives the cells).
    */
   public static Cell[] talusCells(Object source, GeneratorContext context, int chunkX, int chunkZ) {
      Heights heights = FAST.get();
      if (heights == null || context.lookup == null || !source.getClass().getName().startsWith("stilllife.ftfbridge.TerrainFacts")) {
         return null;
      }

      int step = Heights.STEP;
      for (int j = 0; j < 16; j += step) {
         for (int i = 0; i < 16; i += step) {
            int x = (chunkX << 4) + i;
            int z = (chunkZ << 4) + j;
            Cell a = heights.point(context, x, z);
            Cell b = heights.point(context, x + step, z);
            Cell c = heights.point(context, x, z + step);
            Cell d = heights.point(context, x + step, z + step);
            for (int dz = 0; dz < step; dz++) {
               for (int dx = 0; dx < step; dx++) {
                  int at = (j + dz) * 16 + i + dx;
                  Cell cell = heights.full[at];
                  if (cell == null) {
                     cell = heights.full[at] = new Cell();
                  }

                  boolean east = dx * 2 >= step;
                  cell.copyFrom(dz * 2 >= step ? east ? d : c : east ? b : a);
                  float north = a.height + (b.height - a.height) * dx / step;
                  float south = c.height + (d.height - c.height) * dx / step;
                  cell.height = north + (south - north) * dz / step;
               }
            }
         }
      }

      return heights.full;
   }

   private static void runIn(Method mode, Runnable work) {
      if (mode == null) {
         work.run();
         return;
      }

      try {
         mode.invoke(null, (java.util.function.Supplier<Object>)() -> {
            work.run();
            return null;
         });
      } catch (java.lang.reflect.InvocationTargetException thrown) {
         // The work's own (a cancelled launch too).
         if (thrown.getCause() instanceof RuntimeException runtime) {
            throw runtime;
         }

         if (thrown.getCause() instanceof Error error) {
            throw error;
         }

         throw new IllegalStateException(thrown.getCause());
      } catch (IllegalAccessException closed) {
         work.run();
      }
   }

   /** Whether Lifeforged's hooks are there (and none has failed). */
   public static boolean available() {
      return EROSION_PASS != null && !broken;
   }

   /** Whether its snow passes can be followed ({@link #snowPasses}). */
   public static boolean snowAvailable() {
      return available() && NATURAL_ON != null;
   }

   /**
    * Whether the world has Lifeforged's natural_snow_layers on (FreeTerraForged's smoothing is then switched off, the depth
    * is the bridge's own).
    */
   public static boolean naturalSnowLayers() {
      if (!snowAvailable()) {
         return false;
      }

      try {
         return (Boolean)NATURAL_ON.invoke(null);
      } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
         failed("natural snow layers", failure);
         return false;
      }
   }

   private static volatile Method activeSettings;
   private static volatile Method mountainSnowOn;

   /**
    * Whether the world has Lifeforged's mountain_snow on (WorldLock.activeSettings().mountainSnow(), package-private: by
    * reflection). Without it its natural snow layers keep snow off bare rock and gravel but in hollows, which the LODs
    * redo once their terrain features have laid their rock (VoxyWriter).
    */
   public static boolean mountainSnow() {
      if (!snowAvailable()) {
         return false;
      }

      try {
         if (mountainSnowOn == null) {
            Class<?> lock = Class.forName("stilllife.ftfbridge.WorldLock", false, LifeforgedLod.class.getClassLoader());
            Method settings = lock.getDeclaredMethod("activeSettings");
            settings.setAccessible(true);
            Method on = settings.getReturnType().getDeclaredMethod("mountainSnow");
            on.setAccessible(true);
            activeSettings = settings;
            mountainSnowOn = on;
         }

         return (Boolean)mountainSnowOn.invoke(activeSettings.invoke(null));
      } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
         // Taken as on: no rock rule redone.
         return true;
      }
   }

   /** The chunk this thread is making with Lifeforged, or null. */
   static Chunk current() {
      return broken ? null : CURRENT.get();
   }

   private static void failed(String what, Throwable failure) {
      if (!broken) {
         broken = true;
         Throwable cause = failure instanceof InvocationTargetException target && target.getCause() != null ? target.getCause() : failure;
         WorldgenAccelerator.LOG.warn("WGA LOD columns: Lifeforged's {} failed on the LOD columns; LODs without its ground cover and deep rock from now",
            what, cause);
      }
   }

   /**
    * Starts a LOD chunk on this thread: its stand-in chunk (biomes from biomes, FreeTerraForged's cells the stand-in's),
    * and Lifeforged's erosion pass on level (a stand-in level: the seed, the real level, the chunks around). Null when
    * Lifeforged is not followed. Always {@link Chunk#end} it.
    */
   public static Chunk begin(ServerLevel level, ChunkPos pos, Object[] cells, BiomeResolver biomes, WorldGenLevel standIn) {
      if (!available() || cells == null) {
         return null;
      }

      ProtoChunk chunk = com.wgaccel.platform.Mc.columnChunk(pos, level, level.registryAccess(), biomes);
      // Its blocks set as a decorated chunk's (heightmaps kept up, WORLD_SURFACE for deep rock).
      chunk.setPersistedStatus(net.minecraft.world.level.chunk.status.ChunkStatus.FEATURES);
      // Its heightmaps made while it is empty: the first block set scanned the whole chunk for them (8% of the far rings).
      for (net.minecraft.world.level.levelgen.Heightmap.Types type : chunk.getPersistedStatus().heightmapsAfter()) {
         chunk.getOrCreateHeightmapUnprimed(type);
      }

      Chunk made = new Chunk(chunk);
      try {
         SET_CELLS.invoke(chunk, (Object)cells);
         BEGIN.invoke(null, standIn);
      } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
         failed("erosion pass start", failure);
         return null;
      }

      CURRENT.set(made);
      return made;
   }

   /** A LOD chunk being made with Lifeforged: its stand-in chunk. */
   public static final class Chunk {
      public final ProtoChunk chunk;
      private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
      private final int minY;
      private final int maxY;
      private boolean ended;

      Chunk(ProtoChunk chunk) {
         this.chunk = chunk;
         this.minY = com.wgaccel.platform.Mc.minY(chunk);
         this.maxY = this.minY + chunk.getHeight();
      }

      /**
       * Column (x, z) into the chunk: layers[k] at ground - k, the block under them (below) down to DEPTH, and fluid
       * (or nothing) over the ground.
       */
      public void put(int x, int z, int ground, BlockState[] layers, BlockState below, BlockState fluid) {
         for (int k = 0; k < DEPTH; k++) {
            this.set(x, ground - k, z, k < layers.length ? layers[k] : below);
         }

         if (fluid != null) {
            this.set(x, ground + 1, z, fluid);
         }
      }

      /**
       * Column (x, z) into the chunk over the span x span block from it (inside the chunk), as {@link #put}: the other
       * columns of the block get its top blocks only (the snow passes read the ground and a few blocks under it).
       */
      public void put(int x, int z, int ground, BlockState[] layers, BlockState below, BlockState fluid, int span) {
         this.put(x, z, ground, layers, below, fluid);
         for (int dx = 0; dx < span && ((x + dx) & 15) >= (x & 15); dx++) {
            for (int dz = 0; dz < span && ((z + dz) & 15) >= (z & 15); dz++) {
               if (dx == 0 && dz == 0) {
                  continue;
               }

               for (int k = 0; k < REPLICA_DEPTH; k++) {
                  this.set(x + dx, ground - k, z + dz, k < layers.length ? layers[k] : below);
               }

               if (fluid != null) {
                  this.set(x + dx, ground + 1, z + dz, fluid);
               }
            }
         }
      }

      /** One snow layer (the game's freezing) over the ground of the span x span block from (x, z). */
      public void placeSnow(int x, int z, int ground, int span) {
         BlockState snow = net.minecraft.world.level.block.Blocks.SNOW.defaultBlockState();
         for (int dx = 0; dx < span && ((x + dx) & 15) >= (x & 15); dx++) {
            for (int dz = 0; dz < span && ((z + dz) & 15) >= (z & 15); dz++) {
               this.set(x + dx, ground + 1, z + dz, snow);
            }
         }
      }

      /** The snow over column (x, z)'s ground after the passes: 0 none, 1-7 layers, 8 a snow block. */
      public int snow(int x, int z, int ground) {
         int y = ground + 1;
         if (y < this.minY || y >= this.maxY) {
            return 0;
         }

         BlockState state = this.chunk.getBlockState(this.pos.set(x, y, z));
         if (state.is(net.minecraft.world.level.block.Blocks.SNOW)) {
            return state.getValue(net.minecraft.world.level.block.SnowLayerBlock.LAYERS);
         }

         return state.is(net.minecraft.world.level.block.Blocks.SNOW_BLOCK) ? 8 : 0;
      }

      /**
       * Lifeforged's mountain snow over the chunk (its columns all put across their blocks, before the snow is worked
       * out), as at the end of FreeTerraForged's erosion decorator; level reads the chunk's blocks. Only with the
       * preset's erosion decorator (without it, {@link #naturalSnow} runs it, as Lifeforged does). False if it failed.
       */
      public boolean mountainSnow(WorldGenLevel level, boolean screeDecorator) {
         if (broken) {
            return false;
         }

         long start = System.nanoTime();
         try {
            // Its ground cover's level for this pass (mountain snow's bared ground reads it).
            BEGIN.invoke(null, level);
            if (screeDecorator) {
               MOUNTAIN_SNOW.invoke(null, level, this.origin());
            }

            return true;
         } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            failed("mountain snow", failure);
            return false;
         } finally {
            SNOW_NANOS.add(System.nanoTime() - start);
         }
      }

      /**
       * Lifeforged's natural snow layers over the chunk (one layer placed where the game freezes, {@link #placeSnow}),
       * after FreeTerraForged's snow decorator; erodeConfig its erode_config. False if it failed.
       */
      public boolean naturalSnow(WorldGenLevel level, boolean coverPlants, Object erodeConfig) {
         if (broken) {
            return false;
         }

         long start = System.nanoTime();
         try {
            NATURAL_SNOW.invoke(null, level, this.origin(), coverPlants, erodeConfig);
            SNOW_CHUNKS.increment();
            return true;
         } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            failed("natural snow layers", failure);
            return false;
         } finally {
            SNOW_NANOS.add(System.nanoTime() - start);
         }
      }

      private BlockPos origin() {
         return new BlockPos(this.chunk.getPos().getMinBlockX(), 0, this.chunk.getPos().getMinBlockZ());
      }

      /** Column (x, z)'s layers back from the chunk. */
      public void read(int x, int z, int ground, BlockState[] layers) {
         for (int k = 0; k < layers.length; k++) {
            int y = ground - k;
            if (y >= this.minY && y < this.maxY) {
               BlockState state = this.chunk.getBlockState(this.pos.set(x, y, z));
               if (layers[k] != state) {
                  CHANGED.increment();
                  layers[k] = state;
               }
            }
         }
      }

      private void set(int x, int y, int z, BlockState state) {
         if (y >= this.minY && y < this.maxY) {
            com.wgaccel.platform.Mc.setBlockState(this.chunk, this.pos.set(x, y, z), state, false);
         }
      }

      /** Whether Lifeforged's painted country reaches the chunk (asked at its corners and centre: provinces are far larger). */
      public boolean painted(long seed) {
         if (broken || paintBroken || PAINTED_CHUNK == null) {
            return false;
         }

         int x = this.chunk.getPos().getMinBlockX();
         int z = this.chunk.getPos().getMinBlockZ();
         try {
            return near(seed, x + 8, z + 8) || near(seed, x, z) || near(seed, x + 15, z) || near(seed, x, z + 15) || near(seed, x + 15, z + 15);
         } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            paintFailed(failure);
            return false;
         }
      }

      private static boolean near(long seed, int x, int z) throws ReflectiveOperationException {
         return (Boolean)PAINTED_NEAR.invoke(null, seed, x, z);
      }

      private static void paintFailed(Throwable failure) {
         paintBroken = true;
         WorldgenAccelerator.LOG.warn("WGA LOD columns: Lifeforged's painted country failed on the LOD columns; LODs without it from now",
            failure instanceof InvocationTargetException target && target.getCause() != null ? target.getCause() : failure);
      }

      /**
       * Lifeforged's painted country over the chunk (its columns all put across their blocks), as at the end of
       * FreeTerraForged's erosion decorator, before its mountain snow; level reads the chunk's blocks.
       */
      public void paint(WorldGenLevel level) {
         try {
            PAINTED_CHUNK.invoke(null, level, this.origin());
            PAINTED_CHUNKS.increment();
         } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            paintFailed(failure);
         }
      }

      /** Lifeforged's deep rock over the chunk (its columns all put), as at the start of the chunk's light step. */
      public void deepRock(ServerLevel level) {
         if (broken) {
            return;
         }

         long start = System.nanoTime();
         try {
            DEEP_ROCK.invoke(null, level, this.chunk);
         } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            failed("deep rock", failure);
         } finally {
            DEEP_NANOS.add(System.nanoTime() - start);
         }
      }

      /** Ends the chunk's erosion pass on this thread. */
      public void end() {
         if (this.ended) {
            return;
         }

         this.ended = true;
         CURRENT.remove();
         try {
            END.invoke(null);
         } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            failed("erosion pass end", failure);
         }

         long n = CHUNKS.incrementAndGet();
         if (n == 500L || n % 20_000L == 0L) {
            long columns = Math.max(1L, COLUMNS.sum());
            WorldgenAccelerator.LOG.info("WGA LOD columns: Lifeforged on {} LOD chunks: {} of {} dry columns its ground cover took over, {} snow"
               + " tops it kept; {} blocks changed; per chunk {} ms of ground cover and snow caps, {} ms of deep rock; mountain snow and"
               + " natural snow layers on {} chunks, {} ms a chunk; painted country on {} chunks", n, COVERED.sum(), columns,
               SNOW_KEPT.sum(), CHANGED.sum(), String.format(java.util.Locale.ROOT, "%.2f", COVER_NANOS.sum() / 1.0e6 / n),
               String.format(java.util.Locale.ROOT, "%.2f", DEEP_NANOS.sum() / 1.0e6 / n), SNOW_CHUNKS.sum(),
               String.format(java.util.Locale.ROOT, "%.2f", SNOW_NANOS.sum() / 1.0e6 / Math.max(1L, SNOW_CHUNKS.sum())), PAINTED_CHUNKS.sum());
         }
      }
   }

   /**
    * The head of FreeTerraForged's erodeColumn on one dry column of the current chunk, as Lifeforged's ScreeFeatureMixin:
    * its erosion pass settings, its snow caps (a snow top off cliffs kept, the cap's base bared), its ground cover.
    * {@link #KEPT} or {@link #COVERED_BY} when it took the column (FTF's own erosion then left out), {@link #NONE}
    * otherwise; the column's blocks (blocks[k] at ground - k) are read back either way.
    */
   static int erode(Chunk current, Object scree, Object levels, Object rand, Cell cell, int x, int z, int ground, BlockState[] blocks,
         BlockState defaultBlock, float steepness) {
      long start = System.nanoTime();
      COLUMNS.increment();
      try {
         current.put(x, z, ground, blocks, defaultBlock, null);
         EROSION_PASS.invoke(null, scree, levels, rand);
         if ((Boolean)KEEP_SNOW.invoke(null, scree, current.chunk, x, ground, z, steepness)) {
            current.read(x, z, ground, blocks);
            SNOW_KEPT.increment();
            return KEPT;
         }

         BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, ground, z);
         boolean covered = (Boolean)GROUND_COVER.invoke(null, scree, levels, rand, current.chunk, cell, pos, ground);
         current.read(x, z, ground, blocks);
         if (covered) {
            COVERED.increment();
            return COVERED_BY;
         }

         return NONE;
      } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
         failed("ground cover", failure);
         return NONE;
      } finally {
         COVER_NANOS.add(System.nanoTime() - start);
      }
   }

   /**
    * Whether the modifier is Lifeforged's placement filter {@code stilllife_ftf_bridge:terrain} (TerrainFilter: slope,
    * talus, treeline, clearings...; Still Life FTF 0.3.8 puts it on its trees), which reads only FreeTerraForged's model
    * of the column (and the real blocks within 2 blocks, its model instead in a chunk before the noise step): the LOD
    * trees run it on a stand-in level.
    */
   public static boolean terrainFilter(net.minecraft.world.level.levelgen.placement.PlacementModifier modifier) {
      return modifier.getClass().getName().equals("stilllife.ftfbridge.TerrainFilter");
   }

   /**
    * FreeTerraForged's model ground + 1 at (x, z) (the column's cell, unfiltered: the y a placement's heightmap gives,
    * near enough), the y Lifeforged's terrain filter is asked at; Integer.MIN_VALUE when not a FreeTerraForged world.
    */
   public static int modelSurface(ServerLevel level, int x, int z) {
      if (!((Object)level.getChunkSource().randomState() instanceof FTFRandomState ftf) || !ftf.isTerraForged()) {
         return Integer.MIN_VALUE;
      }

      etcodehome.freeterraforged.world.worldgen.GeneratorContext context = ftf.generatorContext();
      if (context == null || context.lookup == null) {
         return Integer.MIN_VALUE;
      }

      Cell cell = new Cell();
      context.lookup.applyCell(cell, x, z, false, true);
      return context.levels.scale(cell.height) + 1;
   }

   /** {@link #erode}'s answers: FTF's erosion goes on; a snow top kept; the ground cover took the column. */
   static final int NONE = 0;
   static final int KEPT = 1;
   static final int COVERED_BY = 2;
}
