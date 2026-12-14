package com.wgaccel.ftf;

import com.wgaccel.Config;
import com.wgaccel.WorldgenAccelerator;
import etcodehome.freeterraforged.world.worldgen.cell.continent.Continent;
import java.util.concurrent.atomic.LongAdder;

/**
 * FreeTerraForged's climate (ClimateModule.apply) asks the continent's land value at the centre of the column's biome
 * cell: "constant per biome cell", yet asked again for every column of the cell (each a continent warp and a coast
 * distance: getEdgeValue 1.5% of all CPU in a 14 Dec 2026 profile, r1000). The value depends on the position alone, so
 * each thread keeps the last centres' values. Every 256th answer from the cache is also asked from the continent and
 * compared; a difference turns this off (config ftfLandValues).
 */
public final class FtfLandValues {
   private static final int SLOTS = 256;
   private static final int CHECK_EVERY = 256;

   private static final class State {
      final Continent[] owners = new Continent[SLOTS];
      final long[] keys = new long[SLOTS];
      final float[] values = new float[SLOTS];
      int sinceCheck;
      int hits;
      int misses;
   }

   private static final ThreadLocal<State> STATE = ThreadLocal.withInitial(State::new);
   private static final LongAdder HITS = new LongAdder();
   private static final LongAdder MISSES = new LongAdder();
   private static final LongAdder CHECKED = new LongAdder();
   private static volatile boolean off;
   private static volatile String why = "";

   private FtfLandValues() {
   }

   /** Continent.getLandValue(x, z) as ClimateModule asks it. */
   public static float landValue(Continent continent, float x, float z) {
      if (off || !Config.FTF_LAND_VALUES.getAsBoolean()) {
         return continent.getLandValue(x, z);
      }

      State state = STATE.get();
      int xb = Float.floatToRawIntBits(x);
      int zb = Float.floatToRawIntBits(z);
      long key = (long)xb << 32 | zb & 0xFFFFFFFFL;
      int h = xb * 0x9E3779B1 + zb * 0x85EBCA77;
      int slot = (h ^ h >>> 15) & SLOTS - 1;
      if (state.owners[slot] == continent && state.keys[slot] == key) {
         float value = state.values[slot];
         if (++state.hits >= 4096) {
            HITS.add(state.hits);
            state.hits = 0;
         }

         if (++state.sinceCheck >= CHECK_EVERY) {
            state.sinceCheck = 0;
            CHECKED.increment();
            float own = continent.getLandValue(x, z);
            if (Float.floatToRawIntBits(own) != Float.floatToRawIntBits(value)) {
               turnOff(String.format(java.util.Locale.ROOT, "a difference at (%s, %s): FreeTerraForged %s, kept %s", x, z, own, value));
               return own;
            }
         }

         return value;
      }

      float value = continent.getLandValue(x, z);
      state.owners[slot] = continent;
      state.keys[slot] = key;
      state.values[slot] = value;
      if (++state.misses >= 1024) {
         MISSES.add(state.misses);
         state.misses = 0;
      }

      return value;
   }

   /** For the end-of-run line: "; climate land values: ..." once used, else nothing. */
   public static String summary() {
      if (HITS.sum() == 0L && MISSES.sum() == 0L && !off) {
         return "";
      }

      return String.format(java.util.Locale.ROOT, "; climate land values: about %,d kept, %,d asked, checked %,d%s", HITS.sum(), MISSES.sum(),
         CHECKED.sum(), off ? " (off: " + why + ")" : "");
   }

   private static void turnOff(String reason) {
      if (!off) {
         off = true;
         why = reason;
         WorldgenAccelerator.LOG.warn("WGA climate land values: {}; off, every column asks the continent", reason);
      }
   }
}
