package com.wgaccel.gen;

import com.wgaccel.Config;
import com.wgaccel.WorldgenAccelerator;
import com.wgaccel.gpu.DensityCodegen;
import com.wgaccel.gpu.FillGpu;
import com.wgaccel.gpu.GpuService;
import com.wgaccel.mixin.access.FluidStatusAccessor;
import com.wgaccel.mixin.access.LevelChunkSectionAccessor;
import com.wgaccel.mixin.access.NoiseBasedAquiferAccessor;
import com.wgaccel.mixin.access.NoiseChunkAccessor;
import com.wgaccel.platform.Mc;
import com.wgaccel.platform.Names;
import com.wgaccel.platform.Platform;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.shorts.ShortArrayList;
import it.unimi.dsi.fastutil.shorts.ShortList;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;

/**
 * GPU step G2.5 (config gpuNoiseFill): the overworld's whole noise fill from the GPU. Per chunk the CPU works out
 * what the GPU cannot read itself, by the game's own code: FreeTerraForged's CellSampler values on the chunk's 17 x 17
 * column grid (its CacheChunk, during its tile stage) and the aquifer's cells over the filled height (each centre, and
 * its fluid status by vanilla's getAquiferStatus, cached in the aquifer as the fill would), then {@link FillGpu} gives
 * every block's state and the aquifer's fluid update flag. The blocks are then written in vanilla's doFill order
 * (setBlockState, so every section's palette comes out the same), the two worldgen heightmaps get each column's top
 * block, and flagged fluid blocks are marked for post-processing in the same order.
 *
 * <p>CHECK writes into copies of the sections, heightmaps and post-processing lists, lets the CPU fill the chunk as
 * usual, and compares: each section's block states byte for byte as the network writes them (palette, data) and its block counts,
 * both heightmaps' raw data and the post-processing lists in order. ON writes into the chunk and skips the CPU fill,
 * except every 64th chunk, which is checked as in CHECK. Chunks with structure terrain (beardifier) or blending, other
 * dimensions, and aquifers other than vanilla's (or C2ME's rewrite of it) stay on the CPU.
 *
 * <p>Known limit: C2ME's fluid update rule compares fluid statuses by object identity; FreeTerraForged's fluid picker
 * makes a new lava status per column change in its coast transition, so if two aquifer cells took such a status
 * straight from the picker, whether they count as equal could depend on the order cells are first used. That needs
 * ground 20 or more blocks below the lava level there; the check cannot see it (its CPU fill reuses the statuses the
 * GPU path cached).
 */
public final class GpuNoiseFill {
   /** Every how many GPU chunks one is checked (config gpuFillCheckEvery, default 64; 1 checks every chunk). */
   private static int checkEvery() {
      return Math.max(1, Config.GPU_FILL_CHECK_EVERY.get());
   }

   /** Config gpuFillDebugChunks: chunks always checked, diagnosed and saved with the game's blocks ("x,z" chunk coordinates). */
   static boolean debugChunk(ChunkAccess chunk) {
      java.util.List<? extends String> list = Config.GPU_FILL_DEBUG_CHUNKS.get();
      if (list.isEmpty()) {
         return false;
      }

      String key = Mc.x(chunk.getPos()) + "," + Mc.z(chunk.getPos());
      for (String each : list) {
         if (each.replace(" ", "").equals(key)) {
            return true;
         }
      }

      return false;
   }
   private static final BlockState AIR = Blocks.AIR.defaultBlockState();

   /** A part of the world with no GPU version, found before any compiling: said plainly, not as a GPU failure. */
   private static final class NoGpuVersion extends RuntimeException {
      NoGpuVersion(String what) {
         super(what, null, false, false);
      }
   }

   private record Program(RandomState random, FillGpu gpu, com.wgaccel.gpu.FillBatcher batcher, List<Object> cellSamplers, long seedLo, long seedHi,
         boolean veins, int aquiferKind, BlockState[] table, boolean[] fluid, double[] noise, int[] permutations, int interpolators, int columns,
         boolean rivers, ServerLevel level, NoiseBasedChunkGenerator generator, java.util.function.Supplier<Aquifer.FluidPicker> fluidPicker) {
   }

   private static final int SAMPLES = 8;
   private static final AtomicInteger SAMPLED = new AtomicInteger();

   /** A chunk worked out on the GPU, waiting to be written (or compared). */
   public static final class Pending {
      /** The dimension's program that made it (set by prepare). */
      private Program program;
      private final ChunkAccess chunk;
      private final int minCellY;
      private final int cellCountY;
      private final int cellWidth;
      private final int cellHeight;
      private final byte[] codes;
      private final boolean check;
      private final long prepNanos;
      private final long gpuNanos;
      private LevelChunkSection[] sections;
      /** Made by the look-ahead (from a stand-in chunk), not in the chunk's own noise step (the codes check's report). */
      private boolean fromAhead;
      /** From the look-ahead, made from the chunk's own noise chunk at its biome step (structure chunks), not a stand-in. */
      private boolean real;
      /** A chunk named in gpuFillDebugChunks: diagnosed and saved even when it is the same. */
      private boolean debug;
      private long[] oceanFloor;
      private long[] worldSurface;
      private ShortList[] marks;
      /** Conquest's water sheets: per column (lx * 16 + lz) its sheet level, then from 256 its falling-water top; null without. */
      private int[] sheets;
      /** Debug chunks only: a copy of the inputs the codes came from, as they were then (diagnose compares them with later ones). */
      private FillGpu.Job used;

      private Pending(ChunkAccess chunk, int minCellY, int cellCountY, int cellWidth, int cellHeight, byte[] codes, boolean check, long prepNanos,
            long gpuNanos) {
         this.chunk = chunk;
         this.minCellY = minCellY;
         this.cellCountY = cellCountY;
         this.cellWidth = cellWidth;
         this.cellHeight = cellHeight;
         this.codes = codes;
         this.check = check;
         this.prepNanos = prepNanos;
         this.gpuNanos = gpuNanos;
      }

      /** True when the CPU fills the chunk too and the result is compared ({@link #compare}); false: {@link #write}. */
      public boolean check() {
         return this.check;
      }
   }

   private static final class Scratch {
      final FillGpu.Job job = new FillGpu.Job();
      /**
       * In use by a prepare on this thread. Reading a chunk's inputs can wait on another mod's work (Conquest
       * ReTerraForged's terrain tiles), and a waiting worker runs other chunks' tasks meanwhile: another chunk's noise
       * step then prepared in the middle of this one, into the same job (2026-10-28: its aquifer numbers in this chunk's).
       */
      boolean busy;
      // The aquifer's statuses numbered as its equals tells them apart: object identity on 1.21.1 (FluidStatus is a class
      // without equals), the level and fluid on 26.1 (a record; numbered by identity, C2ME's flags came out different).
      final java.util.HashMap<Object, Integer> identities = new java.util.HashMap<>();
      final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
      final MutablePointContext point = new MutablePointContext();
      /** The empty chunk the last stand-in was made for (its FreeTerraForged cells; LOD river water, FtfLodWater). */
      net.minecraft.world.level.chunk.ChunkAccess lastProto;
      byte[] codes = new byte[0];
      /** The stand-in being read has the fast LOD cells (FtfLodCells), made for some of its columns only. */
      boolean fastCells;
   }

   private static volatile Program program;
   /**
    * The overworld whose chunks fill on the CPU by the settings (gpuNoiseFillVanilla off), and the program made for its LODs
    * alone, once they ask for it.
    */
   private static volatile ServerLevel lodLevel;
   private static volatile Program lodProgram;
   /** Whether the overworld's program is being made (its compile thread runs): the LODs' CPU mode waits for it then. */
   private static volatile boolean compiling;
   /** C2.5: the other dimensions' programs (the Nether's, the End's...), by their RandomState; no look-ahead there. */
   private static final Map<RandomState, Program> OTHERS = java.util.Collections.synchronizedMap(new IdentityHashMap<>());
   private static volatile boolean failed;
   /**
    * The program itself unusable (a launch or a check that threw, an aquifer it has no version of): the LOD generator's
    * stand-ins off too. A checked chunk that only came out different (another mod's change to a few blocks) turns the fill
    * off for real chunks but leaves the program to the LODs.
    */
   private static volatile boolean broken;
   private static final AtomicInteger BAD_LAUNCHES = new AtomicInteger();
   private static final int BAD_LAUNCHES_ALLOWED = 3;

   /**
    * Whether this failure is a launch with impossible codes ({@link FillGpu.BadCodes}) to be dropped: its chunks fill
    * on the CPU and the GPU fill stays on, unless it keeps happening (then false: the caller turns it off).
    */
   private static boolean badLaunch(Throwable failure, String what) {
      Throwable bad = failure;
      while (bad != null && !(bad instanceof FillGpu.BadCodes)) {
         bad = bad.getCause();
      }

      if (bad == null) {
         return false;
      }

      int count = BAD_LAUNCHES.incrementAndGet();
      if (count > BAD_LAUNCHES_ALLOWED) {
         return false;
      }

      WorldgenAccelerator.LOG.warn("WGA GPU noise fill: a launch came back with impossible codes ({}; for {}); its chunks fill on the CPU ({} of {} allowed before the GPU fill turns off)",
         bad.getMessage(), what, count, BAD_LAUNCHES_ALLOWED);
      return true;
   }

