package com.wgaccel.gen;

import com.wgaccel.WorldgenAccelerator;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.LongAdder;

/**
 * Conquest ReTerraForged's search of the rivers near a column (MIT; this loop is its own, with what is far left out).
 * A continent's rivers are cells of a coarse grid, each traced in 16 to 160 pieces of about 3 blocks; for each column
 * asked it looked at 121 cells and measured the distance to every piece of the near ones: 10% of all generation work,
 * and 40% of its tiles' (29 Dec 2026 profile). Here each square of 8x8 blocks keeps the pieces that can matter to a
 * column in it, and only they are measured, in Conquest's order and with its own formulas: the same answers, to the bit.
 * Left out are those out of the cell's reach, and those that another piece beats for every column of the square, in
 * distance, in distance by width and in depth within the river's edge (what an answer is made of); each with a margin
 * for rounding. One call in 256 is compared whole; a difference turns
 * this off.
 * <p>
 * One of these per river map (ConquestRiverMapMixin). The map's arrays never change once it is made.
 */
public final class RiverReach {
   private static final int BITS = 7;
   private static final int SIDE = 1 << BITS;
   private static final int[] ONCE = new int[0];
   /** Where Conquest's scratch array holds the piece being looked at. */
   private static final int AT = 195;

   private static volatile boolean off;
   private static final LongAdder CHECKED = new LongAdder();
   private static final LongAdder SQUARES = new LongAdder();
   private static final LongAdder PIECES = new LongAdder();

   private final Object map;
   private final int originX;
   private final int originZ;
   private final int size;
   private final int width;
   private final int height;
   private final int[] next;
   private final float[] level;
   private final float[] v;
   private final float[] y;
   private final float[] z;
   private final float[] ends;
   private final float[] widths;
   private final byte[] kinds;
   private final boolean plain;
   private final float[] points;
   private final int[] first;
   private final int[] count;
   private final float[] bends;
   private final float[] circles;
   /** Per cell: its reach (NaN: not worked out yet; the same value whichever thread writes it). */
   private final float[] reach;
   /** Per cell asked: for each piece the least and most width, and the least and most distance its river's edge reaches. */
   private final float[][] bounds;
   /** By square, a newer one in place of the one 1,024 blocks away. */
   private final Square[] squares = new Square[SIDE * SIDE];

   /** Pieces near a square of 8x8 blocks: cell, number of ranges, first and last piece of each; {@link #ONCE}: asked once, not made yet. */
   private record Square(int x, int z, int[] near) {
   }

   private RiverReach(Object map) throws ReflectiveOperationException {
      this.map = map;
      this.originX = (int)field(map, "b", int.class);
      this.originZ = (int)field(map, "c", int.class);
      this.size = (int)field(map, "d", int.class);
      this.width = (int)field(map, "e", int.class);
      this.height = (int)field(map, "f", int.class);
      this.next = (int[])field(map, "i", int[].class);
      this.level = (float[])field(map, "k", float[].class);
      this.v = (float[])field(map, "v", float[].class);
      this.y = (float[])field(map, "y", float[].class);
      this.z = (float[])field(map, "z", float[].class);
      this.ends = (float[])field(map, "G", float[].class);
      this.widths = (float[])field(map, "l", float[].class);
      this.kinds = (byte[])field(map, "x", byte[].class);
      this.bounds = new float[this.level.length][];
      Field other = map.getClass().getDeclaredField("J");
      other.setAccessible(true);
      this.plain = other.get(map) != null;
      Method channels = null;
      for (Method method : map.getClass().getDeclaredMethods()) {
         if (method.getName().equals("c") && method.getParameterCount() == 0) {
            channels = method;
         }
      }

      if (channels == null) {
         throw new NoSuchMethodException("c()");
      }

      channels.setAccessible(true);
      Object traced = channels.invoke(map);
      this.points = (float[])field(traced, "a", float[].class);
      this.first = (int[])field(traced, "b", int[].class);
      this.count = (int[])field(traced, "c", int[].class);
      this.bends = (float[])field(traced, "f", float[].class);
      this.circles = (float[])field(traced, "g", float[].class);
      this.reach = new float[this.level.length];
      Arrays.fill(this.reach, Float.NaN);
   }

