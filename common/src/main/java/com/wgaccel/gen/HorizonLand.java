package com.wgaccel.gen;

import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;

/** What {@link VoxyHorizon} asks a world's terrain: single columns far apart, from several threads. */
public interface HorizonLand {
   /**
    * The world's, or null: not a FreeTerraForged or Conquest ReTerraForged one. (FtfHorizon cannot even be loaded without
    * FreeTerraForged: it is only named here.)
    */
   static HorizonLand of(ServerLevel level) {
      HorizonLand land = com.wgaccel.platform.Platform.get().isModLoaded("freeterraforged") ? com.wgaccel.ftf.FtfHorizon.of(level) : null;
      return land != null ? land : ConquestLand.of(level);
   }

   /** The ground's top block at column (x, z), multiples of 4. */
   int ground(int x, int z);

   /** The top of the ground there, between two blocks where the land knows it: whole blocks make terraces of a gentle slope. */
   default float top(int x, int z) {
      return this.ground(x, z) + 1;
   }

   /**
    * This thread asks for the columns of this square next (side x side of them, spacing blocks apart, the first at (x, z)):
    * what depends on the land around a column (erosion) is worked out from them.
    */
   default void square(int x, int z, int spacing, int side) {
   }

   /** What {@link #square} left this thread, to put it back with {@link #squared(Object)}; null: nothing. */
   default Object squared() {
      return null;
   }

   default void squared(Object before) {
   }

   Holder<Biome> biome(int x, int y, int z);

   /** Changes with the world's settings where mods' versions do not say it all (datapacks); what was kept of it is then made again. */
   default String signature() {
      return "";
   }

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
