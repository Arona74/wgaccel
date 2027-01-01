package com.wgaccel.platform;

import com.wgaccel.mixin.access.AquiferStatusInvoker;
import com.wgaccel.mixin.access.BeardifierAccessor;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.structure.pools.JigsawJunction;

/**
 * The Minecraft calls whose names or forms differ between the versions the mod is made for, each in that version's own
 * form (versions/<mc>/common has one of these per version). This one is 26.1.2's.
 */
public final class Mc {
   /** Each registry access's palette factory (ProtoChunk takes one; it makes codecs, so made once per world). */
   private static final Map<RegistryAccess, PalettedContainerFactory> FACTORIES = new WeakHashMap<>();

   /**
    * Whether a section's own recount (its constructor's) gives the counts block-by-block writing would: here yes (a
    * separate fluid count, and only randomly ticking fluids counted as ticking, in both), so sections made at once keep it.
    */
   public static final boolean SECTION_RECOUNT_EXACT = true;

   /** The GPU fill's kernel for vanilla's NoiseBasedAquifer here: 3, 26.1's (the global fluid above skipSamplingAboveY, four nearest cells). */
   public static final int VANILLA_AQUIFER = 3;

   /**
    * gpuNoiseFillVanilla's default: on. Vanilla 26.1.2, seed 0, radius 2000 (63,001 chunks), C2ME 0.4.0 with 12 threads,
    * RX 9070 XT (28 Oct 2026): 2:23 without the mod and with the CPU parts alone, 1:41 with the GPU fill (3 runs).
    */
   public static final boolean GPU_FILL_VANILLA_DEFAULT = true;

   /**
    * The default of 0.64.1's rewrites that have no live check (they use a feature's random or write blocks: fastPlacementStreams,
    * fastGeodes, fastCarvers, fastOreBlocks, fastSculkMoves, fastNoiseInterpolation): off here: the 0.64.2 A/B (Conquest ReTerraForged, seed 0, r500, 18 Nov 2026) found no gain from them, 33-35 s either way.
    */
   public static final boolean UNCHECKED_REWRITES = false;

   private Mc() {
   }

   /** The aquifer's skipSamplingAboveY: above it computeSubstance gives the global fluid without sampling (vanilla's and C2ME's). */
   public static int skipSamplingAbove(Aquifer.NoiseBasedAquifer aquifer) {
      return ((AquiferStatusInvoker)(Object)aquifer).wgaccel$skipSamplingAboveY();
   }

   public static int x(ChunkPos pos) {
      return pos.x();
   }

   public static int z(ChunkPos pos) {
      return pos.z();
   }

   /** The chunk's key (ChunkPos.toLong on 1.21.1). */
   public static long key(ChunkPos pos) {
      return pos.pack();
   }

   public static long key(int x, int z) {
      return ChunkPos.pack(x, z);
   }

   public static ChunkPos chunk(long key) {
      return ChunkPos.unpack(key);
   }

   /** The lowest block height. */
   public static int minY(LevelHeightAccessor height) {
      return height.getMinY();
   }

   /** One above the highest block height (getMaxY is the highest itself). */
   public static int maxY(LevelHeightAccessor height) {
      return height.getMinY() + height.getHeight();
   }

   /** The lowest section's Y (in sections). */
   public static int minSection(LevelHeightAccessor height) {
      return height.getMinSectionY();
   }

   public static <T> Registry<T> registry(RegistryAccess access, ResourceKey<? extends Registry<? extends T>> key) {
      return access.lookupOrThrow(key);
   }

   /** The registry's value for the key, null when it has none. */
   public static <T> T value(Registry<T> registry, ResourceKey<T> key) {
      return registry.getValue(key);
   }

   public static <T> Holder<T> holder(Registry<T> registry, ResourceKey<T> key) {
      return registry.getOrThrow(key);
   }

   /** The value's id in the registry ("namespace:path"), null when it is not there. */
   public static <T> String name(Registry<T> registry, T value) {
      Identifier id = registry.getKey(value);
      return id != null ? id.toString() : null;
   }

