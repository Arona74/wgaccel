package com.wgaccel.ftf;

import etcodehome.freeterraforged.world.worldgen.FTFRandomState;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.WorldLookup;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * FreeTerraForged's terrain for single columns far apart, straight from its heightmap (no stand-in chunk, no GPU): the ground
 * height and the biome, for the horizon ring of the Voxy LODs. Not eroded: the region filters are left out, as in {@link
 * FtfLodCells}. A column's block coordinates are multiples of 4 (the biome's cell is then the same column's).
 */
public final class FtfHorizon implements com.wgaccel.gen.HorizonLand {
   private static final boolean FTF = com.wgaccel.platform.Platform.get().isModLoaded("freeterraforged");
   private final ServerLevel level;
   private final RandomState random;
   private final WorldLookup lookup;
   private final GeneratorContext context;

   private FtfHorizon(ServerLevel level, RandomState random, GeneratorContext context) {
      this.level = level;
      this.random = random;
      this.context = context;
      this.lookup = context.lookup;
   }

   /** Null: not a FreeTerraForged world. */
   public static FtfHorizon of(ServerLevel level) {
      return FTF ? Inner.make(level) : null;
   }

   /** Its FreeTerraForged classes are only touched with the mod installed. */
   private static final class Inner {
      static FtfHorizon make(ServerLevel level) {
         RandomState random = level.getChunkSource().randomState();
         if (!((Object)random instanceof FTFRandomState ftf) || !ftf.isTerraForged()) {
            return null;
         }

         GeneratorContext context = ftf.generatorContext();
         return context == null || context.lookup == null ? null : new FtfHorizon(level, random, context);
      }
   }

   /** Column (x, z)'s cell without its rivers: working those out builds the river network of every continent touched. */
   private Cell cell(int x, int z) {
      Square square = this.square.get();
      if (square != null) {
         int i = Math.floorDiv(x - square.x, square.spacing);
         int j = Math.floorDiv(z - square.z, square.spacing);
         if (i >= 0 && j >= 0 && i < square.side && j < square.side && x == square.x + i * square.spacing && z == square.z + j * square.spacing) {
            return square.cells[j * square.side + i];
         }
      }

      Kept kept = this.kept.get();
      int at = (x * 0x9E3779B1 ^ z * 0x85EBCA77) >>> 21;
      Cell cell = kept.cells[at];
      if (cell != null && kept.x[at] == x && kept.z[at] == z) {
         return cell;
      }

      cell = this.make(x, z);
      kept.cells[at] = cell;
      kept.x[at] = x;
      kept.z[at] = z;
      return cell;
   }

   /** Columns some blocks apart with FreeTerraForged's erosion over them ({@link #square}). */
   private record Square(int x, int z, int spacing, int side, Cell[] cells) implements etcodehome.freeterraforged.world.worldgen.cell.filter.FilterGrid {
      @Override
      public int getBlockX() {
         return this.x;
      }

      @Override
      public int getBlockZ() {
         return this.z;
      }

      @Override
      public int getSize() {
         return this.side;
      }

      @Override
      public int getBorder() {
         return 0;
      }

      @Override
      public int getTotalSize() {
         return this.side;
      }

      @Override
      public Cell[] getBacking() {
         return this.cells;
      }

      @Override
      public Cell getCellRaw(int i, int j) {
         return this.cells[j * this.side + i];
      }

      @Override
      public float getCellSpacing() {
         return this.spacing;
      }
   }

   private final ThreadLocal<Square> square = new ThreadLocal<>();
   private volatile boolean noErosion;
   private volatile etcodehome.freeterraforged.world.worldgen.cell.filter.Erosion erosion;

   /**
    * FreeTerraForged's erosion filter on these columns alone. It only looks at a column's slopes, and works for any spacing;
    * besides the gullies it says where ridges and valleys are, by which mountain biomes are chosen.
    */
   @Override
   public void square(int x, int z, int spacing, int side) {
      this.square.remove();
      // (FreeTerraForged's own caches may hold another square's cells.)
      forget();
      if (this.noErosion) {
         return;
      }

      try {
         if (this.erosion == null) {
            this.erosion = etcodehome.freeterraforged.world.worldgen.cell.filter.Erosion.factory(this.context).apply(0);
         }

         Square made = new Square(x, z, spacing, side, new Cell[side * side]);
         for (int j = 0; j < side; j++) {
            for (int i = 0; i < side; i++) {
               made.cells[j * side + i] = this.make(x + i * spacing, z + j * spacing);
            }
         }

         this.erosion.apply(made, x, z, 1);
         this.square.set(made);
      } catch (RuntimeException | LinkageError other) {
         this.noErosion = true;
         com.wgaccel.WorldgenAccelerator.LOG.warn("WGA far land: this FreeTerraForged's erosion cannot be run on single columns; without it", other);
      }
   }

   @Override
   public Object squared() {
      return this.square.get();
   }

   @Override
   public void squared(Object before) {
      forget();
      if (before == null) {
         this.square.remove();
      } else {
         this.square.set((Square)before);
      }
   }

   /** A thread's last cells: a chunk's surface asks for the same few columns at every height. */
   private static final class Kept {
      final Cell[] cells = new Cell[2048];
      final int[] x = new int[2048];
      final int[] z = new int[2048];
   }

   private final ThreadLocal<Kept> kept = ThreadLocal.withInitial(Kept::new);

   private Cell make(int x, int z) {
      Cell cell = new Cell();
      etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap heightmap = this.lookup.getHeightmap();
      heightmap.applyTerrain(cell, x, z);
      heightmap.applyClimate(cell, x, z, true);
      return cell;
   }

