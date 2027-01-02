package com.wgaccel.gen;

import com.wgaccel.WorldgenAccelerator;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;

/**
 * Mods' own features run as they are, outside a world, for the Voxy LODs (Conquest of Arborea's forests: their spots,
 * kinds and schematics are all its own code; Lithos's rock and ground cover). The level it gets is a stand-in: blocks read from the LOD columns (the
 * ground, its top block, water up to the surface, air above, and the blocks the feature set so far), heightmaps from the
 * ground; the blocks it sets are kept. Nothing of the real world is read or written. A call the stand-in cannot answer
 * is logged once by name (the feature may then fail: its trees are left out).
 */
final class FeatureSandbox {
   /** The columns around: block column (x, z) to its ground (top solid block), surface (water top) and blocks. */
   interface Columns {
      int ground(int x, int z);

      int surface(int x, int z);

      /** The ground's block k under its top (0: the top block; null: stone). */
      BlockState layer(int x, int z, int k);

      /** The fluid block over the ground (null: water). */
      BlockState fluid(int x, int z);

      /** The column's biome. */
      Holder<Biome> biome(int x, int z);
   }

   /** A block the feature set: absolute position, its state. */
   interface Sink {
      /** run: the index in the runs of the feature that set it last. */
      void set(int x, int y, int z, BlockState state, int run);
   }

   private static final Heightmap.Types[] TYPES = Heightmap.Types.values();
   /** The heightmaps that follow the blocks features set. */
   private static final Heightmap.Types[] LIVE = {Heightmap.Types.WORLD_SURFACE, Heightmap.Types.OCEAN_FLOOR, Heightmap.Types.MOTION_BLOCKING,
      Heightmap.Types.MOTION_BLOCKING_NO_LEAVES};
   private static final Set<String> SAID = ConcurrentHashMap.newKeySet();

