package com.wgaccel.ftf;

import com.mojang.datafixers.util.Pair;
import com.wgaccel.Config;
import com.wgaccel.WorldgenAccelerator;
import etcodehome.freeterraforged.world.worldgen.biome.DeterministicParameterIndex;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.world.level.biome.Climate;

/**
 * FreeTerraForged 1.0.0036+'s underground layout searches (UndergroundBiomeBanding$Layout.findValue: its original and
 * background tables' DeterministicParameterIndex), once per quart column instead of once per cell (config
 * ftfColumnSearch). Its answer is the entry with the smallest (distance, place in the table); down a column only the depth
 * changes (temperature, humidity, continentalness, erosion and weirdness are the column's), and the depth part of an
 * entry's distance depends only on its depth range. So the table is split by depth range (a few groups); per column each
 * group's best entry without the depth (smallest distance, then place: FreeTerraForged's own index over the group, depth
 * left out) is found once, and each cell only adds its depth distance to those few and takes the smallest (distance, place):
 * the same entry as FreeTerraForged's search. Every 256th answer is also searched FreeTerraForged's way and compared; a
 * difference turns this off.
 */
public final class UndergroundSearch {
   /** More depth ranges than this: the table is searched as usual. */
   private static final int MAX_GROUPS = 16;
   private static final int SLOTS = 64;
   private static final int CHECK_EVERY = 256;
   /** After this many answers on a thread, fewer than 3 in 4 from a kept column turns this off (columns don't repeat). */
   private static final int JUDGE_AFTER = 1 << 16;
   private static final int FLUSH = 1024;
   private static final LongAdder ANSWERED = new LongAdder();
   private static final LongAdder COLUMNS = new LongAdder();
   private static final LongAdder CHECKED = new LongAdder();
   private static final Map<Object, Table> TABLES = Collections.synchronizedMap(new WeakHashMap<>());
   private static final Table NONE = new Table(null, null, null, null, null);
   private static final ThreadLocal<State> STATE = ThreadLocal.withInitial(State::new);
   private static volatile boolean off;
   private static volatile String why = "";

   private UndergroundSearch() {
   }

   public static boolean on() {
      return !off && Config.FTF_COLUMN_SEARCH.getAsBoolean();
   }

   /** The layout's search of {@code index} (built from {@code list}; null: not one of the layout's own) for a cell. */
   @SuppressWarnings({"unchecked", "rawtypes"})
   public static Object find(DeterministicParameterIndex<?> index, Climate.TargetPoint target, Climate.ParameterList<?> list) {
      if (list == null || !on()) {
         return index.findValue(target);
      }

      State state = STATE.get();
      Table table = state.table(index, list);
      if (table == NONE) {
         return index.findValue(target);
      }

      long t = target.temperature();
      long h = target.humidity();
      long c = target.continentalness();
      long e = target.erosion();
      long d = target.depth();
      long w = target.weirdness();
      int slot = (int)(mix(t, h, c, e, w, table.id) & (SLOTS - 1));
      long[] key = state.keys[slot];
      int groups = table.groups.length;
      int[] winners = state.winners[slot];
      long[] flat = state.flat[slot];
      if (state.owner[slot] != table || key[0] != t || key[1] != h || key[2] != c || key[3] != e || key[4] != w) {
         // A new column: each depth group's best entry without the depth part (FreeTerraForged's own search of the group).
         Climate.TargetPoint level = new Climate.TargetPoint(t, h, c, e, 0L, w);
         for (int g = 0; g < groups; g++) {
            int place = (Integer)((DeterministicParameterIndex)table.groups[g]).findValue(level);
            winners[g] = place;
            flat[g] = table.flatDistance(place, t, h, c, e, w);
         }

         state.owner[slot] = table;
         key[0] = t;
         key[1] = h;
         key[2] = c;
         key[3] = e;
         key[4] = w;
         state.columns++;
      }

      int best = Integer.MAX_VALUE;
      long bestDistance = Long.MAX_VALUE;
      for (int g = 0; g < groups; g++) {
         long dd = axisDistance(table.minDepth[g], table.maxDepth[g], d);
         long distance = flat[g] + dd * dd;
         int place = winners[g];
         if (distance < bestDistance || distance == bestDistance && place < best) {
            bestDistance = distance;
            best = place;
         }
      }

      Object answer = table.values[best];
      if (++state.answered % FLUSH == 0) {
         ANSWERED.add(FLUSH);
         COLUMNS.add(state.columns - state.columnsFlushed);
         state.columnsFlushed = state.columns;
      }

      if (++state.sinceCheck >= CHECK_EVERY) {
         state.sinceCheck = 0;
         Object own = index.findValue(target);
         CHECKED.increment();
         if (own != answer && (own == null || !own.equals(answer))) {
            turnOff("a difference at " + target + ": FreeTerraForged " + own + ", column search " + answer);
            return own;
         }
      }

      if (state.answered == JUDGE_AFTER && (state.answered - state.columns) * 4 < state.answered * 3) {
         turnOff(String.format(java.util.Locale.ROOT, "columns rarely repeat here (%,d column searches for %,d answers)", state.columns, state.answered));
      }

      return answer;
   }

   /** For the end-of-run line: "; underground search: ..." once used, else nothing. */
   public static String summary() {
      if (ANSWERED.sum() == 0L && !off) {
         return "";
      }

      return String.format(java.util.Locale.ROOT, "; underground search: about %,d answers from %,d column searches, checked %,d%s", ANSWERED.sum(),
         COLUMNS.sum(), CHECKED.sum(), off ? " (off: " + why + ")" : "");
   }

