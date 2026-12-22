package com.wgaccel.gen;

import com.wgaccel.Config;
import com.wgaccel.WorldgenAccelerator;
import com.wgaccel.mixin.access.HeightmapAccessor;
import com.wgaccel.platform.Mc;
import com.wgaccel.platform.Names;
import com.wgaccel.platform.Platform;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.BlockColumn;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;

/**
 * Biolith's surface builders (Blooming Nature's, among others): code of other mods that Biolith's SurfaceSystem mixin
 * runs on a column before and after the surface rules, when the biome at the column's start is one of the builder's. The
 * blocks they set change what the rules see all the way down, and the GPU has only the rules.
 *
 * <p>So the builders run first ({@link #run}, gpuSurfaceBuilders), on every column of the chunk, and the GPU gets the
 * blocks they leave. That is the game's result as long as they only put one solid block in another's place: a column's
 * rules write their own column, and the other columns' builders see of it only the surface's height, which stays the
 * same (the ocean floor's may drop: Blooming Nature's quicksand and marsh do not block motion; the rules do not read
 * it). A chunk where a builder does anything else (air, a fluid), or that has a biome whose builder also works after
 * the rules (generateLate), has its blocks put back and gets its surface on the CPU. While
 * the game's own loop passes over a chunk made this way, Biolith sees no builders (BiolithBuildersOnceMixin).
 *
 * <p>Decided here and not by the kernels' special columns ({@link GpuSurface#specialBiomes}): the LODs run the same
 * program and get no surface at all for a special column, and Blooming Nature has builders for the plains, forests,
 * taigas, deserts and rivers. The LODs keep the rules' surface, without the builders' touches.
 */
final class BiolithBuilders {
   /** By the biomes' registry ids: whether a builder takes the biome. */
   private final boolean[] built;
   private final Registry<Biome> biomes;
   /** By the biomes' registry ids: the biome's builders in Biolith's order; null: none, or one that works after the rules too. */
   private final Object[][] first;
   /** BiolithSurfaceBuilder.generate, its receiver as Object. */
   private final MethodHandle generate;
   private final PositionalRandomFactory random;
   private final int seaLevel;
   /** Whether Biolith's own call of the builders can be left out (else every chunk with a builder stays on the CPU). */
   private final boolean hidden;
   private volatile boolean off;
   /** What a chunk's columns ask for ({@link #plan}). */
   static final int NONE = 0;
   static final int BUILDERS_FIRST = 1;
   static final int ON_CPU = 2;
   static final LongAdder MADE = new LongAdder();
   static final LongAdder REFUSED = new LongAdder();
   static final LongAdder NANOS = new LongAdder();
   private static final AtomicInteger LOGGED = new AtomicInteger();

   private BiolithBuilders(boolean[] built, Registry<Biome> biomes, Object[][] first, MethodHandle generate, PositionalRandomFactory random, int seaLevel,
         boolean hidden) {
      this.built = built;
      this.biomes = biomes;
      this.first = first;
      this.generate = generate;
      this.random = random;
      this.seaLevel = seaLevel;
      this.hidden = hidden;
   }

   /** The builders' biomes, null without Biolith or when no builder takes a biome of this world. */
   static BiolithBuilders of(Registry<Biome> biomes, PositionalRandomFactory random, int seaLevel) {
      if (!Platform.get().isModLoaded("biolith")) {
         return null;
      }

      try {
         Class<?> collector = Names.forName("com.terraformersmc.biolith.impl.surface.SurfaceBuilderCollector");
         Collection<?> builders = (Collection<?>)collector.getMethod("getBuilders").invoke(null);
         if (builders.isEmpty()) {
            return null;
         }

         Method filter = null;
         Method generate = null;
         Class<?> api = Names.forName("com.terraformersmc.biolith.api.surface.BiolithSurfaceBuilder");
         for (Method method : api.getMethods()) {
            if (method.getName().equals("filterBiome") && method.getParameterCount() == 1) {
               filter = method;
            } else if (method.getName().equals("generate") && method.getParameterCount() == 9) {
               generate = method;
            }
         }

         if (filter == null) {
            throw new NoSuchMethodException("BiolithSurfaceBuilder.filterBiome");
         }

         List<String> names = new ArrayList<>();
         List<String> late = new ArrayList<>();
         boolean[] built = new boolean[biomes.size()];
         Object[][] first = new Object[built.length][];
         for (Biome biome : biomes) {
            int id = biomes.getId(biome);
            List<Object> own = new ArrayList<>();
            boolean after = false;
            for (Object builder : builders) {
               if ((Boolean)filter.invoke(builder, biomes.wrapAsHolder(biome))) {
                  own.add(builder);
                  after |= worksAfterTheRules(builder, api);
               }
            }

            if (!own.isEmpty()) {
               built[id] = true;
               first[id] = after ? null : own.toArray();
               (after ? late : names).add(Mc.name(biomes, biome));
            }
         }

         if (names.isEmpty() && late.isEmpty()) {
            return null;
         }

         MethodHandle handle = null;
         if (generate != null) {
            generate.setAccessible(true);
            handle = MethodHandles.lookup().unreflect(generate).asType(MethodType.methodType(void.class, Object.class, BiomeManager.class, BlockColumn.class,
               RandomSource.class, ChunkAccess.class, Biome.class, int.class, int.class, int.class, int.class));
         }

         boolean hidden = handle != null && GpuSurface.hidesBuilders(() -> ((Collection<?>)collector.getMethod("getBuilders").invoke(null)).isEmpty());
         if (hidden) {
            WorldgenAccelerator.LOG.info("WGA GPU surface: Biolith's surface builders run before the GPU in {} biomes: {}; on the CPU, as they work after the rules too, {}: {}",
               names.size(), names, late.size(), late);
         } else {
            names.addAll(late);
            WorldgenAccelerator.LOG.info("WGA GPU surface: chunks with one of the {} biomes of Biolith's surface builders get their surface on the CPU: {}", names.size(), names);
         }

         return new BiolithBuilders(built, biomes, first, handle, random, seaLevel, hidden);
      } catch (ReflectiveOperationException | LinkageError | ClassCastException | java.lang.invoke.WrongMethodTypeException failure) {
         Throwable cause = failure instanceof InvocationTargetException ? failure.getCause() : failure;
         WorldgenAccelerator.LOG.warn("WGA GPU surface: Biolith's surface builders cannot be read ({}); the checks decide", String.valueOf(cause));
         return null;
      }
   }