   /**
    * The stand-in's methods by the names below ({@link ProxyNames}): on Fabric 1.21.1 they run under intermediary names,
    * which {@link Method#getName} gives, so nothing was recognised there (no feature placed anything).
    */
   private static final class Names {
      static final java.util.Map<Method, String> BY_METHOD = ProxyNames.learn(new Class<?>[]{WorldGenLevel.class}, learner -> {
         BlockPos pos = BlockPos.ZERO;
         BlockState air = Blocks.AIR.defaultBlockState();
         learner.call("getBlockState", () -> learner.<WorldGenLevel>as("getBlockState").getBlockState(pos));
         learner.call("getFluidState", () -> learner.<WorldGenLevel>as("getFluidState").getFluidState(pos));
         learner.call("isStateAtPosition", () -> learner.<WorldGenLevel>as("isStateAtPosition").isStateAtPosition(pos, state -> true));
         learner.call("isFluidAtPosition", () -> learner.<WorldGenLevel>as("isFluidAtPosition").isFluidAtPosition(pos, fluid -> true));
         learner.call("setBlock", () -> learner.<WorldGenLevel>as("setBlock").setBlock(pos, air, 0));
         learner.call("setBlock", () -> learner.<WorldGenLevel>as("setBlock").setBlock(pos, air, 0, 0));
         learner.call("removeBlock", () -> learner.<WorldGenLevel>as("removeBlock").removeBlock(pos, false));
         learner.call("destroyBlock", () -> learner.<WorldGenLevel>as("destroyBlock").destroyBlock(pos, false));
         learner.call("destroyBlock", () -> learner.<WorldGenLevel>as("destroyBlock").destroyBlock(pos, false, null));
         learner.call("destroyBlock", () -> learner.<WorldGenLevel>as("destroyBlock").destroyBlock(pos, false, null, 0));
         learner.call("getHeight", () -> learner.<WorldGenLevel>as("getHeight").getHeight(Heightmap.Types.WORLD_SURFACE, 0, 0));
         learner.call("getHeight", () -> learner.<WorldGenLevel>as("getHeight").getHeight());
         learner.call("getHeightmapPos", () -> learner.<WorldGenLevel>as("getHeightmapPos").getHeightmapPos(Heightmap.Types.WORLD_SURFACE, pos));
         learner.call("getMinY", () -> com.wgaccel.platform.Mc.minY(learner.<WorldGenLevel>as("getMinY")));
         learner.call("getSeed", () -> learner.<WorldGenLevel>as("getSeed").getSeed());
         learner.call("getRandom", () -> learner.<WorldGenLevel>as("getRandom").getRandom());
         learner.call("registryAccess", () -> learner.<WorldGenLevel>as("registryAccess").registryAccess());
         learner.call("enabledFeatures", () -> learner.<WorldGenLevel>as("enabledFeatures").enabledFeatures());
         learner.call("dimensionType", () -> learner.<WorldGenLevel>as("dimensionType").dimensionType());
         learner.call("getSeaLevel", () -> learner.<WorldGenLevel>as("getSeaLevel").getSeaLevel());
         learner.call("isClientSide", () -> learner.<WorldGenLevel>as("isClientSide").isClientSide());
         learner.call("ensureCanWrite", () -> learner.<WorldGenLevel>as("ensureCanWrite").ensureCanWrite(pos));
         learner.call("hasChunk", () -> learner.<WorldGenLevel>as("hasChunk").hasChunk(0, 0));
         learner.call("getBlockEntity", () -> learner.<WorldGenLevel>as("getBlockEntity").getBlockEntity(pos));
         learner.call("getLevelData", () -> learner.<WorldGenLevel>as("getLevelData").getLevelData());
         learner.call("getBlockTicks", () -> learner.<WorldGenLevel>as("getBlockTicks").getBlockTicks());
         learner.call("getFluidTicks", () -> learner.<WorldGenLevel>as("getFluidTicks").getFluidTicks());
         learner.call("getCurrentDifficultyAt", () -> learner.<WorldGenLevel>as("getCurrentDifficultyAt").getCurrentDifficultyAt(pos));
         learner.call("getRawBrightness", () -> learner.<WorldGenLevel>as("getRawBrightness").getRawBrightness(pos, 0));
         learner.call("getMaxLocalRawBrightness", () -> learner.<WorldGenLevel>as("getMaxLocalRawBrightness").getMaxLocalRawBrightness(pos));
         learner.call("getBrightness", () -> learner.<WorldGenLevel>as("getBrightness").getBrightness(net.minecraft.world.level.LightLayer.SKY, pos));
         learner.call("canSeeSky", () -> learner.<WorldGenLevel>as("canSeeSky").canSeeSky(pos));
         learner.call("canSeeSkyFromBelowWater", () -> learner.<WorldGenLevel>as("canSeeSkyFromBelowWater").canSeeSkyFromBelowWater(pos));
         learner.call("getSkyDarken", () -> learner.<WorldGenLevel>as("getSkyDarken").getSkyDarken());
         learner.call("getLevel", () -> learner.<WorldGenLevel>as("getLevel").getLevel());
         learner.call("getChunk", () -> learner.<WorldGenLevel>as("getChunk").getChunk(0, 0));
         learner.call("getChunk", () -> learner.<WorldGenLevel>as("getChunk").getChunk(0, 0,
            net.minecraft.world.level.chunk.status.ChunkStatus.FULL, false));
         learner.call("getBiome", () -> learner.<WorldGenLevel>as("getBiome").getBiome(pos));
         learner.call("getNoiseBiome", () -> learner.<WorldGenLevel>as("getNoiseBiome").getNoiseBiome(0, 0, 0));
         learner.call("getUncachedNoiseBiome", () -> learner.<WorldGenLevel>as("getUncachedNoiseBiome").getUncachedNoiseBiome(0, 0, 0));
         learner.call("setCurrentlyGenerating", () -> learner.<WorldGenLevel>as("setCurrentlyGenerating").setCurrentlyGenerating(null));
         learner.call("addFreshEntity", () -> learner.<WorldGenLevel>as("addFreshEntity").addFreshEntity(null));
      });
   }
   /** How often a chunk is begun when mods' features fail by a race. */
   private static final int TRIES = 4;
   private final ServerLevel level;
   private final ChunkGenerator generator;
   private final long seed;
   private final int minY;
   private final int height;

   FeatureSandbox(ServerLevel level) {
      this.level = level;
      this.generator = level.getChunkSource().getGenerator();
      this.seed = level.getSeed();
      this.minY = com.wgaccel.platform.Mc.minY(level);
      this.height = level.getHeight();
   }

   /**
    * Runs the features (in their order: each sees what the ones before set) at chunk (cx, cz) as the game's decoration
    * steps start them (the chunk's corner at the bottom of the world, the random of their index in their step), then hands
    * the final state of each block they set to sink. A feature that fails is left out (logged once).
    */
   void run(List<LodTrees.Run> runs, int cx, int cz, Columns columns, Sink sink) {
      this.run(runs, cx, cz, columns, sink, null);
   }