   /** The key's id ("namespace:path"). */
   /**
    * Whether the chunk is saved finished (status full) in the level's region files: false when it is not saved or saved at
    * an earlier step (the neighbours started around finished chunks, up to 8 chunks out for structure starts), true when it
    * cannot be read (never written over). Asynchronous: the reads of a tile's chunks go out together (one at a time through
    * the storage thread made the Voxy generator's first ring 3x slower).
    */
   public static java.util.concurrent.CompletableFuture<Boolean> savedFull(net.minecraft.server.level.ServerLevel level, int x, int z) {
      try {
         return level.getChunkSource().chunkMap.read(new ChunkPos(x, z)).handle((tag, failure) -> failure != null
            || tag.isPresent() && tag.get().getStringOr("Status", "").endsWith("full"));
      } catch (RuntimeException failure) {
         return java.util.concurrent.CompletableFuture.completedFuture(true);
      }
   }

   public static String id(ResourceKey<?> key) {
      return key.identifier().toString();
   }

   /** The key's id's path. */
   public static String path(ResourceKey<?> key) {
      return key.identifier().getPath();
   }

   public static <T> ResourceKey<T> key(ResourceKey<? extends Registry<T>> registry, String namespace, String path) {
      return ResourceKey.create(registry, Identifier.fromNamespaceAndPath(namespace, path));
   }

   /** RandomState's positional random factory named by id (an id as a density function or surface rule holds it). */
   public static Object randomFactory(RandomState random, Object id) {
      return random.getOrCreateRandomFactory((Identifier)id);
   }

   /** The blocks, for the game's block state parser. */
   public static net.minecraft.core.HolderLookup<Block> blocks() {
      return net.minecraft.core.registries.BuiltInRegistries.BLOCK;
   }

   /** The game's version, as its title screen shows it. */
   public static String version() {
      return SharedConstants.getCurrentVersion().name();
   }

   /** Where players spawn in the level. */
   public static BlockPos spawn(ServerLevel level) {
      return level.getRespawnData().pos();
   }

   /** An empty chunk at pos for running the noise on (no blocks, no structures). */
   public static ProtoChunk emptyChunk(ChunkPos pos, LevelHeightAccessor height, RegistryAccess access) {
      return new ProtoChunk(pos, UpgradeData.EMPTY, height, factory(access), null);
   }

   private static PalettedContainerFactory factory(RegistryAccess access) {
      synchronized (FACTORIES) {
         return FACTORIES.computeIfAbsent(access, PalettedContainerFactory::create);
      }
   }

   /**
    * An empty stand-in chunk whose noise biomes come from biomes (its sampler argument is null) instead of its own
    * (there are none): the LOD columns' chunk that Lifeforged's ground cover and deep rock run on (ftf/LifeforgedLod).
    */
   public static ProtoChunk columnChunk(ChunkPos pos, LevelHeightAccessor height, RegistryAccess access,
         net.minecraft.world.level.biome.BiomeResolver biomes) {
      return new ColumnChunk(pos, height, access, biomes);
   }

   private static final class ColumnChunk extends ProtoChunk {
      private final net.minecraft.world.level.biome.BiomeResolver biomes;

      ColumnChunk(ChunkPos pos, LevelHeightAccessor height, RegistryAccess access, net.minecraft.world.level.biome.BiomeResolver biomes) {
         super(pos, UpgradeData.EMPTY, height, factory(access), null);
         this.biomes = biomes;
      }

      @Override
      public Holder<Biome> getNoiseBiome(int x, int y, int z) {
         return this.biomes.getNoiseBiome(x, y, z, null);
      }
   }

   /** A beardifier with no structures in it (adds nothing to the density). */
   public static Beardifier noStructures() {
      return Beardifier.EMPTY;
   }

   /** A section's block states, all fill. */
   public static PalettedContainer<BlockState> blockStates(BlockState fill) {
      return new PalettedContainer<>(fill, States.STRATEGY);
   }

   /** The current development pass targets 1.21.1; other versions retain the existing builder. */
   public static PalettedContainer<BlockState> packedBlockStates(BlockState[] palette, int size, int bits, long[] data) {
      return null;
   }

   /** A section's block states as saved. */
   public static PalettedContainerRO.PackedData<BlockState> pack(PalettedContainerRO<BlockState> states) {
      return states.pack(States.STRATEGY);
   }

   /** Sets a block in a chunk being generated (not moved by a piston). */
   public static void setBlock(ChunkAccess chunk, BlockPos pos, BlockState state) {
      chunk.setBlockState(pos, state);
   }

   /** Whether trees grow on it; here the dirt tag has no grass blocks. */
   public static boolean soil(net.minecraft.world.level.block.state.BlockState state) {
      return state.is(net.minecraft.tags.BlockTags.SUBSTRATE_OVERWORLD) || state.is(net.minecraft.tags.BlockTags.DIRT);
   }