   private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);
   private static final AtomicInteger ELIGIBLE = new AtomicInteger();
   private static final LongAdder WRITTEN = new LongAdder();
   private static final LongAdder CHECKED = new LongAdder();
   private static final LongAdder CHECKED_BLOCKS = new LongAdder();
   private static final LongAdder DIFFERENT = new LongAdder();
   /** Conquest worlds: checked chunks that differed by a few blocks between rock and fluid only, kept on (see compare). */
   private static final LongAdder TOLERATED = new LongAdder();
   private static final AtomicInteger LOGGED_TOLERATED = new AtomicInteger();
   /** Conquest worlds: the most blocks a checked chunk may differ by, rock against fluid only, without the fill going off. */
   private static final int CONQUEST_TOLERANCE = 8;
   private static final LongAdder SKIP_STRUCTURES = new LongAdder();
   private static final LongAdder SKIP_BLENDING = new LongAdder();
   private static final LongAdder SKIP_OTHER = new LongAdder();
   /** Chunks with other mods' terrain in their Beardifier (ModTerrain: an altar, a road). */
   private static final LongAdder SKIP_MOD_TERRAIN = new LongAdder();
   private static final LongAdder SKIP_BUSY = new LongAdder();
   private static final LongAdder PREP_NANOS = new LongAdder();
   private static final LongAdder GPU_NANOS = new LongAdder();
   private static final LongAdder WRITE_NANOS = new LongAdder();
   private static final LongAdder CPU_NANOS = new LongAdder();
   private static final AtomicInteger LOGGED_DIFFERENCES = new AtomicInteger();
   private static final AtomicInteger NEXT_REPORT = new AtomicInteger(64);

   private GpuNoiseFill() {
   }

   /** At server start (gpuNoiseFill not OFF, gpuMode not OFF): makes and compiles the fill code on its own thread. */
   public static void start(ServerLevel overworld) {
      Program old = program;
      if (old != null && old.batcher() != null) {
         old.batcher().stop();
      }

      Ahead oldAhead = ahead;
      ahead = null;
      if (oldAhead != null) {
         oldAhead.stop();
      }

      program = null;
      synchronized (OTHERS) {
         for (Program other : OTHERS.values()) {
            if (other.batcher() != null) {
               other.batcher().stop();
            }
         }

         OTHERS.clear();
      }

      stopLods();
      failed = false;
      broken = false;
      compiling = false;
      if (Config.GPU_NOISE_FILL.get() == Config.GpuFilterMode.OFF || Config.GPU_MODE.get() == Config.GpuMode.OFF || !com.wgaccel.gpu.Lwjgl.PRESENT) {
         return;
      }

      // Conquest ReTerraForged's world type: its CPU fill (its cell map, its aquifer) is slow enough for the GPU to win
      // (user's C2ME run, Chunky 16,129 chunks: noise fill 15.7 -> 1.9 ms a chunk, 2:40 -> 2:20).
      boolean conquest = conquestWorld(overworld);
      if (!Names.className(overworld.getChunkSource().getGenerator().getClass()).contains("TerraForged") && !conquest && !Config.GPU_NOISE_FILL_VANILLA.get()
         && !com.wgaccel.c2me.AreaStep.on()) {
         WorldgenAccelerator.LOG.info("WGA GPU noise fill: off in this world (not FreeTerraForged's or Conquest ReTerraForged's; gpuNoiseFillVanilla is false)");
         lodLevel = overworld;
         return;
      }

      com.wgaccel.gpu.GpuPrepare.Task task = com.wgaccel.gpu.GpuPrepare.begin("noise fill");
      Thread thread = new Thread(() -> {
         long start = System.nanoTime();
         task.here();
         try {
            program = build(overworld);
            if (Config.GPU_LOOK_AHEAD.get() == Config.GpuFilterMode.ON && Config.GPU_NOISE_FILL.get() == Config.GpuFilterMode.ON) {
               ahead = new Ahead(program, lookAheadBudget());
            }

            task.done();
            WorldgenAccelerator.LOG.info(String.format(Locale.ROOT, "WGA GPU noise fill: ready in %.0f ms (%s, aquifer %s, ore veins %s); chunks now fill on the GPU (%s)",
               (System.nanoTime() - start) / 1.0e6, Config.GPU_NOISE_FILL.get(), program.aquiferKind == 2 ? "C2ME's" : program.aquiferKind == 4 ? "C2ME 0.78's" : "vanilla's", program.veins ? "on" : "off",
               Config.GPU_NOISE_FILL.get() == Config.GpuFilterMode.ON ? "every 64th checked" : "every chunk checked"));
         } catch (DensityCodegen.Unsupported unsupported) {
            task.failed(unsupported.kind);
            com.wgaccel.WgaChat.warnOff("WGA GPU noise fill off: the density function kind {} has no GPU version", unsupported.kind);
         } catch (NoGpuVersion missing) {
            task.failed(missing.getMessage());
            com.wgaccel.WgaChat.warnOff("WGA GPU noise fill off: {} has no GPU version; chunks fill on the CPU", missing.getMessage());
         } catch (Throwable failure) {
            task.failed(failure.toString());
            com.wgaccel.WgaChat.gpuOff("WGA GPU noise fill off", com.wgaccel.gpu.GpuSelfTest.describe(failure));
         } finally {
            compiling = false;
         }
      }, "WGA GPU noise fill compile");
      thread.setDaemon(true);
      compiling = true;
      thread.start();
   }

   /**
    * A vein's ore, raw block and filler as the game gives them: other mods change them (Seamless Ores 6.3: tuff iron ore,
    * granite copper ore). Asked of OreVeinifier itself, in the middle of a vein (toggle: its kind) at the vein's own y.
    */
   private static BlockState[] veinBlocks(RandomState random, BlockState[] vanilla, double toggle, int y) throws ReflectiveOperationException {
      java.lang.reflect.Method create = Names.declaredMethod(net.minecraft.world.level.levelgen.OreVeinifier.class, "create", DensityFunction.class,
         DensityFunction.class, DensityFunction.class, net.minecraft.world.level.levelgen.PositionalRandomFactory.class);
      create.setAccessible(true);
      DensityFunction kind = net.minecraft.world.level.levelgen.DensityFunctions.constant(toggle);
      DensityFunction inside = net.minecraft.world.level.levelgen.DensityFunctions.constant(-1.0);
      // The gap noise under -0.3: only filler; over it: ore in 3 of 10, 2% of it raw.
      Map<BlockState, Integer> fillers = veinCounts((NoiseChunk.BlockStateFiller)create.invoke(null, kind, inside, inside, random.oreRandom()), y);
      Map<BlockState, Integer> all = veinCounts((NoiseChunk.BlockStateFiller)create.invoke(null, kind, inside,
         net.minecraft.world.level.levelgen.DensityFunctions.constant(1.0), random.oreRandom()), y);
      if (fillers.size() != 1) {
         throw new NoGpuVersion("the ore veins as another mod changes them (fillers " + fillers.keySet() + ")");
      }

      BlockState filler = fillers.keySet().iterator().next();
      all.remove(filler);
      List<BlockState> ores = new ArrayList<>(all.keySet());
      ores.sort(java.util.Comparator.comparing(all::get, java.util.Comparator.reverseOrder()));
      if (ores.isEmpty() || ores.size() > 2) {
         throw new NoGpuVersion("the ore veins as another mod changes them (ores " + ores + ")");
      }

      BlockState[] found = {ores.get(0), ores.get(ores.size() - 1), filler};
      if (!Arrays.equals(found, vanilla)) {
         WorldgenAccelerator.LOG.info("WGA GPU noise fill: ore vein blocks from another mod: {} (the game's own: {})", Arrays.toString(found),
            Arrays.toString(vanilla));
      }

      return found;
   }

   private static Map<BlockState, Integer> veinCounts(NoiseChunk.BlockStateFiller vein, int y) {
      Map<BlockState, Integer> counts = new java.util.HashMap<>();
      for (int i = 0; i < 8192; i++) {
         BlockState state = vein.calculate(new DensityFunction.SinglePointContext(i & 127, y, i >> 7));
         if (state != null) {
            counts.merge(state, 1, Integer::sum);
         }
      }

      return counts;
   }

   private static synchronized void stopLods() {
      Program old = lodProgram;
      lodLevel = null;
      lodProgram = null;
      if (old != null) {
         if (old.batcher() != null) {
            old.batcher().stop();
         }

         old.gpu().close();
      }
   }

   /** The LODs' program where the chunks have none, begun at the first call; null: not there yet, or never. */
   private static Program forLods() {
      Program made = lodProgram;
      if (made != null || lodLevel == null || compiling || broken) {
         return made;
      }

      synchronized (GpuNoiseFill.class) {
         ServerLevel level = lodLevel;
         if (level == null || lodProgram != null || compiling || broken) {
            return lodProgram;
         }

         compiling = true;
         Thread thread = new Thread(() -> {
            long start = System.nanoTime();
            try {
               Program built = build(level);
               synchronized (GpuNoiseFill.class) {
                  if (lodLevel == level) {
                     lodProgram = built;
                  } else {
                     // The world was closed meanwhile.
                     if (built.batcher() != null) {
                        built.batcher().stop();
                     }

                     built.gpu().close();
                     return;
                  }
               }

               WorldgenAccelerator.LOG.info(String.format(Locale.ROOT, "WGA GPU noise fill: ready in %.0f ms for far land only; chunks fill on the CPU", (System.nanoTime() - start) / 1.0e6));
            } catch (Throwable failure) {
               lodLevel = lodLevel == level ? null : lodLevel;
               WorldgenAccelerator.LOG.info("WGA GPU noise fill: not for far land either: {}", failure.toString());
            } finally {
               compiling = false;
            }
         }, "WGA GPU noise fill compile (far land)");
         thread.setDaemon(true);
         thread.start();
         return null;
      }
   }

   /**
    * C2.5: a dimension other than the overworld loads (after the overworld's {@link #start}): its own fill program, made on
    * its own thread (config gpuNoiseFillOtherDimensions); its chunks fill on the GPU once it is ready. A density function
    * kind with no GPU version leaves only this dimension on the CPU.
    */
   public static void startOther(ServerLevel level) {
      if (!Config.GPU_NOISE_FILL_OTHER_DIMENSIONS.get() || Config.GPU_NOISE_FILL.get() == Config.GpuFilterMode.OFF || Config.GPU_MODE.get() == Config.GpuMode.OFF
         || !com.wgaccel.gpu.Lwjgl.PRESENT || !(level.getChunkSource().getGenerator() instanceof NoiseBasedChunkGenerator)) {
         return;
      }

      String name = Mc.id(level.dimension());
      if (Config.GPU_NOISE_FILL_CPU_DIMENSIONS.get().contains(name)) {
         WorldgenAccelerator.LOG.info("WGA GPU noise fill: off in {} (gpuNoiseFillCpuDimensions)", name);
         return;
      }

      // On the world-loading screen's list too (0.17.2): loaded after the overworld, so after its reset.
      com.wgaccel.gpu.GpuPrepare.Task task = com.wgaccel.gpu.GpuPrepare.begin("noise fill (" + Mc.path(level.dimension()) + ")");
      Thread thread = new Thread(() -> {
         long start = System.nanoTime();
         task.here();
         try {
            Program built = build(level);
            OTHERS.put(built.random(), built);
            task.done();
            WorldgenAccelerator.LOG.info(String.format(Locale.ROOT, "WGA GPU noise fill (%s): ready in %.0f ms (aquifer %s, ore veins %s)", name,
               (System.nanoTime() - start) / 1.0e6, built.aquiferKind == 0 ? "disabled" : built.aquiferKind == 2 ? "C2ME's" : built.aquiferKind == 4 ? "C2ME 0.78's" : "vanilla's", built.veins ? "on" : "off"));
         } catch (DensityCodegen.Unsupported unsupported) {
            // A mod's own terrain in its own dimension (Create Riftborne's rift: its whole final density is its
            // shattered_pillars, worked out per block): that dimension fills on the CPU as it would without the mod, the
            // others keep theirs. Expected, so not a warning nor a chat message.
            task.failed(unsupported.kind);
            WorldgenAccelerator.LOG.info("WGA GPU noise fill: off in {}, its chunks fill on the CPU as usual (its density function kind {} has no GPU version)",
               name, unsupported.kind);
         } catch (Throwable failure) {
            task.failed(failure.toString());
            com.wgaccel.WgaChat.warnOff("WGA GPU noise fill off in " + name + ": {}", failure.toString());
         }
      }, "WGA GPU noise fill compile " + name);
      thread.setDaemon(true);
      thread.start();
   }

   /** Whether the overworld's noise settings are Conquest ReTerraForged's (its world type, by registry id). */
   private static boolean conquestWorld(ServerLevel overworld) {
      return overworld.getChunkSource().getGenerator() instanceof net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator noise
         && noise.generatorSettings().unwrapKey().map(key -> key.toString().contains("conquest-reterraforged:")).orElse(false);
   }

   private static Program build(ServerLevel overworld) throws Exception {
      if (!(overworld.getChunkSource().getGenerator() instanceof NoiseBasedChunkGenerator generator)) {
         throw new IllegalStateException("the level has no noise generator");
      }

      RandomState random = overworld.getChunkSource().randomState();
      NoiseRouter router = random.router();
      DensityCodegen codegen = new DensityCodegen();
      codegen.hoistColumns(true);
      codegen.riverShifts(ReflowingRivers.shifts());
      // Every block-time function first: they register the interpolators whose corners the corner kernel works out.
      String step = codegen.function(router.finalDensity(), DensityCodegen.Mode.BLOCK_STEP);
      String toggle = codegen.function(router.veinToggle(), DensityCodegen.Mode.BLOCK_STEP);
      String ridged = codegen.function(router.veinRidged(), DensityCodegen.Mode.BLOCK_STEP);
      String gap = codegen.function(router.veinGap(), DensityCodegen.Mode.BLOCK_STEP);
      String barrier = codegen.function(router.barrierNoise(), DensityCodegen.Mode.BLOCK_STEP);
      List<String> corners = new ArrayList<>();
      for (Object input : codegen.interpolatorInputs()) {
         corners.add(codegen.function(input, DensityCodegen.Mode.CORNER));
      }

      String source = codegen.fillSource(step, corners, toggle, ridged, gap, barrier);
      try {
         String file = overworld.dimension() == net.minecraft.world.level.Level.OVERWORLD ? "wgaccel-noise-fill.cu"
            : "wgaccel-noise-fill-" + Mc.path(overworld.dimension()) + ".cu";
         Files.writeString(Platform.logs().resolve(file), source, StandardCharsets.UTF_8);
      } catch (Exception ignored) {
      }

      if (DensityCodegen.wrappedWorld(random.oreRandom())) {
         throw new NoGpuVersion("Exotic Worlds' looped world (its noises repeat with the loop)");
      }

      Object oreRandom = DensityCodegen.vanillaRandom(random.oreRandom());
      boolean veins = generator.generatorSettings().value().oreVeinsEnabled();
      // The vein seeds only when there are veins: the Nether and the End use the legacy random (no seedLo / seedHi).
      // A mod's own positional random (Exotic Worlds' CanonicalRandomFactory) has no seedLo / seedHi: no GPU ore veins.
      if (veins && !Names.className(oreRandom.getClass()).endsWith("XoroshiroPositionalRandomFactory")) {
         throw new NoGpuVersion("the world's ore vein random (" + Names.className(oreRandom.getClass()) + ")");
      }
      long seedLo = veins ? (Long)field(oreRandom, "seedLo") : 0L;
      long seedHi = veins ? (Long)field(oreRandom, "seedHi") : 0L;
      int aquiferKind = Mc.VANILLA_AQUIFER;
      for (java.lang.reflect.Field each : Aquifer.NoiseBasedAquifer.class.getDeclaredFields()) {
         if (Names.name(each).equals("c2me$packed1")) {
            aquiferKind = 2;
         }
      }

      if (aquiferKind == 2) {
         // C2ME 0.4.0-alpha.0.78 (Dec 2026) packs its candidates with c2me$packCell: vanilla's order, the nearest four exact.
         for (java.lang.reflect.Method each : Aquifer.NoiseBasedAquifer.class.getDeclaredMethods()) {
            if (each.getName().equals("c2me$packCell")) {
               aquiferKind = 4;
            }
         }
      }

      if (!generator.generatorSettings().value().aquifersEnabled()) {
         // C2.5: the Nether's kind: the disabled aquifer (the global fluid picker only, no fluid updates).
         aquiferKind = 0;
      }

      BlockState[] copper = {Blocks.COPPER_ORE.defaultBlockState(), Blocks.RAW_COPPER_BLOCK.defaultBlockState(), Blocks.GRANITE.defaultBlockState()};
      BlockState[] iron = {Blocks.DEEPSLATE_IRON_ORE.defaultBlockState(), Blocks.RAW_IRON_BLOCK.defaultBlockState(), Blocks.TUFF.defaultBlockState()};
      if (veins) {
         copper = veinBlocks(random, copper, 1.0, 25);
         iron = veinBlocks(random, iron, -1.0, -34);
      }

      BlockState[] table = {generator.generatorSettings().value().defaultBlock(), copper[0], copper[1], copper[2], iron[0], iron[1], iron[2],
         AIR, Blocks.WATER.defaultBlockState(), Blocks.LAVA.defaultBlockState(),
         // 10: Conquest ReTerraForged's water sheet, its flowing water level from the column (Pending.sheets); this one stands
         // for all of them in the heightmap tests (water: not air, does not block motion, whatever its level).
         Blocks.WATER.defaultBlockState().setValue(net.minecraft.world.level.block.LiquidBlock.LEVEL, 1)};
      boolean[] fluid = new boolean[16];
      for (int i = 0; i < table.length; i++) {
         fluid[i] = !table[i].getFluidState().isEmpty();
      }

      FillGpu gpu = new FillGpu(GpuService.context(), source, codegen.noiseData(), codegen.permutations(), corners.size(),
         codegen.columnFunctions().size());
      // S7: the Beardifier's kernel table, as the game made it.
      java.lang.reflect.Field kernel = Names.declaredField(net.minecraft.world.level.levelgen.Beardifier.class, "BEARD_KERNEL");
      kernel.setAccessible(true);
      gpu.setBeardKernel((float[])kernel.get(null));
      gpu.setMaxCode(table.length - 1);
      WorldgenAccelerator.LOG.info(String.format(Locale.ROOT,
         "WGA GPU noise fill: final density with %d interpolators, %d CellSampler inputs and %d subtrees worked out once per column, CUDA source %,d KB",
         corners.size(), codegen.cellSamplers().size(), codegen.columnFunctions().size(), source.length() / 1024));
      SAMPLED.set(0);
      int batch = Config.GPU_BATCH_CHUNKS.get();

      com.wgaccel.gpu.FillBatcher batcher = batch > 0 ? new com.wgaccel.gpu.FillBatcher(gpu, batch, 2, 200L) : null;
      return new Program(random, gpu, batcher, List.copyOf(codegen.cellSamplers()), seedLo, seedHi, veins, aquiferKind, table, fluid, codegen.noiseData(),
         codegen.permutations(), corners.size(), codegen.columnFunctions().size(), codegen.rivers(), overworld, generator, fluidPicker(generator));
   }

   private static Object field(Object target, String name) throws ReflectiveOperationException {
      for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
         try {
            java.lang.reflect.Field field = Names.declaredField(type, name);
            field.setAccessible(true);
            return field.get(target);
         } catch (NoSuchFieldException ignored) {
         }
      }

      throw new NoSuchFieldException(name);
   }

   /** The state code of a fluid status type: 7 air, 8 water, 9 lava (default states), -1 anything else (CPU then). */
   private static int fluidCode(BlockState state) {
      if (state == AIR) {
         return 7;
      } else if (state == Blocks.WATER.defaultBlockState()) {
         return 8;
      } else if (state == Blocks.LAVA.defaultBlockState()) {
         return 9;
      }

      return -1;
   }

   /**
    * At the start of a chunk's fill (inside FreeTerraForged's tile stage): the chunk worked out on the GPU, or null
    * when it stays on the CPU (off, not ready, not the overworld, structures, blending, an unsupported aquifer).
    */
   public static Pending prepare(NoiseChunk noise, ChunkAccess chunk, RandomState random, int minCellY, int cellCountY) {
      Program p = program;
      boolean main = p != null && random == p.random;
      if (!main) {
         p = OTHERS.isEmpty() ? null : OTHERS.get(random);
      }

      if (p == null || failed || Config.GPU_NOISE_FILL.get() == Config.GpuFilterMode.OFF) {
         return null;
      }

      NoiseChunkAccessor access = (NoiseChunkAccessor)noise;
      if (access.wgaccel$blender() != Blender.empty()) {
         SKIP_BLENDING.increment();
         dropAhead(chunk);
         return null;
      }

      if (ModTerrain.shapes(access.wgaccel$beardifier())) {
         SKIP_MOD_TERRAIN.increment();
         dropAhead(chunk);
         return null;
      }

      if (!ReflowingRivers.shifts() && ReflowingRivers.moves(chunk.getPos().getMinBlockX() >> 4, chunk.getPos().getMinBlockZ() >> 4)) {
         SKIP_MOD_TERRAIN.increment();
         dropAhead(chunk);
         return null;
      }

      boolean structured = DensityTap.hasStructures(access.wgaccel$beardifier());
      if (structured && !Config.GPU_STRUCTURES.get()) {
         SKIP_STRUCTURES.increment();
         dropAhead(chunk);
         return null;
      }

      if (structured) {
         // S7: filled on the GPU with its Beardifier: from the look-ahead only if made from this chunk itself at its biome
         // step (afterBiomes); a stand-in's result has no structures.
         STRUCTURED.increment();
      }

      int cellWidth = access.wgaccel$cellWidth();
      int cellHeight = access.wgaccel$cellHeight();
      if (!(chunk instanceof ProtoChunk) || access.wgaccel$cellNoiseMinY() != minCellY || cellWidth <= 0 || 16 % cellWidth != 0 || cellCountY <= 0
         || (p.aquiferKind == 0) == (ConquestAquifer.vanilla(noise.aquifer()) != null)) {
         SKIP_OTHER.increment();
         return null;
      }

      boolean on = Config.GPU_NOISE_FILL.get() == Config.GpuFilterMode.ON;
      Ahead look = main ? ahead : null;
      if (look != null && on) {
         Pending ready = look.take(chunk, minCellY, cellCountY, cellWidth, cellHeight, structured);
         if (ready != null) {
            ready.program = p;
            return ready;
         }
      }

      if (structured && main) {
         dropAhead(chunk);
      }

      Object place = !on ? com.wgaccel.gpu.GpuQueue.NONE : p.batcher() != null ? (p.batcher().busy() ? null : com.wgaccel.gpu.GpuQueue.NONE)
         : com.wgaccel.gpu.GpuQueue.tryFill();
      if (place == null) {
         SKIP_BUSY.increment();
         return null;
      }

      Scratch scratchInUse = null;
      try {
         long start = System.nanoTime();
         Scratch own = SCRATCH.get();
         // A prepare inside another on this thread (see Scratch.busy) gets scratch of its own.
         Scratch scratch = own.busy ? new Scratch() : own;
         scratch.busy = true;
         scratchInUse = scratch;
         FillGpu.Job job = scratch.job;
         if (!inputs(p, noise, chunk.getPos().getMinBlockX(), chunk.getPos().getMinBlockZ(), minCellY, cellCountY, cellWidth, cellHeight, job, scratch)) {
            SKIP_OTHER.increment();
            return null;
         }

         if (Config.GPU_LOOK_AHEAD.get() == Config.GpuFilterMode.CHECK && LOOK_CHECK_TURN.getAndIncrement() % 8 == 0) {
            checkStandIn(p, chunk.getPos(), minCellY, job);
         }

         long gpuStart = System.nanoTime();
         if (scratch.codes.length < 256 * cellCountY * cellHeight) {
            scratch.codes = new byte[256 * cellCountY * cellHeight];
         }

         // The thread's own buffer: this chunk is written or compared before the thread fills another.
         byte[] codes = scratch.codes;
         if (p.batcher() != null) {
            if (!p.batcher().fill(job, codes)) {
               SKIP_BUSY.increment();
               return null;
            }
         } else {
            p.gpu.fill(job, codes);
         }
         long end = System.nanoTime();
         int sample = SAMPLED.getAndIncrement();
         if (sample < SAMPLES && main) {
            writeSample(p, job, codes, 256 * cellCountY * cellHeight, sample);
         }
         countRivers(p, job);
         boolean debug = debugChunk(chunk);
         boolean check = Config.GPU_NOISE_FILL.get() == Config.GpuFilterMode.CHECK || ELIGIBLE.getAndIncrement() % checkEvery() == 0 || debug;
         Pending pending = new Pending(chunk, minCellY, cellCountY, cellWidth, cellHeight, codes, check, gpuStart - start, end - gpuStart);
         pending.program = p;
         pending.debug = debug;
         pending.sheets = sheets(job);
         if (debug) {
            pending.used = copyJob(job);
         }
         PREP_NANOS.add(pending.prepNanos);
         GPU_NANOS.add(pending.gpuNanos);
         if (check && !snapshot(pending)) {
            SKIP_OTHER.increment();
            return null;
         }

         return pending;
      } catch (Throwable failure) {
         if (badLaunch(failure, chunk.getPos().toString())) {
            return null;
         }

         failed = true;
         broken = true;
         com.wgaccel.WgaChat.warnOff("WGA GPU noise fill off (chunks fill on the CPU from now on): {}", failure.toString());
         return null;
      } finally {
         if (scratchInUse != null) {
            scratchInUse.busy = false;
         }

         com.wgaccel.gpu.GpuQueue.release(place);
      }
   }

   /**
    * A chunk's fill inputs into the job, from its noise chunk (inside FreeTerraForged's tile stage): the CellSampler
    * values on the 17 x 17 column grid through the noise chunk's own wrapped samplers, the aquifer's cells and statuses
    * (cached in the noise chunk's aquifer), the chunk's cell range and the world's constants. False when the aquifer has
    * something the GPU does not know, or Reflowing Core cannot say how its rivers move the chunk's land
    * ({@link ReflowingRivers}; a version that only says that they do: any chunk they move).
    */
   private static boolean inputs(Program p, NoiseChunk noise, int chunkX, int chunkZ, int minCellY, int cellCountY, int cellWidth, int cellHeight,
         FillGpu.Job job, Scratch scratch) {
      if (!ReflowingRivers.shifts() && ReflowingRivers.moves(chunkX >> 4, chunkZ >> 4)) {
         return false;
      }

      NoiseChunkAccessor access = (NoiseChunkAccessor)noise;
      job.beard = beard(access.wgaccel$beardifier());
      List<Object> inputs = p.cellSamplers;
      if (p.rivers) {
         // The CellSampler values, then the rivers' numbers (part of the fingerprint, the copies and the samples as they are).
         double[] cells = ReflowingRivers.cells(job.cells, inputs.size() * 289, chunkX >> 4, chunkZ >> 4);
         if (cells == null) {
            return false;
         }

         job.cells = cells;
      } else if (job.cells == null || job.cells.length != Math.max(1, inputs.size() * 289)) {
         job.cells = new double[Math.max(1, inputs.size() * 289)];
      }

      boolean climateDepth = false;
      for (int k = 0; k < inputs.size(); k++) {
         if (BiomeInputs.isClimateDepth(inputs.get(k))) {
            climateDepth = true;
            continue;
         }

         DensityFunction wrapped = access.wgaccel$wrapped().get((DensityFunction)inputs.get(k));
         if (wrapped == null) {
            throw new IllegalStateException("the noise chunk has no wrapped form of CellSampler " + inputs.get(k));
         }

         for (int lx = 0; lx <= 16; lx++) {
            for (int lz = 0; lz <= 16; lz++) {
               job.cells[k * 289 + lx * 17 + lz] = wrapped.compute(scratch.point.at(chunkX + lx, 0, chunkZ + lz));
            }
         }
      }

      for (int k = 0; climateDepth && k < inputs.size(); k++) {
         if (BiomeInputs.isClimateDepth(inputs.get(k))) {
            if (scratch.fastCells) {
               com.wgaccel.ftf.FtfLodCells.surfaces(p.random, scratch.lastProto, job.cells, k * 289);
            } else {
               BiomeInputs.cornerSurfaces(inputs.get(k), chunkX, chunkZ, cellWidth, job.cells, k * 289);
            }
         }
      }

      int minY = minCellY * cellHeight;
      if (p.aquiferKind == 0) {
         // The disabled aquifer: only the global fluid picker (the one the generator hands its noise chunks).
         if (!picks(p.fluidPicker.get(), job, chunkX, chunkZ)) {
            return false;
         }

         job.cellsUsed = 0;
         java.util.Arrays.fill(job.grid, 0);
         job.skipAbove = Integer.MAX_VALUE;
      } else if (!aquifer(noise.aquifer(), job, scratch, chunkX, chunkZ, minY, minY + cellCountY * cellHeight - 1)) {
         return false;
      }

      job.chunkX = chunkX;
      job.chunkZ = chunkZ;
      job.cellMinY = minCellY;
      job.cellCountY = cellCountY;
      job.cellWidth = cellWidth;
      job.cellHeight = cellHeight;
      job.seedLo = p.seedLo;
      job.seedHi = p.seedHi;
      job.veins = p.veins;
      job.aquifer = p.aquiferKind | (job.conquest ? 8 : 0);
      return true;
   }

   // G4b: fills worked out ahead (config gpuLookAhead ON).
   private static volatile Ahead ahead;

   public static void stopLookAhead() {
      Ahead old = ahead; ahead = null;
      if (old != null) old.stop();
   }

   /** Releases batchers and world-owned fill programs after the server has drained chunk generation. */
   public static void stopWorld() {
      stopLookAhead();
      stopLods();
      Program old = program;
      program = null;
      if (old != null) {
         if (old.batcher() != null) {
            old.batcher().stop();
         }
         old.gpu().close();
      }

      synchronized (OTHERS) {
         for (Program other : OTHERS.values()) {
            if (other.batcher() != null) {
               other.batcher().stop();
            }
            other.gpu().close();
         }

         OTHERS.clear();
      }
   }

   /** The 4 x 4 area step: whether the look-ahead still has this chunk queued or being made (its result not ready yet). */
   public static boolean aheadPending(long key) {
      Ahead look = ahead;
      return look != null && Ahead.pending(look.states.get(key));
   }

   /** The 4 x 4 area step: the chunk queued (at the front) unless already queued, made, or done (structure terrain). */
   public static void aheadSoon(long key) {
      Ahead look = ahead;
      if (look != null && look.states.putIfAbsent(key, Ahead.QUEUED) == null) {
         look.noticed.increment();
         look.soon.add(key);
      }
   }

   /** At a new overworld chunk's structure references: its fill may be worked out ahead. */
   public static void noticed(ServerLevel level, net.minecraft.world.level.ChunkPos pos, boolean structured) {
      Ahead look = ahead;
      if (look != null && level == look.p.level()) {
         look.notice(pos, structured);
      }
   }

   /**
    * Whether the chunk's references include a structure that shapes the terrain (its Beardifier then has pieces: it
    * takes them from these references). Such chunks are filled at their noise step (run of 0.9.45: 1,610 made ahead
    * for nothing).
    */
   public static boolean structureTerrain(ChunkAccess chunk) {
      for (var entry : chunk.getAllReferences().entrySet()) {
         if (entry.getKey().terrainAdaptation() != net.minecraft.world.level.levelgen.structure.TerrainAdjustment.NONE && !entry.getValue().isEmpty()) {
            return true;
         }
      }

      return false;
   }

   /**
    * How many made chunks may wait: gpuLookAheadChunks, but at least 4,096 (about 480 MB) with a heap over 10 GB: with
    * whole 4 x 4 areas noticed, 2,048 pushed out many results before their chunks came (run of 0.9.44: 8,956 dropped).
    */
   private static int lookAheadBudget() {
      int wanted = Config.GPU_LOOK_AHEAD_CHUNKS.get();
      return Runtime.getRuntime().maxMemory() > 10L * 1024 * 1024 * 1024 ? Math.max(wanted, 4096) : wanted;
   }

   /**
    * Right after a chunk's biome step: a chunk with structure terrain has its noise chunk now (vanilla makes it in the
    * biome step, its Beardifier included), so its fill job is made from it and handed to the look-ahead at the front,
    * ready for its noise step (0.9.88's vanilla profile: these chunks filled on the CPU, Beardifier 7.9% of the CPU).
    * Anything unusual: nothing (the noise step does it as before).
    */
   public static void afterBiomes(ChunkAccess chunk, RandomState random) {
      Program p = program;
      Ahead look = ahead;
      if (p == null || failed || look == null || random != p.random || Config.GPU_NOISE_FILL.get() != Config.GpuFilterMode.ON || !Config.GPU_STRUCTURES.get()
         || !(chunk instanceof ProtoChunk)) {
         return;
      }

      try {
         NoiseChunk noise = ((com.wgaccel.mixin.access.ChunkAccessAccessor)chunk).wgaccel$noiseChunk();
         if (noise == null) {
            return;
         }

         NoiseChunkAccessor access = (NoiseChunkAccessor)noise;
         if (access.wgaccel$blender() != Blender.empty() || !DensityTap.hasStructures(access.wgaccel$beardifier())
            || ModTerrain.shapes(access.wgaccel$beardifier()) || ConquestAquifer.vanilla(noise.aquifer()) == null) {
            return;
         }

         int cellWidth = access.wgaccel$cellWidth();
         int cellHeight = access.wgaccel$cellHeight();
         net.minecraft.world.level.levelgen.NoiseSettings full = p.generator.generatorSettings().value().noiseSettings().clampToHeightAccessor(chunk);
         int minCellY = Math.floorDiv(full.minY(), full.getCellHeight());
         int cellCountY = com.wgaccel.ftf.FtfCellsGround.clampWrapCells(
            Math.min(Math.floorDiv(full.height(), full.getCellHeight()), access.wgaccel$cellCountY()),
            random, chunk, p.generator.getSeaLevel(), full);
         if (access.wgaccel$cellNoiseMinY() != minCellY || cellWidth <= 0 || 16 % cellWidth != 0 || cellCountY <= 0) {
            return;
         }

         Scratch scratch = new Scratch();
         if (inputs(p, noise, chunk.getPos().getMinBlockX(), chunk.getPos().getMinBlockZ(), minCellY, cellCountY, cellWidth, cellHeight, scratch.job, scratch)) {
            look.submitPrepared(Mc.key(chunk.getPos()), scratch.job);
         }
      } catch (Throwable ignored) {
         // The noise step fills it as before.
      }
   }

   private static void dropAhead(ChunkAccess chunk) {
      Ahead look = ahead;
      if (look != null) {
         look.drop(chunk.getPos());
      }
   }

   /**
    * The look-ahead: chunks noticed at their structure references are queued; two threads take up to 64 at a time, make
    * their inputs from stand-in chunks ({@link #standIn}, proven the same as the real chunks' by gpuLookAhead CHECK), run
    * them in one launch per kernel ({@link FillGpu#fillBatch}, on the thread's own lane) and keep the codes until the
    * chunk's noise step takes them ({@link #take}: only when its cell range is the one the stand-in had; chunks with
    * structure terrain or blending never get here). At most {@code budget} results wait; the oldest are dropped.
    */
   private static final class Ahead {
      private static final Object QUEUED = new Object();
      private static final Object DONE = new Object();
      private record Prepared(FillGpu.Job job) {}
      /** Unique ownership token: an older worker cannot publish into a newer request for the same chunk. */
      private static final class Work {
         final FillGpu.Job prepared;
         Work(Object queued) { this.prepared = queued instanceof Prepared real ? real.job : null; }
      }
      private static boolean pending(Object state) {
         return state == QUEUED || state instanceof Prepared || state instanceof Work;
      }
      private static final int DONE_KEEP = 65_536;
      private static final int BATCH = 64;

      /** real: made from the chunk's own noise chunk at its biome step (structure pieces included), not a stand-in. */
      private record Result(int minCellY, int cellCountY, int cellWidth, int cellHeight, byte[] codes, boolean real, long hash1, long hash2, int[] sheets) {
      }

      /** Results whose inputs were no longer the chunk's at its noise step (not used; the chunk filled the usual way). */
      final LongAdder inputsChanged = new LongAdder();
      private final AtomicInteger inputsLogged = new AtomicInteger();

      /** Jobs made from real chunks (structure chunks at their biome step), used instead of a stand-in for their keys. */
      final LongAdder preparedMade = new LongAdder();
      final LongAdder preparedUsed = new LongAdder();

      /** A structure chunk's job from its real noise chunk: queued at the front, made like the others (marked real). */
      void submitPrepared(long key, FillGpu.Job job) {
         if (this.stopped) return;
         // Keep source identity and inputs together with the queued request, rather than in separately raced maps.
         Object before = this.states.put(key, new Prepared(job));
         if (before instanceof Result) this.readyCount.decrementAndGet();
         this.soon.add(key);
      }

      final Program p;
      private final int budget;
      private final java.util.concurrent.LinkedBlockingQueue<Long> wanted = new java.util.concurrent.LinkedBlockingQueue<>();
      /** The noticed chunks themselves (real chunks, their noise step next): made before the area mates queued earlier. */
      private final java.util.concurrent.LinkedBlockingQueue<Long> soon = new java.util.concurrent.LinkedBlockingQueue<>();
      private final java.util.concurrent.ConcurrentHashMap<Long, Object> states = new java.util.concurrent.ConcurrentHashMap<>();
      private final java.util.concurrent.ConcurrentLinkedQueue<Long> readyOrder = new java.util.concurrent.ConcurrentLinkedQueue<>();
      private final AtomicInteger readyCount = new AtomicInteger();
      private final java.util.concurrent.ConcurrentLinkedQueue<Long> doneOrder = new java.util.concurrent.ConcurrentLinkedQueue<>();
      private final AtomicInteger doneCount = new AtomicInteger();
      private final List<Thread> threads = new ArrayList<>();
      private volatile boolean stopped;
      final LongAdder noticed = new LongAdder();
      final LongAdder areaMates = new LongAdder();
      private static final long WORK_WAIT_NANOS = 600_000L;
      final LongAdder waited = new LongAdder();
      final LongAdder waitedInTime = new LongAdder();
      final LongAdder structuredSkipped = new LongAdder();
      final LongAdder made = new LongAdder();
      final LongAdder used = new LongAdder();
      final LongAdder late = new LongAdder();
      final LongAdder mismatched = new LongAdder();
      final LongAdder dropped = new LongAdder();
      final LongAdder skipped = new LongAdder();
      final LongAdder batches = new LongAdder();
      final LongAdder inputNanos = new LongAdder();
      final LongAdder gpuNanos = new LongAdder();
      private final AtomicInteger failures = new AtomicInteger();

      Ahead(Program p, int budget) {
         this.p = p;
         this.budget = budget;
         // Two threads: three (run AF) made smaller launches and more GPU time per chunk (3.2 -> 5.1 ms) for few more ready.
         // FreeTerraForged without tiles (1.0.0013): a stand-in's chunk cells are the heavy part and are made here (shared
         // with the chunk, FtfChunkCells), so more threads ({@link com.wgaccel.ftf.FtfSlowPaths#lookAheadThreads}).
         for (int i = 0; i < com.wgaccel.ftf.FtfSlowPaths.lookAheadThreads(2); i++) {
            Thread thread = new Thread(this::run, "WGA GPU look-ahead " + i);
            thread.setDaemon(true);
            thread.setPriority(Thread.NORM_PRIORITY - 1);
            this.threads.add(thread);
            thread.start();
         }
      }

      void stop() {
         this.stopped = true;
         this.soon.clear(); this.wanted.clear();
         for (Thread thread : this.threads) {
            thread.interrupt();
         }
      }

      void notice(net.minecraft.world.level.ChunkPos pos, boolean structured) {
         long self = Mc.key(pos);
         if (com.wgaccel.c2me.AreaStep.on()) {
            // The 4 x 4 area step queues the chunks itself (only its areas' chunks wait in line); here only the chunks
            // with structure terrain are marked, so the area job leaves them to their noise step.
            if (structured) {
               this.structuredSkipped.increment();
               this.drop(pos);
            }

            return;
         }

         if (structured) {
            this.structuredSkipped.increment();
            this.drop(pos);
         } else if (this.states.putIfAbsent(self, QUEUED) == null) {
            this.noticed.increment();
            this.soon.add(self);
         } else if (this.states.get(self) == QUEUED) {
            // Queued already as an area mate: to the front now (the maker skips the copy it meets later).
            this.soon.add(self);
         }

         if (!Config.GPU_AREA_BATCHES.get()) {
            return;
         }

         // S5: the chunk's whole aligned 4 x 4 area at once, so the launches are bigger (a mate whose noise step comes
         // with another cell range, structures or blending simply does not use its result).
         int ax = Mc.x(pos) & ~3;
         int az = Mc.z(pos) & ~3;
         for (int dx = 0; dx < 4; dx++) {
            for (int dz = 0; dz < 4; dz++) {
               if (this.noticeOne(Mc.key(ax + dx, az + dz)) && (ax + dx != Mc.x(pos) || az + dz != Mc.z(pos))) {
                  this.areaMates.increment();
               }
            }
         }
      }

      private boolean noticeOne(long key) {
         if (this.states.putIfAbsent(key, QUEUED) == null) {
            this.noticed.increment();
            this.wanted.add(key);
            return true;
         }

         return false;
      }

      void drop(net.minecraft.world.level.ChunkPos pos) {
         // A QUEUED chunk now DONE: its maker skips it when it sees this.
         if (this.done(Mc.key(pos)) instanceof Result) {
            this.readyCount.decrementAndGet();
         }
      }

      /**
       * The chunk's step has run (or it was dropped): marked DONE, so an area mate's notice never queues it again (run
       * of 0.9.44: a third of the look-ahead's GPU work was such chunks, made again and never used). The newest 65,536
       * are remembered. Returns what the chunk had before.
       */
      private Object done(long key) {
         Object before = this.states.put(key, DONE);
         if (before != DONE) {
            this.doneOrder.add(key);
            if (this.doneCount.incrementAndGet() > DONE_KEEP) {
               Long old = this.doneOrder.poll();
               if (old != null) {
                  this.doneCount.decrementAndGet();
                  this.states.remove(old, DONE);
               }
            }
         }

         return before;
      }

      /** The chunk's ready fill as a pending write (or check), or null: not made yet, or made for another cell range. */
      Pending take(ChunkAccess chunk, int minCellY, int cellCountY, int cellWidth, int cellHeight) {
         return this.take(chunk, minCellY, cellCountY, cellWidth, cellHeight, false);
      }

      /** As take; with realOnly (a structure chunk) only a result made from the real chunk is used. */
      Pending take(ChunkAccess chunk, int minCellY, int cellCountY, int cellWidth, int cellHeight, boolean realOnly) {
         long waitKey = Mc.key(chunk.getPos());
         Object curState = this.states.get(waitKey);
         if (pending(curState)) {
            // Still queued or on the card: to the front, and if already in-flight on the GPU (Work), allow a short wait.
            this.soon.add(waitKey);
            this.waited.increment();
            if (curState instanceof Work) {
               long until = System.nanoTime() + WORK_WAIT_NANOS;
               while (this.states.get(waitKey) instanceof Work && System.nanoTime() < until) {
                  java.util.concurrent.locks.LockSupport.parkNanos(150_000L);
               }
            }

            if (this.states.get(waitKey) instanceof Result) {
               this.waitedInTime.increment();
            }
         }

         long key = Mc.key(chunk.getPos());
         Object state = this.done(key);
         if (!(state instanceof Result result)) {
            if (pending(state)) {
               // Still waiting or being made: the maker skips it, as it is DONE now.
               this.late.increment();
            }

            return null;
         }

         this.readyCount.decrementAndGet();
         if (realOnly && !result.real) {
            return null;
         }

         if (result.minCellY != minCellY || result.cellCountY != cellCountY || result.cellWidth != cellWidth || result.cellHeight != cellHeight) {
            this.mismatched.increment();
            return null;
         }

         // The identical-world rule (the user, 2026-10-22): a result made earlier (a stand-in's, or a structure chunk's at
         // its biome step) is used only if the chunk's own inputs now are the same as the ones it was made from (0.11.0's
         // only fill difference: a structure chunk's job made at its biome step, its inputs changed by the noise step;
         // the GPU from the noise step's inputs gave the game's blocks). The same inputs give the same blocks.
         String changed = this.changedInputs(chunk, result);
         if (changed != null) {
            this.inputsChanged.increment();
            if (this.inputsLogged.incrementAndGet() <= 8) {
               WorldgenAccelerator.LOG.info("WGA GPU look-ahead: chunk {}'s inputs changed since its {} was made ({}); filled the usual way", chunk.getPos(),
                  result.real ? "structure-chunk job (at its biome step)" : "stand-in", changed);
            }

            return null;
         }

         this.used.increment();
         countRivers(this.p, this.verify.get().job);
         if (result.real) {
            this.preparedUsed.increment();
         }
         boolean debug = debugChunk(chunk);
         boolean check = ELIGIBLE.getAndIncrement() % checkEvery() == 0 || debug;
         Pending pending = new Pending(chunk, minCellY, cellCountY, cellWidth, cellHeight, result.codes, check, 0L, 0L);
         pending.fromAhead = true;
         pending.debug = debug;
         pending.real = result.real;
         pending.sheets = result.sheets;
         pending.program = this.p;
         if (debug) {
            // changedInputs just made the chunk's own inputs (the same fingerprint as the stand-in's).
            pending.used = copyJob(this.verify.get().job);
         }
         if (check && !snapshot(pending)) {
            SKIP_OTHER.increment();
            return null;
         }

         return pending;
      }

      private final ThreadLocal<Scratch> verify = ThreadLocal.withInitial(Scratch::new);

      String memorySummary() {
         return String.format(Locale.ROOT, "fill look-ahead states %,d (results %,d), queues %,d + %,d, done %,d", this.states.size(),
            this.readyCount.get(), this.wanted.size(), this.soon.size(), this.doneCount.get());
      }

      /** Verifies that the chunk's inputs at noise-fill time still match the 128-bit fingerprint saved when made ahead. */
      private String changedInputs(ChunkAccess chunk, Result made) {
         try {
            NoiseChunk noise = ((com.wgaccel.mixin.access.ChunkAccessAccessor)chunk).wgaccel$noiseChunk();
            if (noise == null) {
               return "no noise chunk to compare with";
            }

            Scratch scratch = this.verify.get();
            if (!inputs(this.p, noise, chunk.getPos().getMinBlockX(), chunk.getPos().getMinBlockZ(), made.minCellY, made.cellCountY, made.cellWidth,
               made.cellHeight, scratch.job, scratch)) {
               return "its aquifer has something the GPU does not know";
            }

            long h1 = hashInputs(scratch.job, 0x9E3779B97F4A7C15L);
            long h2 = hashInputs(scratch.job, 0xBF58476D1CE4E5B9L);
            return h1 == made.hash1 && h2 == made.hash2 ? null : "input fingerprint mismatch";
         } catch (Throwable failure) {
            return failure.toString();
         }
      }

      private void run() {
         com.wgaccel.gpu.GpuStreams.background();
         List<Long> keys = new ArrayList<>();
         List<FillGpu.Job> jobs = new ArrayList<>();
         List<byte[]> codes = new ArrayList<>();
         List<Long> made = new ArrayList<>();
         List<Work> claims = new ArrayList<>();
         java.util.Set<Long> inBatch = new java.util.HashSet<>();
         Scratch workerScratch = new Scratch();
         FillGpu.Job[] batchJobs = new FillGpu.Job[BATCH];
         for (int i = 0; i < BATCH; i++) {
            batchJobs[i] = new FillGpu.Job();
         }
         while (!this.stopped) {
            keys.clear();
            try {
               Long first = this.soon.poll();
               boolean urgent = first != null;
               if (first == null) {
                  first = this.wanted.poll(5, java.util.concurrent.TimeUnit.MILLISECONDS);
               }

               if (first == null) {
                  continue;
               }

               keys.add(first);
               int limit = urgent ? 4 : BATCH;
               int drainedSoon = this.soon.drainTo(keys, limit - keys.size());
               urgent |= drainedSoon > 0;
               if (!urgent) {
                  this.wanted.drainTo(keys, BATCH - keys.size());
                  if (keys.size() < BATCH) {
                     // Nobody waits on these yet: a moment for more to gather into the launch.
                     Long more = this.wanted.poll(10, java.util.concurrent.TimeUnit.MILLISECONDS);
                     if (more != null) {
                        keys.add(more);
                        this.wanted.drainTo(keys, BATCH - keys.size());
                     }
                  }
               }
            } catch (InterruptedException interrupted) {
               break;
            }

            jobs.clear();
            codes.clear();
            made.clear();
            claims.clear();
            long start = System.nanoTime();
            inBatch.clear();
            for (Long key : keys) {
               if (!inBatch.add(key)) {
                  continue;
               }

               Object queued = this.states.get(key);
               Work claim = new Work(queued);
               if ((queued != QUEUED && !(queued instanceof Prepared)) || !this.states.replace(key, queued, claim)) {
                  this.skipped.increment();
                  continue;
               }

               try {
                  FillGpu.Job prepared = claim.prepared;
                  FillGpu.Job job = prepared != null ? prepared : standIn(this.p, Mc.chunk(key), Integer.MIN_VALUE, workerScratch, batchJobs[jobs.size()]);
                  if (job == null) {
                     this.states.remove(key, claim);
                     this.skipped.increment();
                     continue;
                  }

                  jobs.add(job);
                  codes.add(new byte[256 * job.cellCountY * job.cellHeight]);
                  made.add(key);
                  claims.add(claim);
               } catch (Throwable failure) {
                  this.states.remove(key, claim);
                  this.skipped.increment();
                  int failed = this.failures.incrementAndGet();
                  if (failed == 1) {
                     // The first with its stack (a message alone could not say where: a user's 2,288-tall world, 1 Nov 2026).
                     WorldgenAccelerator.LOG.warn("WGA GPU look-ahead: chunk {}'s stand-in failed", Mc.chunk(key), failure);
                  } else if (failed <= 8) {
                     WorldgenAccelerator.LOG.warn("WGA GPU look-ahead: chunk {}'s stand-in failed: {}", Mc.chunk(key), failure.toString());
                  }
               }
            }

            long gpuStart = System.nanoTime();
            this.inputNanos.add(gpuStart - start);
            if (jobs.isEmpty()) {
               continue;
            }

            try {
               this.p.gpu.fillBatch(jobs, codes);
            } catch (Throwable failure) {
               if (badLaunch(failure, "the look-ahead's " + made.size() + " chunks")) {
                  // None of the launch's codes are kept: those chunks fill the usual way at their noise step.
                  for (int i = 0; i < made.size(); i++) {
                     this.states.remove(made.get(i), claims.get(i));
                  }

                  continue;
               }

               com.wgaccel.WgaChat.warnOff("WGA GPU look-ahead off: {}", failure.toString());
               ahead = null;
               this.stop();
               return;
            }

            this.gpuNanos.add(System.nanoTime() - gpuStart);
            this.batches.increment();
            for (int i = 0; i < made.size(); i++) {
               FillGpu.Job job = jobs.get(i);
               Long key = made.get(i);
               Work claim = claims.get(i);
               boolean real = claim.prepared != null;
               if (real) {
                  this.preparedMade.increment();
               }

               Result result = new Result(job.cellMinY, job.cellCountY, job.cellWidth, job.cellHeight, codes.get(i), real,
                  hashInputs(job, 0x9E3779B97F4A7C15L), hashInputs(job, 0xBF58476D1CE4E5B9L), sheets(job));
               if (!this.stopped && this.states.replace(key, claim, result)) {
                  this.made.increment();
                  this.readyCount.incrementAndGet();
                  this.readyOrder.add(key);
               } else this.states.remove(key, claim);
            }

            // Past the budget: the oldest results go (chunks noticed but never filled, at the edge of what was asked).
            while (this.readyCount.get() > this.budget) {
               Long old = this.readyOrder.poll();
               if (old == null) {
                  break;
               }

               Object state = this.states.get(old);
               if (state instanceof Result && this.states.remove(old, state)) {
                  this.readyCount.decrementAndGet();
                  this.dropped.increment();
               }
            }
         }
      }

      String summary() {
         long b = Math.max(1, this.batches.sum());
         long m = Math.max(1, this.made.sum());
         return String.format(Locale.ROOT, "; look-ahead: %,d noticed (%,d as area mates, %,d with structure terrain skipped), %,d made in %,d launches (%.1f chunks each; inputs %.2f ms and GPU %.2f ms per chunk on its own threads), %,d used, %,d not ready in time (%,d waited for, %,d of them in time), %,d other cell range, %,d dropped, %,d waiting of %,d, structure chunks made at their biome step %,d (%,d used), %,d not used: inputs changed since made",
            this.noticed.sum(), this.areaMates.sum(), this.structuredSkipped.sum(), this.made.sum(), this.batches.sum(), (double)this.made.sum() / b, this.inputNanos.sum() / 1.0e6 / m, this.gpuNanos.sum() / 1.0e6 / m,
            this.used.sum(), this.late.sum(), this.waited.sum(), this.waitedInTime.sum(), this.mismatched.sum(), this.dropped.sum(), this.readyCount.get(), this.budget, this.preparedMade.sum(), this.preparedUsed.sum(), this.inputsChanged.sum());
      }
   }

   // G4b.0: the look-ahead's way of making a chunk's inputs, checked against the real chunk's (config gpuLookAhead).
   private static final ThreadLocal<Scratch> STAND_IN = ThreadLocal.withInitial(Scratch::new);
   private static final AtomicInteger LOOK_CHECK_TURN = new AtomicInteger();
   private static final LongAdder LOOK_CHECKED = new LongAdder();
   private static final LongAdder LOOK_DIFFERENT = new LongAdder();
   private static final LongAdder LOOK_FAILED = new LongAdder();
   private static final LongAdder LOOK_NANOS = new LongAdder();
   private static final AtomicInteger LOOK_LOGGED = new AtomicInteger();
   private static volatile java.lang.reflect.Method beginTileStage;
   private static volatile java.lang.reflect.Method endTileStage;

   @SuppressWarnings("unchecked")
   static java.util.function.Supplier<Aquifer.FluidPicker> fluidPicker(NoiseBasedChunkGenerator generator) throws ReflectiveOperationException {
      return (java.util.function.Supplier<Aquifer.FluidPicker>)field(generator, "globalFluidPicker");
   }

   /**
    * A chunk's inputs made without the game's chunk: a stand-in ProtoChunk, its own noise chunk (an empty Beardifier as
    * the game makes for a chunk without structures, no blending, cut to the ground as the game's would be) and FreeTerraForged's tile stage around the reading, as
    * doFill has it. The chunk's cell range: minCellY as the game's, the count the stand-in's noise chunk gives. Null
    * when the aquifer has something the GPU does not know. The job is this thread's own (reused).
    */
   private static FillGpu.Job standIn(Program p, net.minecraft.world.level.ChunkPos pos, int minCellY, Scratch scratch) throws ReflectiveOperationException {
      return standIn(p, pos, minCellY, scratch, scratch.job);
   }

   private static FillGpu.Job standIn(Program p, net.minecraft.world.level.ChunkPos pos, int minCellY, Scratch scratch, FillGpu.Job job) throws ReflectiveOperationException {
      return standIn(p, pos, minCellY, scratch, job, null, 0);
   }

   /** As above; with prelim, also the noise chunk's preliminary surface at the chunk's four cell corners (x, z; x + 16, z; x, z + 16; x + 16, z + 16). */
   private static FillGpu.Job standIn(Program p, net.minecraft.world.level.ChunkPos pos, int minCellY, Scratch scratch, FillGpu.Job job, double[] prelim,
         int fastStride) throws ReflectiveOperationException {
      net.minecraft.world.level.chunk.ProtoChunk proto = Mc.emptyChunk(pos, p.level, p.level.registryAccess());
      scratch.lastProto = proto;
      net.minecraft.world.level.levelgen.NoiseGeneratorSettings settings = p.generator.generatorSettings().value();
      // A fast LOD stand-in (FtfLodCells): FreeTerraForged's cells for its read columns only, no regions built around it.
      boolean fastCells = fastStride > 0 && com.wgaccel.ftf.FtfLodCells.prepare(p.random, proto, fastStride);
      if (!fastCells) {
         com.wgaccel.ftf.FtfRegionsAhead.ensureAround(p.random, Mc.x(pos), Mc.z(pos));
      }

      NoiseChunk noise = NoiseChunk.forChunk(proto, p.random, Mc.noStructures(), settings,
         p.fluidPicker.get(), Blender.empty());
      tileStage(noise, true);
      scratch.fastCells = fastCells;
      try {
         NoiseChunkAccessor access = (NoiseChunkAccessor)noise;
         net.minecraft.world.level.levelgen.NoiseSettings full = settings.noiseSettings().clampToHeightAccessor(proto);
         int fullCells = Math.floorDiv(full.height(), full.getCellHeight());
         int cellCountY = com.wgaccel.ftf.FtfCellsGround.clampWrapCells(
            Math.min(fullCells, access.wgaccel$cellCountY()),
            p.random, proto, p.generator.getSeaLevel(), full);
         if (minCellY == Integer.MIN_VALUE) {
            // As NoiseBasedChunkGenerator.fillFromNoise works it out.
            minCellY = Math.floorDiv(full.minY(), full.getCellHeight());
         }

         if (!inputs(p, noise, pos.getMinBlockX(), pos.getMinBlockZ(), minCellY, cellCountY, access.wgaccel$cellWidth(), access.wgaccel$cellHeight(),
               job, scratch)) {
            return null;
         }

         if (prelim != null) {
            // As the surface's inputs read them (SurfaceAhead.filled): the 16-block cell corners around the chunk, each
            // shared by four chunks (PrelimCorners: one scan of the density down the world's height each).
            int cellX = pos.getMinBlockX() >> 4 << 4;
            int cellZ = pos.getMinBlockZ() >> 4 << 4;
            boolean fast = fastStride > 0;
            prelim[0] = PrelimCorners.get(p.random, fast, cellX, cellZ, noise);
            prelim[1] = PrelimCorners.get(p.random, fast, cellX + 16, cellZ, noise);
            prelim[2] = PrelimCorners.get(p.random, fast, cellX, cellZ + 16, noise);
            prelim[3] = PrelimCorners.get(p.random, fast, cellX + 16, cellZ + 16, noise);
         }

         return job;
      } finally {
         scratch.fastCells = false;
         tileStage(noise, false);
      }
   }

   /**
    * The preliminary surface at 16-block corners for the LOD stand-ins, shared: a corner is the same for the four chunks
    * around it (the router's initialDensityWithoutJaggedness scanned down from the top; in a 768-block world it was the
    * largest cost of a stand-in). Kept per world (its RandomState) and per kind of stand-in (fast ones read other
    * FreeTerraForged cells); emptied when it grows past its size.
    */
   static final class PrelimCorners {
      private static final int MAX = 1 << 18;
      private static final java.util.concurrent.ConcurrentHashMap<Long, Integer> CORNERS = new java.util.concurrent.ConcurrentHashMap<>();
      private static volatile Object owner;

      static double get(Object random, boolean fast, int x, int z, NoiseChunk noise) {
         if (owner != random) {
            synchronized (PrelimCorners.class) {
               if (owner != random) {
                  CORNERS.clear();
                  owner = random;
               }
            }
         }

         // x and z are multiples of 16: their block positions >> 4 fit 27 bits each.
         long key = ((long)(x >> 4) & 0x7FFFFFFL) << 28 | ((long)(z >> 4) & 0x7FFFFFFL) << 1 | (fast ? 1L : 0L);
         Integer known = CORNERS.get(key);
         if (known != null) {
            return known;
         }

         int level = (int)noise.preliminarySurfaceLevel(x, z);
         if (CORNERS.size() >= MAX) {
            CORNERS.clear();
         }

         CORNERS.put(key, level);
         return level;
      }
   }

   /**
    * LOD prototype ({@link LodColumns}): the overworld fill program's stand-ins (no structures, no blending) for chunks
    * nobody generates, worked out in one launch as the look-ahead does. One per thread: the jobs and scratch are its own.
    */
   public static final class StandIns {
      private final Program p;
      private final Scratch scratch = new Scratch();
      private final FillGpu.Job[] pool;
      /** Per job (index for index with the fill's lists): the preliminary surface corners, made when {@link #prelims} is set. */
      private final double[][] prelim;
      /** Per job: the empty chunk its stand-in was made for (FreeTerraForged's cells on it). */
      private final net.minecraft.world.level.chunk.ChunkAccess[] protos;
      /** Whether the fills also make each chunk's preliminary surface corners (for its surface, LodSurface). */
      public boolean prelims;
      /** Above 0: the stand-ins are fast ones at this stride (FtfLodCells: FreeTerraForged's cells for the read columns only). */
      public int fastStride;
      public long inputNanos;
      public long gpuNanos;
      public int standInsFailed;

      private StandIns(Program p, int size) {
         this.p = p;
         this.pool = new FillGpu.Job[size];
         this.prelim = new double[size][4];
         this.protos = new net.minecraft.world.level.chunk.ChunkAccess[size];
         for (int i = 0; i < size; i++) {
            this.pool[i] = new FillGpu.Job();
         }
      }

      /**
       * For the overworld's program, or null when it is not ready (off, still compiling) or broken. Kept after a checked
       * chunk came out different: the LODs do not need every block right.
       */
      public static StandIns create(int size) {
         Program p = program != null ? program : forLods();
         return p == null || broken ? null : new StandIns(p, size);
      }

      /** Whether {@link #create} gives stand-ins now (the overworld's program is made and not broken). */
      public static boolean ready() {
         return (program != null || lodProgram != null) && !broken;
      }

      /** Whether the overworld's program is still being made (so {@link #create} may give stand-ins later). */
      public static boolean coming() {
         return compiling;
      }

      /** Why {@link #create} gives null: "off" when the program is broken or the fill is off, else "not ready". */
      public static String unavailable() {
         return broken || Config.GPU_NOISE_FILL.get() == Config.GpuFilterMode.OFF || Config.GPU_MODE.get() == Config.GpuMode.OFF ? "GPU fill off (see the log)"
            : "GPU fill not ready";
      }

      public ServerLevel level() {
         return this.p.level;
      }

      /** The i-th filled chunk's empty stand-in chunk (holding its FreeTerraForged cells). */
      public net.minecraft.world.level.chunk.ChunkAccess proto(int i) {
         return this.protos[i];
      }

      /** The i-th filled chunk's preliminary surface corners (with {@link #prelims}). */
      public double[] prelim(int i) {
         return this.prelim[i];
      }

      /** The fill program's RandomState (the surface program must be the same world's). */
      public net.minecraft.world.level.levelgen.RandomState random() {
         return this.p.random;
      }

      /** The fill codes' block states (code & 15 indexes it; 10 is Conquest's water sheet, a water state). */
      public BlockState[] table() {
         return this.p.table;
      }

      /**
       * The chunks' fills into jobs and codes (index for index; a chunk whose stand-in failed is left out of both, its
       * position out of done). Only every stride-th column in x and z (1, 2, 4, 8 or 16), its codes indexed
       * ((ly * n + lz / stride) * n + lx / stride) with n = 16 / stride and ly = y - job.cellMinY * job.cellHeight.
       */
      public void fill(List<net.minecraft.world.level.ChunkPos> chunks, int stride, List<net.minecraft.world.level.ChunkPos> done, List<FillGpu.Job> jobs,
            List<byte[]> codes) {
         this.prepare(chunks, stride, done, jobs, codes);
         this.launch(jobs, codes);
      }

      /** The CPU half of {@link #fill}: the chunks' stand-in jobs and code arrays, not yet launched. */
      public void prepare(List<net.minecraft.world.level.ChunkPos> chunks, int stride, List<net.minecraft.world.level.ChunkPos> done, List<FillGpu.Job> jobs,
            List<byte[]> codes) {
         long start = System.nanoTime();
         for (net.minecraft.world.level.ChunkPos pos : chunks) {
            if (jobs.size() >= this.pool.length) {
               throw new IllegalArgumentException("more chunks than the batch holds (" + this.pool.length + ")");
            }

            FillGpu.Job job;
            try {
               job = standIn(this.p, pos, Integer.MIN_VALUE, this.scratch, this.pool[jobs.size()], this.prelims ? this.prelim[jobs.size()] : null,
                  this.fastStride);
            } catch (Throwable failure) {
               if (this.standInsFailed++ == 0) {
                  WorldgenAccelerator.LOG.warn("WGA LOD columns: chunk {}'s stand-in failed", pos, failure);
               }

               continue;
            }

            if (job == null) {
               this.standInsFailed++;
               continue;
            }

            job.stride = stride;
            this.protos[jobs.size()] = this.scratch.lastProto;
            done.add(pos);
            jobs.add(job);
            codes.add(new byte[job.codeCount()]);
         }

         this.inputNanos += System.nanoTime() - start;
      }

      /**
       * The GPU half of {@link #fill}: one launch for the jobs, which may come from several StandIns of the same program
       * (one thread launching for others, DhLodGenerator).
       */
      public void launch(List<FillGpu.Job> jobs, List<byte[]> codes) {
         long gpuStart = System.nanoTime();
         if (!jobs.isEmpty()) {
            this.p.gpu.fillBatch(jobs, codes);
         }

         this.gpuNanos += System.nanoTime() - gpuStart;
      }

      /** Whether two StandIns launch through the same GPU program (their jobs may share a launch). */
      public boolean sameProgram(StandIns other) {
         return other != null && other.p == this.p;
      }
   }

   /** FreeTerraForged's NoiseChunkTileOwner.beginTileStage / endTileStage on the noise chunk (by name: FTF is optional). */
   static void tileStage(NoiseChunk noise, boolean begin) throws ReflectiveOperationException {
      if (tileOwner == null) {
         try {
            Class<?> owner = Names.forName("etcodehome.freeterraforged.world.worldgen.densityfunction.tile.NoiseChunkTileOwner");
            endTileStage = Names.method(owner, "freeterraforged$endTileStage");
            beginTileStage = Names.method(owner, "freeterraforged$beginTileStage");
            tileOwner = owner;
         } catch (ClassNotFoundException absent) {
            // No FreeTerraForged (C2, vanilla: 0.9.79's look-ahead failed on every stand-in here): no tile stage.
            tileOwner = Void.class;
         }
      }

      if (tileOwner.isInstance(noise)) {
         (begin ? beginTileStage : endTileStage).invoke(noise);
      }
   }

   private static volatile Class<?> tileOwner;

   private static final AtomicInteger DIFFER_SAMPLES = new AtomicInteger();

   /**
    * After a fill difference: the chunk's inputs made again from its own noise chunk, run on the GPU again and compared
    * with the blocks that were used (and, for a stand-in's result, a fresh stand-in's inputs with the real ones), so the
    * log says whether the inputs or the GPU code differ. The real job is saved as wgaccel-noise-fill-sample-10N.bin for
    * cudaFillBench. Diagnostics only: anything failing here is just reported.
    */
   private static String diagnose(Pending pending) {
      Program p = pending.program;
      if (p == null) {
         return "";
      }

      ChunkAccess chunk = pending.chunk;
      StringBuilder out = new StringBuilder();
      try {
         NoiseChunk noise = ((com.wgaccel.mixin.access.ChunkAccessAccessor)chunk).wgaccel$noiseChunk();
         if (noise == null) {
            return "; (no noise chunk to diagnose)";
         }

         Scratch scratch = new Scratch();
         if (!inputs(p, noise, chunk.getPos().getMinBlockX(), chunk.getPos().getMinBlockZ(), pending.minCellY, pending.cellCountY, pending.cellWidth,
            pending.cellHeight, scratch.job, scratch)) {
            return "; (its aquifer has something the GPU does not know)";
         }

         int blocks = 256 * pending.cellCountY * pending.cellHeight;
         byte[] again = new byte[Math.max(pending.codes.length, blocks)];
         p.gpu.fill(scratch.job, again);
         int differ = 0;
         for (int i = 0; i < blocks; i++) {
            differ += again[i] != pending.codes[i] ? 1 : 0;
         }

         out.append(String.format(Locale.ROOT, "; the GPU again from the chunk's own inputs: %,d of %,d codes differ from the ones used", differ, blocks));
         if (pending.used != null) {
            String changed = difference(scratch.job, pending.used);
            out.append("; its inputs now against those at fill time: ").append(changed == null ? "the same" : changed);
         }
         if (pending.fromAhead && !pending.real) {
            FillGpu.Job made = standIn(p, chunk.getPos(), pending.minCellY, new Scratch());
            String difference = made == null ? "the stand-in's aquifer has an unknown fluid" : difference(scratch.job, made);
            out.append("; a new stand-in's inputs: ").append(difference == null ? "the same as the chunk's" : difference);
         }

         byte[] game = gameCodes(p, chunk, pending.minCellY * pending.cellHeight, blocks);
         int gameDiffer = 0;
         for (int i = 0; i < blocks; i++) {
            gameDiffer += (again[i] & 15) != game[i] ? 1 : 0;
         }

         out.append(String.format(Locale.ROOT, "; and %,d differ from the game's blocks", gameDiffer));
         try {
            // The same inputs through the batched kernels (the look-ahead's), alone and beside a copy of themselves.
            byte[] one = new byte[again.length];
            p.gpu.fillBatch(List.of(scratch.job), List.of(one));
            byte[] two = new byte[again.length];
            byte[] twoMate = new byte[again.length];
            p.gpu.fillBatch(List.of(copyJob(scratch.job), scratch.job), List.of(twoMate, two));
            int oneSingle = 0, oneGame = 0, twoSingle = 0, twoGame = 0;
            for (int i = 0; i < blocks; i++) {
               oneSingle += one[i] != again[i] ? 1 : 0;
               oneGame += (one[i] & 15) != game[i] ? 1 : 0;
               twoSingle += two[i] != again[i] ? 1 : 0;
               twoGame += (two[i] & 15) != game[i] ? 1 : 0;
            }

            out.append(String.format(Locale.ROOT, "; batched kernels alone: %,d differ from the single fill, %,d from the game; second of two: %,d and %,d",
               oneSingle, oneGame, twoSingle, twoGame));
         } catch (Throwable failure) {
            out.append("; (batched fill failed: ").append(failure).append(')');
         }
         out.append(explain(p, scratch.job, noise, again, game, pending.minCellY * pending.cellHeight, blocks));
         int index = DIFFER_SAMPLES.getAndIncrement();
         if (index < 8) {
            writeSample(p, scratch.job, again, blocks, 100 + index, game);
            out.append("; saved as wgaccel-noise-fill-sample-").append(100 + index).append(".bin");
         }
      } catch (Throwable failure) {
         out.append("; (diagnosing failed: ").append(failure).append(')');
      }

      return out.toString();
   }

   /**
    * For the first few blocks that differ from the game's: the block, both codes, Conquest ReTerraForged's five numbers
    * for its column (when its aquifer wraps this chunk's), and what the chunk's own aquifer answers there for a density
    * just above and just below 0. If the game's block is the answer for one sign and the GPU's for the other, the two
    * disagree on the density's sign at that block; if the game's block is neither, something else differs (6 Dec 2026:
    * a Conquest EA-5 difference whose sample could not tell).
    */
   private static String explain(Program p, FillGpu.Job job, NoiseChunk noise, byte[] gpu, byte[] game, int minY, int blocks) {
      StringBuilder out = new StringBuilder();
      Aquifer aquifer = noise.aquifer();
      int shown = 0;
      for (int t = 0; t < blocks && shown < 4; t++) {
         int gpuCode = gpu[t] & 15;
         if (gpuCode == game[t]) {
            continue;
         }

         shown++;
         int lx = t & 15;
         int lz = t >> 4 & 15;
         int x = job.chunkX + lx;
         int y = minY + t / 256;
         int z = job.chunkZ + lz;
         out.append(String.format(Locale.ROOT, "; block (%d, %d, %d): game %s, gpu %s (flag %d)", x, y, z, codeName(p, game[t]), codeName(p, gpuCode),
            gpu[t] >> 4 & 1));
         if (job.conquest) {
            int column = lx * 16 + lz;
            out.append(String.format(Locale.ROOT, ", Conquest column: water top %s, ground %d, no-fluid floor %s, sheet level %d, sheet top %s",
               intName(job.lava[256 + column]), job.lava[512 + column], intName(job.lava[768 + column]), job.lava[1024 + column],
               intName(job.lava[1280 + column])));
         }

         out.append(", the chunk's aquifer for density +1e-9: ").append(substance(aquifer, x, y, z, 1.0e-9))
            .append(", -1e-9: ").append(substance(aquifer, x, y, z, -1.0e-9));
      }

      return out.toString();
   }

   private static String codeName(Program p, int code) {
      return code >= 0 && code < p.table.length ? p.table[code].toString() : "code " + code;
   }

   private static String intName(int value) {
      return value == Integer.MIN_VALUE ? "none" : value == Integer.MAX_VALUE ? "max" : Integer.toString(value);
   }

   private static String substance(Aquifer aquifer, int x, int y, int z, double density) {
      try {
         BlockState state = aquifer.computeSubstance(new DensityFunction.SinglePointContext(x, y, z), density);
         return (state == null ? "solid (null)" : state.toString()) + (aquifer.shouldScheduleFluidUpdate() ? " [flow]" : "");
      } catch (Throwable failure) {
         return "(" + failure + ")";
      }
   }

   /**
    * The game's blocks of a chunk just filled on the CPU, as the fill's state codes (the code's table index; 15: a state
    * the table does not have), in the kernel's order (y, then z, then x).
    */
   private static byte[] gameCodes(Program p, ChunkAccess chunk, int minY, int blocks) {
      byte[] out = new byte[blocks];
      LevelChunkSection[] sections = chunk.getSections();
      java.util.Map<BlockState, Integer> index = new java.util.IdentityHashMap<>();
      for (int i = p.table.length - 1; i >= 0; i--) {
         index.put(p.table[i], i);
      }

      net.minecraft.world.level.chunk.PalettedContainer<BlockState> states = null;
      int section = Integer.MIN_VALUE;
      for (int t = 0; t < blocks; t++) {
         int y = minY + t / 256;
         int s = chunk.getSectionIndex(y);
         if (s != section) {
            section = s;
            states = s >= 0 && s < sections.length ? sections[s].getStates().copy() : null;
         }

         BlockState state = states == null ? AIR : states.get(t % 16, y & 15, t % 256 / 16);
         Integer code = index.get(state);
         out[t] = (byte)(code == null ? 15 : code);
      }

      return out;
   }

   /** CHECK: the stand-in's inputs for this chunk against the real ones just made (the job). */
   private static void checkStandIn(Program p, net.minecraft.world.level.ChunkPos pos, int minCellY, FillGpu.Job real) {
      long start = System.nanoTime();
      try {
         FillGpu.Job made = standIn(p, pos, minCellY, STAND_IN.get());
         LOOK_NANOS.add(System.nanoTime() - start);
         LOOK_CHECKED.increment();
         String difference = made == null ? "the stand-in's aquifer has an unknown fluid" : difference(real, made);
         if (difference != null) {
            LOOK_DIFFERENT.increment();
            if (LOOK_LOGGED.incrementAndGet() <= 12) {
               WorldgenAccelerator.LOG.warn("WGA GPU look-ahead check: chunk {}: the stand-in's inputs differ: {}", pos, difference);
            }
         }
      } catch (Throwable failure) {
         LOOK_FAILED.increment();
         if (LOOK_LOGGED.incrementAndGet() <= 12) {
            WorldgenAccelerator.LOG.warn("WGA GPU look-ahead check: chunk {}: the stand-in failed: {}", pos, failure.toString());
         }
      }
   }

   private static long mix64(long h, long v) {
      h ^= v;
      h *= 0x9E3779B97F4A7C15L;
      return h ^ (h >>> 30);
   }

   /** Deterministic 64-bit input fingerprint matching every field checked by {@link #difference}. */
   private static long hashInputs(FillGpu.Job job, long seed) {
      long h = mix64(seed, job.chunkX);
      h = mix64(h, job.chunkZ);
      h = mix64(h, job.cellMinY);
      h = mix64(h, job.cellCountY);
      h = mix64(h, job.cellWidth);
      h = mix64(h, job.cellHeight);
      h = mix64(h, job.cellsUsed);
      h = mix64(h, job.skipAbove);
      h = mix64(h, job.sea);
      h = mix64(h, job.seaType);
      h = mix64(h, job.veins ? 1L : 0L);
      h = mix64(h, job.aquifer);
      h = mix64(h, job.conquest ? 1L : 0L);
      h = mix64(h, job.seedLo);
      h = mix64(h, job.seedHi);
      for (int v : job.grid) {
         h = mix64(h, v);
      }
      for (int v : job.lava) {
         h = mix64(h, v);
      }
      if (job.beard != null) {
         h = mix64(h, job.beard.length);
         for (int v : job.beard) {
            h = mix64(h, v);
         }
      } else {
         h = mix64(h, -1L);
      }
      for (int i = 0, n = 3 * job.cellsUsed; i < n; i++) {
         h = mix64(h, job.loc[i]);
         h = mix64(h, job.status[i]);
      }
      h = mix64(h, job.cells.length);
      for (double v : job.cells) {
         h = mix64(h, Double.doubleToRawLongBits(v));
      }
      return h;
   }

   /** The first field in which two jobs differ, or null when they are the same (doubles compared by their bits). */
   /** A deep copy of a job's inputs (diagnostics). */
   private static FillGpu.Job copyJob(FillGpu.Job a) {
      FillGpu.Job b = new FillGpu.Job();
      b.cells = a.cells.clone();
      b.chunkX = a.chunkX;
      b.chunkZ = a.chunkZ;
      b.cellMinY = a.cellMinY;
      b.cellCountY = a.cellCountY;
      b.cellWidth = a.cellWidth;
      b.cellHeight = a.cellHeight;
      b.seedLo = a.seedLo;
      b.seedHi = a.seedHi;
      b.veins = a.veins;
      b.aquifer = a.aquifer;
      System.arraycopy(a.grid, 0, b.grid, 0, a.grid.length);
      b.skipAbove = a.skipAbove;
      System.arraycopy(a.lava, 0, b.lava, 0, a.lava.length);
      b.conquest = a.conquest;
      b.loc = a.loc.clone();
      b.status = a.status.clone();
      b.cellsUsed = a.cellsUsed;
      b.sea = a.sea;
      b.seaType = a.seaType;
      b.beard = a.beard == null ? null : a.beard.clone();
      b.stride = a.stride;
      return b;
   }

   private static String difference(FillGpu.Job a, FillGpu.Job b) {
      if (a.chunkX != b.chunkX || a.chunkZ != b.chunkZ || a.cellMinY != b.cellMinY || a.cellCountY != b.cellCountY || a.cellWidth != b.cellWidth
         || a.cellHeight != b.cellHeight) {
         return String.format(Locale.ROOT, "cells: real y %d + %d (width %d, height %d), stand-in y %d + %d (width %d, height %d)", a.cellMinY, a.cellCountY,
            a.cellWidth, a.cellHeight, b.cellMinY, b.cellCountY, b.cellWidth, b.cellHeight);
      }

      if (a.cells.length != b.cells.length) {
         return String.format(Locale.ROOT, "the rivers' numbers after the CellSamplers: real %d cells in all, stand-in %d", a.cells.length, b.cells.length);
      }

      for (int i = 0; i < a.cells.length; i++) {
         if (Double.doubleToRawLongBits(a.cells[i]) != Double.doubleToRawLongBits(b.cells[i])) {
            return String.format(Locale.ROOT, "CellSampler %d (past the last one: the rivers' numbers) at column (%d, %d): real %s, stand-in %s", i / 289, i % 289 / 17, i % 17, a.cells[i], b.cells[i]);
         }
      }

      if (!Arrays.equals(a.grid, b.grid) || a.cellsUsed != b.cellsUsed || a.skipAbove != b.skipAbove) {
         return "aquifer grid: real " + Arrays.toString(a.grid) + " (" + a.cellsUsed + " cells), stand-in " + Arrays.toString(b.grid) + " (" + b.cellsUsed + ")";
      }

      for (int i = 0; i < a.lava.length; i++) {
         if (a.lava[i] != b.lava[i]) {
            return String.format(Locale.ROOT, "lava/Conquest int %d (part %d, column %d): real %d, stand-in %d", i, i / 256, i % 256, a.lava[i], b.lava[i]);
         }
      }

      if (a.sea != b.sea || a.seaType != b.seaType) {
         return "sea: real " + a.sea + "/" + a.seaType + ", stand-in " + b.sea + "/" + b.seaType;
      }

      if (!Arrays.equals(a.beard, b.beard)) {
         return String.format(Locale.ROOT, "structure terrain (Beardifier): real %d ints, made %d", a.beard == null ? -1 : a.beard.length,
            b.beard == null ? -1 : b.beard.length);
      }

      if (a.veins != b.veins || a.aquifer != b.aquifer || a.seedLo != b.seedLo || a.seedHi != b.seedHi) {
         return "ore veins or aquifer kind";
      }

      for (int i = 0; i < 3 * a.cellsUsed; i++) {
         if (a.loc[i] != b.loc[i]) {
            return String.format(Locale.ROOT, "aquifer cell %d centre part %d: real %d, stand-in %d", i / 3, i % 3, a.loc[i], b.loc[i]);
         }

         if (a.status[i] != b.status[i]) {
            return String.format(Locale.ROOT, "aquifer cell %d status (%s): real %d, stand-in %d", i / 3, i % 3 == 0 ? "level" : i % 3 == 1 ? "fluid" : "identity",
               a.status[i], b.status[i]);
         }
      }

      return null;
   }

   /**
    * One chunk's GPU inputs and result as logs/wgaccel-noise-fill-sample-N.bin, beside logs/wgaccel-noise-fill.cu, so
    * the fill can be timed and changed outside the game against real data (gradlew.bat cudaFillBench).
    */
   private static void writeSample(Program p, FillGpu.Job job, byte[] codes, int blocks, int index) {
      writeSample(p, job, codes, blocks, index, null);
   }

   /** As above; with the game's own block codes (version 3), for cudaFillBench to compare the GPU with the game. */
   private static void writeSample(Program p, FillGpu.Job job, byte[] codes, int blocks, int index, byte[] game) {
      java.nio.file.Path path = Platform.logs().resolve("wgaccel-noise-fill-sample-" + index + ".bin");
      try (java.io.DataOutputStream out = new java.io.DataOutputStream(new java.io.BufferedOutputStream(Files.newOutputStream(path)))) {
         // Version 2: the chunk's structure pieces and the Beardifier's kernel table at the end (version 1 had none, so
         // offline its structure chunks were worked out without their structure terrain and looked different).
         out.writeInt(game == null ? 2 : 3);
         out.writeInt(p.noise.length);
         for (double value : p.noise) {
            out.writeDouble(value);
         }

         out.writeInt(p.permutations.length);
         for (int value : p.permutations) {
            out.writeInt(value);
         }

         out.writeInt(p.interpolators);
         out.writeInt(p.columns);
         out.writeInt(job.cells.length);
         for (double value : job.cells) {
            out.writeDouble(value);
         }

         int[] header = {job.chunkX, job.chunkZ, job.cellMinY, job.cellCountY, job.cellWidth, job.cellHeight, job.veins ? 1 : 0, job.aquifer, job.sea,
            job.seaType, job.cellsUsed};
         for (int value : header) {
            out.writeInt(value);
         }

         out.writeLong(job.seedLo);
         out.writeLong(job.seedHi);
         for (int value : job.grid) {
            out.writeInt(value);
         }

         for (int value : Arrays.copyOf(job.lava, 256)) {
            out.writeInt(value);
         }

         for (int i = 0; i < 3 * job.cellsUsed; i++) {
            out.writeInt(job.loc[i]);
         }

         for (int i = 0; i < 3 * job.cellsUsed; i++) {
            out.writeInt(job.status[i]);
         }

         out.writeInt(blocks);
         out.write(codes, 0, blocks);
         out.writeInt(job.beard.length);
         for (int value : job.beard) {
            out.writeInt(value);
         }

         java.lang.reflect.Field kernelField = Names.declaredField(net.minecraft.world.level.levelgen.Beardifier.class, "BEARD_KERNEL");
         kernelField.setAccessible(true);
         float[] kernel = (float[])kernelField.get(null);
         out.writeInt(kernel.length);
         for (float value : kernel) {
            out.writeFloat(value);
         }

         if (game != null) {
            out.writeInt(game.length);
            out.write(game);
         }
      } catch (Exception failure) {
         WorldgenAccelerator.LOG.warn("WGA GPU noise fill: could not save a sample: {}", failure.toString());
      }
   }

   /** Each column's lava level and the sea from a fluid picker, into the job; false when a fluid is not air, water or lava. */
   private static boolean picks(Aquifer.FluidPicker picker, FillGpu.Job job, int chunkX, int chunkZ) {
      for (int lx = 0; lx < 16; lx++) {
         for (int lz = 0; lz < 16; lz++) {
            FluidStatusAccessor low = (FluidStatusAccessor)(Object)picker.computeFluid(chunkX + lx, -1_000_000, chunkZ + lz);
            int lowType = fluidCode(low.wgaccel$type());
            if (lowType < 0) {
               return false;
            }

            job.lava[lx * 16 + lz] = lowType == 9 ? low.wgaccel$level() : Integer.MIN_VALUE;
            FluidStatusAccessor high = (FluidStatusAccessor)(Object)picker.computeFluid(chunkX + lx, 1_000_000, chunkZ + lz);
            job.sea = high.wgaccel$level();
            job.seaType = fluidCode(high.wgaccel$type());
            if (job.seaType < 0) {
               return false;
            }
         }
      }

      return true;
   }

   /**
    * The aquifer's cells the fill can reach (y from minY to maxY, the three nearest grid layers of each block), in the
    * job: centres from the aquifer's location cache (or vanilla's own draw), fluid statuses by vanilla's getAquiferStatus
    * with an identity number per status object, each column's lava level and the sea from the global fluid picker.
    * False when a fluid type is not plain air, water or lava.
    */
   private static boolean aquifer(Aquifer aquifer, FillGpu.Job job, Scratch scratch, int chunkX, int chunkZ, int minY, int maxY) {
      job.conquest = false;
      if (ConquestAquifer.wraps(aquifer)) {
         // Conquest ReTerraForged's wrapper: its five numbers per column (the kernel's bands), then the vanilla aquifer it wraps.
         if (!ConquestAquifer.columns(aquifer, chunkX, chunkZ, job.lava)) {
            return false;
         }

         job.conquest = true;
         aquifer = ConquestAquifer.vanilla(aquifer);
      }

      if (!(aquifer instanceof Aquifer.NoiseBasedAquifer)) {
         // Another mod's own aquifer: the GPU knows vanilla's (C2ME's rewrite keeps its class) and Conquest ReTerraForged's
         // wrapper around it only, so every chunk of this world fills on the CPU; the fill goes off rather than prepare chunks for nothing.
         broken = true;
         if (!failed) {
            failed = true;
            com.wgaccel.WgaChat.warnOff("WGA GPU noise fill off: the world's aquifer ({}) has no GPU version; chunks fill on the CPU",
               Names.className(aquifer.getClass()));
         }

         return false;
      }

      NoiseBasedAquiferAccessor a = (NoiseBasedAquiferAccessor)aquifer;
      if (!picks(a.wgaccel$picker(), job, chunkX, chunkZ)) {
         return false;
      }

      int minGridX = a.wgaccel$minGridX();
      int minGridY = a.wgaccel$minGridY();
      int minGridZ = a.wgaccel$minGridZ();
      int sizeX = a.wgaccel$gridSizeX();
      int sizeZ = a.wgaccel$gridSizeZ();
      long[] locations = a.wgaccel$locationCache();
      int sizeY = locations.length / (sizeX * sizeZ);
      int low = Math.floorDiv(minY + 1, 12) - 1;
      int high = Math.floorDiv(maxY + 1, 12) + 1;
      if (low < minGridY || high >= minGridY + sizeY) {
         return false;
      }

      int layers = high - low + 1;
      int cells = sizeX * layers * sizeZ;
      if (job.loc.length < 3 * cells) {
         job.loc = new int[3 * cells];
         job.status = new int[3 * cells];
      }

      Map<Object, Integer> identities = scratch.identities;
      identities.clear();
      for (int gy = 0; gy < layers; gy++) {
         for (int gz = 0; gz < sizeZ; gz++) {
            for (int gx = 0; gx < sizeX; gx++) {
               int index = (gy * sizeZ + gz) * sizeX + gx;
               int x = minGridX + gx;
               int y = low + gy;
               int z = minGridZ + gz;
               int cell = ((y - minGridY) * sizeZ + gz) * sizeX + gx;
               long packed = locations[cell];
               if (packed == Long.MAX_VALUE) {
                  RandomSource source = a.wgaccel$random().at(x, y, z);
                  packed = BlockPos.asLong(x * 16 + source.nextInt(10), y * 12 + source.nextInt(9), z * 16 + source.nextInt(10));
                  // Kept as vanilla's own draw keeps it (the same centre): 26.1's getAquiferStatus(index) works the status out
                  // at the cached centre, and an unfilled one (Long.MAX_VALUE) gave every such cell a status from a far-off
                  // position, cached for the CPU fill too: dry oceans in Conquest ReTerraForged without C2ME (seed
                  // -859374634895007785 at -9619, -4610, 28 Oct 2026), unseen by the checks as both fills used it.
                  locations[cell] = packed;
               }

               job.loc[index * 3] = BlockPos.getX(packed);
               job.loc[index * 3 + 1] = BlockPos.getY(packed);
               job.loc[index * 3 + 2] = BlockPos.getZ(packed);
               if (BlockPos.getY(packed) < y * 12 || BlockPos.getY(packed) > y * 12 + 8) {
                  // A centre past BlockPos's 12 bits of y (-2048 to 2047: a world's top aquifer layer above y 2040, a
                  // user's FreeTerraForged world built to 2032, 1 Nov 2026) wraps to the other end, as vanilla's own
                  // centre does: so far from every block that vanilla never asks its status (it is never among a block's
                  // three nearest), but asking it here read the status cache at a negative index (ArrayIndexOutOfBounds,
                  // the GPU fill off). Kept as vanilla keeps it, with the status of the cell below (never used).
                  if (gy == 0) {
                     return false;
                  }

                  int below = ((gy - 1) * sizeZ + gz) * sizeX + gx;
                  job.status[index * 3] = job.status[below * 3];
                  job.status[index * 3 + 1] = job.status[below * 3 + 1];
                  job.status[index * 3 + 2] = job.status[below * 3 + 2];
                  continue;
               }

               Aquifer.FluidStatus status = Mc.aquiferStatus((Aquifer.NoiseBasedAquifer)(Object)a, cell, packed);
               FluidStatusAccessor fluid = (FluidStatusAccessor)(Object)status;
               int type = fluidCode(fluid.wgaccel$type());
               if (type < 0) {
                  return false;
               }

               Integer identity = identities.get(status);
               if (identity == null) {
                  identity = identities.size();
                  identities.put(status, identity);
               }

               job.status[index * 3] = fluid.wgaccel$level();
               job.status[index * 3 + 1] = type;
               job.status[index * 3 + 2] = identity;
            }
         }
      }

      job.grid[0] = minGridX;
      job.grid[1] = low;
      job.grid[2] = minGridZ;
      job.grid[3] = sizeX;
      job.grid[4] = layers;
      job.grid[5] = sizeZ;
      job.skipAbove = Mc.skipSamplingAbove((Aquifer.NoiseBasedAquifer)(Object)a);
      job.cellsUsed = cells;
      return true;
   }

   /** Writes a GPU chunk into the chunk itself (ON). */
   public static void write(Pending pending) {
      long start = System.nanoTime();
      ChunkAccess chunk = pending.chunk;
      Heightmap ocean = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR_WG);
      Heightmap surface = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);
      write(pending, chunk.getSections(), ocean, surface, chunk.getPostProcessing());
      // The surface's kept codes are the overworld's only (keyed by chunk position).
      if (pending.program == program && SurfaceAhead.wantsCodes()) try {
         NoiseChunk noise = ((com.wgaccel.mixin.access.ChunkAccessAccessor)chunk).wgaccel$noiseChunk();
         String origin = (pending.fromAhead ? "the look-ahead" : "the noise step") + (noise != null
            && DensityTap.hasStructures(((NoiseChunkAccessor)noise).wgaccel$beardifier()) ? ", with structure terrain" : ", no structure terrain");
         // A noise-step fill's codes are the thread's own buffer, which its next chunk overwrites: kept as a copy. Kept
         // as they were, a chunk's surface step found another chunk's codes (22 Oct 2026, RX 9070 XT, radius 1000: the
         // codes check's lava-for-stone chunk, 10,689 blocks, "filled by the noise step"). A look-ahead result's are its own.
         byte[] codes = pending.fromAhead ? pending.codes : Arrays.copyOf(pending.codes, 256 * pending.cellCountY * pending.cellHeight);
         SurfaceAhead.filled(chunk, noise, codes, pending.program.table, pending.minCellY, pending.cellCountY, pending.cellHeight, origin);
      } catch (Throwable failure) {
         // Never break the noise step: the chunk's surface then goes the usual way.
         SurfaceAhead.failed(chunk, failure);
      }
      WRITTEN.increment();
      WRITE_NANOS.add(System.nanoTime() - start);
      report();
   }

   /**
    * The blocks in vanilla doFill's order (cell x, cell z, cell layers and blocks from the top down, x, z), each column's
    * top block for the two heightmaps (vanilla's update leaves exactly that from an unprimed heightmap), and flagged fluid
    * blocks into the post-processing lists.
    */
   private static void write(Pending pending, LevelChunkSection[] sections, Heightmap ocean, Heightmap surface, ShortList[] marks) {
      Program p = pending.program;
      ChunkAccess chunk = pending.chunk;
      byte[] codes = pending.codes;
      BlockState[] table = p.table;
      boolean[] fluid = p.fluid;
      int cellWidth = pending.cellWidth;
      int cellHeight = pending.cellHeight;
      int cells = 16 / cellWidth;
      int[] topSurface = new int[256];
      int[] topOcean = new int[256];
      Arrays.fill(topSurface, Integer.MIN_VALUE);
      Arrays.fill(topOcean, Integer.MIN_VALUE);
      BlockState[] surfaceState = new BlockState[256];
      BlockState[] oceanState = new BlockState[256];
      boolean[] surfaceTest = new boolean[16];
      boolean[] oceanTest = new boolean[16];
      for (int i = 0; i < table.length; i++) {
         surfaceTest[i] = Heightmap.Types.WORLD_SURFACE_WG.isOpaque().test(table[i]);
         oceanTest[i] = Heightmap.Types.OCEAN_FLOOR_WG.isOpaque().test(table[i]);
      }

      BlockPos.MutableBlockPos pos = SCRATCH.get().pos;
      int chunkX = chunk.getPos().getMinBlockX();
      int chunkZ = chunk.getPos().getMinBlockZ();
      boolean[] uniform = uniformSections(pending, sections, table);
      for (int kx = 0; kx < cells; kx++) {
         for (int kz = 0; kz < cells; kz++) {
            int sectionIndex = Integer.MIN_VALUE;
            LevelChunkSection section = null;
            for (int cy = pending.cellCountY - 1; cy >= 0; cy--) {
               for (int iy = cellHeight - 1; iy >= 0; iy--) {
                  int y = (pending.minCellY + cy) * cellHeight + iy;
                  int ly = cy * cellHeight + iy;
                  int index = chunk.getSectionIndex(y);
                  if (index != sectionIndex) {
                     sectionIndex = index;
                     section = sections[index];
                  }

                  for (int ix = 0; ix < cellWidth; ix++) {
                     int lx = kx * cellWidth + ix;
                     for (int iz = 0; iz < cellWidth; iz++) {
                        int lz = kz * cellWidth + iz;
                        int code = codes[(ly * 16 + lz) * 16 + lx];
                        int c = code & 15;
                        BlockState state = c == SHEET ? sheet(pending, lx, lz, y) : table[c];
                        if (state == AIR) {
                           continue;
                        }

                        if (!uniform[index]) {
                           section.setBlockState(lx, y & 15, lz, state, false);
                        }

                        int column = lx * 16 + lz;
                        if (surfaceTest[c] && topSurface[column] == Integer.MIN_VALUE) {
                           topSurface[column] = y;
                           surfaceState[column] = state;
                        }

                        if (oceanTest[c] && topOcean[column] == Integer.MIN_VALUE) {
                           topOcean[column] = y;
                           oceanState[column] = state;
                        }

                        if ((code & 16) != 0 && fluid[c]) {
                           pos.set(chunkX + lx, y, chunkZ + lz);
                           if (!chunk.isOutsideBuildHeight(pos)) {
                              ChunkAccess.getOrCreateOffsetList(marks, index).add(ProtoChunk.packOffsetCoordinates(pos));
                           }
                        }
                     }
                  }
               }
            }
         }
      }

      for (int lx = 0; lx < 16; lx++) {
         for (int lz = 0; lz < 16; lz++) {
            int column = lx * 16 + lz;
            if (topSurface[column] != Integer.MIN_VALUE) {
               surface.update(lx, topSurface[column], lz, surfaceState[column]);
            }

            if (topOcean[column] != Integer.MIN_VALUE) {
               ocean.update(lx, topOcean[column], lz, oceanState[column]);
            }
         }
      }
   }

   private static final LongAdder UNIFORM_SECTIONS = new LongAdder();
   private static final LongAdder STRUCTURED = new LongAdder();
   /** Chunks from the GPU whose land a river of Reflowing Core moved. */
   private static final LongAdder RIVERS = new LongAdder();

   private static void countRivers(Program p, FillGpu.Job job) {
      if (p.rivers && job.cells[p.cellSamplers.size() * 289] != 0.0) {
         RIVERS.increment();
      }
   }

   private static final int[] NO_BEARD = {0, 0};

   /**
    * S7: the chunk's Beardifier as the GPU reads it (FillGpu.Job#beard): its pieces then junctions, in the iterators'
    * order (the order Minecraft and C2ME sum them in), the iterators left at their start.
    */
   private static int[] beard(net.minecraft.world.level.levelgen.DensityFunctions.BeardifierOrMarker beardifier) {
      if (!(beardifier instanceof net.minecraft.world.level.levelgen.Beardifier)) {
         return NO_BEARD;
      }

      it.unimi.dsi.fastutil.ints.IntArrayList out = new it.unimi.dsi.fastutil.ints.IntArrayList();
      out.add(0);
      out.add(0);
      int pieceCount = 0;
      for (net.minecraft.world.level.levelgen.Beardifier.Rigid piece : Mc.pieces((net.minecraft.world.level.levelgen.Beardifier)beardifier)) {
         net.minecraft.world.level.levelgen.structure.BoundingBox box = piece.box();
         out.add(box.minX());
         out.add(box.minY());
         out.add(box.minZ());
         out.add(box.maxX());
         out.add(box.maxY());
         out.add(box.maxZ());
         out.add(piece.groundLevelDelta());
         out.add(switch (piece.terrainAdjustment()) {
            case NONE -> 0;
            case BURY -> 1;
            case BEARD_THIN -> 2;
            case BEARD_BOX -> 3;
            case ENCAPSULATE -> 4;
         });
         pieceCount++;
      }

      int junctionCount = 0;
      for (net.minecraft.world.level.levelgen.structure.pools.JigsawJunction junction : Mc.junctions((net.minecraft.world.level.levelgen.Beardifier)beardifier)) {
         out.add(junction.getSourceX());
         out.add(junction.getSourceGroundY());
         out.add(junction.getSourceZ());
         junctionCount++;
      }

      if (pieceCount == 0 && junctionCount == 0) {
         return NO_BEARD;
      }

      out.set(0, pieceCount);
      out.set(1, junctionCount);
      return out.toIntArray();
   }
   private static final LongAdder MIXED_SECTIONS = new LongAdder();

   /**
    * S3: every still-empty section the fill covers completely with one block (not air) becomes a single-value section
    * at once (its biomes kept), instead of 4,096 writes; the writing loop then skips its blocks but still works out the
    * heightmaps and fluid marks from them. The same blocks and counts either way (saving packs the palette anew).
    */
   private static boolean[] uniformSections(Pending pending, LevelChunkSection[] sections, BlockState[] table) {
      boolean[] uniform = new boolean[sections.length];
      ChunkAccess chunk = pending.chunk;
      byte[] codes = pending.codes;
      int fillMinY = pending.minCellY * pending.cellHeight;
      int fillMaxY = fillMinY + pending.cellCountY * pending.cellHeight;
      for (int index = 0; index < sections.length; index++) {
         int minY = net.minecraft.core.SectionPos.sectionToBlockCoord(chunk.getSectionYFromSectionIndex(index));
         if (minY < fillMinY || minY + 16 > fillMaxY || !sections[index].hasOnlyAir()) {
            continue;
         }

         int from = (minY - fillMinY) * 256;
         int c = codes[from] & 15;
         boolean same = true;
         for (int i = from + 1; i < from + 4096 && same; i++) {
            same = (codes[i] & 15) == c;
         }

         if (same && table[c] == AIR || same && c == SHEET) {
            continue;
         }

         if (!same && com.wgaccel.Config.GPU_BULK_SECTIONS.get()) {
            LevelChunkSection compact = SectionBuilder.fromCodes(codes, from, table, SHEET,
               sections[index].getBiomes());
            if (compact != null) {
               sections[index] = compact;
               uniform[index] = true;
               continue;
            }
            // S3 rest: a mixed section the fill covers completely, made at once from its codes (the writing loop still
            // works the heightmaps and fluid marks out from them).
            BlockState[] blocks = new BlockState[4096];
            for (int i = 0; i < 4096; i++) {
               int c2 = codes[from + i] & 15;
               // The kernel's order: y, then z, then x.
               blocks[i] = c2 == SHEET ? sheet(pending, i & 15, i >> 4 & 15, minY + (i >> 8)) : table[c2];
            }

            LevelChunkSection old = sections[index];
            LevelChunkSection rebuilt = SectionBuilder.buildSection(blocks, old.getBiomes());
            if (rebuilt != null) {
               sections[index] = rebuilt;
               uniform[index] = true;
               MIXED_SECTIONS.increment();
            }

            continue;
         }

         if (same) {
            LevelChunkSection old = sections[index];
            sections[index] = SectionBuilder.uniform(table[c], old.getBiomes());
            uniform[index] = true;
            UNIFORM_SECTIONS.increment();
         }
      }

      return uniform;
   }

   /** The fill's code of Conquest's water sheets (table[10] stands for them). */
   private static final int SHEET = 10;
   /** Conquest's aquifer's flowing water: its d[] (level 8 - k for 1 to 7, the source at 8) and its falling sheet top (level 8). */
   private static final BlockState[] SHEET_STATES = new BlockState[9];
   private static final BlockState SHEET_FALLING = Blocks.WATER.defaultBlockState().setValue(net.minecraft.world.level.block.LiquidBlock.LEVEL, 8);

   static {
      for (int k = 1; k < 8; k++) {
         SHEET_STATES[k] = Blocks.WATER.defaultBlockState().setValue(net.minecraft.world.level.block.LiquidBlock.LEVEL, 8 - k);
      }

      SHEET_STATES[8] = Blocks.WATER.defaultBlockState();
   }

   /** A sheet block's state as Conquest's aquifer gives it: falling water up to the sheet's top, else its level's water. */
   private static BlockState sheet(Pending pending, int lx, int lz, int y) {
      int column = lx * 16 + lz;
      int level = pending.sheets[column];
      return y <= pending.sheets[256 + column] ? SHEET_FALLING : SHEET_STATES[level];
   }

   /** The job's sheet levels and tops (its numbers 4 and 5), copied: the job is the thread's own and reused. */
   private static int[] sheets(FillGpu.Job job) {
      if (job == null || !job.conquest) {
         return null;
      }

      int[] sheets = new int[512];
      System.arraycopy(job.lava, 256 + 3 * 256, sheets, 0, 512);
      return sheets;
   }

   private static int lowSection(Pending pending) {
      return pending.chunk.getSectionIndex(pending.minCellY * pending.cellHeight);
   }

   private static int highSection(Pending pending) {
      return pending.chunk.getSectionIndex((pending.minCellY + pending.cellCountY) * pending.cellHeight - 1);
   }

   /** Before the CPU fill of a checked chunk: copies of the sections it fills, both heightmaps and the post-processing lists. */
   private static boolean snapshot(Pending pending) {
      ChunkAccess chunk = pending.chunk;
      LevelChunkSection[] real = chunk.getSections();
      pending.sections = new LevelChunkSection[real.length];
      for (int i = lowSection(pending); i <= highSection(pending); i++) {
         // A fresh container, as a new chunk's sections start: PalettedContainer.copy() keeps the original's resize
         // handler, so writing into a copy resized the original instead (nothing landed, and every block cost a full
         // palette copy). Sections that are not plain air yet are not compared.
         if (!real[i].hasOnlyAir()) {
            return false;
         }

         pending.sections[i] = new LevelChunkSection(
            Mc.blockStates(AIR), real[i].getBiomes());
      }

      pending.oceanFloor = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR_WG).getRawData().clone();
      pending.worldSurface = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG).getRawData().clone();
      ShortList[] lists = chunk.getPostProcessing();
      pending.marks = new ShortList[lists.length];
      for (int i = 0; i < lists.length; i++) {
         pending.marks[i] = lists[i] == null ? null : new ShortArrayList(lists[i]);
      }

      return true;
   }

   /** Checked chunks whose CPU fill is running, with the filling thread: marks on them from other threads are kept. */
   private static final java.util.concurrent.ConcurrentHashMap<ChunkAccess, Thread> FILLING = new java.util.concurrent.ConcurrentHashMap<>();
   /** Those marks: the section index above 16 bits, ProtoChunk's packed offset below. */
   private static final java.util.concurrent.ConcurrentHashMap<ChunkAccess, java.util.concurrent.ConcurrentLinkedQueue<Long>> FOREIGN =
      new java.util.concurrent.ConcurrentHashMap<>();
   public static final LongAdder FOREIGN_MARKS = new LongAdder();

   /** Around a checked chunk's CPU fill. */
   public static void fillBegins(ChunkAccess chunk) {
      FILLING.put(chunk, Thread.currentThread());
   }

   public static void fillEnds(ChunkAccess chunk) {
      FILLING.remove(chunk);
      // Marks traced after the check took them.
      FOREIGN.remove(chunk);
   }

   /** ProtoChunk.markPosForPostprocessing (ProtoChunkMarkTraceMixin): another thread's mark on a chunk being filled. */
   public static void traceMark(ChunkAccess chunk, net.minecraft.core.BlockPos pos) {
      if (FILLING.isEmpty()) {
         return;
      }

      Thread filler = FILLING.get(chunk);
      if (filler == null || filler == Thread.currentThread()) {
         return;
      }

      long mark = ((long)chunk.getSectionIndex(pos.getY()) << 16) | (net.minecraft.world.level.chunk.ProtoChunk.packOffsetCoordinates(pos) & 0xFFFFL);
      if (FOREIGN.size() > 1024) {
         // Chunks whose check never came (a failed job): dropped.
         FOREIGN.clear();
      }

      FOREIGN.computeIfAbsent(chunk, c -> new java.util.concurrent.ConcurrentLinkedQueue<>()).add(mark);
   }

   /**
    * Whether the game's marks are the GPU's plus some of the traced ones (as sets with counts): how many traced ones
    * they hold, or -1 when not.
    */
   private static int foreignMarks(ShortList game, ShortList gpu, ShortList traced) {
      short[] g = game == null ? new short[0] : game.toShortArray();
      short[] own = gpu == null ? new short[0] : gpu.toShortArray();
      short[] extra = traced.toShortArray();
      Arrays.sort(g);
      Arrays.sort(own);
      Arrays.sort(extra);
      int added = 0;
      int o = 0;
      int e = 0;
      for (short mark : g) {
         if (o < own.length && own[o] < mark) {
            // One of the GPU's marks is missing from the game's.
            return -1;
         }

         if (o < own.length && own[o] == mark) {
            o++;
            continue;
         }

         while (e < extra.length && extra[e] < mark) {
            e++;
         }

         if (e == extra.length || extra[e] != mark) {
            return -1;
         }

         e++;
         added++;
      }

      return o == own.length ? added : -1;
   }

   /** After the CPU fill of a checked chunk: the GPU chunk written into the copies and compared with what the CPU made. */
   public static void compare(Pending pending, long cpuNanos) {
      try {
         CPU_NANOS.add(cpuNanos);
         ChunkAccess chunk = pending.chunk;
         Heightmap ocean = new Heightmap(chunk, Heightmap.Types.OCEAN_FLOOR_WG);
         ocean.setRawData(chunk, Heightmap.Types.OCEAN_FLOOR_WG, pending.oceanFloor);
         Heightmap surface = new Heightmap(chunk, Heightmap.Types.WORLD_SURFACE_WG);
         surface.setRawData(chunk, Heightmap.Types.WORLD_SURFACE_WG, pending.worldSurface);
         long start = System.nanoTime();
         write(pending, pending.sections, ocean, surface, pending.marks);
         WRITE_NANOS.add(System.nanoTime() - start);
         List<String> differences = new ArrayList<>();
         LevelChunkSection[] real = chunk.getSections();
         for (int i = lowSection(pending); i <= highSection(pending); i++) {
            // The fill still holds the real section's lock, which writing it out would take: compare a copy of its
            // block states (copying takes no lock; only the palette and data, as a rebuilt section recounts its blocks
            // and vanilla's recount counts fluid blocks twice), and the real block counts as the fill kept them.
            LevelChunkSection game = new LevelChunkSection(real[i].getStates().copy(), real[i].getBiomes());
            LevelChunkSectionAccessor a = (LevelChunkSectionAccessor)pending.sections[i];
            LevelChunkSectionAccessor b = (LevelChunkSectionAccessor)real[i];
            if (!samePacked(pending.sections[i], game)) {
               differences.add("section " + i + " (" + firstDifference(chunk, pending.sections[i], game, i) + ")");
            } else if (a.wgaccel$nonEmpty() != b.wgaccel$nonEmpty() || a.wgaccel$tickingBlocks() != b.wgaccel$tickingBlocks()
               || a.wgaccel$tickingFluids() != b.wgaccel$tickingFluids()) {
               differences.add(String.format(Locale.ROOT, "section %d block counts (game %d, %d, %d; gpu %d, %d, %d)", i, b.wgaccel$nonEmpty(),
                  b.wgaccel$tickingBlocks(), b.wgaccel$tickingFluids(), a.wgaccel$nonEmpty(), a.wgaccel$tickingBlocks(), a.wgaccel$tickingFluids()));
            }
         }

         if (!Arrays.equals(ocean.getRawData(), chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR_WG).getRawData())) {
            differences.add("heightmap OCEAN_FLOOR_WG");
         }

         if (!Arrays.equals(surface.getRawData(), chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG).getRawData())) {
            differences.add("heightmap WORLD_SURFACE_WG");
         }

         // The game's marks copied before the traced ones are taken: every mark in the copy was traced by then.
         ShortList[] lists = chunk.getPostProcessing().clone();
         for (int i = 0; i < lists.length; i++) {
            lists[i] = lists[i] == null ? null : new ShortArrayList(lists[i]);
         }

         // Marks other threads made on the chunk while its CPU fill and this check ran (neighbours' features: Feature.
         // markAboveForPostProcessing has no far-chunk check; game 108 and 123 marks, the GPU 0, every block the same, in
         // a Still Life world, 24 Oct 2026). A mark is traced before it lands in the list, so one traced just now may not
         // be there yet: the game's marks must be the GPU's plus some of the traced ones, compared as sets of positions
         // with counts, as they came in between the fill's own.
         java.util.concurrent.ConcurrentLinkedQueue<Long> foreign = FOREIGN.remove(chunk);
         ShortList[] traced = new ShortList[lists.length];
         if (foreign != null) {
            for (long mark : foreign) {
               int index = (int)(mark >> 16);
               if (index >= 0 && index < traced.length) {
                  if (traced[index] == null) {
                     traced[index] = new ShortArrayList();
                  }

                  traced[index].add((short)mark);
               }
            }
         }

         for (int i = 0; i < lists.length; i++) {
            ShortList game = lists[i];
            boolean empty = game == null || game.isEmpty();
            boolean emptyGpu = pending.marks[i] == null || pending.marks[i].isEmpty();
            int added = traced[i] == null ? -1 : foreignMarks(game, pending.marks[i], traced[i]);
            boolean same = traced[i] == null ? empty == emptyGpu && (empty || game.equals(pending.marks[i])) : added >= 0;
            if (!same) {
               differences.add(String.format(Locale.ROOT, "fluid marks in section %d (game %d, gpu %d, traced from other threads %d)", i,
                  empty ? 0 : game.size(), emptyGpu ? 0 : pending.marks[i].size(), traced[i] == null ? 0 : traced[i].size()));
            } else if (added > 0) {
               FOREIGN_MARKS.add(added);
            }
         }

         CHECKED.increment();
         CHECKED_BLOCKS.add(256L * pending.cellCountY * pending.cellHeight);
         if (pending.debug) {
            WorldgenAccelerator.LOG.info("WGA GPU noise fill debug chunk {} (the GPU's blocks from {}): {}{}", chunk.getPos(),
               !pending.fromAhead ? "its own noise step" : pending.real ? "the structure-chunk job made at its biome step" : "the look-ahead's stand-in chunk",
               differences.isEmpty() ? "IDENTICAL" : String.join("; ", differences), diagnose(pending));
         }

         int tolerated = differences.isEmpty() ? 0 : conquestTolerated(pending);
         if (tolerated > 0) {
            // Conquest's own terrain is not the same from run to run (chunk [-9, 111] in Conquest Reforged EA-5: the game's
            // blocks stone in two runs, water in another, from byte-identical GPU inputs and GPU blocks, 6 Dec 2026): a few
            // blocks between rock and fluid are its variance, not the GPU's. The checked chunk keeps the CPU's blocks; the
            // heightmaps, block counts and fluid marks that follow from those blocks differ with them.
            TOLERATED.increment();
            if (LOGGED_TOLERATED.incrementAndGet() <= 12) {
               WorldgenAccelerator.LOG.info("WGA GPU noise fill check: chunk {} differs by {} block(s) between rock and fluid only, within Conquest's own "
                  + "run-to-run variance; the GPU fill stays on: {}", chunk.getPos(), tolerated, String.join("; ", differences));
            }
         } else if (!differences.isEmpty()) {
            DIFFERENT.increment();
            String origin = !pending.fromAhead ? "its own noise step" : pending.real ? "the structure-chunk job made at its biome step"
               : "the look-ahead's stand-in chunk";
            if (LOGGED_DIFFERENCES.incrementAndGet() <= 12) {
               WorldgenAccelerator.LOG.warn("WGA GPU noise fill check: chunk {} differs (the GPU's blocks came from {}): {}{}", chunk.getPos(), origin,
                  String.join("; ", differences), diagnose(pending));
            }

            // A difference turns the GPU fill off for this game (the checked chunk itself keeps the CPU's blocks).
            failed = true;
            com.wgaccel.WgaChat.warnOff("WGA GPU noise fill off: chunk {} came out different from the game's (see the log); chunks fill on the CPU from now on",
               chunk.getPos());
         }

         report();
      } catch (Throwable failure) {
         failed = true;
         broken = true;
         WorldgenAccelerator.LOG.warn("WGA GPU noise fill check failed (chunks fill on the CPU from now on): {}", failure.toString());
      }
   }

   /**
    * Whether two sections hold the same blocks, in the form saving writes (PalettedContainer.pack: the palette rebuilt from
    * the blocks in index order, then the packed data). A single-value section (S3) and one written block by block hold
    * different palettes in memory but pack the same when their blocks are the same.
    */
   private static boolean samePacked(LevelChunkSection a, LevelChunkSection b) {
      var pa = Mc.pack(a.getStates());
      var pb = Mc.pack(b.getStates());
      if (!pa.paletteEntries().equals(pb.paletteEntries())) {
         return false;
      }

      long[] da = pa.storage().map(java.util.stream.LongStream::toArray).orElse(new long[0]);
      long[] db = pb.storage().map(java.util.stream.LongStream::toArray).orElse(new long[0]);
      return Arrays.equals(da, db);
   }

   /** A section's block states as the network writes them: bits, palette, data. */
   private static ByteBuf bytes(LevelChunkSection section) {
      FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
      section.getStates().write(buffer);
      return buffer;
   }

   /**
    * A Conquest world's checked chunk (its job had Conquest's aquifer): the number of blocks that differ when there are 1
    * to CONQUEST_TOLERANCE of them and each is rock against fluid (one side a fluid block, the other a solid block
    * without fluid, neither air); 0 otherwise (another world, no block differs, more blocks or another kind).
    */
   private static int conquestTolerated(Pending pending) {
      if (pending.sheets == null) {
         return 0;
      }

      LevelChunkSection[] real = pending.chunk.getSections();
      int count = 0;
      for (int i = lowSection(pending); i <= highSection(pending); i++) {
         var game = real[i].getStates().copy();
         var gpu = pending.sections[i].getStates();
         for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
               for (int x = 0; x < 16; x++) {
                  BlockState a = game.get(x, y, z);
                  BlockState b = gpu.get(x, y, z);
                  if (a == b) {
                     continue;
                  }

                  if (++count > CONQUEST_TOLERANCE || !(rock(a) && fluid(b) || fluid(a) && rock(b))) {
                     return 0;
                  }
               }
            }
         }
      }

      return count;
   }

   private static boolean rock(BlockState state) {
      return !state.isAir() && state.getFluidState().isEmpty();
   }

   private static boolean fluid(BlockState state) {
      return state.getBlock() instanceof net.minecraft.world.level.block.LiquidBlock;
   }

   private static String firstDifference(ChunkAccess chunk, LevelChunkSection gpu, LevelChunkSection game, int index) {
      int count = 0;
      String first = null;
      for (int y = 0; y < 16; y++) {
         for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
               BlockState a = game.getBlockState(x, y, z);
               BlockState b = gpu.getBlockState(x, y, z);
               if (a != b) {
                  count++;
                  if (first == null) {
                     first = String.format(Locale.ROOT, "first at (%d, %d, %d): game %s, gpu %s", chunk.getPos().getMinBlockX() + x,
                        chunk.getSectionYFromSectionIndex(index) * 16 + y, chunk.getPos().getMinBlockZ() + z, a, b);
                  }
               }
            }
         }
      }

      return count == 0 ? "same blocks, different palette" : count + " blocks differ, " + first;
   }

   /** A summary every so often: chunks from the GPU, checked and identical, left to the CPU and why, times per chunk. */
   private static void report() {
      long done = WRITTEN.sum() + CHECKED.sum();
      int next = NEXT_REPORT.get();
      if (done < next || !NEXT_REPORT.compareAndSet(next, next < 1024 ? next * 2 : next + 2048)) {
         return;
      }

      long checked = CHECKED.sum();
      long gpuChunks = Math.max(1, done);
      Program p = program;
      double[] kernels = p == null ? null : p.gpu.kernelMillis();
      String split = kernels == null ? "" : String.format(Locale.ROOT, " (on the GPU, sampled: corners %.2f, columns %.2f, block states %.2f, copy out %.2f)",
         kernels[0], kernels[1], kernels[2], kernels[3]);
      Ahead look = ahead;
      if (look != null) {
         split += look.summary();
      }

      if (LOOK_CHECKED.sum() + LOOK_FAILED.sum() > 0) {
         split += String.format(Locale.ROOT, "; look-ahead check: %,d chunks' stand-in inputs %s, %,d failed, %.2f ms each", LOOK_CHECKED.sum(),
            LOOK_DIFFERENT.sum() == 0 ? "IDENTICAL" : LOOK_DIFFERENT.sum() + " DIFFER", LOOK_FAILED.sum(), LOOK_NANOS.sum() / 1.0e6 / Math.max(1, LOOK_CHECKED.sum()));
      }

      if (p != null && p.batcher() != null && p.batcher().batches.sum() > 0) {
         split += String.format(Locale.ROOT, " in batches of %.1f chunks on average", (double)p.batcher().chunks.sum() / p.batcher().batches.sum());
      }
      WorldgenAccelerator.LOG.info(String.format(Locale.ROOT,
         "WGA GPU noise fill: %,d chunks (%,d written from the GPU, %,d checked: %s, %,d blocks, %,d marks from other threads added); on the CPU: %,d with structures, %,d blending, %,d with mods' terrain, %,d other, %,d while the GPU was busy; per chunk: CPU inputs %.2f ms, GPU %.2f ms%s, writing %.2f ms%s",
         done, WRITTEN.sum(), checked, (DIFFERENT.sum() == 0 ? "IDENTICAL" : String.format(Locale.ROOT, "%,d DIFFER", DIFFERENT.sum()))
            + (TOLERATED.sum() == 0 ? "" : String.format(Locale.ROOT, ", %,d within Conquest's variance", TOLERATED.sum())), CHECKED_BLOCKS.sum(), FOREIGN_MARKS.sum(),
         SKIP_STRUCTURES.sum(), SKIP_BLENDING.sum(), SKIP_MOD_TERRAIN.sum(), SKIP_OTHER.sum(), SKIP_BUSY.sum(), PREP_NANOS.sum() / 1.0e6 / gpuChunks, GPU_NANOS.sum() / 1.0e6 / gpuChunks, split,
         WRITE_NANOS.sum() / 1.0e6 / gpuChunks, checked == 0 ? "" : String.format(Locale.ROOT, ", the CPU fill of checked chunks %.2f ms", CPU_NANOS.sum() / 1.0e6 / checked))
         + String.format(Locale.ROOT, "; %,d one-block and %,d mixed sections written at once; %,d chunks with structures on the GPU, %,d with a river's valley", UNIFORM_SECTIONS.sum(),
            MIXED_SECTIONS.sum(), STRUCTURED.sum(), RIVERS.sum()));
   }

   /** For the memory report: what the fill's look-ahead holds now. */
   public static String memorySummary() {
      Ahead look = ahead;
      return look == null ? "fill look-ahead off" : look.memorySummary();
   }
}
