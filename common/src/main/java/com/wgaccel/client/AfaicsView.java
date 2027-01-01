package com.wgaccel.client;

import com.afaics.api.SurfaceTile;
import com.wgaccel.WorldgenAccelerator;
import com.wgaccel.gen.LodView;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL33;
import org.lwjgl.system.MemoryUtil;

/**
 * The LOD view ({@link LodView}) in AFAICS's far land. All of its programs, its own and those it makes of a shader pack's,
 * read their vertices with one function; the tint is added to the end of it, by what is drawn there: single blocks (real
 * chunks or ours), blocks of 2, or the surface, whose levels have a point every 4, 8, 16... blocks and take the colours of
 * those strides. Off, the shader only tests a uniform.
 *
 * <p>What the shader cannot know, whether a chunk is a real one and whether a tile is made in full yet, comes in a texture,
 * read from AFAICS's own lists twice a second while the view is on.
 */
public final class AfaicsView {
   private static final long REPAINT_NANOS = 500_000_000L;
   private static final long DRAWN_NANOS = 2_000_000_000L;
   /** Chunks a side of the texture's first part, by position, wrapped (further than AFAICS has single blocks). */
   private static final int CHUNKS = 512;
   /** Tiles a side a level has at most; the levels' squares stand side by side under the chunks. */
   private static final int TILES = 64;
   private static final int MOST_LEVELS = CHUNKS / TILES;
   private static final int HEIGHT = CHUNKS + TILES;
   private static final byte OURS = 1;
   private static final byte REAL = 2;
   private static final byte ROUGH = 1;
   private static final byte EXACT = 2;
   /** Chunk.REAL in AFAICS. */
   private static final int SOURCE_REAL = 2;
   /** From the last texture units; AFAICS has the last ten. */
   private static final int UNIT_FROM_END = 16;

   private static final String READ = "void afaicsRead() {\n    afaicsFlat();\n";
   private static final Pattern CELL = Pattern.compile("ivec3 first = \\(section\\.xyz \\* (\\d+) \\+");
   private static final String TINT = """
      // x: on; y: tiles a side of a level.
      uniform ivec2 wgaView;
      uniform usampler2D wgaCodes;
      void wgaTint() {
          if (wgaView.x == 0 || afaicsKind == 0) {
              return;
          }
          const vec3 strides[9] = vec3[9](
              vec3(0.1, 0.85, 0.2), vec3(0.65, 1.0, 0.1), vec3(1.0, 0.92, 0.1), vec3(1.0, 0.55, 0.05), vec3(0.95, 0.12, 0.1),
              vec3(0.95, 0.2, 0.8), vec3(0.6, 0.2, 0.95), vec3(0.2, 0.35, 1.0), vec3(0.3, 0.3, 0.35));
          vec3 colour;
          if (afaicsKind >= 3) {
              uvec2 face = texelFetch(afaicsFaces, gl_VertexID >> 2).rg;
              ivec4 section = texelFetch(afaicsSections, int(face.y >> 16));
              colour = strides[min(section.w, 1)];
              if (section.w == 0) {
                  ivec2 block = section.xz * WGACELL + ivec2(face.x & 31u, face.x >> 10 & 31u);
                  if (texelFetch(wgaCodes, block >> 4 & 511, 0).r == 2u) {
                      colour = vec3(1.0);
                  }
              }
          } else {
              ivec2 tile = afaicsNode.xy >> 5 & wgaView.y - 1;
              ivec2 corner = ivec2(afaicsPos.xz);
              ivec2 point = afaicsNode.xy + corner;
              colour = strides[clamp(afaicsNode.z + 2, 0, 8)];
              if (afaicsNode.z == 0 && texelFetch(wgaCodes, ivec2(tile.x, 512 + tile.y), 0).r != 2u && (point.x + point.y >> 2 & 1) == 0) {
                  colour *= 0.5;
              }
              if (corner.x == 0 || corner.y == 0 || corner.x == 32 || corner.y == 32) {
                  colour *= 0.35;
              }
          }
          float light = dot(afaicsShown.rgb, vec3(0.299, 0.587, 0.114));
          afaicsShown.rgb = mix(afaicsShown.rgb, colour * (0.35 + 0.9 * light), 0.7);
      }
      """;

