package com.wgaccel.gen;

import com.wgaccel.Config;
import java.util.Iterator;
import java.util.List;
import java.util.function.Predicate;

/**
 * FreeTerraForged's Lithostitched biome rules (LithostitchedCapabilityProvider.selectionDecoration): for every 4-block
 * cell it goes through every replacement rule and searches its list of target biomes for the cell's biome, nearly always
 * in vain (a fifth of the biome step with many biome mods). Which rules have a biome among their targets never changes,
 * so it is worked out once per rule list and biome, and only those rules are gone through, in the same order (config
 * {@code fasterBiomeChoice}). Every 4096th answer is worked out again and compared.
 */
public final class RuleFilter {
   private static final FastCheck CHECK = new FastCheck("fast Lithostitched biome rules", 4096);
   private static final int SIZE = 4096;
   /** Entries never change once made (records), so threads may share them without locks: a lost one is made again. */
   private static final Entry[] ENTRIES = new Entry[SIZE];

   private record Entry(List<?> rules, Object biome, List<?> kept) {
   }

   private RuleFilter() {
   }

   public static Iterator<?> iterator(List<?> rules, Object biome, Predicate<Object> targets) {
      int hash = (System.identityHashCode(rules) * 31 + System.identityHashCode(biome)) * 0x9E3779B1;
      int at = hash >>> 20;
      Entry entry = ENTRIES[at];
      if (entry == null || entry.rules != rules || entry.biome != biome) {
         entry = new Entry(rules, biome, kept(rules, targets));
         ENTRIES[at] = entry;
      } else if (CHECK.sample()) {
         return CHECK.sameValue(entry.kept, kept(rules, targets), biome).iterator();
      }

      return entry.kept.iterator();
   }

   public static boolean on() {
      return CHECK.on() && Config.FASTER_BIOME_CHOICE.getAsBoolean();
   }

   private static List<?> kept(List<?> rules, Predicate<Object> targets) {
      return rules.stream().filter(targets).toList();
   }

   /** The world is closed: nothing of its biomes is kept. */
   public static void clearWorld() {
      java.util.Arrays.fill(ENTRIES, null);
   }
}
