package com.wgaccel.gen;

import com.wgaccel.WorldgenAccelerator;
import com.wgaccel.platform.Mc;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * Conquest ReTerraForged's terrain for single columns, from its noise settings alone: their "depth" is a line falling with
 * height, 0 at the terrain cell's height less a constant.
 *
 * <p>A column costs microseconds, but the first one on a continent (some 11,000 blocks across) makes the mod work out all
 * its rivers and relief: 2-4 s on that thread for most. It keeps only a few continents (measured: made again after 4 to 10
 * others), so far columns are asked one continent after the other ({@link #sweep}) and not too far out ({@link #reach}).
 */
final class ConquestLand implements HorizonLand {
   private static final String SETTINGS = "conquest-reterraforged:";
   /** The line: 1.5 at y -64 to -1.5 at y 384. */
   private static final double PER_BLOCK = 3.0 / 448.0;
   /** What the settings' depth takes off. */
   private static final double LESS = 0.205;

   private final ServerLevel level;
   private final RandomState random;
   private final DensityFunction depth;

   private ConquestLand(ServerLevel level, RandomState random) {
      this.level = level;
      this.random = random;
      this.depth = random.router().depth();
   }

   /** Null: another world. */
   static ConquestLand of(ServerLevel level) {
      if (!(level.getChunkSource().getGenerator() instanceof NoiseBasedChunkGenerator noise)
         || !noise.generatorSettings().unwrapKey().map(key -> Mc.id(key).startsWith(SETTINGS)).orElse(false)) {
         return null;
      }

      ConquestLand land = new ConquestLand(level, level.getChunkSource().randomState());
      if (Math.abs(land.at(0, 0, 0) - land.at(0, 128, 0) - 128 * PER_BLOCK) > 1.0e-4) {
         WorldgenAccelerator.LOG.warn("WGA Voxy LOD generator: no horizon: this Conquest ReTerraForged's heights are not laid out as known");
         return null;
      }

      return land;
   }

   private double at(int x, int y, int z) {
      return this.depth.compute(new DensityFunction.SinglePointContext(x, y, z));
   }

   @Override
   public int ground(int x, int z) {
      return (int)Math.floor((this.at(x, 0, z) + LESS) / PER_BLOCK);
   }

   @Override
   public Holder<Biome> biome(int x, int y, int z) {
      return this.level.getChunkSource().getGenerator().getBiomeSource()
         .getNoiseBiome(QuartPos.fromBlock(x), QuartPos.fromBlock(y), QuartPos.fromBlock(z), this.random.sampler());
   }

   @Override
   public int reach() {
      return 1024;
   }

   @Override
   public boolean sweep() {
      return true;
   }

   /** Most of the time goes on the mod's own land, whatever the blocks: twice over it (16, then 8) costs more than 8 alone. */
   @Override
   public boolean fine() {
      return true;
   }

   /** A place's surface waits for a whole tile of the mod's terrain, some 200 ms: one place, but many of its columns. */
   @Override
   public int asked() {
      return 1;
   }

   @Override
   public int spacing() {
      return 4;
   }
}