   private static volatile boolean patched;
   private static boolean warned;
   private static long drawn;
   private static WeakReference<Object> surface = new WeakReference<>(null);
   private static WeakReference<Object> near = new WeakReference<>(null);
   /** The fields of AFAICS read here; null until asked for. */
   private static Fields fields;
   private static boolean fieldsFailed;
   private static volatile byte[] painted;
   private static volatile boolean painting;
   private static long lastPaint;
   private static int side = TILES;
   private static int levels;
   private static int texture;
   private static ByteBuffer upload;

   private record Fields(Field shown, Field side, Field levels, Field made, Field chunks) {
   }

   private AfaicsView() {
   }

   /** Whether AFAICS draws the far land now. The render thread's. */
   static boolean active() {
      return drawn != 0L && System.nanoTime() - drawn < DRAWN_NANOS;
   }

   /** Levels of its surface, the first a point every 4 blocks; 0: not known yet. */
   static int levels() {
      return levels;
   }

   /** The vertex stage with the tint, or null: not one of the far land's, or not as expected. */
   public static String patch(String vertex) {
      if (vertex == null || !vertex.contains("void afaicsRead()")) {
         return null;
      }

      Matcher cell = CELL.matcher(vertex);
      int at = vertex.indexOf(READ);
      if (at < 0 || vertex.indexOf(READ, at + 1) >= 0 || !cell.find()) {
         if (!warned) {
            warned = true;
            WorldgenAccelerator.LOG.warn("WGA LOD view: AFAICS's shader is not the one expected; the LOD view is off");
         }

         return null;
      }

      return vertex.substring(0, at) + TINT.replace("WGACELL", cell.group(1)) + READ + "    wgaTint();\n" + vertex.substring(at + READ.length());
   }

   /** A program made with the patched stage: its sampler gets its unit at once (two types of sampler on one unit are an error). */
   public static void linked(int program) {
      int before = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
      GL20.glUseProgram(program);
      GL20.glUniform1i(GL20.glGetUniformLocation(program, "wgaCodes"), unit());
      GL20.glUseProgram(before);
      patched = true;
      LodView.patched(true);
   }

   public static void notLinked(RuntimeException failure) {
      WorldgenAccelerator.LOG.warn("WGA LOD view: AFAICS's shader does not work with the view in it and is left as it is", failure);
   }

   private static int unit() {
      return GL11.glGetInteger(GL20.GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS) - UNIT_FROM_END;
   }

   /** Every frame, before the land is drawn. */
   public static void surface(Object shown) {
      drawn = System.nanoTime();
      if (surface.get() != shown) {
         surface = new WeakReference<>(shown);
         painted = null;
         lastPaint = 0L;
      }
   }

   public static void near(Object shown) {
      if (near.get() != shown) {
         near = new WeakReference<>(shown);
      }
   }

   /** The bound program is about to draw. */
   public static void bind(int program) {
      if (!patched) {
         return;
      }

      int at = GL20.glGetUniformLocation(program, "wgaView");
      if (at < 0) {
         return;
      }

      if (!LodView.on()) {
         GL20.glUniform2i(at, 0, side);
         return;
      }

      repaint();
      byte[] ready = painted;
      if (ready != null || texture == 0) {
         painted = null;
         upload(ready == null ? new byte[CHUNKS * HEIGHT] : ready);
      }

      GL20.glUniform2i(at, 1, side);
      int active = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
      int unit = unit();
      GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
      GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
      GL33.glBindSampler(unit, 0);
      GL13.glActiveTexture(active);
   }