   /**
    * As {@link #run}, each run's time (ns) added to nanos[r] when given. Mods fill plain maps while their features run, which
    * breaks when several of our threads are the first to run one (Lithos's ground cover): the chunk is then begun again from
    * its bare columns, a few times at most.
    */
   void run(List<LodTrees.Run> runs, int cx, int cz, Columns columns, Sink sink, long[] nanos) {
      for (int again = TRIES - 1; again >= 0; again--) {
         try {
            this.run(runs, cx, cz, columns, sink, nanos, again == 0);
            return;
         } catch (java.util.ConcurrentModificationException race) {
            // Begun again.
         }
      }
   }

   /** last: a feature that fails by a race is left out as any other; else the race is thrown, before sink got anything. */
   private void run(List<LodTrees.Run> runs, int cx, int cz, Columns columns, Sink sink, long[] nanos, boolean last) {
      int x0 = cx << 4;
      int z0 = cz << 4;
      net.minecraft.world.level.levelgen.WorldgenRandom random = new net.minecraft.world.level.levelgen.WorldgenRandom(
         new net.minecraft.world.level.levelgen.XoroshiroRandomSource(net.minecraft.world.level.levelgen.RandomSupport.generateUniqueSeed()));
      long decoration = random.setDecorationSeed(this.seed, x0, z0);
      Stage stage = new Stage(columns, random);
      stage.cx = cx;
      stage.cz = cz;
      WorldGenLevel fake = (WorldGenLevel)Proxy.newProxyInstance(WorldGenLevel.class.getClassLoader(), new Class<?>[]{WorldGenLevel.class}, stage);
      SandboxPlacing.enter();
      try {
         this.runAll(runs, x0, z0, stage, fake, random, decoration, nanos, last);
      } finally {
         SandboxPlacing.leave();
      }

      for (it.unimi.dsi.fastutil.longs.Long2ObjectMap.Entry<BlockState> entry : stage.set.long2ObjectEntrySet()) {
         long pos = entry.getLongKey();
         sink.set(BlockPos.getX(pos), BlockPos.getY(pos), BlockPos.getZ(pos), entry.getValue(), stage.by.get(pos));
      }
   }

   /**
    * The failure as a race between threads, or null: a list changed while it was read, or while it was sorted (Java's sort
    * then says the comparison breaks its contract: Streams Reflowing's river cache, 2 Jan 2027).
    */
   private static java.util.ConcurrentModificationException race(Throwable failure) {
      if (failure instanceof java.util.ConcurrentModificationException race) {
         return race;
      }

      StackTraceElement[] trace = failure.getStackTrace();
      return failure instanceof IllegalArgumentException && trace.length > 0 && trace[0].getClassName().endsWith("TimSort")
         ? new java.util.ConcurrentModificationException(failure) : null;
   }

   private void runAll(List<LodTrees.Run> runs, int x0, int z0, Stage stage, WorldGenLevel fake,
         net.minecraft.world.level.levelgen.WorldgenRandom random, long decoration, long[] nanos, boolean last) {
      for (int r = 0; r < runs.size(); r++) {
         LodTrees.Run run = runs.get(r);
         stage.current = r;
         PlacedFeature placed = run.placed();
         random.setFeatureSeed(decoration, run.index(), run.step());
         long started = System.nanoTime();
         try {
            // As PlacedFeature.placeWithContext (private; placeWithBiomeCheck would count in the features report): its
            // placement from the chunk's corner, then the feature at each position (none for Arborea's and Lithos's).
            net.minecraft.world.level.levelgen.placement.PlacementContext context = new net.minecraft.world.level.levelgen.placement.PlacementContext(
               fake, this.generator, java.util.Optional.of(placed));
            java.util.stream.Stream<BlockPos> positions = java.util.stream.Stream.of(new BlockPos(x0, this.minY, z0));
            for (net.minecraft.world.level.levelgen.placement.PlacementModifier modifier : placed.placement()) {
               positions = positions.flatMap(pos -> modifier.getPositions(context, random, pos));
            }

            net.minecraft.world.level.levelgen.feature.ConfiguredFeature<?, ?> feature = placed.feature().value();
            DiskPatches.Run patch = DiskPatches.begin(feature, fake, context);
            if (patch == null) {
               OreBlobs blobs = OreBlobs.begin(feature, fake);
               try {
                  positions.forEach(pos -> feature.place(fake, this.generator, random, pos));
               } finally {
                  if (blobs != null) {
                     blobs.close();
                  }
               }
            } else {
               try {
                  positions.forEach(pos -> patch.place(random, pos.getX(), pos.getY(), pos.getZ()));
               } finally {
                  patch.close();
               }
            }
         } catch (RuntimeException | LinkageError failure) {
            java.util.ConcurrentModificationException race = race(failure);
            if (!last && race != null) {
               if (SAID.add("race " + placed.feature().value().feature().getClass().getName())) {
                  WorldgenAccelerator.LOG.info("WGA Voxy LODs: {} was run by several threads at once and failed; the chunk is begun again (said once)", name(placed));
               }

               throw race;
            }

            if (com.wgaccel.util.Interrupts.only(failure)) {
               // Another mod stops its threads: the chunk is given up, not kept without what this feature sets.
               throw new java.util.concurrent.CancellationException("interrupted");
            }

            if (SAID.add("failed " + placed.feature().value().feature().getClass().getName())) {
               WorldgenAccelerator.LOG.warn("WGA Voxy LODs: {} failed outside a world; left out where it fails (said once)", name(placed), failure);
            }
         } finally {
            if (nanos != null) {
               nanos[r] += System.nanoTime() - started;
            }
         }
      }
   }