   /** Whether the builder has its own generateLate (Biolith's does nothing). */
   private static boolean worksAfterTheRules(Object builder, Class<?> api) {
      for (Method method : builder.getClass().getMethods()) {
         if (method.getName().equals("generateLate") && method.getDeclaringClass() != api) {
            return true;
         }
      }

      return false;
   }

   private boolean has(int id) {
      return id >= 0 && id < this.built.length && this.built[id];
   }

   /** A check found a difference in a chunk whose builders ran first: from now on such chunks stay on the CPU. */
   void turnOff() {
      this.off = true;
   }

   /**
    * What the chunk's columns ask for, by the biome buildSurface asks for each column, before the surface; for
    * {@link #BUILDERS_FIRST} each column's biome is left in {@code work}.
    */
   int plan(ChunkAccess chunk, BiomeManager manager, BlockPos.MutableBlockPos pos, Work work) {
      boolean may = this.hidden && !this.off && chunk.getClass() == ProtoChunk.class && Config.GPU_SURFACE_BUILDERS.get();
      boolean any = false;
      int minX = chunk.getPos().getMinBlockX();
      int minZ = chunk.getPos().getMinBlockZ();
      for (int t = 0; t < 256; t++) {
         int lx = t / 16;
         int lz = t % 16;
         pos.set(minX + lx, chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, lx, lz) + 1, minZ + lz);
         Biome biome = manager.getBiome(pos).value();
         int id = this.biomes.getId(biome);
         work.biomes[t] = null;
         if (this.has(id)) {
            if (!may || this.first[id] == null) {
               return ON_CPU;
            }

            work.biomes[t] = biome;
            any = true;
         }
      }