   private static void repaint() {
      long now = System.nanoTime();
      Object land = surface.get();
      if (painting || fieldsFailed || land == null || lastPaint != 0L && now - lastPaint < REPAINT_NANOS) {
         return;
      }

      lastPaint = now;
      Object blocks = near.get();
      try {
         if (fields == null) {
            fields = fields(land.getClass(), blocks == null ? null : blocks.getClass());
         }

         side = Math.min(TILES, fields.side.getInt(land));
         levels = Math.min(MOST_LEVELS, fields.levels.getInt(land));
      } catch (ReflectiveOperationException | RuntimeException failure) {
         failed(failure);
         return;
      }

      Fields of = fields;
      int tiles = side;
      int all = levels;
      painting = true;
      Thread thread = new Thread(() -> {
         try {
            painted = paint(of, land, blocks, tiles, all);
         } catch (ReflectiveOperationException | RuntimeException failure) {
            failed(failure);
         } finally {
            painting = false;
         }
      }, "WGA LOD view");
      thread.setDaemon(true);
      thread.start();
   }

   private static void failed(Exception failure) {
      fieldsFailed = true;
      WorldgenAccelerator.LOG.warn("WGA LOD view: AFAICS's lists could not be read; real chunks and land made in full are not told apart", failure);
   }

   private static Fields fields(Class<?> surface, Class<?> near) throws ReflectiveOperationException {
      Field shown = open(surface, "shown");
      return new Fields(shown, open(surface, "side"), open(surface, "levels"), open(shown.getType().getComponentType(), "made"), near == null ? null : open(near, "chunks"));
   }

   private static Field open(Class<?> of, String name) throws ReflectiveOperationException {
      Field field = of.getDeclaredField(name);
      field.setAccessible(true);
      return field;
   }

   /** Off the render thread: a tile or chunk that changes meanwhile is right the next time. */
   private static byte[] paint(Fields of, Object surface, Object near, int side, int levels) throws ReflectiveOperationException {
      byte[] codes = new byte[CHUNKS * HEIGHT];
      Object[] shown = (Object[])of.shown.get(surface);
      for (int level = 0; level < levels; level++) {
         for (int z = 0; z < side; z++) {
            for (int x = 0; x < side; x++) {
               Object tile = shown[(level * side + z) * side + x];
               if (tile != null) {
                  codes[(CHUNKS + z) * CHUNKS + level * TILES + x] = ((SurfaceTile)of.made.get(tile)).exact ? EXACT : ROUGH;
               }
            }
         }
      }

      if (near != null && of.chunks != null) {
         Field source = null;
         for (Map.Entry<?, ?> entry : ((Map<?, ?>)of.chunks.get(near)).entrySet()) {
            if (source == null) {
               source = open(entry.getValue().getClass(), "source");
            }

            long key = (Long)entry.getKey();
            int x = (int)(key >> 32) & CHUNKS - 1;
            int z = (int)key & CHUNKS - 1;
            codes[z * CHUNKS + x] = source.getByte(entry.getValue()) == SOURCE_REAL ? REAL : OURS;
         }
      }

      return codes;
   }

   private static void upload(byte[] codes) {
      // The game's state left as it was.
      int bound = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
      int buffer = GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING);
      int alignment = GL11.glGetInteger(GL11.GL_UNPACK_ALIGNMENT);
      int rowLength = GL11.glGetInteger(GL11.GL_UNPACK_ROW_LENGTH);
      int skipRows = GL11.glGetInteger(GL11.GL_UNPACK_SKIP_ROWS);
      int skipPixels = GL11.glGetInteger(GL11.GL_UNPACK_SKIP_PIXELS);
      GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
      GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
      GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0);
      GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0);
      GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0);
      boolean made = texture == 0;
      if (made) {
         texture = GL11.glGenTextures();
         upload = MemoryUtil.memAlloc(codes.length);
      }

      upload.clear();
      upload.put(codes).flip();
      GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
      if (made) {
         GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
         GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
         GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, 0);
         GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_R8UI, CHUNKS, HEIGHT, 0, GL30.GL_RED_INTEGER, GL11.GL_UNSIGNED_BYTE, upload);
      } else {
         GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, CHUNKS, HEIGHT, GL30.GL_RED_INTEGER, GL11.GL_UNSIGNED_BYTE, upload);
      }

      GL11.glBindTexture(GL11.GL_TEXTURE_2D, bound);
      GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, alignment);
      GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, rowLength);
      GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, skipRows);
      GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, skipPixels);
      GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, buffer);
   }
}