   /**
    * Structure pieces placed in chunk (cx, cz) as the game's decoration does (StructureStart.placeInChunk over the chunk's
    * full height; before each structure the random of its index in its step: steps[i], indices[i], starts in the game's
    * order), on the stand-in level; the final state of each block they set to sink (run: the start's index). Pieces ask
    * their structure manager for nothing real: it is bound to the stand-in (no starts around). A structure that fails is
    * left out (logged once).
    */
   void place(List<net.minecraft.world.level.levelgen.structure.StructureStart> starts, int[] steps, int[] indices, String[] names, int cx, int cz,
         Columns columns, Sink sink) {
      int x0 = cx << 4;
      int z0 = cz << 4;
      net.minecraft.world.level.levelgen.WorldgenRandom random = new net.minecraft.world.level.levelgen.WorldgenRandom(
         new net.minecraft.world.level.levelgen.XoroshiroRandomSource(net.minecraft.world.level.levelgen.RandomSupport.generateUniqueSeed()));
      long decoration = random.setDecorationSeed(this.seed, x0, z0);
      Stage stage = new Stage(columns, random);
      stage.cx = cx;
      stage.cz = cz;
      WorldGenLevel fake = (WorldGenLevel)Proxy.newProxyInstance(WorldGenLevel.class.getClassLoader(), new Class<?>[]{WorldGenLevel.class}, stage);
      net.minecraft.world.level.StructureManager manager = com.wgaccel.platform.Mc.structureManager(fake, this.level);
      // The chunk's writable area, as the game's getWritableArea: its columns, the world's height but its top and bottom.
      net.minecraft.world.level.levelgen.structure.BoundingBox box = new net.minecraft.world.level.levelgen.structure.BoundingBox(
         x0, this.minY + 1, z0, x0 + 15, this.minY + this.height - 2, z0 + 15);
      net.minecraft.world.level.ChunkPos pos = new net.minecraft.world.level.ChunkPos(cx, cz);
      for (int i = 0; i < starts.size(); i++) {
         stage.current = i;
         if (i == 0 || steps[i] != steps[i - 1] || indices[i] != indices[i - 1]) {
            // Once per structure, as the game (its starts here then share the random in turn).
            random.setFeatureSeed(decoration, indices[i], steps[i]);
         }

         SandboxPlacing.enter();
         try {
            starts.get(i).placeInChunk(fake, manager, this.generator, random, box, pos);
         } catch (RuntimeException | LinkageError failure) {
            if (SAID.add("structure " + names[i])) {
               WorldgenAccelerator.LOG.warn("WGA Voxy LODs: structure {} failed outside a world; left out where it fails (said once)", names[i], failure);
            }
         } finally {
            SandboxPlacing.leave();
         }
      }

      for (it.unimi.dsi.fastutil.longs.Long2ObjectMap.Entry<BlockState> entry : stage.set.long2ObjectEntrySet()) {
         long at = entry.getLongKey();
         sink.set(BlockPos.getX(at), BlockPos.getY(at), BlockPos.getZ(at), entry.getValue(), stage.by.get(at));
      }
   }

