package com.wgaccel.client;

import com.wgaccel.WorldgenAccelerator;
import com.wgaccel.gen.LodView;
import com.wgaccel.gen.VoxyAuto;
import java.nio.ByteBuffer;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL45;
import org.lwjgl.system.MemoryUtil;

/**
 * The LOD view ({@link LodView}) in Voxy's terrain shader. Voxy's quads3.vert hands each fragment its position (wgaLocal,
 * relative to Voxy's base section) and quads.frag tints its colour by the chunk's code, read from an R8UI texture of
 * size x size chunks around the player (unit {@link #UNIT}) whose origin and size come in the uniform wgaView (x: on).
 * The shaders are patched once, when Voxy builds them; off, the uniform's x is 0 and the shader only tests it.
 *
 * <p>The codes are painted from the integrated server's generator on a thread of their own, at most once a second while
 * the view is on, and uploaded here (Voxy's render thread, just before it draws).
 */
public final class LodViewRender {
   /** A texture unit Voxy leaves alone (it uses 0-2). */
   private static final int UNIT = 14;
   private static final long REPAINT_NANOS = 1_000_000_000L;

   private static final String VERTEX_DECLARE = "layout(location = 13) out vec3 wgaLocal;\n";
   private static final String VERTEX_SET = "\n    wgaLocal = quad.basePoint + swizzelDataAxis(quad.axis, vec3(quad.quadSizeAddin * (vec2((cornerId >> 1) & 1u, cornerId & 1u) * quad.lodScale), 0.0));";

