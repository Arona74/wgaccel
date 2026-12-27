package com.wgaccel.gen;

import com.wgaccel.platform.Platform;
import net.minecraft.server.level.WorldGenRegion;

/**
 * Whether a level's blocks may be read from its chunks' sections. The fast feature paths do that instead of asking
 * WorldGenRegion.getBlockState, which is only the same while no other mod answers there. Farland does (0.7.2): it
 * holds a growing feature's blocks back until the chunk is decorated, and hides what the neighbour chunks grew, so that
 * land looks the same whatever the order it is made in. Those blocks show in the region's own answers alone (27 Dec 2026:
 * block rules, block predicates and disk columns differed within a second). Its distant land is a region of another
 * class, whose chunks are not the game's either.
 *
 * <p>Where this is false, the fast paths ask the region or leave the work to the game. Ores are not concerned: the
 * game's own code reads and writes sections there.
 */
public final class DirectReads {
   /** Farland's own switch: -Dfarland.alone=false leaves the regions as they are. */
   private static final boolean HELD_BACK = Platform.get().isModLoaded("farland")
      && Boolean.parseBoolean(System.getProperty("farland.alone", "true"));

   private DirectReads() {
   }

   public static boolean of(Object level) {
      return !HELD_BACK && level != null && level.getClass() == WorldGenRegion.class;
   }
}