   /**
    * A stand-in level for passes that ask the level only for the world's seed, its real level, biomes and the chunks
    * around (their FreeTerraForged cells): Lifeforged's ground cover on the LOD columns (ftf/LifeforgedLod). Its chunks
    * come from chunks (by Mc.key); its blocks are all air.
    */
   WorldGenLevel cellsLevel(java.util.function.LongFunction<net.minecraft.world.level.chunk.ChunkAccess> chunks) {
      return this.cellsLevel(chunks, null);
   }

   /**
    * As {@link #cellsLevel}, with the blocks and heightmaps of chunk blocks (a decorated chunk's: its final heightmaps)
    * read from it; air elsewhere. Lifeforged's snow passes on the LOD columns (ftf/LifeforgedLod): one level per chunk
    * (Lifeforged keeps the ground it read per level).
    */
   WorldGenLevel cellsLevel(java.util.function.LongFunction<net.minecraft.world.level.chunk.ChunkAccess> chunks,
         net.minecraft.world.level.chunk.ChunkAccess blocks) {
      Columns none = new Columns() {
         @Override
         public int ground(int x, int z) {
            return FeatureSandbox.this.minY - 1;
         }

         @Override
         public int surface(int x, int z) {
            return FeatureSandbox.this.minY - 1;
         }

         @Override
         public BlockState layer(int x, int z, int k) {
            return null;
         }

         @Override
         public BlockState fluid(int x, int z) {
            return null;
         }

         @Override
         public Holder<Biome> biome(int x, int z) {
            return null;
         }
      };
      Stage stage = new Stage(none, RandomSource.create(this.seed));
      stage.chunkSource = chunks;
      stage.blocks = blocks;
      return (WorldGenLevel)Proxy.newProxyInstance(WorldGenLevel.class.getClassLoader(), new Class<?>[]{WorldGenLevel.class}, stage);
   }

   static String name(PlacedFeature placed) {
      return String.valueOf(net.minecraft.core.registries.BuiltInRegistries.FEATURE.getKey(placed.feature().value().feature()));
   }

   /** The stand-in level of one run. */
   private final class Stage implements InvocationHandler {
      final Columns columns;
      final RandomSource random;
      /** The blocks set in this run (packed position to state), read back. */
      final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<BlockState> set = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();
      /** Which run set each of them last ({@link #current} when it did). */
      final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap by = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
      int current;
      /**
       * The live heightmaps (by type's ordinal) of the columns a block was set in: the game's follow each block a feature
       * sets, all but the two world-gen ones. Read as the bare ground's, whatever starts from them after Lithos's grass
       * layers (its own vegetation fill, plants) started in the layer and placed nothing: whole chunks without plants.
       */
      final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<int[]> raised = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();
      /** The chunk being decorated. */
      int cx;
      int cz;
      /** The stand-in chunks handed out for their step ({@code getChunk}), by position. */
      final java.util.HashMap<Long, net.minecraft.world.level.chunk.ProtoChunk> chunks = new java.util.HashMap<>();
      /** Where getChunk's chunks come from instead ({@link #cellsLevel}), or null. */
      java.util.function.LongFunction<net.minecraft.world.level.chunk.ChunkAccess> chunkSource;
      /** The chunk whose blocks and heightmaps are read from it ({@link #cellsLevel(java.util.function.LongFunction, net.minecraft.world.level.chunk.ChunkAccess)}), or null. */
      net.minecraft.world.level.chunk.ChunkAccess blocks;

      private boolean inBlocks(int x, int z) {
         return this.blocks != null && x >> 4 == com.wgaccel.platform.Mc.x(this.blocks.getPos()) && z >> 4 == com.wgaccel.platform.Mc.z(this.blocks.getPos());
      }

      Stage(Columns columns, RandomSource random) {
         this.columns = columns;
         this.random = random;
      }

      BlockState state(BlockPos pos) {
         BlockState own = this.set.get(pos.asLong());
         if (own != null) {
            return own;
         }

         if (this.inBlocks(pos.getX(), pos.getZ())) {
            return this.blocks.getBlockState(pos);
         }

         int x = pos.getX();
         int y = pos.getY();
         int z = pos.getZ();
         int ground = this.columns.ground(x, z);
         if (y > ground) {
            if (y <= this.columns.surface(x, z)) {
               BlockState fluid = this.columns.fluid(x, z);
               return fluid == null ? Blocks.WATER.defaultBlockState() : fluid;
            }

            return Blocks.AIR.defaultBlockState();
         }

         BlockState layer = this.columns.layer(x, z, ground - y);
         return layer == null ? Blocks.STONE.defaultBlockState() : layer;
      }