   private static final String FRAGMENT_DECLARE = """
      #ifndef PATCHED_SHADER
      layout(location = 13) in vec3 wgaLocal;
      uniform ivec4 wgaView;
      uniform vec4 wgaVoxy;
      uniform vec4 wgaHaze = vec4(0.0);
      uniform vec4 wgaAir = vec4(0.0);
      uniform vec2 wgaEven = vec2(0.0, 540.0);
      layout(binding = 14) uniform usampler2D wgaCodes;
      vec2 wgaFoot = vec2(1.0);
      vec3 wgaFoot3 = vec3(1.0);

      float wgaCross(vec2 a, vec2 b) {
          return abs(a.x * b.y - b.x * a.y);
      }

      // Voxy's own test (hierarchical/screenspace.glsl): the screen area of a node's cube, its 3 front and 3 back faces
      // halved; a node with more than minSSS (wgaVoxy.x) is split into its children.
      float wgaNodeArea(ivec3 node, int level) {
          vec3 base = vec3(((node << level) - baseSectionPos) << 5);
          vec4 p000 = MVP * vec4(base, 1.0);
          mat3x4 axis = mat3x4(MVP) * float(32 << level);
          vec4 p100 = axis[0] + p000;
          vec4 p001 = axis[2] + p000;
          vec4 p101 = axis[2] + p100;
          vec4 p010 = axis[1] + p000;
          vec4 p110 = axis[1] + p100;
          vec4 p011 = axis[1] + p001;
          vec4 p111 = axis[1] + p101;
          vec2 s000 = p000.xy / p000.w * 0.5;
          vec2 s100 = p100.xy / p100.w * 0.5;
          vec2 s001 = p001.xy / p001.w * 0.5;
          vec2 s101 = p101.xy / p101.w * 0.5;
          vec2 s010 = p010.xy / p010.w * 0.5;
          vec2 s110 = p110.xy / p110.w * 0.5;
          vec2 s011 = p011.xy / p011.w * 0.5;
          vec2 s111 = p111.xy / p111.w * 0.5;
          float area = wgaCross(s100 - s000, s010 - s000) + wgaCross(s100 - s000, s001 - s000) + wgaCross(s001 - s000, s010 - s000);
          area += wgaCross(s011 - s111, s101 - s111) + wgaCross(s011 - s111, s110 - s111) + wgaCross(s110 - s111, s101 - s111);
          return area * 0.5;
      }

      // The level Voxy aims at for a 32-block section (from the level 4 roots down), whether or not it has it yet.
      int wgaLevel(ivec3 section) {
          int level = 4;
          while (level > 0 && wgaNodeArea(section >> level, level) > wgaVoxy.x) {
              level--;
          }
          return level;
      }

      // On the edge of this fragment's node (at its level), facing a node Voxy draws at another level.
      bool wgaLevelEdge() {
          ivec3 section = baseSectionPos + ivec3(floor(wgaLocal / 32.0));
          int level = wgaLevel(section);
          ivec3 node = section >> level;
          vec3 q = wgaLocal - vec3(((node << level) - baseSectionPos) << 5);
          float size = float(32 << level);
          vec3 w = max(wgaFoot3, vec3(0.001)) * 2.0;
          for (int a = 0; a < 3; a++) {
              int side = q[a] < w[a] ? -1 : (size - q[a] < w[a] ? 1 : 0);
              if (side != 0) {
                  ivec3 next = node;
                  next[a] += side;
                  if (wgaLevel(next << level) != level) {
                      return true;
                  }
              }
          }
          return false;
      }

      vec2 wgaPos() {
          return wgaLocal.xz + vec2((baseSectionPos.xz << 5) - wgaView.yz);
      }

      uint wgaCode(ivec2 c) {
          if (any(lessThan(c, ivec2(0))) || any(greaterThanEqual(c, ivec2(wgaView.w)))) {
              return 0u;
          }
          return texelFetch(wgaCodes, c, 0).r;
      }

      vec3 wgaColour(uint kind) {
          const vec3 colours[14] = vec3[14](
              vec3(1.0), vec3(1.0), vec3(0.55, 0.8, 1.0), vec3(0.15, 0.95, 0.95), vec3(1.0),
              vec3(0.1, 0.85, 0.2), vec3(0.65, 1.0, 0.1), vec3(1.0, 0.92, 0.1), vec3(1.0, 0.55, 0.05), vec3(0.95, 0.12, 0.1),
              vec3(0.95, 0.2, 0.8), vec3(0.6, 0.2, 0.95), vec3(0.2, 0.35, 1.0), vec3(0.3, 0.3, 0.35));
          return colours[min(kind, 13u)];
      }

      float wgaTile(uint kind) {
          if (kind >= 5u && kind <= 9u) {
              return 8.0 * 16.0;
          }
          if (kind >= 10u && kind <= 13u) {
              return 7.0 * float(1u << (kind - 9u)) * 16.0;
          }
          return 0.0;
      }

      // voxyHaze: the light lost on the way here and the sky's light scattered into it, blue first; the air thins with
      // height. wgaHaze: the sky's colour, the loss per block (0: off); wgaAir: where it starts, the camera's height
      // over the sea, the height over which the air thins.
      vec4 wgaHazed(vec4 colour) {
          if (wgaHaze.a <= 0.0) {
              return colour;
          }
          vec3 way = wgaLocal - cameraSubPos;
          float rise = way.y / wgaAir.z;
          float air = exp(-max(wgaAir.y, 0.0) / wgaAir.z) * (abs(rise) < 0.001 ? 1.0 : (1.0 - exp(-rise)) / rise);
          float blocks = max(0.0, length(way) - wgaAir.x) * min(air, 1.0);
          vec3 kept = exp(-blocks * wgaHaze.a * vec3(0.6, 0.85, 1.25));
          #ifdef TRANSLUCENT
          // Water as solid as the air before it: at the land's edge there is nothing behind it but Voxy's black.
          colour.a = mix(1.0, colour.a, kept.g);
          #endif
          return vec4(mix(wgaHaze.rgb, colour.rgb, kept), colour.a);
      }

      // voxySmooth: block sides, darker than tops, and corners make stripes and rings on far slopes. Both go with distance:
      // from where a block is 6 pixels (130 blocks away at 1080p), gone where it is 2 (390). wgaEven: how much, half the
      // screen's height in pixels.
      float wgaEvenness() {
          // A block's pixels one block away, the zoom in it.
          float block = length(vec3(MVP[0][1], MVP[1][1], MVP[2][1])) * wgaEven.y;
          return wgaEven.x * clamp(log2(6.0 * length(wgaLocal - cameraSubPos) / block) / 1.585, 0.0, 1.0);
      }

      // A number from 0 to 1 for the voxel (a block, or 2 to 16 far away), the same wherever it is seen from.
      float wgaOfVoxel(uint level) {
          uvec3 b = uvec3((ivec3(floor(wgaLocal + 0.013)) + (baseSectionPos << 5)) >> int(level));
          uint h = b.x * 73856093u ^ b.y * 19349663u ^ b.z * 83492791u;
          h = (h ^ (h >> 15)) * 2246822519u;
          return float((h ^ (h >> 13)) & 1023u) / 1024.0;
      }

      // Voxy darkens corners (ssao.comp, by a third at most) by comparing depths half a block apart. From some 2,500 blocks
      // away the depth is not that exact: pixels of the far land go dark and light again as the view moves, and darkened land
      // shows through the haze. Those corners are under a pixel from 400 blocks on: the mark asking for them (bit 6 of alpha)
      // goes from 500 to 1,000 blocks away, voxel by voxel, so there is no line, and none is left past that.
      vec4 wgaFarShade(vec4 colour) {
      #ifndef TRANSLUCENT
          uint mark = uint(colour.a * 255.0 + 0.5);
          if ((mark & 64u) != 0u) {
              float gone = max((length(wgaLocal - cameraSubPos) - 500.0) / 500.0, wgaEven.x > 0.0 ? wgaEvenness() : 0.0);
              if (gone > wgaOfVoxel((mark >> 3) & 7u)) {
                  colour.a = float(mark & ~64u) / 255.0;
              }
          }
      #endif
          return colour;
      }

      // Voxy's smallest textures are 2 x 2 colours a block side (the game's go down to one): a block a few pixels wide keeps
      // a pattern about a pixel wide, which beats with the screen's pixels: stripes and wavy rings that change with every
      // move of the view. The side's mean colour takes over as a block gets from 5 pixels to 2.5. foot: blocks a pixel covers.
      vec3 wgaFlat(vec3 colour, float foot) {
          float flatness = clamp(log2(max(foot, 0.001) * 5.0), 0.0, 1.0);
          if (flatness <= 0.0) {
              return colour;
          }
          vec2 base = getBaseUV();
          vec2 side = 1.0 / (vec2(3.0, 2.0) * 256.0);
          vec4 sum = vec4(0.0);
          for (int i = 0; i < 4; i++) {
              vec4 part = textureLod(blockModelAtlas, base + side * (vec2(i & 1, i >> 1) * 0.5 + 0.25), 3.0);
              // What is see-through hardly counts.
              float weight = max(part.a, 0.02);
              sum += vec4(part.rgb * weight, weight);
          }
          return mix(colour, sum.rgb / sum.a, flatness);
      }

      #ifndef Z_AXIS_FACE_TINT
      #define Z_AXIS_FACE_TINT 0.8
      #endif
      #ifndef X_AXIS_FACE_TINT
      #define X_AXIS_FACE_TINT 0.6
      #endif
      vec4 wgaEvened(vec4 colour) {
      #ifndef TRANSLUCENT
          uint axis = getFace() >> 1;
          if (wgaEven.x > 0.0 && axis != 0u && (uint(colour.a * 255.0 + 0.5) & 64u) != 0u) {
              float shade = axis == 1u ? float(Z_AXIS_FACE_TINT) : float(X_AXIS_FACE_TINT);
              colour.rgb *= mix(shade, max(shade, 1.0), wgaEvenness()) / max(shade, 0.01);
          }
      #endif
          return colour;
      }

      vec4 wgaTint(vec4 colour) {
          if (wgaView.x == 0) {
              return wgaHazed(colour);
          }
          vec2 p = wgaPos();
          vec2 w = max(wgaFoot, vec2(0.001));
          ivec2 c = ivec2(floor(p / 16.0));
          uint code = wgaCode(c);
          uint kind = code & 15u;
          vec3 rgb = colour.rgb;
          if (kind != 0u) {
              float lum = dot(rgb, vec3(0.299, 0.587, 0.114));
              rgb = mix(rgb, wgaColour(kind) * (0.35 + 0.9 * lum), kind == 1u ? 0.8 : 0.7);
              float foot = max(w.x, w.y);
              if ((code & 128u) != 0u) {
                  float period = max(8.0, exp2(ceil(log2(foot * 6.0))));
                  if (fract((p.x + p.y) / period) < 0.5) {
                      rgb *= 0.55;
                  }
              }
              float tile = wgaTile(kind);
              if (tile > 0.0 && foot * 6.0 < tile) {
                  vec2 f = p - tile * floor(p / tile);
                  vec2 d = min(f, vec2(tile) - f);
                  if (any(lessThan(d, w * 1.2))) {
                      rgb *= 0.35;
                  }
              }
          }
          vec2 f = p - 16.0 * floor(p / 16.0);
          int sx = f.x < w.x * 1.5 ? -1 : (16.0 - f.x < w.x * 1.5 ? 1 : 0);
          int sz = f.y < w.y * 1.5 ? -1 : (16.0 - f.y < w.y * 1.5 ? 1 : 0);
          if (sx != 0 && wgaCode(c + ivec2(sx, 0)) != code || sz != 0 && wgaCode(c + ivec2(0, sz)) != code) {
              rgb = vec3(1.0);
          }
          if (wgaVoxy.x > 0.0 && wgaLevelEdge()) {
              rgb = vec3(1.0, 0.0, 0.0);
          }
          return vec4(rgb, colour.a);
      }
      #endif

      void main() {
      #ifndef PATCHED_SHADER
          wgaFoot = fwidth(wgaPos());
          wgaFoot3 = fwidth(wgaLocal);
      #endif
      """;

