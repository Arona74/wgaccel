package com.wgaccel.gen;

import com.wgaccel.WorldgenAccelerator;

/**
 * How many of Conquest ReTerraForged's continents are kept in memory. One takes about 25 MB, and a server with its mods
 * needs some 3 GB without them: of what the game may use beyond that, they get less than half. With 64, far land works
 * out nearly none of them twice.
 */
public final class Continents {
   private static final int MOST = 96;
   private static final int KEPT = Integer.getInteger("wgaccel.conquestContinents", kept(Runtime.getRuntime().maxMemory() >> 20));
   private static boolean said;

   private Continents() {
   }

   private static int kept(long megabytes) {
      return (int)Math.min(MOST, (megabytes - 3072) / 64);
   }

   public static int kept(int usual) {
      int kept = Math.max(usual, KEPT);
      if (!said) {
         said = true;
         WorldgenAccelerator.LOG.info("WGA keeps {} of Conquest ReTerraForged's continents in memory, not {}", kept, usual);
      }

      return kept;
   }
}