      /** Sky light at pos: 15 over the column's surface (minus the water above, one a block), 0 in the ground. */
      int sky(BlockPos pos) {
         int ground = this.columns.ground(pos.getX(), pos.getZ());
         int surface = this.columns.surface(pos.getX(), pos.getZ());
         int y = pos.getY();
         return y > surface ? 15 : y > ground ? Math.max(0, 15 - (surface - y + 1)) : 0;
      }

      int height(Heightmap.Types type, int x, int z) {
         if (this.inBlocks(x, z)) {
            // The chunk keeps its final heightmaps (a decorated chunk's), the world-gen ones as theirs.
            Heightmap.Types kept = type == Heightmap.Types.WORLD_SURFACE_WG ? Heightmap.Types.WORLD_SURFACE
               : type == Heightmap.Types.OCEAN_FLOOR_WG ? Heightmap.Types.OCEAN_FLOOR : type;
            return this.blocks.getHeight(kept, x & 15, z & 15) + 1;
         }

         if (type != Heightmap.Types.WORLD_SURFACE_WG && type != Heightmap.Types.OCEAN_FLOOR_WG && !this.raised.isEmpty()) {
            int[] raised = this.raised.get(column(x, z));
            if (raised != null) {
               return raised[type.ordinal()];
            }
         }

         return this.bare(type, x, z);
      }

      /** The heightmap before any feature. */
      private int bare(Heightmap.Types type, int x, int z) {
         // One over the highest block the heightmap counts: the ground, or the water's top for those that count fluids.
         boolean fluids = type != Heightmap.Types.OCEAN_FLOOR && type != Heightmap.Types.OCEAN_FLOOR_WG;
         int top = fluids ? Math.max(this.columns.ground(x, z), this.columns.surface(x, z)) : this.columns.ground(x, z);
         return top + 1;
      }

      private static long column(int x, int z) {
         return (long)x << 32 | z & 0xFFFFFFFFL;
      }

      void put(BlockPos pos, BlockState state) {
         this.set.put(pos.asLong(), state);
         this.by.put(pos.asLong(), this.current);
         int x = pos.getX();
         int y = pos.getY();
         int z = pos.getZ();
         int[] heights = this.raised.get(column(x, z));
         if (heights == null) {
            heights = new int[TYPES.length];
            for (Heightmap.Types type : LIVE) {
               heights[type.ordinal()] = this.bare(type, x, z);
            }

            this.raised.put(column(x, z), heights);
         }

         // As Heightmap.update: up to a block it counts set over it, down to the next one when its own goes.
         for (Heightmap.Types type : LIVE) {
            int top = heights[type.ordinal()];
            if (y < top - 1) {
               continue;
            }

            if (type.isOpaque().test(state)) {
               heights[type.ordinal()] = y + 1;
            } else if (y == top - 1) {
               BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
               int below = y - 1;
               while (below >= FeatureSandbox.this.minY && !type.isOpaque().test(this.state(at.set(x, below, z)))) {
                  below--;
               }

               heights[type.ordinal()] = below + 1;
            }
         }
      }

      Holder<Biome> biome(int qx, int qy, int qz) {
         return FeatureSandbox.this.generator.getBiomeSource().getNoiseBiome(qx, qy, qz,
            FeatureSandbox.this.level.getChunkSource().randomState().sampler());
      }