   private static volatile boolean vertexPatched;
   private static volatile boolean fragmentPatched;

   /** Painted codes waiting for the render thread. */
   private record Painted(int ox, int oz, int size, byte[] codes) {
   }

   private static volatile Painted painted;
   private static volatile boolean painting;
   private static long lastPaint;
   private static int texture;
   private static int textureSize;
   private static int originX;
   private static int originZ;
   private static ByteBuffer upload;
   private static java.lang.reflect.Field voxyConfig;
   private static java.lang.reflect.Field subDivision;
   private static boolean voxyConfigFailed;

   private LodViewRender() {
   }

   /** Voxy's ShaderLoader.parse result for id, patched (null: not one of ours, or its text is not the one expected). */
   public static String patch(String id, String source) {
      if (source == null) {
         return null;
      }

      if (id.equals("voxy:lod/gl46/quads3.vert")) {
         // Without the line's indentation: Roxy's fog (0.5.0 and later) writes this line and quads.frag's again, unindented.
         String anchor = "interData = quad.attributeData;";
         String main = "\nvoid main() {";
         if (once(source, anchor) && once(source, main)) {
            vertexPatched = true;
            said();
            String patched = source.replace(anchor, VERTEX_SET.substring(1) + "\n" + anchor).replace(main, "\n" + VERTEX_DECLARE + "void main() {");
            return curved(seaLevelled(patched), anchor, BEND, "\nvoid main() {");
         }

         WorldgenAccelerator.LOG.warn("WGA LOD view: Voxy's {} is not the one expected; the LOD view is off", id);
         return null;
      }

      if (id.equals("voxy:lod/gl46/quads.frag")) {
         String anchor = "outColour = colour;";
         String main = "\nvoid main() {\n";
         if (once(source, anchor) && once(source, main)) {
            fragmentPatched = true;
            said();
            String sample = "\n        colour = textureGrad(blockModelAtlas, texPos, dx, dy);\n";
            String flat = source;
            if (once(source, sample)) {
               flat = source.replace(sample, sample + "        #ifndef PATCHED_SHADER\n        colour.rgb = wgaFlat(colour.rgb, max(length(dFdx(uv)), length(dFdy(uv))));\n        #endif\n");
            } else {
               WorldgenAccelerator.LOG.warn("WGA Voxy LODs: Voxy's {} is not the one expected; its textures may make waves far away", id);
            }

            return flat.replace(anchor, "outColour = wgaFarShade(wgaTint(wgaEvened(colour)));").replace(main, "\n" + FRAGMENT_DECLARE);
         }

         WorldgenAccelerator.LOG.warn("WGA LOD view: Voxy's {} is not the one expected; the LOD view is off", id);
         return null;
      }

      // The curve (voxyCurvature) for what Voxy hides or not too: its sections' boxes and its tree's nodes.
      if (id.equals("voxy:lod/gl46/cull/raster.vert")) {
         String anchor = "    //Bring closer to camera";
         return curved(source, anchor, "    gl_Position += MVP * vec4(0.0, -wgaDrop((vec3(pos)+offset*(1<<detail)).xz - cameraSubPos.xz), 0.0, 0.0);\n", "\nvoid main() {");
      }

      if (id.equals("voxy:lod/hierarchical/traversal_dev.comp")) {
         String anchor = "    _frustumCulled = outsideFrustum(";
         return curved(source, anchor, "    basePos.y -= wgaDrop(basePos.xz + float(16<<node.lodLevel));\n", "\nvoid setupScreenspace(in UnpackedNode node) {");
      }

      return null;
   }