   private static void turnOff(String reason) {
      if (!off) {
         off = true;
         why = reason;
         WorldgenAccelerator.LOG.warn("WGA underground search: {}; off, every cell searched FreeTerraForged's way", reason);
      }
   }

   /** DeterministicParameterIndex's distance along one axis. */
   private static long axisDistance(long min, long max, long value) {
      long above = value - max;
      if (above > 0L) {
         return above;
      }

      return Math.max(min - value, 0L);
   }

   private static long mix(long t, long h, long c, long e, long w, int id) {
      long x = t * 0x9E3779B97F4A7C15L;
      x = (x ^ h) * 0xC2B2AE3D27D4EB4FL;
      x = (x ^ c) * 0x165667B19E3779F9L;
      x = (x ^ e) * 0x9E3779B97F4A7C15L;
      x = (x ^ w ^ id) * 0xC2B2AE3D27D4EB4FL;
      return x ^ (x >>> 29);
   }

   /** A table split by depth range: each group's own index (depth left out; answers the entry's place in the table). */
   private static final class Table {
      private static int ids;
      final int id;
      final Object[] groups;
      final long[] minDepth;
      final long[] maxDepth;
      /** Per entry: temperature, humidity, continentalness, erosion, weirdness as min and max (10 longs), then offset squared. */
      final long[] entries;
      final Object[] values;

      Table(Object[] groups, long[] minDepth, long[] maxDepth, long[] entries, Object[] values) {
         synchronized (Table.class) {
            this.id = ids++;
         }

         this.groups = groups;
         this.minDepth = minDepth;
         this.maxDepth = maxDepth;
         this.entries = entries;
         this.values = values;
      }

      /** An entry's distance without the depth part, as DeterministicParameterIndex's leaf works it out. */
      long flatDistance(int place, long t, long h, long c, long e, long w) {
         int at = place * 11;
         long[] p = this.entries;
         long dt = axisDistance(p[at], p[at + 1], t);
         long dh = axisDistance(p[at + 2], p[at + 3], h);
         long dc = axisDistance(p[at + 4], p[at + 5], c);
         long de = axisDistance(p[at + 6], p[at + 7], e);
         long dw = axisDistance(p[at + 8], p[at + 9], w);
         return dt * dt + dh * dh + dc * dc + de * de + dw * dw + p[at + 10];
      }

      static Table of(Climate.ParameterList<?> list) {
         List<? extends Pair<Climate.ParameterPoint, ?>> values = list.values();
         Map<List<Long>, List<Pair<Climate.ParameterPoint, Integer>>> byDepth = new LinkedHashMap<>();
         long[] entries = new long[values.size() * 11];
         Object[] answers = new Object[values.size()];
         Climate.Parameter flat = new Climate.Parameter(0L, 0L);
         for (int i = 0; i < values.size(); i++) {
            Climate.ParameterPoint p = values.get(i).getFirst();
            Climate.Parameter[] axes = {p.temperature(), p.humidity(), p.continentalness(), p.erosion(), p.weirdness()};
            for (int k = 0; k < 5; k++) {
               entries[i * 11 + 2 * k] = axes[k].min();
               entries[i * 11 + 2 * k + 1] = axes[k].max();
            }

            entries[i * 11 + 10] = p.offset() * p.offset();
            answers[i] = values.get(i).getSecond();
            // The group's index sees the point with its depth flattened: depth distance 0 for a depth-0 target.
            byDepth.computeIfAbsent(List.of(p.depth().min(), p.depth().max()), key -> new ArrayList<>())
               .add(Pair.of(new Climate.ParameterPoint(p.temperature(), p.humidity(), p.continentalness(), p.erosion(), flat, p.weirdness(), p.offset()), i));
         }

         if (byDepth.isEmpty() || byDepth.size() > MAX_GROUPS) {
            return NONE;
         }

         Object[] groups = new Object[byDepth.size()];
         long[] minDepth = new long[groups.length];
         long[] maxDepth = new long[groups.length];
         int g = 0;
         for (Map.Entry<List<Long>, List<Pair<Climate.ParameterPoint, Integer>>> group : byDepth.entrySet()) {
            // Places in each group stay in table order, so the group's own tie rule picks the earliest place too.
            groups[g] = DeterministicParameterIndex.from(group.getValue());
            minDepth[g] = group.getKey().get(0);
            maxDepth[g] = group.getKey().get(1);
            g++;
         }

         return new Table(groups, minDepth, maxDepth, entries, answers);
      }
   }

   private static final class State {
      final Object[] owner = new Object[SLOTS];
      final long[][] keys = new long[SLOTS][5];
      final int[][] winners = new int[SLOTS][MAX_GROUPS];
      final long[][] flat = new long[SLOTS][MAX_GROUPS];
      Object lastIndex;
      Table lastTable;
      Object otherIndex;
      Table otherTable;
      long answered;
      long columns;
      long columnsFlushed;
      int sinceCheck;

      /** The table for an index: the two last used kept here, the rest in the shared map. */
      Table table(Object index, Climate.ParameterList<?> list) {
         if (index == this.lastIndex) {
            return this.lastTable;
         }

         if (index == this.otherIndex) {
            Object i = this.otherIndex;
            Table t = this.otherTable;
            this.otherIndex = this.lastIndex;
            this.otherTable = this.lastTable;
            this.lastIndex = i;
            this.lastTable = t;
            return t;
         }

         Table table = TABLES.computeIfAbsent(index, key -> Table.of(list));
         this.otherIndex = this.lastIndex;
         this.otherTable = this.lastTable;
         this.lastIndex = index;
         this.lastTable = table;
         return table;
      }
   }
}