   /** The ground's top block at column (x, z). */
   @Override
   public int ground(int x, int z) {
      return this.context.levels.scale(this.cell(x, z).height);
   }

   /** Before it is cut to whole blocks: the average of the blocks' tops around. */
   @Override
   public float top(int x, int z) {
      return this.cell(x, z).height * this.context.levels.scale(1.0F) + 0.5F;
   }

   // CellSampler.pushLookupOverride (not in the FreeTerraForged the build compiles against): this thread's cells for biomes.
   private static final java.lang.reflect.Method PUSH;
   private static final Class<?> OVERRIDE;
   /** WorldgenThreadCaches.clearCurrentThread, null when this FreeTerraForged has none. */
   private static final java.lang.reflect.Method FORGET;

   static {
      java.lang.reflect.Method push = null;
      Class<?> override = null;
      if (FTF) {
         try {
            ClassLoader loader = FtfHorizon.class.getClassLoader();
            String sampler = "etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler";
            override = Class.forName(sampler + "$LookupOverride", false, loader);
            for (java.lang.reflect.Method method : Class.forName(sampler, false, loader).getMethods()) {
               push = method.getName().equals("pushLookupOverride") ? method : push;
            }
         } catch (ReflectiveOperationException | LinkageError older) {
            push = null;
         }
      }

      java.lang.reflect.Method forget = null;
      if (push != null) {
         try {
            forget = Class.forName("etcodehome.freeterraforged.world.worldgen.WorldgenThreadCaches", false, FtfHorizon.class.getClassLoader()).getMethod("clearCurrentThread");
         } catch (ReflectiveOperationException | LinkageError older) {
            // Its caches are elsewhere.
         }
      }

      FORGET = forget;
      PUSH = push;
      OVERRIDE = override;
   }

   /** The land whose river-free cells this thread uses now ({@link #with}). */
   private static final ThreadLocal<FtfHorizon> ACTIVE = new ThreadLocal<>();
   private static final java.util.concurrent.atomic.AtomicInteger USERS = new java.util.concurrent.atomic.AtomicInteger();

   /** Inside {@link #with}: a stand-in chunk's cell made without rivers too ({@link FtfLodCells}); false: not inside. */
   static boolean fill(Cell cell, int x, int z) {
      FtfHorizon active = ACTIVE.get();
      if (active == null) {
         return false;
      }

      cell.copyFrom(active.cell(x, z));
      return true;
   }

   /** Runs with this thread's FreeTerraForged cells (what the biomes read) made without rivers, where that is possible. */
   @Override
   public void with(Runnable work) {
      USERS.incrementAndGet();
      forget();
      ACTIVE.set(this);
      try {
         this.withLookup(work);
      } finally {
         ACTIVE.remove();
         forget();
         USERS.decrementAndGet();
      }
   }

   /** What FreeTerraForged keeps per thread (heights without rivers must not meet those with). */
   private static void forget() {
      if (FORGET != null) {
         try {
            FORGET.invoke(null);
         } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("FreeTerraForged's thread caches", failure);
         }
      }
   }

   /**
    * Cells for a cache every thread reads (RawChunkCache, asked by another mod's ground inside {@link #with}): made with
    * their rivers, else the game's own chunks there would have none.
    */
   public static <T> T shared(java.util.function.Supplier<T> work) {
      FtfHorizon active = USERS.get() == 0 ? null : ACTIVE.get();
      if (active == null) {
         return work.get();
      }

      ACTIVE.remove();
      try {
         return work.get();
      } finally {
         ACTIVE.set(active);
      }
   }

   /** Inside {@link #with} on this thread. */
   public static boolean active() {
      return USERS.get() != 0 && ACTIVE.get() != null;
   }

   /** FreeTerraForged's heightmap asked for a column inside {@link #with}: made without its rivers. False: not inside. */
   public static boolean dry(etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap heightmap, Cell cell, float x, float z, boolean climate) {
      if (!active()) {
         return false;
      }

      heightmap.applyTerrain(cell, x, z);
      heightmap.applyClimate(cell, x, z, climate);
      return true;
   }

   private void withLookup(Runnable work) {
      if (PUSH == null) {
         work.run();
         return;
      }

      Object lookup = java.lang.reflect.Proxy.newProxyInstance(OVERRIDE.getClassLoader(), new Class<?>[]{OVERRIDE}, (proxy, method, args) -> {
         if (args != null && args.length == 2) {
            // minimumSurfaceY(x, z), FreeTerraForged 1.0.0087 and later: none of its own (it then asks for the cells, as before).
            return Integer.MIN_VALUE;
         }

         if (args == null || args.length != 3) {
            return method.getReturnType() == int.class ? (Object)System.identityHashCode(proxy) : method.getReturnType() == boolean.class ? (Object)(proxy == args[0]) : "WGA horizon";
         }

         return this.cell((Integer)args[0], (Integer)args[1]);
      });
      try (AutoCloseable scope = (AutoCloseable)PUSH.invoke(null, this.lookup, lookup)) {
         work.run();
      } catch (RuntimeException failure) {
         throw failure;
      } catch (Exception failure) {
         throw new IllegalStateException("FreeTerraForged's cells", failure);
      }
   }

   public int waterLevel() {
      return this.context.levels.waterLevel;
   }

   @Override
   public Holder<Biome> biome(int x, int y, int z) {
      return this.level.getChunkSource().getGenerator().getBiomeSource()
         .getNoiseBiome(QuartPos.fromBlock(x), QuartPos.fromBlock(y), QuartPos.fromBlock(z), this.random.sampler());
   }
}