   private static Object field(Object of, String name, Class<?> type) throws ReflectiveOperationException {
      Field field = of.getClass().getDeclaredField(name);
      if (field.getType() != type) {
         throw new NoSuchFieldException(name + " is a " + field.getType().getSimpleName());
      }

      field.setAccessible(true);
      return field.get(of);
   }

   /** Conquest's own formulas (obfuscated; EA-5's names). */
   private static final class Handles {
      private static MethodHandle widthAt;
      private static MethodHandle depthAt;
      private static MethodHandle narrowed;
      private static MethodHandle bank;
      private static MethodHandle grown;
      private static MethodHandle wide;
      private static MethodHandle edge;
      private static MethodHandle same;
      private static MethodHandle finish;

      static boolean open(Class<?> map) {
         try {
            Class<?> f = float.class;
            Class<?> i = int.class;
            widthAt = handle(map, "g", f, i, f);
            depthAt = handle(map, "h", f, i, f);
            narrowed = handle(map, "a", f, i, f);
            bank = handle(map, "f", f, f, f);
            grown = handle(map, "d", f, f, f);
            edge = handle(map, "e", f, f, f);
            wide = handle(map, "d", f, f, f, f);
            same = handle(map, "d", boolean.class, i, i);
            finish = handle(map, "c", void.class, f, f, float[].class, float[].class);
            return true;
         } catch (ReflectiveOperationException | RuntimeException failure) {
            WorldgenAccelerator.LOG.info("WGA Conquest river search: not used with this Conquest ReTerraForged ({})", failure.toString());
            return false;
         }
      }

      private static MethodHandle handle(Class<?> map, String name, Class<?> returns, Class<?>... takes) throws ReflectiveOperationException {
         Method method = map.getDeclaredMethod(name, takes);
         if (method.getReturnType() != returns) {
            throw new NoSuchMethodException(name + " returns " + method.getReturnType().getSimpleName());
         }

         method.setAccessible(true);
         MethodHandle handle = MethodHandles.lookup().unreflect(method);
         return java.lang.reflect.Modifier.isStatic(method.getModifiers()) ? handle : handle.asType(handle.type().changeParameterType(0, Object.class));
      }
   }

   /** Handles as constants, for the JIT to inline. */
   private static final class Own {
      private static final MethodHandle WIDTH = Handles.widthAt;
      private static final MethodHandle DEPTH = Handles.depthAt;
      private static final MethodHandle NARROWED = Handles.narrowed;
      private static final MethodHandle BANK = Handles.bank;
      private static final MethodHandle GROWN = Handles.grown;
      private static final MethodHandle WIDE = Handles.wide;
      private static final MethodHandle EDGE = Handles.edge;
      private static final MethodHandle SAME = Handles.same;
      private static final MethodHandle FINISH = Handles.finish;
   }

   private static boolean opened;

   public static boolean on() {
      return !off;
   }

   /** The search for a river map; null when Conquest is another version. */
   public static RiverReach of(Object map) {
      synchronized (RiverReach.class) {
         if (off) {
            return null;
         }

         if (!opened) {
            if (!Handles.open(map.getClass())) {
               off = true;
               return null;
            }

            opened = true;
         }
      }

      try {
         return new RiverReach(map);
      } catch (ReflectiveOperationException | RuntimeException failure) {
         off = true;
         WorldgenAccelerator.LOG.info("WGA Conquest river search: not used with this Conquest ReTerraForged ({})", failure.toString());
         return null;
      }
   }

   /** Conquest's own search, for the compared calls and the first of a square. */
   public interface Search {
      boolean near(float x, float z, float[] first, float[] second, float[] scratch, float[] all);
   }

   public boolean near(float x, float z, float[] first, float[] second, float[] scratch, float[] all, Search own) {
      int squareX = (int)Math.floor(x) >> 3;
      int squareZ = (int)Math.floor(z) >> 3;
      int slot = (squareZ & SIDE - 1) << BITS | squareX & SIDE - 1;
      Square square = this.squares[slot];
      if (square == null || square.x != squareX || square.z != squareZ) {
         this.squares[slot] = new Square(squareX, squareZ, ONCE);
         return own.near(x, z, first, second, scratch, all);
      }

      int[] near = square.near;
      if (near == ONCE) {
         near = this.make(squareX, squareZ);
         this.squares[slot] = new Square(squareX, squareZ, near);
      }

      if (ThreadLocalRandom.current().nextInt(256) == 0) {
         return this.compared(x, z, first, second, scratch, all, near, own);
      }

      return this.search(x, z, first, second, scratch, all, near);
   }