   /**
    * voxyCurvature: the source with bend put before anchor, and the drop (blocks, from the way to the camera) declared before
    * function. Nothing within the game's own render distance, whose chunks stay flat. Written into the shader as Voxy builds
    * it: reloading the renderer (F3+A, a new render distance) takes the new values. Neo-Voxy, which has its own, is left.
    */
   private static String curved(String source, String anchor, String bend, String function) {
      int percent = com.wgaccel.Config.VOXY_CURVATURE.get();
      if (percent <= 0 || NEO) {
         return source;
      }

      return bent(source, anchor, bend, function, percent, net.minecraft.client.Minecraft.getInstance().options.getEffectiveRenderDistance() * 16.0);
   }

   private static String bent(String source, String anchor, String bend, String function, int percent, double from) {
      if (!once(source, anchor) || !once(source, function)) {
         WorldgenAccelerator.LOG.warn("WGA Voxy LODs: Voxy's shader is not the one expected; voxyCurvature cannot bend it");
         return source;
      }

      String drop = String.format(java.util.Locale.ROOT, "\nfloat wgaDrop(vec2 way) {\n    return max(0.0, dot(way, way) - %.1f) * %.12e;\n}\n",
         from * from, percent / 100.0 / (2.0 * EARTH_RADIUS));
      return source.replace(anchor, bend + anchor).replace(function, drop + function);
   }

