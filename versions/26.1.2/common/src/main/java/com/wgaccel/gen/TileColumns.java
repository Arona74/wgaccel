package com.wgaccel.gen;

import com.wgaccel.WorldgenAccelerator;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * Conquest ReTerraForged's landforms and surface heights, noted while its terrain tiles are made. A tile works out the
 * terrain cell of each of its columns, then its erosion changes them; the api functions ConquestLandforms and
 * ConquestSurface work the same cell out again, before erosion, for each column asked (the GPU surface's beach and sea
 * tests, Conquest of Arborea's trees). That second time was 18% of all generation work (29 Dec 2026 profile). Here the
 * two answers are taken from the tile's cell when it is made, and {@link LandformMemo} hands them out.
 * <p>
 * Kept per chunk, only when all 256 columns came in the order a tile makes them; asked from a table where a chunk
 * replaces the one 64 (x) or 128 (z) chunks away. LandformMemo compares about 1 in 256 with the api function's own
 * answer; a difference turns this off.
 */
public final class TileColumns {
   private static final int CHUNKS_X = 64;
   private static final int CHUNKS_Z = 128;

   private static volatile boolean off;
   private static final LongAdder CHUNKS = new LongAdder();
   private static final LongAdder CHECKED = new LongAdder();
   private static final Map<Object, Table> TABLES = Collections.synchronizedMap(new WeakHashMap<>());
   private static volatile Known known = new Known(new WeakReference<>(null), new WeakReference<>(null));
   private static final ThreadLocal<Row> ROW = ThreadLocal.withInitial(Row::new);

   private TileColumns() {
   }

   /** One chunk's answers, by z * 16 + x. */
   private record Chunk(int x, int z, int[] landforms, int[] surface) {
   }

   /** The world last asked for (weak: a closed world is let go). */
   private record Known(WeakReference<Object> terrain, WeakReference<Table> table) {
   }

   /** One world's chunks. A Chunk has final fields only: read whole or not at all by another thread. */
   static final class Table {
      private final Chunk[] slots = new Chunk[CHUNKS_X * CHUNKS_Z];

      private static int slot(int chunkX, int chunkZ) {
         return (chunkZ & CHUNKS_Z - 1) * CHUNKS_X + (chunkX & CHUNKS_X - 1);
      }

      /** The kind's answers of the column's chunk, or null when no tile brought them. */
      int[] answers(LandformMemo.Kind kind, int x, int z) {
         Chunk chunk = this.slots[slot(x >> 4, z >> 4)];
         return chunk == null || chunk.x != x >> 4 || chunk.z != z >> 4 ? null : kind == LandformMemo.Kind.LANDFORMS ? chunk.landforms : chunk.surface;
      }
   }

   /** The chunk a thread is taking in, and the terrain it last worked a cell out with. */
   private static final class Row {
      private WeakReference<Object> terrain = new WeakReference<>(null);
      private int chunkX;
      private int chunkZ;
      private int next;
      private int[] landforms;
      private int[] surface;
   }

   /** Conquest's names are obfuscated: found by what they are, from the api class, which keeps its name. */
   private static final class Handles {
      /** The terrain's height levels. */
      private static final MethodHandle LEVELS;
      /** The levels' world height, by which a cell's height is multiplied. */
      private static final MethodHandle WORLD;
      private static final MethodHandle HEIGHT;
      private static final MethodHandle CLASSIFY;

      static {
         MethodHandle levels = null;
         MethodHandle world = null;
         MethodHandle height = null;
         MethodHandle classify = null;
         try {
            Class<?> api = Class.forName("conquest.reterraforged.api.ConquestLandforms", false, TileColumns.class.getClassLoader());
            MethodHandles.Lookup lookup = MethodHandles.lookup();
            for (Method method : api.getDeclaredMethods()) {
               Class<?>[] types = method.getParameterTypes();
               if (method.getName().equals("classify") && types.length == 4 && method.getReturnType() == int.class) {
                  method.setAccessible(true);
                  classify = lookup.unreflect(method).asType(MethodType.methodType(int.class, Object.class, Object.class, int.class, int.class));
                  height = first(lookup, types[0], float.class).asType(MethodType.methodType(float.class, Object.class));
                  world = first(lookup, types[1], int.class).asType(MethodType.methodType(int.class, Object.class));
                  Object terrain = ROW.get().terrain.get();
                  levels = first(lookup, terrain.getClass(), types[1]).asType(MethodType.methodType(Object.class, Object.class));
               }
            }
         } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            classify = null;
            WorldgenAccelerator.LOG.info("WGA Conquest tile columns: not used with this Conquest ReTerraForged ({})", failure.toString());
         }

         LEVELS = levels;
         WORLD = world;
         HEIGHT = height;
         CLASSIFY = classify;
      }

      /** The class's first own field of the type. */
      private static MethodHandle first(MethodHandles.Lookup lookup, Class<?> in, Class<?> type) throws ReflectiveOperationException {
         for (Field field : in.getDeclaredFields()) {
            if (field.getType() == type && !Modifier.isStatic(field.getModifiers())) {
               field.setAccessible(true);
               return lookup.unreflectGetter(field);
            }
         }

         throw new NoSuchFieldException(type.getSimpleName() + " in " + in.getName());
      }
   }

   /** Conquest's terrain has worked out the cell at (x, z), climate included, before any erosion (ConquestTerrainMixin). */
   public static void cell(Object terrain, Object cell, float x, float z, boolean climate) {
      Row row = ROW.get();
      if (row.terrain.get() != terrain) {
         row.terrain = new WeakReference<>(terrain);
      }

      if (off || !climate) {
         return;
      }

      int blockX = (int)x;
      int blockZ = (int)z;
      int index = (blockZ & 15) << 4 | blockX & 15;
      if (index == 0) {
         row.chunkX = blockX >> 4;
         row.chunkZ = blockZ >> 4;
         row.next = 0;
         row.landforms = new int[256];
         row.surface = new int[256];
      } else if (index != row.next || blockX >> 4 != row.chunkX || blockZ >> 4 != row.chunkZ) {
         row.next = -1;
         return;
      }

      if (blockX != x || blockZ != z || Handles.CLASSIFY == null) {
         row.next = -1;
         return;
      }

      try {
         Object levels = (Object)Handles.LEVELS.invokeExact(terrain);
         float height = (float)Handles.HEIGHT.invokeExact(cell);
         int world = (int)Handles.WORLD.invokeExact(levels);
         int block = (int)Math.floor(height * world);
         row.landforms[index] = (int)Handles.CLASSIFY.invokeExact(cell, levels, blockX, blockZ) | Math.max(0, block + 64) << 8;
         row.surface[index] = (int)Math.floor(height * world * 256.0F);
      } catch (Throwable failure) {
         off = true;
         WorldgenAccelerator.LOG.warn("WGA Conquest tile columns off: {}", failure.toString());
         return;
      }

      if (++row.next == 256) {
         table(terrain).slots[Table.slot(row.chunkX, row.chunkZ)] = new Chunk(row.chunkX, row.chunkZ, row.landforms, row.surface);
         row.next = -1;
         CHUNKS.increment();
      }
   }

   private static Table table(Object terrain) {
      Known last = known;
      Table table = last.terrain.get() == terrain ? last.table.get() : null;
      if (table != null) {
         return table;
      }

      table = TABLES.computeIfAbsent(terrain, world -> new Table());
      known = new Known(new WeakReference<>(terrain), new WeakReference<>(table));
      return table;
   }

   /** The table of the terrain this thread last worked a cell out with: asked right after an api function did. */
   static Table justAsked() {
      Object terrain = ROW.get().terrain.get();
      return terrain == null || off ? null : table(terrain);
   }

   static boolean on() {
      return !off;
   }

   /** An answer compared with the api function's own; returns that one. */
   static int verify(LandformMemo.Kind kind, int kept, int real, int x, int z) {
      CHECKED.increment();
      if (kept != real && !off) {
         off = true;
         WorldgenAccelerator.LOG.warn("WGA Conquest tile columns off: {} at {}, {} was {} in the tile and is {} by Conquest's own function (they differ)", kind.label, x, z, kept, real);
      }

      return real;
   }

   public static String summary() {
      return String.format(Locale.ROOT, "WGA Conquest tile columns: %,d chunks noted from tiles, checked %,d: %s", CHUNKS.sum(), CHECKED.sum(), off ? "DIFFER (off)" : "IDENTICAL");
   }
}