   private boolean compared(float x, float z, float[] first, float[] second, float[] scratch, float[] all, int[] near, Search own) {
      float[] first2 = first.clone();
      float[] second2 = second == null ? null : second.clone();
      float[] scratch2 = scratch.clone();
      float[] all2 = all == null ? null : all.clone();
      boolean found = this.search(x, z, first2, second2, scratch2, all2, near);
      boolean real = own.near(x, z, first, second, scratch, all);
      CHECKED.increment();
      if (found != real || !Arrays.equals(first, first2) || !Arrays.equals(second, second2) || !Arrays.equals(scratch, scratch2) || !Arrays.equals(all, all2)) {
         if (!off) {
            off = true;
            WorldgenAccelerator.LOG.warn("WGA Conquest river search: an answer at {}, {} differs from Conquest's; off, its own search is used", x, z);
         }
      } else if (CHECKED.sum() % 16384 == 0) {
         WorldgenAccelerator.LOG.info(summary());
      }

      return real;
   }

   public static String summary() {
      return String.format(Locale.ROOT, "WGA Conquest river search: %,d squares of 8x8 blocks, %.1f pieces of river near each, checked %,d: %s", SQUARES.sum(),
         (double)PIECES.sum() / Math.max(1, SQUARES.sum()), CHECKED.sum(), off ? "DIFFER (off)" : "IDENTICAL");
   }

   private boolean flows(int cell) {
      return cell >= 0 && !Float.isNaN(this.level[cell]);
   }

   private float reach(int cell) {
      float known = this.reach[cell];
      if (!Float.isNaN(known)) {
         return known;
      }

      try {
         int down = this.next[cell];
         float width = Math.max((float)Own.WIDTH.invokeExact(this.map, cell, 0.0F), (float)Own.WIDTH.invokeExact(this.map, cell, 1.0F));
         float a = Math.max(this.v[cell], this.flows(down) ? this.v[down] : 0.0F);
         float yHere = this.y[cell];
         float yDown = this.flows(down) ? this.y[down] : yHere;
         float zHere = this.z[cell];
         float zDown = this.flows(down) ? this.z[down] : zHere;
         float most = Math.max(yHere, yDown);
         float bend = this.bends[cell];
         float banks = (float)Own.GROWN.invokeExact((float)Own.BANK.invokeExact(width, a), most);
         float made = width + banks + 2.0F * bend + (float)Own.EDGE.invokeExact(most, this.plain ? 1.0F : Math.max(zHere, zDown))
            + (float)Own.WIDE.invokeExact(bend, width, banks);
         this.reach[cell] = made;
         return made;
      } catch (Throwable failure) {
         throw new IllegalStateException(failure);
      }
   }