   /** Whether it snows at pos in the biome (seaLevel: the world's). */
   public static boolean coldEnoughToSnow(Biome biome, BlockPos pos, int seaLevel) {
      return biome.coldEnoughToSnow(pos, seaLevel);
   }

   /**
    * The biome's temperature at pos, height adjusted (seaLevel: the world's). Biome.getTemperature is private; only
    * FreeTerraForged's LOD snow erosion asks (FreeTerraForged is 1.21.1 only), so here only its side of 0.15 (snow).
    */
   public static float temperature(Biome biome, BlockPos pos, int seaLevel) {
      return biome.coldEnoughToSnow(pos, seaLevel) ? 0.0F : 1.0F;
   }

   /** Whether it snows at pos in the biome; context: the surface rules' context there (for its sea level). */
   public static boolean coldEnoughToSnow(Biome biome, BlockPos pos, Object context) {
      return biome.coldEnoughToSnow(pos, ((SurfaceRules.Context)context).getSeaLevel());
   }

   /** The block states' palette strategy, made once the blocks are registered. */
   private static final class States {
      static final Strategy<BlockState> STRATEGY = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);
   }

   /** The beardifier's structure pieces. */
   public static List<Beardifier.Rigid> pieces(Beardifier beardifier) {
      return ((BeardifierAccessor)beardifier).wgaccel$pieces();
   }

   /** The beardifier's jigsaw junctions. */
   public static List<JigsawJunction> junctions(Beardifier beardifier) {
      return ((BeardifierAccessor)beardifier).wgaccel$junctions();
   }

   /** The aquifer's fluid status of a grid cell: index in its caches, packed its centre's position. */
   public static Aquifer.FluidStatus aquiferStatus(Aquifer.NoiseBasedAquifer aquifer, int index, long packed) {
      return ((AquiferStatusInvoker)(Object)aquifer).wgaccel$status(index);
   }

   /** A section's block-state data as PalettedContainer.read takes it after the palette: the packed longs, without a length (the reader knows it from the bits). */
   public static void writeStateData(FriendlyByteBuf buffer, long[] data) {
      buffer.writeFixedSizeLongArray(data);
   }

   /** A features step's region was made, before any feature is placed (the Lithos noise table is queued for its chunk). */
   /** Whether this block put here is marked to be looked at again once its chunk is done. */
   public static boolean postProcessed(net.minecraft.world.level.BlockGetter level, net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state) {
      return state.getPostProcessPos(level, pos) != null;
   }

   /** A features step starts on this thread: a mark for {@link #featuresEnd} (26.1.2: Lithos noise tables handed back). */
   public static int featuresMark() {
      return com.wgaccel.gen.LithosNoise.featuresMark();
   }

   /** The features step started at mark has ended (its regions are done with). */
   public static void featuresEnd(int mark) {
      com.wgaccel.gen.LithosNoise.featuresEnd(mark);
   }

   public static void featuresStart(net.minecraft.server.level.WorldGenRegion region) {
      com.wgaccel.gen.LithosNoise.featuresStart(region);
   }

   /** Block light attenuation (0..15). */
   public static int lightBlock(BlockState state) {
      return state.getLightDampening();
   }

   /** Directional face occlusion shape for lighting checks. */
   public static net.minecraft.world.phys.shapes.VoxelShape occlusionShape(BlockState state, net.minecraft.core.Direction dir) {
      return net.minecraft.world.level.lighting.LightEngine.getOcclusionShape(state, dir);
   }
   /** The provider's block state at pos (level: the feature's level, which 26.1.2's providers take). */
   public static BlockState state(net.minecraft.world.level.levelgen.feature.stateproviders.BlockStateProvider provider, net.minecraft.world.level.WorldGenLevel level, net.minecraft.util.RandomSource random, BlockPos pos) {
      return provider.getState(level, random, pos);
   }

   /** The int provider's largest value. */
   public static int maxValue(net.minecraft.util.valueproviders.IntProvider provider) {
      return provider.maxInclusive();
   }

   /** ChunkAccess.setBlockState with 1.21.1's moved-by-piston flag (an update flag on 26.1.2). */
   public static BlockState setBlockState(ChunkAccess chunk, BlockPos pos, BlockState state, boolean moving) {
      return chunk.setBlockState(pos, state, moving ? Block.UPDATE_ALL | Block.UPDATE_MOVE_BY_PISTON : Block.UPDATE_ALL);
   }

   /** A block getter over blocks, from minY up for height blocks, without block entities. */
   public static net.minecraft.world.level.BlockGetter blockGetter(int minY, int height, java.util.function.Function<BlockPos, BlockState> blocks) {
      return new net.minecraft.world.level.BlockGetter() {
         @Override
         public net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(BlockPos pos) {
            return null;
         }

         @Override
         public BlockState getBlockState(BlockPos pos) {
            return blocks.apply(pos);
         }

         @Override
         public net.minecraft.world.level.material.FluidState getFluidState(BlockPos pos) {
            return blocks.apply(pos).getFluidState();
         }

         @Override
         public int getHeight() {
            return height;
         }

         @Override
         public int getMinY() {
            return minY;
         }
      };
   }

   /** The blocks a geode's sample points may not land on (26.1.2: the geode's own configured tag). */
   public static net.minecraft.tags.TagKey<Block> geodeInvalidBlocks(net.minecraft.world.level.levelgen.GeodeBlockSettings settings) {
      return settings.invalidBlocks;
   }

   /** A block state provider's block at pos with no level (26.1.2 asks for one; the simple providers ignore it). */
   public static net.minecraft.world.level.block.state.BlockState providedState(
      net.minecraft.world.level.levelgen.feature.stateproviders.BlockStateProvider provider, net.minecraft.util.RandomSource random,
      net.minecraft.core.BlockPos pos) {
      return provider.getState(null, random, pos);
   }

   /**
    * A tree grown by its own trunk and foliage placers (TreeFeature's steps) in an empty world: logs and leaves handed out.
    * False when this version cannot (the caller draws a simple shape).
    */
   public static boolean growTree(net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration config,
      net.minecraft.util.RandomSource random, int height, net.minecraft.core.BlockPos pos, int foliageHeight, int foliageRadius,
      java.util.function.BiConsumer<net.minecraft.core.BlockPos, net.minecraft.world.level.block.state.BlockState> logs,
      java.util.function.BiConsumer<net.minecraft.core.BlockPos, net.minecraft.world.level.block.state.BlockState> leaves) {
      // Its placers take a WorldGenLevel: an empty one (EmptyWorld).
      net.minecraft.world.level.WorldGenLevel empty = com.wgaccel.gen.EmptyWorld.of(net.minecraft.world.level.WorldGenLevel.class);
      net.minecraft.world.level.levelgen.feature.foliageplacers.FoliagePlacer.FoliageSetter setter =
         new net.minecraft.world.level.levelgen.feature.foliageplacers.FoliagePlacer.FoliageSetter() {
            @Override
            public void set(net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state) {
               leaves.accept(pos, state);
            }

            @Override
            public boolean isSet(net.minecraft.core.BlockPos pos) {
               return false;
            }
         };
      for (net.minecraft.world.level.levelgen.feature.foliageplacers.FoliagePlacer.FoliageAttachment attachment
         : config.trunkPlacer.placeTrunk(empty, logs, random, height, pos, config)) {
         config.foliagePlacer.createFoliage(empty, setter, random, config, height, attachment, foliageHeight, foliageRadius);
      }

      return true;
   }

   /** A huge mushroom's cap provider, stem provider and cap radius. */
   public static Object[] mushroom(net.minecraft.world.level.levelgen.feature.configurations.HugeMushroomFeatureConfiguration config) {
      return new Object[]{config.capProvider(), config.stemProvider(), config.foliageRadius()};
   }

   /** A random patch's tries, xz spread and placed feature (RandomPatchConfiguration), else null. */
   public static Object[] patch(net.minecraft.world.level.levelgen.feature.configurations.FeatureConfiguration config) {
      // Random patches are placement modifiers here: none read (no ground cover check).
      return null;
   }

   /**
    * The structure starts the game puts in chunk: its own createStructures (the structure_starts step), the chunk standing in
    * for the real one. Nothing when the world has structures off.
    */
   public static void createStructures(ServerLevel level, net.minecraft.world.level.chunk.ChunkAccess chunk) {
      if (level.structureManager().shouldGenerateStructures()) {
         level.getChunkSource().getGenerator().createStructures(level.registryAccess(), level.getChunkSource().getGeneratorState(),
            level.structureManager(), chunk, level.getStructureManager(), level.dimension());
      }
   }

   /** A structure manager on level (a stand-in: its starts and references are read from level's chunks), the world's options. */
   public static net.minecraft.world.level.StructureManager structureManager(net.minecraft.world.level.LevelAccessor level, ServerLevel real) {
      return new net.minecraft.world.level.StructureManager(level, real.getServer().getWorldGenSettings().options(), null);
   }

   /** Whether the command's sender is an operator (permission level 2: game masters). */
   public static boolean isOp(net.minecraft.commands.CommandSourceStack source) {
      return source.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER);
   }

   /** voxyPregen: the codecs of a saved chunk's sections, made once for the level's registries. */
   private record RealCodecs(RegistryAccess access, com.mojang.serialization.Codec<? extends PalettedContainerRO<BlockState>> states,
      com.mojang.serialization.Codec<PalettedContainerRO<Holder<Biome>>> biomes) {
   }

   private static volatile RealCodecs realCodecs;

   /**
    * voxyPregen: a saved chunk's sections, light and heights ({@link com.wgaccel.gen.RealChunk}), or null when it was
    * not saved finished. Only what its LOD needs is read (no entities, ticks, structures, nothing made into a chunk).
    */
   public static com.wgaccel.gen.RealChunk realChunk(ServerLevel level, int x, int z, net.minecraft.nbt.CompoundTag tag) {
      if (!tag.getStringOr("Status", "").endsWith("full")) {
         return null;
      }

      RealCodecs codecs = realCodecs;
      if (codecs == null || codecs.access() != level.registryAccess()) {
         PalettedContainerFactory factory = PalettedContainerFactory.create(level.registryAccess());
         codecs = new RealCodecs(level.registryAccess(), factory.blockStatesContainerCodec(), factory.biomeContainerCodec());
         realCodecs = codecs;
      }

      int minY = minY(level);
      int minSection = minY >> 4;
      int count = level.getSectionsCount();
      com.wgaccel.gen.RealChunk chunk = new com.wgaccel.gen.RealChunk(x, z, minSection, count);
      boolean lit = tag.getBooleanOr("isLightOn", false);
      RealCodecs made = codecs;
      net.minecraft.nbt.ListTag sections = tag.getListOrEmpty("sections");
      for (int i = 0; i < sections.size(); i++) {
         net.minecraft.nbt.CompoundTag section = sections.getCompoundOrEmpty(i);
         java.util.Optional<Byte> sy = section.getByte("Y");
         int s = sy.isPresent() ? sy.get() - minSection : -1;
         if (s < 0 || s >= count) {
            // The light-only sections under and over the level.
            continue;
         }

         chunk.states[s] = section.getCompound("block_states")
            .flatMap(states -> made.states().parse(net.minecraft.nbt.NbtOps.INSTANCE, states).result()).orElse(null);
         chunk.biomes[s] = section.getCompound("biomes")
            .flatMap(biomes -> made.biomes().parse(net.minecraft.nbt.NbtOps.INSTANCE, biomes).result()).orElse(null);
         if (lit) {
            chunk.sky[s] = section.getByteArray("SkyLight").orElse(null);
            chunk.block[s] = section.getByteArray("BlockLight").orElse(null);
         }
      }

      net.minecraft.nbt.CompoundTag heightmaps = tag.getCompoundOrEmpty("Heightmaps");
      chunk.heights(heightmaps.getLongArray("WORLD_SURFACE").orElse(null), heightmaps.getLongArray("OCEAN_FLOOR").orElse(null), minY,
         level.getHeight());
      return chunk;
   }

   /** Whether both biomes have the same carvers in the same order: the carving step reads nothing else of a biome. */
   public static boolean sameCarvers(net.minecraft.world.level.biome.BiomeGenerationSettings a, net.minecraft.world.level.biome.BiomeGenerationSettings b) {
      return sameCarvers(a.getCarvers(), b.getCarvers());
   }

   private static boolean sameCarvers(Iterable<Holder<net.minecraft.world.level.levelgen.carver.ConfiguredWorldCarver<?>>> a, Iterable<Holder<net.minecraft.world.level.levelgen.carver.ConfiguredWorldCarver<?>>> b) {
      java.util.Iterator<Holder<net.minecraft.world.level.levelgen.carver.ConfiguredWorldCarver<?>>> left = a.iterator();
      java.util.Iterator<Holder<net.minecraft.world.level.levelgen.carver.ConfiguredWorldCarver<?>>> right = b.iterator();
      while (left.hasNext() && right.hasNext()) {
         if (!com.wgaccel.gen.CarverBiomes.same(left.next().value(), right.next().value(), 0)) {
            return false;
         }
      }

      return left.hasNext() == right.hasNext();
   }

   /** The game's own pool for background work. */
   public static java.util.concurrent.Executor backgroundExecutor() {
      return net.minecraft.util.Util.backgroundExecutor();
   }
}
