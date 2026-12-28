package com.wgaccel.gen;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The land a spyglass shows (voxySpyglass): lines of sight through its round view, followed over what Voxy has now until each
 * meets the ground. So only what is in sight counts, not what a mountain hides.
 */
final class Spyglass {
   /** Where a line meets the ground, and how far that is (blocks). */
   record Hit(int x, int z, double distance) {
   }

   /** Half the view's angle: the game's spyglass shows a tenth of the field of view (3.5 degrees at 70, 4.5 at 90). */
   private static final double HALF = Math.toRadians(4.5);
   /** Circles of lines around the middle one: at 8,000 blocks about 50 blocks apart. */
   private static final int CIRCLES = 12;
   /** Blocks from the eye the lines start at: what is nearer (the leaves one looks through) is no matter. */
   private static final double START = 64.0;
   private static final int NOTHING = Integer.MIN_VALUE;
   /** At most this many of Voxy's sections are looked at, for at most this long. */
   private static final int MOST_SECTIONS = 6000;
   private static final long MOST_NANOS = 400_000_000L;

   /** What is kept of a section (256 KB, given back at once): each column's highest voxel (-1 none), index z << 5 | x. */
   private record Section(byte[] highest, int children) {
   }

   private record At(int lvl, int x, int y, int z) {
   }

   private final CoarseSections.Engine engine;
   private final int minY;
   private final int maxY;
   private final Map<At, Section> sections = new HashMap<>();
   private final Long2IntOpenHashMap[] tops = new Long2IntOpenHashMap[5];

   private Spyglass(CoarseSections.Engine engine, int minY, int maxY) {
      this.engine = engine;
      this.minY = minY;
      this.maxY = maxY;
      for (int lvl = 0; lvl < this.tops.length; lvl++) {
         this.tops[lvl] = new Long2IntOpenHashMap();
      }
   }

   /**
    * What is seen from an eye looking along (lx, ly, lz) (length 1), the middle of the view first.
    *
    * @param reach blocks after which nothing is looked for
    */
   static List<Hit> look(CoarseSections.Engine engine, double x, double y, double z, double lx, double ly, double lz, int minY, int maxY, double reach) {
      return new Spyglass(engine, minY, maxY).lines(x, y, z, lx, ly, lz, reach);
   }

   private List<Hit> lines(double x, double y, double z, double lx, double ly, double lz, double reach) {
      // The view's own left and up.
      double flat = Math.sqrt(lx * lx + lz * lz);
      double ax = flat < 1.0e-6 ? 1.0 : lz / flat;
      double az = flat < 1.0e-6 ? 0.0 : -lx / flat;
      double ux = ly * az;
      double uy = lz * ax - lx * az;
      double uz = -ly * ax;
      if (uy < 0.0) {
         ux = -ux;
         uy = -uy;
         uz = -uz;
      }

      long until = System.nanoTime() + MOST_NANOS;
      List<Hit> hits = new ArrayList<>();
      for (int circle = 0; circle <= CIRCLES; circle++) {
         int lines = Math.max(1, (int)Math.round(2.0 * Math.PI * circle));
         double off = Math.tan(HALF * circle / CIRCLES);
         for (int i = 0; i < lines; i++) {
            if (this.sections.size() >= MOST_SECTIONS || System.nanoTime() > until) {
               return hits;
            }

            double turn = 2.0 * Math.PI * i / lines;
            double side = off * Math.cos(turn);
            double up = off * Math.sin(turn);
            double dx = lx + ax * side + ux * up;
            double dy = ly + uy * up;
            double dz = lz + az * side + uz * up;
            double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
            Hit hit = this.line(x, y, z, dx / length, dy / length, dz / length, reach);
            if (hit != null) {
               hits.add(hit);
            }
         }
      }

      return hits;
   }

   private Hit line(double x, double y, double z, double dx, double dy, double dz, double reach) {
      double d = START;
      while (d < reach) {
         double at = y + dy * d;
         if (at < this.minY || at > this.maxY && dy >= 0.0) {
            return null;
         }

         if (at > this.maxY) {
            d = Math.max(d + 1.0, (this.maxY - y) / dy);
            continue;
         }

         int bx = (int)Math.floor(x + dx * d);
         int bz = (int)Math.floor(z + dz * d);
         double step = 4.0 + d * 0.004;
         // Voxels of a quarter of a step: finer than what the next step could miss.
         int lvl = Math.min(4, 31 - Integer.numberOfLeadingZeros((int)Math.max(1.0, step / 4.0)));
         int top = this.top(lvl, bx, bz);
         if (top != NOTHING && at <= top) {
            return new Hit(bx, bz, d);
         }

         // High over the ground: further at once (no slope rises that fast for long).
         d += Math.max(step, top == NOTHING ? 32.0 : (at - top) * 0.4);
      }

      return null;
   }

   /** The top (y) of the highest voxel with a block in the column at a level, NOTHING when Voxy has none there. */
   private int top(int lvl, int x, int z) {
      long key = (long)(x >> lvl) << 32 | z >> lvl & 0xFFFFFFFFL;
      Long2IntOpenHashMap known = this.tops[lvl];
      if (known.containsKey(key)) {
         return known.get(key);
      }

      int top = NOTHING;
      for (int sy = this.maxY >> 9; sy >= this.minY >> 9 && top == NOTHING; sy--) {
         top = this.top(4, sy, lvl, x, z);
      }

      known.put(key, top);
      return top;
   }

   /** In section sy of a level, or in the finer ones Voxy has under it, down to a level. */
   private int top(int lvl, int sy, int down, int x, int z) {
      Section section = this.sections.computeIfAbsent(new At(lvl, x >> lvl + 5, sy, z >> lvl + 5), this::read);
      if (lvl > down && section.children != 0) {
         int side = x >> lvl + 4 & 1 | (z >> lvl + 4 & 1) << 1;
         for (int half = 1; half >= 0; half--) {
            if ((section.children & 1 << (side | half << 2)) != 0) {
               int top = this.top(lvl - 1, sy * 2 + half, down, x, z);
               if (top != NOTHING) {
                  return top;
               }
            }
         }

         return NOTHING;
      }

      int highest = section.highest[(z >> lvl & 31) << 5 | x >> lvl & 31];
      return highest < 0 ? NOTHING : (sy * 32 + highest + 1 << lvl) - 1;
   }

   private Section read(At at) {
      Object held = this.engine.acquire(at.lvl, at.x, at.y, at.z);
      try {
         long[] data = this.engine.read(held);
         byte[] highest = new byte[1024];
         java.util.Arrays.fill(highest, (byte)-1);
         int left = 1024;
         for (int i = 32767; i >= 0 && left > 0; i--) {
            if (highest[i & 1023] < 0 && CoarseSections.block(data[i])) {
               highest[i & 1023] = (byte)(i >> 10);
               left--;
            }
         }

         return new Section(highest, at.lvl == 0 ? 0 : this.engine.children(held));
      } finally {
         this.engine.release(held);
      }
   }
}