   /**
    * See {@link #bounds}. Along a cell its values go evenly from one end's to the other's, and the formulas only grow with
    * each of them: a piece's least and most come from its two ends.
    */
   private float[] bounds(int cell) {
      float[] known = this.bounds[cell];
      if (known != null) {
         return known;
      }

      int count = this.count[cell];
      float[] made = new float[(count + 1) * 4];
      int down = this.next[cell];
      boolean flows = this.flows(down);
      float half = this.widths[cell] * 0.5F;
      float halfDown = flows ? this.widths[down] * 0.5F : half;
      if (this.kinds[cell] == 0) {
         half = 0.75F;
      }

      try {
         float[] values = new float[10];
         for (int end = 0; end <= count + 1; end++) {
            float along = Math.min(1.0F, (float)end / count);
            int at = (end & 1) * 5;
            values[at] = half + (halfDown - half) * along;
            values[at + 1] = (float)Own.NARROWED.invokeExact(this.map, cell, along);
            values[at + 2] = this.v[cell] + ((flows ? this.v[down] : this.v[cell]) - this.v[cell]) * along;
            values[at + 3] = this.y[cell] + ((flows ? this.y[down] : this.y[cell]) - this.y[cell]) * along;
            values[at + 4] = this.z[cell] + ((flows ? this.z[down] : this.z[cell]) - this.z[cell]) * along;
            if (end > 0) {
               int to = (end - 1) * 4;
               for (int most = 0; most < 2; most++) {
                  float width = Math.max(0.75F, pick(values, 0, most) * pick(values, 1, most)) * (most == 0 ? 0.9999F : 1.0001F);
                  float yAt = pick(values, 3, most);
                  float banks = (float)Own.GROWN.invokeExact((float)Own.BANK.invokeExact(width, pick(values, 2, most)), yAt);
                  float touched = width + banks + 2.0F * this.bends[cell]
                     + (float)Own.EDGE.invokeExact(yAt, this.plain ? 1.0F : pick(values, 4, most))
                     + (float)Own.WIDE.invokeExact(this.bends[cell], width, banks);
                  made[to + most] = width;
                  made[to + 2 + most] = touched * (most == 0 ? 0.9999F : 1.0001F);
               }
            }
         }
      } catch (RuntimeException | Error failure) {
         throw failure;
      } catch (Throwable failure) {
         throw new IllegalStateException(failure);
      }

      this.bounds[cell] = made;
      return made;
   }

   private static float pick(float[] values, int which, int most) {
      return most == 0 ? Math.min(values[which], values[which + 5]) : Math.max(values[which], values[which + 5]);
   }

   /** The pieces that matter to some column of the square. */
   private int[] make(int squareX, int squareZ) {
      int[] near = new int[64];
      int n = 0;
      int pieces = 0;
      float midX = (squareX << 3) + 4.0F;
      float midZ = (squareZ << 3) + 4.0F;
      // Half the square's diagonal (5.66), and what rounding can do to a distance so far from the world's middle.
      float margin = 6.5F + 32.0F * Math.ulp(Math.max(Math.abs(midX), Math.abs(midZ)));
      int fromX = Math.floorDiv((squareX << 3) - this.originX, this.size) - 5;
      int toX = Math.floorDiv((squareX << 3) + 7 - this.originX, this.size) + 5;
      int fromZ = Math.floorDiv((squareZ << 3) - this.originZ, this.size) - 5;
      int toZ = Math.floorDiv((squareZ << 3) + 7 - this.originZ, this.size) + 5;
      for (int cellZ = Math.max(0, fromZ); cellZ <= Math.min(this.height - 1, toZ); cellZ++) {
         for (int cellX = Math.max(0, fromX); cellX <= Math.min(this.width - 1, toX); cellX++) {
            int cell = cellZ * this.width + cellX;
            if (Float.isNaN(this.level[cell]) || this.next[cell] < 0) {
               continue;
            }

            float reach = this.reach(cell);
            boolean end = this.ends != null && !Float.isNaN(this.ends[cell * 2]);
            float dx = this.circles[cell * 3] - midX;
            float dz = this.circles[cell * 3 + 1] - midZ;
            float far = this.circles[cell * 3 + 2] + reach + (end ? 70.0F : 0.0F) + margin;
            if (dx * dx + dz * dz > far * far * 1.0001F) {
               continue;
            }

            int last = end ? this.count[cell] + 1 : this.count[cell];
            float limit = reach + margin;
            limit *= limit * 1.0001F;
            int head = n;
            float[] away = new float[last + 1];
            int close = 1;
            for (int piece = 1; piece <= last; piece++) {
               away[piece] = this.distance(cell, piece, midX, midZ);
               if (away[piece] < away[close]) {
                  close = piece;
               }
            }

            if (last < 1 || away[close] > limit) {
               continue;
            }

            // The piece nearest the square's middle, at its worst for any of the columns: what does better nowhere is left out.
            float[] bounds = this.bounds(cell);
            float worst = (float)Math.sqrt(away[close]) + margin;
            float worstRatio = worst / bounds[(close - 1) * 4];
            float worstDepth = bounds[(close - 1) * 4 + 2] - worst;
            int open = -1;
            for (int piece = 1; piece <= last + 1; piece++) {
               boolean in = piece <= last && away[piece] <= limit;
               if (in && worst < reach) {
                  float least = Math.max(0.0F, (float)Math.sqrt(away[piece]) - margin);
                  float depth = bounds[(piece - 1) * 4 + 3] - least;
                  in = least <= worst || depth >= worstDepth
                     || least / bounds[(piece - 1) * 4 + 1] <= worstRatio;
               }

               if (in) {
                  pieces++;
                  if (open < 0) {
                     open = piece;
                  }
               } else if (open >= 0) {
                  if (n + 4 > near.length) {
                     near = Arrays.copyOf(near, near.length * 2);
                  }

                  if (n == head) {
                     near[n] = cell;
                     near[n + 1] = 0;
                     n += 2;
                  }

                  near[head + 1]++;
                  near[n++] = open;
                  near[n++] = piece - 1;
                  open = -1;
               }
            }
         }
      }

      SQUARES.increment();
      PIECES.add(pieces);
      return Arrays.copyOf(near, n);
   }