      return any ? BUILDERS_FIRST : NONE;
   }

   /**
    * The chunk's builders, column by column in the game's order and with what Biolith hands them. False when one did
    * something the rules' order matters for: the caller puts the blocks back ({@link Work#undo}).
    */
   boolean run(ChunkAccess chunk, BiomeManager manager, Heightmap[] maps, Work work) throws Throwable {
      long start = System.nanoTime();
      work.start(chunk, maps);
      if (maps == null) {
         return false;
      }

      int minX = chunk.getPos().getMinBlockX();
      int minZ = chunk.getPos().getMinBlockZ();
      for (int t = 0; t < 256; t++) {
         Biome biome = work.biomes[t];
         if (biome == null) {
            continue;
         }

         int lx = t / 16;
         int lz = t % 16;
         int x = minX + lx;
         int z = minZ + lz;
         int height = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, lx, lz) + 1;
         work.column = t;
         RandomSource random = this.random.at(x, height, z);
         for (Object builder : this.first[this.biomes.getId(biome)]) {
            this.generate.invokeExact(builder, manager, (BlockColumn)work, random, chunk, biome, x, z, height, this.seaLevel);
            if (work.refused) {
               REFUSED.increment();
               return false;
            }
         }
      }

      NANOS.add(System.nanoTime() - start);
      MADE.increment();
      return true;
   }

   /** A thread's column for the builders: writes straight into the chunk's sections, each noted so it can be put back. */
   static final class Work implements BlockColumn {
      final Biome[] biomes = new Biome[256];
      private ChunkAccess chunk;
      private LevelChunkSection[] sections;
      private Heightmap[] maps;
      private Predicate<BlockState>[] counted;
      /** The heightmaps from before the builders, once one of them changed; else null. */
      private long[][] mapsBefore;
      private int minY;
      private int maxY;
      private int column;
      private boolean refused;
      private int writes;
      /** Each write's place ((y - minY) * 256 + x * 16 + z, as the surface's job counts) and the block it replaced. */
      private int[] places = new int[256];
      private BlockState[] old = new BlockState[256];

      @SuppressWarnings("unchecked")
      private void start(ChunkAccess chunk, Heightmap[] maps) {
         this.chunk = chunk;
         this.sections = chunk.getSections();
         this.minY = Mc.minY(chunk);
         this.maxY = Mc.maxY(chunk);
         this.writes = 0;
         this.refused = false;
         this.maps = maps;
         this.mapsBefore = null;
         this.counted = new Predicate[maps == null ? 0 : maps.length];
         for (int i = 0; i < this.counted.length; i++) {
            this.counted[i] = ((HeightmapAccessor)maps[i]).wgaccel$opaque();
         }
      }

      @Override
      public BlockState getBlock(int y) {
         if (y < this.minY || y >= this.maxY) {
            return Blocks.VOID_AIR.defaultBlockState();
         }

         return this.sections[this.chunk.getSectionIndex(y)].getBlockState(this.column >> 4, y & 15, this.column & 15);
      }

      @Override
      public void setBlock(int y, BlockState state) {
         if (this.refused || y < this.minY || y >= this.maxY) {
            return;
         }

         BlockState before = this.getBlock(y);
         if (before == state) {
            return;
         }

         if (before.isAir() || state.isAir() || !before.getFluidState().isEmpty() || !state.getFluidState().isEmpty()) {
            this.refuse(y, before, state);
            return;
         }

         if (this.writes == this.places.length) {
            this.places = java.util.Arrays.copyOf(this.places, this.writes * 2);
            this.old = java.util.Arrays.copyOf(this.old, this.writes * 2);
         }

         this.places[this.writes] = (y - this.minY) * 256 + this.column;
         this.old[this.writes++] = before;
         this.sections[this.chunk.getSectionIndex(y)].setBlockState(this.column >> 4, y & 15, this.column & 15, state, false);
         // A map that counts both blocks, or neither, keeps its height.
         for (int i = 0; i < this.counted.length; i++) {
            if (this.counted[i].test(before) != this.counted[i].test(state)) {
               if (this.mapsBefore == null) {
                  this.mapsBefore = this.rawMaps();
               }

               this.maps[i].update(this.column >> 4, y, this.column & 15, state);
            }
         }
      }

      private long[][] rawMaps() {
         long[][] raw = new long[this.maps.length][];
         for (int i = 0; i < raw.length; i++) {
            raw[i] = this.maps[i].getRawData().clone();
         }

         return raw;
      }

      /** The heightmaps now, when the builders changed one; else null. */
      long[][] changedMaps() {
         return this.mapsBefore == null ? null : this.rawMaps();
      }

      private void refuse(int y, BlockState before, BlockState state) {
         this.refused = true;
         if (LOGGED.incrementAndGet() <= 4) {
            WorldgenAccelerator.LOG.info("WGA GPU surface: chunk {} stays on the CPU: a surface builder of Biolith's in {} puts {} in place of {} at y {} (height {})",
               this.chunk.getPos(), this.chunk.getNoiseBiome(this.column >> 6, y >> 2, (this.column & 15) >> 2).unwrapKey().map(Mc::id).orElse("?"), state, before, y,
               this.chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, this.column >> 4, this.column & 15));
         }
      }

      /** The blocks the builders set, in the surface's inputs (read before they ran); {@code before}: a checked chunk's blocks, or null. */
      void into(byte[] kinds, BlockState[] before, BlockState defaultBlock) {
         for (int i = 0; i < this.writes; i++) {
            int at = this.places[i];
            BlockState now = this.now(at);
            kinds[at] = (byte)(now == defaultBlock ? 2 : 3);
            if (before != null) {
               before[at] = now;
            }
         }
      }

      private BlockState now(int at) {
         int y = this.minY + (at >> 8);
         return this.sections[this.chunk.getSectionIndex(y)].getBlockState(at >> 4 & 15, y & 15, at & 15);
      }

      /** The chunk's blocks as they were, the last write first (a place may have been written twice). */
      void undo() {
         for (int i = this.writes - 1; i >= 0; i--) {
            int at = this.places[i];
            int y = this.minY + (at >> 8);
            this.sections[this.chunk.getSectionIndex(y)].setBlockState(at >> 4 & 15, y & 15, at & 15, this.old[i], false);
         }

         for (int i = 0; this.mapsBefore != null && i < this.maps.length; i++) {
            long[] raw = this.maps[i].getRawData();
            System.arraycopy(this.mapsBefore[i], 0, raw, 0, raw.length);
         }

         this.end();
      }

      /** Lets go of the chunk. */
      void end() {
         this.writes = 0;
         this.chunk = null;
         this.sections = null;
         this.maps = null;
         this.mapsBefore = null;
      }
   }

   /** Whether any of these biome ids (a chunk's quarts and those around it) is a builder's: then a column may be. */
   boolean containsAny(int[] ids) {
      for (int id : ids) {
         if (this.has(id)) {
            return true;
         }
      }

      return false;
   }
}
