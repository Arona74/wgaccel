package com.wgaccel.gen;

import com.wgaccel.Config;
import net.minecraft.core.QuartPos;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.Structure;

/**
 * Nether fossils (biome mods use them in the overworld too) are tried in every fourth chunk: the game works out the
 * whole terrain column, looks down it for a floor from a random height to the sea level, and only then asks whether the
 * biome there may have the fossil. In a tall overworld that is 2.4 ms for each try, nearly all in vain. Here the biomes
 * between the two heights are asked first; when none may have the fossil the column cannot matter and an empty one is
 * given, in which no floor is found (config {@code fastLayerPlacement}). Every 64th such try also gets its real column:
 * a fossil starting there would turn this off.
 */
public final class FossilBiomes {
   private static final FastCheck CHECK = new FastCheck("fast fossil biome test", 64);
   private static final NoiseColumn EMPTY = new NoiseColumn(0, new BlockState[0]);
   /** A compared try in work on this thread: said to be in vain, its real column given. */
   private static final ThreadLocal<Boolean> COMPARED = new ThreadLocal<>();

   private FossilBiomes() {
   }

   /** An empty column when no floor from y down to the sea level is in a biome of the structure, else null (work it out). */
   public static NoiseColumn column(Structure.GenerationContext context, int x, int z, int y) {
      COMPARED.remove();
      if (!CHECK.on() || !Config.FAST_LAYER_PLACEMENT.getAsBoolean()) {
         return null;
      }

      BiomeSource source = context.chunkGenerator().getBiomeSource();
      Climate.Sampler sampler = context.randomState().sampler();
      int quartX = QuartPos.fromBlock(x);
      int quartZ = QuartPos.fromBlock(z);
      int low = QuartPos.fromBlock(context.chunkGenerator().getSeaLevel());
      for (int quartY = QuartPos.fromBlock(y); quartY >= low; quartY--) {
         if (context.validBiome().test(source.getNoiseBiome(quartX, quartY, quartZ, sampler))) {
            return null;
         }
      }

      if (CHECK.sample()) {
         COMPARED.set(Boolean.TRUE);
         return null;
      }

      return EMPTY;
   }

   /** The try's outcome, for the compared ones. */
   public static void done(boolean started, Object where) {
      if (COMPARED.get() != null) {
         COMPARED.remove();
         CHECK.same(false, started, where);
      }
   }
}