   private static final String BEND = """
          #if defined(USE_NV_JANK) && defined(GL_NV_gpu_shader5)
          gl_Position += f16vec4(MVP * vec4(0.0, -wgaDrop(wgaLocal.xz - cameraSubPos.xz), 0.0, 0.0));
          #else
          gl_Position += MVP * vec4(0.0, -wgaDrop(wgaLocal.xz - cameraSubPos.xz), 0.0, 0.0);
          #endif
      """;
   private static final double EARTH_RADIUS = 6_371_000.0;
   /** Neo-Voxy bends its land itself (its own setting). */
   private static final boolean NEO = neo();

   private static boolean neo() {
      try {
         Class.forName("me.cortex.voxy.client.compat.LodPipelineHooks", false, LodViewRender.class.getClassLoader());
         return true;
      } catch (ClassNotFoundException | LinkageError plain) {
         return false;
      }
   }

   /**
    * Voxy draws a water voxel's top under the voxel's own: the sea is 0.9 blocks higher at its level 1 (2-block voxels) than
    * at level 0, and it draws no side between two water voxels, so along the seam (our rings' edge, a straight line) the sea
    * floor shows through the gap. Here the sea's top is where the game has it at every level. Neo-Voxy sees to it itself.
    */
   private static String seaLevelled(String source) {
      String corner = "    uint cornerId = gl_VertexID&3;";
      if (source.contains("resolveFluidTopIndentation")) {
         return source;
      }

      for (String needed : new String[]{"getLoDLevel(uvec2", "getLoDPosition(uvec2", "extractFaceIndentation(uint", "modelIsTranslucent(BlockModel",
         "quad.basePoint = ", "setupQuad(quad, quadData[uint(gl_VertexID)>>2], pos,"}) {
         if (!source.contains(needed) || !once(source, corner)) {
            WorldgenAccelerator.LOG.info("WGA LOD view: Voxy's sea is left as it draws it (its shader is not the one expected)");
            return source;
         }
      }

      return source.replace("\nvoid main() {", "\nuniform int wgaSea = -100000;\nvoid main() {").replace(corner, SEA_SET + corner);
   }

   private static final String SEA_SET = """
          {
              uint wgaLevel = getLoDLevel(pos);
              Quad wgaQuad = quadData[uint(gl_VertexID)>>2];
              if (wgaLevel > 0u && extractFace(wgaQuad) == 1u) {
                  BlockModel wgaModel = modelData[extractStateId(wgaQuad)];
                  float wgaInset = extractFaceIndentation(wgaModel.faceData[1]);
                  int wgaBase = (getLoDPosition(pos).y * 32 + int(extractPos(wgaQuad).y)) << wgaLevel;
                  int wgaSize = 1 << wgaLevel;
                  // A liquid's top (a little under its voxel's), the sea's highest block in this voxel.
                  if (modelIsTranslucent(wgaModel) && wgaInset > 0.0 && wgaInset < 0.25 && wgaSea >= wgaBase && wgaSea < wgaBase + wgaSize) {
                      quad.basePoint.y += float(wgaSea - wgaBase) + (1.0 - wgaInset) * float(1 - wgaSize);
                  }
              }
          }
      """;

