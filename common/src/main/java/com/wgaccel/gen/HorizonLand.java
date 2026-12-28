package com.wgaccel.gen;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;

/** What {@link VoxyHorizon} asks a world's terrain: single columns far apart, from several threads. */
public interface HorizonLand {
   /** The ground's top block at column (x, z), multiples of 4. */
   int ground(int x, int z);

   Holder<Biome> biome(int x, int y, int z);

   /** Runs with this thread set up for these columns. */
   default void with(Runnable work) {
      work.run();
   }

   /** The furthest horizon worth making, in chunks. */
   default int reach() {
      return 4096;
   }

   /** Whether the terrain keeps little of the far parts it was asked: the tiles are then made in a sweep around the player. */
   default boolean sweep() {
      return false;
   }

   /** Whether the horizon is made in blocks of 8 at once, all of it, instead of 16 first. */
   default boolean fine() {
      return false;
   }

   /** Places of a kind whose surface is worked out (the commonest is used). */
   default int asked() {
      return 3;
   }

   /** Blocks between the columns looked at in such a place's chunk (1-16). */
   default int spacing() {
      return 16;
   }
}