      @Override
      public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
         String name = Names.BY_METHOD.getOrDefault(method, method.getName());
         int n = args == null ? 0 : args.length;
         switch (name) {
            case "getBlockState":
               if (n == 1 && args[0] instanceof BlockPos pos) {
                  return this.state(pos);
               }
               break;
            case "getFluidState":
               if (n == 1 && args[0] instanceof BlockPos pos) {
                  FluidState fluid = this.state(pos).getFluidState();
                  return fluid == null ? Fluids.EMPTY.defaultFluidState() : fluid;
               }
               break;
            case "isStateAtPosition":
               if (n == 2 && args[0] instanceof BlockPos pos && args[1] instanceof java.util.function.Predicate<?> test) {
                  @SuppressWarnings("unchecked")
                  java.util.function.Predicate<BlockState> states = (java.util.function.Predicate<BlockState>)test;
                  return states.test(this.state(pos));
               }
               break;
            case "isFluidAtPosition":
               if (n == 2 && args[0] instanceof BlockPos pos && args[1] instanceof java.util.function.Predicate<?> test) {
                  @SuppressWarnings("unchecked")
                  java.util.function.Predicate<FluidState> fluids = (java.util.function.Predicate<FluidState>)test;
                  return fluids.test(this.state(pos).getFluidState());
               }
               break;
            case "setBlock":
               if (n >= 2 && args[0] instanceof BlockPos pos && args[1] instanceof BlockState state) {
                  this.put(pos.immutable(), state);
                  return true;
               }
               break;
            case "removeBlock":
               if (n >= 1 && args[0] instanceof BlockPos pos) {
                  this.put(pos.immutable(), Blocks.AIR.defaultBlockState());
                  return true;
               }
               break;
            case "destroyBlock":
               if (n >= 1 && args[0] instanceof BlockPos pos) {
                  this.put(pos.immutable(), Blocks.AIR.defaultBlockState());
                  return true;
               }
               break;
            case "getHeight":
               if (n == 3 && args[0] instanceof Heightmap.Types type) {
                  return this.height(type, (Integer)args[1], (Integer)args[2]);
               }

               if (n == 0) {
                  return FeatureSandbox.this.height;
               }
               break;
            case "getHeightmapPos":
               if (n == 2 && args[0] instanceof Heightmap.Types type && args[1] instanceof BlockPos pos) {
                  return new BlockPos(pos.getX(), this.height(type, pos.getX(), pos.getZ()), pos.getZ());
               }
               break;
            case "getMinY":
            case "getMinBuildHeight":
               if (n == 0) {
                  return FeatureSandbox.this.minY;
               }
               break;
            case "getSeed":
               return FeatureSandbox.this.seed;
            case "getLevel":
               // The real level, for what is the world's rather than the chunks' (Conquest's landform API takes its
               // generator from it); the blocks are still asked of the stand-in.
               if (n == 0) {
                  return FeatureSandbox.this.level;
               }
               break;
            case "getRandom":
               return this.random;
            case "registryAccess":
               return FeatureSandbox.this.level.registryAccess();
            case "enabledFeatures":
               return FeatureSandbox.this.level.enabledFeatures();
            case "dimensionType":
               return FeatureSandbox.this.level.dimensionType();
            case "environmentAttributes":
               // 26.1 and up: the dimension's settings, only read (lava's speed, when a ruined portal is placed). By
               // reflection: 1.21.1 has no such method.
               if (n == 0) {
                  return method.invoke(FeatureSandbox.this.level);
               }
               break;
            case "getSeaLevel":
               return FeatureSandbox.this.level.getSeaLevel();
            case "isClientSide":
               return false;
            case "ensureCanWrite":
               return true;
            case "hasChunk":
               return false;
            case "getChunk":
               // getChunk(x, z) and getChunk(x, z, status, load): an empty stand-in chunk, for its step. The chunk
               // being decorated is at the carvers step, the ones around already decorated (features): as for the
               // second of two neighbours in the game, so Lithos's ground cover does the border columns between them
               // (with "none decorated" no run did them: a line at every chunk edge).
               if ((n == 2 || n == 4) && args[0] instanceof Integer cx && args[1] instanceof Integer cz) {
                  if (this.chunkSource != null) {
                     return this.chunkSource.apply(com.wgaccel.platform.Mc.key(cx, cz));
                  }

                  return this.chunks.computeIfAbsent(com.wgaccel.platform.Mc.key(cx, cz), key -> {
                     net.minecraft.world.level.chunk.ProtoChunk chunk = com.wgaccel.platform.Mc.emptyChunk(
                        new net.minecraft.world.level.ChunkPos(cx, cz), FeatureSandbox.this.level, FeatureSandbox.this.level.registryAccess());
                     chunk.setPersistedStatus(cx == this.cx && cz == this.cz
                        ? net.minecraft.world.level.chunk.status.ChunkStatus.CARVERS : net.minecraft.world.level.chunk.status.ChunkStatus.FEATURES);
                     if (com.wgaccel.ftf.LifeforgedLod.fast()) {
                        // Lifeforged's filters ask for the chunk's cells: exact ones had its whole region eroded, for each of the
                        // places far apart whose plants AFAICS asks for (17 s a far tile, 1 Jan 2027).
                        com.wgaccel.ftf.FtfLodCells.prepare(FeatureSandbox.this.level.getChunkSource().randomState(), chunk, 8);
                     }

                     return chunk;
                  });
               }
               break;
            case "getBlockEntity":
               // None: (pos) null, (pos, type) empty (the desert pyramid's suspicious sand).
               return n == 2 ? java.util.Optional.empty() : null;
            case "getBlockTicks":
            case "getFluidTicks":
               // Ticks go nowhere (Dynamic Trees' trunks schedule one while their vines ray-trace the branches).
               if (n == 0) {
                  return net.minecraft.world.ticks.BlackholeTickAccess.emptyLevelList();
               }
               break;
            case "getLevelData":
               // The real level's time and weather (a structure's mob asks the moon's phase).
               if (n == 0) {
                  return FeatureSandbox.this.level.getLevelData();
               }
               break;
            case "getCurrentDifficultyAt":
               // The world's difficulty, as for a chunk never lived in (a structure's mob: its equipment).
               if (n == 1) {
                  return new net.minecraft.world.DifficultyInstance(FeatureSandbox.this.level.getDifficulty(), 0L, 0L, 0.0F);
               }
               break;
            // Light, without a light engine (plants' survival checks: mushrooms want the dark, flowers the sky): full sky
            // light over the column's surface, none at or under its ground; no block light.
            case "getRawBrightness":
               if (n == 2 && args[0] instanceof BlockPos pos && args[1] instanceof Integer darken) {
                  return Math.max(0, this.sky(pos) - darken);
               }
               break;
            case "getMaxLocalRawBrightness":
               if (n >= 1 && args[0] instanceof BlockPos pos) {
                  return this.sky(pos);
               }
               break;
            case "getBrightness":
               if (n == 2 && args[0] instanceof net.minecraft.world.level.LightLayer layer && args[1] instanceof BlockPos pos) {
                  return layer == net.minecraft.world.level.LightLayer.SKY ? this.sky(pos) : 0;
               }
               break;
            case "canSeeSky":
            case "canSeeSkyFromBelowWater":
               if (n == 1 && args[0] instanceof BlockPos pos) {
                  return pos.getY() > this.columns.surface(pos.getX(), pos.getZ());
               }
               break;
            case "getSkyDarken":
               return 0;
            case "getBiome":
               if (n == 1 && args[0] instanceof BlockPos pos) {
                  return this.biome(pos.getX() >> 2, pos.getY() >> 2, pos.getZ() >> 2);
               }
               break;
            case "getNoiseBiome":
            case "getUncachedNoiseBiome":
               if (n == 3) {
                  return this.biome((Integer)args[0], (Integer)args[1], (Integer)args[2]);
               }
               break;
            case "setCurrentlyGenerating":
            case "blockUpdated":
            case "updateNeighborsAt":
            case "scheduleTick":
            case "gameEvent":
            case "levelEvent":
            case "playSound":
            case "addParticle":
            case "neighborShapeChanged":
               return null;
            case "addFreshEntity":
               return false;
            case "hashCode":
               if (n == 0) {
                  return System.identityHashCode(proxy);
               }
               break;
            case "equals":
               if (n == 1) {
                  return proxy == args[0];
               }
               break;
            case "toString":
               if (n == 0) {
                  return "wgaccel Voxy LOD stand-in level";
               }
               break;
            default:
               break;
         }

         if (method.isDefault()) {
            return InvocationHandler.invokeDefault(proxy, method, args);
         }

         Class<?> type = method.getReturnType();
         if (type == java.util.List.class) {
            // The entities, the players: none (an ocean ruin's drowned looks for chickens to ride). Its own list, as the game's.
            return new java.util.ArrayList<>();
         }

         if (SAID.add(name + Arrays.toString(method.getParameterTypes()))) {
            // Its answer: nothing (the feature may fail on it).
            WorldgenAccelerator.LOG.info("WGA Voxy LOD trees: a feature run outside the world asked for {}({}), which the stand-in level"
               + " leaves empty (said once)", name, Arrays.stream(method.getParameterTypes()).map(Class::getSimpleName).toList());
         }

         if (type == boolean.class) {
            return false;
         } else if (type == int.class) {
            return 0;
         } else if (type == long.class) {
            return 0L;
         } else if (type == float.class) {
            return 0.0F;
         } else if (type == double.class) {
            return 0.0;
         } else if (type == byte.class || type == short.class || type == char.class) {
            return type == char.class ? (Object)(char)0 : type == byte.class ? (Object)(byte)0 : (Object)(short)0;
         }

         return null;
      }
   }
}