   /** The y of the sea's highest block in the player's dimension. */
   private static int sea() {
      net.minecraft.client.Minecraft game = net.minecraft.client.Minecraft.getInstance();
      net.minecraft.client.multiplayer.ClientLevel level = game.level;
      if (level == null) {
         return -100000;
      }

      net.minecraft.client.server.IntegratedServer server = game.getSingleplayerServer();
      net.minecraft.server.level.ServerLevel own = server == null ? null : server.getLevel(level.dimension());
      return (own == null ? level.getSeaLevel() : own.getChunkSource().getGenerator().getSeaLevel()) - 1;
   }

   private static void said() {
      if (vertexPatched && fragmentPatched && !LodView.patched()) {
         LodView.patched(true);
         WorldgenAccelerator.LOG.info("WGA LOD view: Voxy's terrain shaders patched (/wgaccel lod view to show what made each LOD)");
      }
   }

   private static boolean once(String text, String part) {
      int at = text.indexOf(part);
      return at >= 0 && text.indexOf(part, at + 1) < 0;
   }

   /** From Voxy's renderer, its terrain program bound, before it draws: the view's uniform, texture and codes. */
   public static void bind() {
      if (!vertexPatched || !fragmentPatched) {
         return;
      }

      int program = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
      int sea = program == 0 ? -1 : GL20.glGetUniformLocation(program, "wgaSea");
      if (sea >= 0) {
         GL20.glUniform1i(sea, sea());
      }

      haze(program);
      int even = program == 0 ? -1 : GL20.glGetUniformLocation(program, "wgaEven");
      if (even >= 0) {
         GL20.glUniform2f(even, com.wgaccel.Config.VOXY_SMOOTH.get() / 100.0F,
            net.minecraft.client.Minecraft.getInstance().getWindow().getHeight() * 0.5F);
      }

      int location = program == 0 ? -1 : GL20.glGetUniformLocation(program, "wgaView");
      if (location < 0) {
         return;
      }

      if (!LodView.on()) {
         GL20.glUniform4i(location, 0, 0, 0, 0);
         return;
      }

      repaint();
      Painted ready = painted;
      if (ready != null) {
         painted = null;
         upload(ready);
      }

      if (texture == 0) {
         GL20.glUniform4i(location, 0, 0, 0, 0);
         return;
      }

      GL45.glBindTextureUnit(UNIT, texture);
      GL20.glUniform4i(location, 1, originX * 16, originZ * 16, textureSize);
      int voxy = GL20.glGetUniformLocation(program, "wgaVoxy");
      if (voxy >= 0) {
         GL20.glUniform4f(voxy, minScreenArea(), 0.0F, 0.0F, 0.0F);
      }
   }

   /** The height over which the air thins to about a third (the real one, 8,000 m, would never show in a world 300 to 1,000 high). */
   private static final float AIR_HEIGHT = 800.0F;

   /** voxyHaze's uniforms: off (0 loss) under water, in lava or powder snow, and where there is no sky. */
   private static void haze(int program) {
      int at = program == 0 ? -1 : GL20.glGetUniformLocation(program, "wgaHaze");
      if (at < 0) {
         return;
      }

      net.minecraft.client.Minecraft game = net.minecraft.client.Minecraft.getInstance();
      int chunks = com.wgaccel.Config.VOXY_HAZE.get();
      net.minecraft.client.Camera camera = game.gameRenderer.getMainCamera();
      float[] sky = chunks <= 0 || game.level == null || !game.level.dimensionType().hasSkyLight()
         || camera.getFluidInCamera() != net.minecraft.world.level.material.FogType.NONE ? null : ViewAngle.fogColour(game);
      if (sky == null) {
         GL20.glUniform4f(at, 0.0F, 0.0F, 0.0F, 0.0F);
         return;
      }

      // 2% of the contrast left at the distance set (the usual meaning of "visibility").
      GL20.glUniform4f(at, sky[0], sky[1], sky[2], 3.912F / (chunks * 16.0F));
      float from = game.options.getEffectiveRenderDistance() * 16.0F;
      GL20.glUniform4f(GL20.glGetUniformLocation(program, "wgaAir"), from, (float)ViewAngle.cameraY(camera) - sea(), AIR_HEIGHT, 0.0F);
   }

