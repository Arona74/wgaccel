package com.wgaccel.gen;

import com.wgaccel.Config;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;

/**
 * Oh The Biomes We've Gone looks for its palisade grove (2.7.0), crag gardens and basalt barrera before every chunk's surface: it asks the
 * biome source, not the chunk, for the biome of all 256 columns (13% of the surface step in FreeTerraForged with many
 * biome mods). The game's biome zoom gives a block one of the 4-block biome cells around it, so a chunk's columns share a
 * few dozen cells: here each cell is asked once, through the mod's own function, and shared (config
 * {@code fastLayerPlacement}). The mod keeps one answer per column whatever the height, and so does this. Every 1024th
 * column is compared with the mod's answer; only its own biomes count, as it does nothing in the others.
 */
public final class BwgBiomes implements Function<BlockPos, Holder<Biome>> {
   private static final FastCheck CHECK = new FastCheck("fast Oh The Biomes We've Gone biomes", 1024);
   /** The chunk in work on this thread: its later steps get the first one's answers, as the mod's own function would. */
   private static final ThreadLocal<BwgBiomes> CURRENT = new ThreadLocal<>();
   private final Function<BlockPos, Holder<Biome>> original;
   private final BiomeManager zoom;
   private final Long2ObjectOpenHashMap<Holder<Biome>> columns = new Long2ObjectOpenHashMap<>(512);
   private final Long2ObjectOpenHashMap<Holder<Biome>> cells = new Long2ObjectOpenHashMap<>();
   private BlockPos asked;

   private BwgBiomes(Function<BlockPos, Holder<Biome>> original, long worldSeed) {
      this.original = original;
      this.zoom = new BiomeManager(this::cell, BiomeManager.obfuscateSeed(worldSeed));
   }

   /** The palisade grove's function (the first step in 2.7.0) or the crag gardens' (the first in 2.6): the same chunk's when it has one. */
   public static Function<BlockPos, Holder<Biome>> begin(Function<BlockPos, Holder<Biome>> original, long worldSeed) {
      if (!CHECK.on() || !Config.FAST_LAYER_PLACEMENT.getAsBoolean()) {
         CURRENT.remove();
         return original;
      }

      BwgBiomes known = CURRENT.get();
      if (known != null && known.original == original) {
         return known;
      }

      BwgBiomes biomes = new BwgBiomes(original, worldSeed);
      CURRENT.set(biomes);
      return biomes;
   }

   /** The last step's (basalt barrera): the same chunk's, when it got the same function. */
   public static Function<BlockPos, Holder<Biome>> next(Function<BlockPos, Holder<Biome>> original) {
      BwgBiomes biomes = CURRENT.get();
      CURRENT.remove();
      return biomes != null && biomes.original == original ? biomes : original;
   }

   /** A biome cell's biome: the mod's function asked for the block in work, whose cell this is. */
   private Holder<Biome> cell(int x, int y, int z) {
      long key = BlockPos.asLong(x, y, z);
      Holder<Biome> known = this.cells.get(key);
      if (known == null) {
         known = this.original.apply(this.asked);
         this.cells.put(key, known);
      }

      return known;
   }

   @Override
   public Holder<Biome> apply(BlockPos pos) {
      long column = (long)pos.getX() << 32 | pos.getZ() & 0xFFFFFFFFL;
      Holder<Biome> known = this.columns.get(column);
      if (known == null) {
         this.asked = pos;
         known = this.zoom.getBiome(pos);
         if (CHECK.sample()) {
            Holder<Biome> real = this.original.apply(pos);
            CHECK.sameValue(special(known), special(real), pos);
            known = real;
         }

         this.columns.put(column, known);
      }

      return known;
   }

   private static String special(Holder<Biome> biome) {
      String name = biome.getRegisteredName();
      return name.equals("biomeswevegone:crag_gardens") || name.equals("biomeswevegone:basalt_barrera") || name.equals("biomeswevegone:palisade_grove")
         ? name
         : "another";
   }
}