   /** Squared, from (x, z) to a cell's piece. */
   private float distance(int cell, int piece, float x, float z) {
      int at = this.first[cell] * 2 + (piece - 1) * 2;
      float fromX = this.points[at];
      float fromZ = this.points[at + 1];
      boolean end = piece > this.count[cell];
      float alongX = (end ? this.ends[cell * 2] : this.points[at + 2]) - fromX;
      float alongZ = (end ? this.ends[cell * 2 + 1] : this.points[at + 3]) - fromZ;
      float length = alongX * alongX + alongZ * alongZ;
      float t = length > 0.0F ? Math.max(0.0F, Math.min(1.0F, ((x - fromX) * alongX + (z - fromZ) * alongZ) / length)) : 0.0F;
      float dx = fromX + alongX * t - x;
      float dz = fromZ + alongZ * t - z;
      return dx * dx + dz * dz;
   }

   private static int row(int index) {
      return 217 + index * 22;
   }

   /** Conquest's search over the pieces near the column's square. */
   private boolean search(float x, float z, float[] first, float[] second, float[] scratch, float[] all, int[] near) {
      if (all != null) {
         all[0] = 0.0F;
      }

      int cellX = Math.floorDiv((int)Math.floor(x) - this.originX, this.size);
      int cellZ = Math.floorDiv((int)Math.floor(z) - this.originZ, this.size);
      int found = 0;
      float[] points = this.points;
      try {
         for (int n = 0; n < near.length;) {
            int cell = near[n];
            int ranges = n + 2;
            int end = ranges + near[n + 1] * 2;
            n = end;
            if (Math.abs(cell % this.width - cellX) > 5 || Math.abs(cell / this.width - cellZ) > 5) {
               continue;
            }

            float reach = this.reach(cell);
            float circleX = this.circles[cell * 3] - x;
            float circleZ = this.circles[cell * 3 + 1] - z;
            boolean hasEnd = this.ends != null && !Float.isNaN(this.ends[cell * 2]);
            float circle = this.circles[cell * 3 + 2] + reach + (hasEnd ? 70.0F : 0.0F);
            if (circleX * circleX + circleZ * circleZ > circle * circle) {
               continue;
            }

            int down = this.next[cell];
            int count = this.count[cell];
            int base = this.first[cell] * 2;
            boolean flows = this.flows(down);
            float bend = this.bends[cell];
            // The root is only taken for what can be within reach.
            float limit = reach * reach * 1.0001F;
            float best = Float.MAX_VALUE;
            float deepest = 0.0F;
            float nearest = Float.MAX_VALUE;
            for (int range = ranges; range < end; range += 2) {
               for (int piece = near[range]; piece <= near[range + 1]; piece++) {
                  int at = base + (piece - 1) * 2;
                  float fromX = points[at];
                  float fromZ = points[at + 1];
                  float toX;
                  float toZ;
                  if (piece <= count) {
                     toX = points[at + 2];
                     toZ = points[at + 3];
                  } else {
                     toX = this.ends[cell * 2];
                     toZ = this.ends[cell * 2 + 1];
                  }

                  float alongX = toX - fromX;
                  float alongZ = toZ - fromZ;
                  float length = alongX * alongX + alongZ * alongZ;
                  float t = length > 0.0F ? Math.max(0.0F, Math.min(1.0F, ((x - fromX) * alongX + (z - fromZ) * alongZ) / length)) : 0.0F;
                  float dx = fromX + alongX * t - x;
                  float dz = fromZ + alongZ * t - z;
                  float squared = dx * dx + dz * dz;
                  if (squared > limit) {
                     continue;
                  }

                  float distance = (float)Math.sqrt(squared);
                  if (!(distance < reach)) {
                     continue;
                  }

                  float along = Math.min(1.0F, (piece - 1 + t) / count);
                  float width = (float)Own.WIDTH.invokeExact(this.map, cell, along);
                  float a = this.v[cell] + ((flows ? this.v[down] : this.v[cell]) - this.v[cell]) * along;
                  float yHere = this.y[cell];
                  float yAt = yHere + ((flows ? this.y[down] : yHere) - yHere) * along;
                  float zHere = this.z[cell];
                  float zAt = zHere + ((flows ? this.z[down] : zHere) - zHere) * along;
                  float banks = (float)Own.GROWN.invokeExact((float)Own.BANK.invokeExact(width, a), yAt);
                  float ratio = distance / width;
                  float touched = width + banks + 2.0F * bend + (float)Own.EDGE.invokeExact(yAt, this.plain ? 1.0F : zAt)
                     + (float)Own.WIDE.invokeExact(bend, width, banks);
                  nearest = Math.min(nearest, distance);
                  if (distance < touched) {
                     deepest = Math.max(deepest, touched - distance);
                     if (ratio < best) {
                        best = ratio;
                        float long_ = (float)Math.sqrt(length);
                        scratch[AT] = distance;
                        scratch[AT + 1] = width;
                        scratch[AT + 2] = (float)Own.DEPTH.invokeExact(this.map, cell, along);
                        scratch[AT + 3] = long_ > 0.0F ? alongX / long_ : 1.0F;
                        scratch[AT + 4] = long_ > 0.0F ? alongZ / long_ : 0.0F;
                        scratch[AT + 5] = cell;
                        scratch[AT + 6] = along;
                        scratch[AT + 7] = a;
                        scratch[AT + 8] = banks;
                        scratch[AT + 9] = long_ * count;
                        scratch[AT + 10] = yAt;
                        scratch[AT + 11] = zAt;
                        scratch[AT + 21] = ratio;
                     }
                  }
               }
            }

            if (best < Float.MAX_VALUE) {
               if (all != null) {
                  int noted = (int)all[0];
                  if (noted < 64) {
                     int to = 1 + noted * 23;
                     System.arraycopy(scratch, AT, all, to, 22);
                     all[to + 21] = nearest;
                     all[to + 22] = deepest;
                     all[0] = noted + 1;
                  }
               }

               found = keep(scratch, found);
            }
         }

         scratch[305] = found;
         if (found == 0) {
            return false;
         }

         System.arraycopy(scratch, row(0), first, 0, 21);
         if (second != null) {
            second[5] = -1.0F;
            int cell = (int)first[5];
            for (int other = 1; other < found; other++) {
               if (!(boolean)Own.SAME.invokeExact(this.map, cell, (int)scratch[row(other) + 5])) {
                  System.arraycopy(scratch, row(other), second, 0, 21);
                  break;
               }
            }
         }

         Own.FINISH.invokeExact(this.map, x, z, first, scratch);
         if (second != null && second[5] >= 0.0F) {
            Own.FINISH.invokeExact(this.map, x, z, second, scratch);
         }

         return true;
      } catch (RuntimeException | Error failure) {
         throw failure;
      } catch (Throwable failure) {
         throw new IllegalStateException(failure);
      }
   }

   /** The four nearest cells, nearest first: the one looked at put in its place. */
   private static int keep(float[] scratch, int found) {
      float ratio = scratch[AT + 21];
      int place = found;
      while (place > 0 && ratio < scratch[row(place - 1) + 21]) {
         place--;
      }

      if (place >= 4) {
         return found;
      }

      for (int move = Math.min(found, 3); move > place; move--) {
         System.arraycopy(scratch, row(move - 1), scratch, row(move), 22);
      }

      System.arraycopy(scratch, AT, scratch, row(place), 22);
      return Math.min(found + 1, 4);
   }
}
