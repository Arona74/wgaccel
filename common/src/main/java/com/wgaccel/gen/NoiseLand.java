package com.wgaccel.gen;

import com.wgaccel.WorldgenAccelerator;
import com.wgaccel.platform.Mc;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * The terrain of the game's own overworlds (and of those of mods and datapacks laid out like them) for single columns. The
 * router's "depth" is a line falling with height, 0 near the ground: from there the final density is asked at the corners
 * of the noise cells, a cell's height apart, up or down to the first change from ground to air. Between them it is a
 * straight line, as in the game's own fill: at multiples of 4 the ground is the real one, but for thin caves and aquifers.
 */
final class NoiseLand implements HorizonLand {
   /** Cells looked at below the first guess: a cave's mouth under it is not the ground. */
   private static final int DOWN = 6;
   private static final int KEPT = 1 << 13;

   private static final class Kept {
      final long[] places = new long[KEPT];
      final float[] tops = new float[KEPT];

      Kept() {
         java.util.Arrays.fill(this.places, Long.MIN_VALUE);
      }
   }

   private final ServerLevel level;
   private final RandomState random;
   private final DensityFunction depth;
   private final DensityFunction density;
   private final double perBlock;
   private final int cell;
   private final int lowest;
   private final int highest;
   private final ThreadLocal<Kept> kept = ThreadLocal.withInitial(Kept::new);
   private final String signature;

   private NoiseLand(ServerLevel level, RandomState random, NoiseSettings settings, double perBlock) {
      this.level = level;
      this.random = random;
      this.depth = random.router().depth();
      this.density = random.router().finalDensity();
      this.perBlock = perBlock;
      this.cell = settings.getCellHeight();
      this.lowest = settings.minY() + this.cell;
      this.highest = settings.minY() + settings.height();
      int hash = 1;
      for (int i = 0; i < 24; i++) {
         int x = (i * 7919 % 97 - 48) * 256;
         int z = (i * 104729 % 89 - 44) * 256;
         hash = hash * 31 + Float.floatToIntBits(this.top(x, z));
         hash = hash * 31 + Mc.id(this.biome(x, this.ground(x, z), z).unwrapKey().orElseThrow()).hashCode();
      }

      this.signature = "noise " + Integer.toHexString(hash);
   }

   /** Null: another kind of world (flat, the End, the Nether). */
   static NoiseLand of(ServerLevel level) {
      if (!(level.getChunkSource().getGenerator() instanceof NoiseBasedChunkGenerator noise) || level.dimensionType().hasCeiling()) {
         return null;
      }

      RandomState random = level.getChunkSource().randomState();
      DensityFunction depth = random.router().depth();
      double perBlock = (at(depth, 0, 0, 0) - at(depth, 0, 128, 0)) / 128;
      for (int i = 0; i < 4; i++) {
         int x = i * 1000;
         if (perBlock <= 0 || Math.abs(at(depth, x, 16, -x) - at(depth, x, 112, -x) - 96 * perBlock) > 1.0e-4) {
            return null;
         }
      }

      try {
         return new NoiseLand(level, random, noise.generatorSettings().value().noiseSettings(), perBlock);
      } catch (RuntimeException | LinkageError other) {
         WorldgenAccelerator.LOG.warn("WGA far land: {}'s terrain cannot be asked for single columns: none there", Mc.id(level.dimension()), other);
         return null;
      }
   }

   private static double at(DensityFunction function, int x, int y, int z) {
      return function.compute(new DensityFunction.SinglePointContext(x, y, z));
   }

   /** The density before the game's squeeze (c / 2 - c^3 / 24), which bends the line between two corners. */
   private double density(int x, int y, int z) {
      double squeezed = 2 * at(this.density, x, y, z);
      return squeezed + squeezed * squeezed * squeezed / 12;
   }

   /** Where the density goes from ground to air. */
   private float change(int x, int z) {
      double guess = at(this.depth, x, 0, z) / this.perBlock;
      int y = Math.clamp((int)Math.round((guess - this.lowest) / this.cell) * this.cell + this.lowest, this.lowest, this.highest - this.cell);
      double here = this.density(x, y, z);
      if (here > 0) {
         while (y + this.cell < this.highest) {
            double over = this.density(x, y + this.cell, z);
            if (over <= 0) {
               return (float)(y + this.cell * here / (here - over));
            }

            y += this.cell;
            here = over;
         }

         return this.highest - 1;
      }

      for (int n = 0; n < DOWN && y - this.cell >= this.lowest; n++) {
         y -= this.cell;
         double under = this.density(x, y, z);
         if (under > 0) {
            return (float)(y + this.cell * under / (under - here));
         }

         here = under;
      }

      return (float)Math.clamp(guess, this.lowest, this.highest - 1);
   }

   private float kept(int x, int z) {
      Kept kept = this.kept.get();
      long place = (long)x << 32 | z & 0xFFFFFFFFL;
      int at = (x * 0x9E3779B1 ^ z * 0x85EBCA77) >>> 19;
      if (kept.places[at] != place) {
         kept.tops[at] = this.change(x, z);
         kept.places[at] = place;
      }

      return kept.tops[at];
   }

   @Override
   public int ground(int x, int z) {
      return (int)Math.ceil(this.kept(x, z)) - 1;
   }

   /** (The last block of ground lies up to one under the change.) */
   @Override
   public float top(int x, int z) {
      return this.kept(x, z) + 0.5F;
   }

   @Override
   public Holder<Biome> biome(int x, int y, int z) {
      return this.level.getChunkSource().getGenerator().getBiomeSource()
         .getNoiseBiome(QuartPos.fromBlock(x), QuartPos.fromBlock(y), QuartPos.fromBlock(z), this.random.sampler());
   }

   @Override
   public String signature() {
      return this.signature;
   }
}