   /**
    * Voxy's minSSS as its traverser works it out (HierarchicalOcclusionTraverser.uploadUniform): subDivisionSize squared
    * over the viewport's pixels. 0 (no level edges) when its config cannot be read.
    */
   private static float minScreenArea() {
      if (voxyConfigFailed) {
         return 0.0F;
      }

      try {
         if (subDivision == null) {
            Class<?> config = Class.forName("me.cortex.voxy.client.config.VoxyConfig");
            voxyConfig = config.getField("CONFIG");
            subDivision = config.getField("subDivisionSize");
         }

         Object config = voxyConfig.get(null);
         if (config == null) {
            return 0.0F;
         }

         float size = subDivision.getFloat(config);
         int[] viewport = new int[4];
         GL11.glGetIntegerv(GL11.GL_VIEWPORT, viewport);
         return viewport[2] <= 0 || viewport[3] <= 0 ? 0.0F : size * size / ((float)viewport[2] * viewport[3]);
      } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
         if (!voxyConfigFailed) {
            voxyConfigFailed = true;
            WorldgenAccelerator.LOG.warn("WGA LOD view: Voxy's subDivisionSize could not be read; no detail level edges", failure);
         }

         subDivision = null;
         return 0.0F;
      }
   }

   /** At most once a second, the codes around the player painted again (off the render thread). */
   private static void repaint() {
      long now = System.nanoTime();
      if (painting || now - lastPaint < REPAINT_NANOS) {
         return;
      }

      net.minecraft.client.player.LocalPlayer player = net.minecraft.client.Minecraft.getInstance().player;
      if (player == null) {
         return;
      }

      lastPaint = now;
      int radius = VoxyAuto.viewRadius();
      if (radius <= 0) {
         return;
      }

      int size = Math.min(LodView.MAX_SIZE, Math.max(256, Integer.highestOneBit(2 * radius + 32 - 1) << 1));
      int ox = (player.getBlockX() >> 4) - size / 2;
      int oz = (player.getBlockZ() >> 4) - size / 2;
      painting = true;
      Thread thread = new Thread(() -> {
         try {
            byte[] codes = new byte[size * size];
            if (VoxyAuto.paintView(ox, oz, size, codes)) {
               painted = new Painted(ox, oz, size, codes);
            }
         } catch (RuntimeException failure) {
            WorldgenAccelerator.LOG.warn("WGA LOD view: the codes could not be painted", failure);
         } finally {
            painting = false;
         }
      }, "WGA LOD view");
      thread.setDaemon(true);
      thread.start();
   }

   private static void upload(Painted ready) {
      if (texture == 0 || textureSize != ready.size) {
         if (texture != 0) {
            GL11.glDeleteTextures(texture);
         }

         texture = GL45.glCreateTextures(GL11.GL_TEXTURE_2D);
         GL45.glTextureStorage2D(texture, 1, GL30.GL_R8UI, ready.size, ready.size);
         GL45.glTextureParameteri(texture, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
         GL45.glTextureParameteri(texture, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
         GL45.glTextureParameteri(texture, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
         GL45.glTextureParameteri(texture, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
         textureSize = ready.size;
         if (upload != null) {
            MemoryUtil.memFree(upload);
         }

         upload = MemoryUtil.memAlloc(ready.size * ready.size);
      }

      upload.clear();
      upload.put(ready.codes, 0, ready.size * ready.size).flip();
      // The game's unpack state left as it was.
      int buffer = GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING);
      int alignment = GL11.glGetInteger(GL11.GL_UNPACK_ALIGNMENT);
      int rowLength = GL11.glGetInteger(GL11.GL_UNPACK_ROW_LENGTH);
      int skipRows = GL11.glGetInteger(GL11.GL_UNPACK_SKIP_ROWS);
      int skipPixels = GL11.glGetInteger(GL11.GL_UNPACK_SKIP_PIXELS);
      GL30.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
      GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
      GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0);
      GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0);
      GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0);
      GL45.glTextureSubImage2D(texture, 0, 0, 0, ready.size, ready.size, GL30.GL_RED_INTEGER, GL11.GL_UNSIGNED_BYTE, upload);
      GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, alignment);
      GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, rowLength);
      GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, skipRows);
      GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, skipPixels);
      GL30.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, buffer);
      originX = ready.ox;
      originZ = ready.oz;
   }
}
