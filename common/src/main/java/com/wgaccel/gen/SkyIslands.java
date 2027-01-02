package com.wgaccel.gen;

import com.wgaccel.WorldgenAccelerator;
import com.wgaccel.platform.Platform;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;

/**
 * Sky Lands: Reimagined's floating islands in the LODs (voxySkyIslands). They are features run as they are
 * ({@link LodTrees.Run}): the big ones a top-layer feature of every overworld biome, the small ones features of the sky
 * biomes, which fill round regions from about y 290 up and which no LOD column's own biome is. Both only where a region is
 * near: one biome lookup at a region's centre tells it for the whole region (the mod gives a region one biome, or none).
 */
final class SkyIslands {
   private static final boolean INSTALLED = Platform.get().isModLoaded("skylands");
   private static final String BIG = "skylands:procedural_overworld_terrain";
   /**
    * How far from its region an island reaches (blocks): its centre is in the region, its radius up to 80, its satellites'
    * edges up to some 150 from it (the same blocks as with 288, 2 Jan 2027).
    */
   private static final int REACH = 192;
   /** Its defaults, when its own settings cannot be read: regions every 1 / 0.0014 blocks, 200 blocks in radius. */
   private static final double FREQUENCY = 0.0014;
   private static final double RADIUS = 200;
   private static final int SAMPLE_Y = 350;

   private final ServerLevel level;
   private final double frequency;
   private final double radius;
   private final int sampleY;
   /** The flat ground far islands are made over: they then are the same whichever chunk asks, and whole over chunk edges. */
   static final int GROUND = 64;
   private final Map<Long, Optional<Holder<Biome>>> regions = new ConcurrentHashMap<>();

   private SkyIslands(ServerLevel level) {
      this.level = level;
      double frequency = FREQUENCY;
      double radius = RADIUS;
      int y = SAMPLE_Y;
      try {
         Object profile = Class.forName("net.deepcanion.skylands.worldgen.SkyGenerationSettings").getMethod("active").invoke(null);
         frequency = (Double)profile.getClass().getMethod("frequency").invoke(profile);
         radius = ((Double)profile.getClass().getMethod("distanceThreshold").invoke(profile) + 1) / frequency;
         Method sampleY = Class.forName("net.deepcanion.skylands.worldgen.VerticalLayout").getMethod("sampleY");
         y = (Integer)sampleY.invoke(null);
      } catch (ReflectiveOperationException | LinkageError | ClassCastException failure) {
         frequency = FREQUENCY;
         radius = RADIUS;
         y = SAMPLE_Y;
         WorldgenAccelerator.LOG.info("WGA Voxy LODs: Sky Lands' region settings could not be read ({}); its defaults are used", failure.toString());
      }

      this.frequency = frequency;
      this.radius = radius;
      this.sampleY = y;
   }

   /** The level's, or null: the mod is not installed or has no islands there. */
   static SkyIslands of(ServerLevel level) {
      return INSTALLED && level.dimension() == Level.OVERWORLD ? new SkyIslands(level) : null;
   }

   /** A flat dry land at {@link #GROUND}, biome everywhere. */
   static FeatureSandbox.Columns flat(Holder<Biome> biome) {
      return new FeatureSandbox.Columns() {
         @Override
         public int ground(int x, int z) {
            return GROUND;
         }

         @Override
         public int surface(int x, int z) {
            return GROUND;
         }

         @Override
         public net.minecraft.world.level.block.state.BlockState layer(int x, int z, int k) {
            return null;
         }

         @Override
         public net.minecraft.world.level.block.state.BlockState fluid(int x, int z) {
            return null;
         }

         @Override
         public Holder<Biome> biome(int x, int z) {
            return biome;
         }
      };
   }

   /** One of the mod's island features. */
   static boolean is(LodTrees.Run run) {
      return INSTALLED && run.kind() == LodTrees.TERRAIN && run.name().startsWith("skylands:");
   }

   /** The feature of the big islands: run only {@link #near} a region. */
   static boolean big(LodTrees.Run run) {
      return BIG.equals(run.name());
   }

   /** Whether an island can stand over chunk (cx, cz). */
   boolean near(int cx, int cz) {
      return this.within(cx, cz, this.radius + REACH) != null;
   }

   /** Whether an island can stand over one of the side x side chunks from (cx, cz). */
   boolean near(int cx, int cz, int side) {
      for (int x = 0; x < side; x++) {
         for (int z = 0; z < side; z++) {
            if (this.near(cx + x, cz + z)) {
               return true;
            }
         }
      }

      return false;
   }

   /** The sky biome over chunk (cx, cz), null none. */
   Holder<Biome> over(int cx, int cz) {
      // Any part of the chunk: half its diagonal more.
      return this.within(cx, cz, this.radius + 12);
   }

   private Holder<Biome> within(int cx, int cz, double distance) {
      double x = (cx << 4) + 8;
      double z = (cz << 4) + 8;
      int fromX = (int)Math.ceil((x - distance) * this.frequency);
      int toX = (int)Math.floor((x + distance) * this.frequency);
      int fromZ = (int)Math.ceil((z - distance) * this.frequency);
      int toZ = (int)Math.floor((z + distance) * this.frequency);
      for (int rx = fromX; rx <= toX; rx++) {
         for (int rz = fromZ; rz <= toZ; rz++) {
            double dx = rx / this.frequency - x;
            double dz = rz / this.frequency - z;
            if (dx * dx + dz * dz <= distance * distance) {
               Holder<Biome> biome = this.region(rx, rz);
               if (biome != null) {
                  return biome;
               }
            }
         }
      }

      return null;
   }

   private Holder<Biome> region(int rx, int rz) {
      long key = com.wgaccel.platform.Mc.key(rx, rz);
      Optional<Holder<Biome>> known = this.regions.get(key);
      if (known == null) {
         Holder<Biome> biome = this.level.getChunkSource().getGenerator().getBiomeSource().getNoiseBiome(
            QuartPos.fromBlock((int)Math.floor(rx / this.frequency)), QuartPos.fromBlock(this.sampleY), QuartPos.fromBlock((int)Math.floor(rz / this.frequency)),
            this.level.getChunkSource().randomState().sampler());
         known = biome.getRegisteredName().startsWith("skylands:") ? Optional.of(biome) : Optional.empty();
         this.regions.put(key, known);
      }

      return known.orElse(null);
   }
}
