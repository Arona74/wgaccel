package com.wgaccel.gpu;

import java.util.List;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Natural Philosophy's surface conditions that read the chunk while the column loop changes it (MIT; its
 * NPSurfaceConditions and ContextMixin), in the production surface source of {@link SurfaceCodegen}:
 * <ul>
 * <li>cliff and flat_liquid keep their first answer for the whole column, and it depends on the block that asked: the
 * last launch of surfaceFloors finds the column's first block to ask, from the top down;
 * <li>cave_depth and cliff read OCEAN_FLOOR_WG, which drops when a rule puts something that does not block motion
 * (water, powder snow) at a column's top. The kernel surfaceFloors works each column's height after its rules out
 * first. It needs those of the columns before it (north and west), so it runs in rounds until none changes; a chunk
 * still changing in the last round gets its surface on the CPU (special's bit 1).
 * </ul>
 * columnDepth holds, after the surface depths: at 256 the heights before the surface, at 512 and 768 those of the
 * rounds, the last at 512; at 1024 the column's answered conditions.
 */
final class NaturalPhilosophy {
   /** Rounds of surfaceFloors after round 0 (even: the last one's heights are at 512). */
   static final int ROUNDS = 4;
   /** The launches of surfaceFloors: round 0, the rounds, then the column's answers. */
   static final int LAUNCHES = ROUNDS + 2;
   /** In special: the column was still changing in the last round (with the bit that leaves the chunk to the CPU). */
   static final int UNSETTLED = 1 << 30 | 1;
   /** Ints per chunk in columnDepth. */
   static final int DEPTH_INTS = 1280;

   private static final String FIELDS = """
          const unsigned char* npKinds;
          const int* npFloor;
          // Where in npFloor the heights after the surface are.
          int npAt;
          int npT;
          int npMinY;
          int npHeight;
          // The column's own OCEAN_FLOOR_WG height when the block is asked.
          int npOwn;
          // WORLD_SURFACE_WG the same here and in the four columns beside.
          int npFlat;
          // The conditions answered in this column (1 cliff, 2 flat_liquid), and those that hold (4, 8). In a buffer (the
          // block's own place in out), so no context holds the address of a local array.
          short* npLazy;
      """;

   private static final String HELPERS = """
      // 0 air, 1 fluid, 2 and more solid.
      __device__ int np_kind(const SCtx& c, int t, int y) {
          return y < c.npMinY || y >= c.npMinY + c.npHeight ? 0 : c.npKinds[(y - c.npMinY) * 256 + t] & 3;
      }
      // CaveDepthCondition.test.
      __device__ __noinline__ bool np_cave(const SCtx& c, int depth) {
          int floorY = c.npOwn;
          if (c.stoneAbove >= floorY - c.y + 1) return false;
          if (floorY - depth <= c.y) return false;
          int current = floorY - c.y + c.stoneAbove;
          if (current < 12) return true;
          // The last solid block at or above this one with none under it, that the loop has shown the context.
          int last = 2147483647;
          for (int y = c.y; y < c.npMinY + c.npHeight; y++) {
              int k = np_kind(c, c.npT, y);
              if ((k == 2 || k == 3 && NP_ANY_SOLID) && np_kind(c, c.npT, y - 1) < 2) {
                  last = y;
                  break;
              }
          }
          if ((int)((unsigned int)last - (unsigned int)(c.y + c.stoneAbove)) < current * 3 / 4) return true;
          int level = c.y + c.stoneAbove - 2;
          int lx = c.npT >> 4;
          int lz = c.npT & 15;
          return np_kind(c, lx * 16 + max(lz - 1, 0), level) == 0 || np_kind(c, min(lx + 1, 15) * 16 + lz, level) == 0
              || np_kind(c, lx * 16 + min(lz + 1, 15), level) == 0 || np_kind(c, max(lx - 1, 0) * 16 + lz, level) == 0;
      }
      // CliffCondition.compute.
      __device__ __noinline__ bool np_cliff_first(const SCtx& c) {
          int t = c.npT;
          int lx = t >> 4;
          int lz = t & 15;
          int north = lz > 0 ? c.npFloor[c.npAt + t - 1] : c.npOwn;
          int west = lx > 0 ? c.npFloor[c.npAt + t - 16] : c.npOwn;
          int south = lz < 15 ? c.npFloor[256 + t + 1] : c.npOwn;
          int east = lx < 15 ? c.npFloor[256 + t + 16] : c.npOwn;
          int least = min(north, min(east, min(south, west)));
          int beside = least;
          if (lz > 0) beside = north;
          if (lx < 15) beside = max(beside, east);
          if (lz < 15) beside = max(beside, south);
          if (lx > 0) beside = max(beside, west);
          int y = c.y + c.stoneAbove - 1;
          int most = max(y, beside);
          if (!(most - least >= 3 || most > beside && most - least == 2)) return false;
          if (c.stoneBelow <= 3 && most - y < 2) return false;
          if (most - y > 11 && y - least > 1) return true;
          if (y + 2 < north && np_kind(c, lz > 0 ? t - 1 : t, y + 2) == 0) return false;
          if (y + 2 < east && np_kind(c, lx < 15 ? t + 16 : t, y + 2) == 0) return false;
          if (y + 2 < south && np_kind(c, lz < 15 ? t + 1 : t, y + 2) == 0) return false;
          if (y + 2 < west && np_kind(c, lx > 0 ? t - 16 : t, y + 2) == 0) return false;
          return true;
      }
      __device__ bool np_cliff(const SCtx& c) {
          int known = c.npLazy[0];
          if ((known & 1) == 0) {
              known |= np_cliff_first(c) ? 5 : 1;
              c.npLazy[0] = (short)known;
          }
          return (known & 4) != 0;
      }
      // FlatLiquidCondition.compute.
      __device__ bool np_flat_liquid(const SCtx& c) {
          int known = c.npLazy[0];
          if ((known & 2) == 0) {
              known |= 2;
              int lx = c.npT >> 4;
              int lz = c.npT & 15;
              if (c.npFlat != 0 && np_kind(c, c.npT, c.y - 1) >= 2 && (lx > 0 && lx < 15 && lz > 0 && lz < 15 || c.y <= 63)) known |= 8;
              c.npLazy[0] = (short)known;
          }
          return (known & 8) != 0;
      }
      """;

   private static final String WALK = """
      // The rules' answer at another block of c's column, its height as own says.
      __device__ __noinline__ int np_rule(const SCtx& base, const SxData& sx, int y, int own, const int* above, const int* below, const int* water,
                                          const int* special, const int* grid, const int* g, long long zoomSeed, const float* temperature, const int* modifier) {
          SCtx c = base;
          int ly = y - c.npMinY;
          int i = ly * 256 + c.npT;
          int flags = special[c.npT] >> 1;
          c.y = y;
          c.npOwn = own;
          c.stoneAbove = above[i];
          c.stoneBelow = below[i];
          c.water = water[i];
      NP_FLAGS
          c.biome = bm_biome(grid, g, zoomSeed, c.x, y, c.z);
          c.cold = c.biome >= 0 ? bm_cold(sx, temperature, modifier, c.biome, c.x, y, c.z) : 0;
          return NP_ROOT(c);
      }
      """;

   /** The rule's own badlands flag and the loop's shortcut (such a block is not asked), as surfaceBlocks has them from FreeTerraForged 1.0.0062 on. */
   private static final String FLAGS_62 = """
          if (sf60_fast(flags & 1, y, c.stoneAbove, c.stoneBelow)) return -1;
          c.fastFlags = (flags & 2) != 0 && ly >= flags >> 2 ? 0 : 1;
      """;

   private static final String COLUMN = """
             c.npKinds = kinds;
             c.npFloor = columnDepth;
             c.npT = t;
             c.npMinY = minY;
             c.npHeight = height;
             {
                 int here = sf_height(heights[t]);
                 c.npFlat = heightNorth == here && heightSouth == here && heightWest == here && heightEast == here ? 1 : 0;
             }
             c.npLazy = NP_LAZY;
             c.npLazy[0] = 0;
      """;

   private static final String ANSWER = """
             c.npAt = 512;
             c.npOwn = max(columnDepth[512 + t], y);
             int answered = columnDepth[1024 + t] & 15;
             c.npLazy[0] = (short)answered;
             int r = NP_ROOT(c);
             // Asked under the preliminary surface and by nothing over it (no rule of the mod's does): a block that does
             // not exist, which leaves the chunk to the CPU. Looking for the first to ask from here took so long in a
             // full batch that the driver reset the card.
             if ((c.npLazy[0] & 3) != (answered & 3) && y < c.minSurface) r = 32767;
      """;

   private static final String FLOORS = """
             int first = min(sf_height(heights[t]), minY + height - 1);
             while (first >= minY && (kinds[(first - minY) * 256 + t] & 3) < 2) first--;
             if (round == 0) {
                 int y0 = min(sf_height_before(heights[t]), first);
                 while (y0 >= minY && (kinds[(y0 - minY) * 256 + t] & 3) < 2) y0--;
                 columnDepth[256 + t] = y0;
                 columnDepth[512 + t] = first;
                 return;
             }
             if (round > NP_ROUNDS) {
                 // cliff's and flat_liquid's answers for the column: those of the first block that asks, from the top down.
                 c.npAt = 512;
                 int last = max(c.minSurface, minY);
                 for (int y1 = min(sf_height(heights[t]), minY + height - 1); y1 >= last && (c.npLazy[0] & 3) != 3; y1--) {
                     if (above[(y1 - minY) * 256 + t] != 0) {
                         np_rule(c, sx, y1, max(columnDepth[512 + t], y1), above, below, water, special, grid, g, zoomSeed, temperature, modifier);
                     }
                 }
                 return;
             }
             c.npAt = (round & 1) != 0 ? 512 : 768;
             int left = first;
             for (; left >= minY; left--) {
                 int k = kinds[(left - minY) * 256 + t] & 3;
                 if (k < 2) continue;
                 if (k == 3) break;
                 int r = np_rule(c, sx, left, left, above, below, water, special, grid, g, zoomSeed, temperature, modifier);
                 if (!sf_in(r, np_open, NP_WORDS)) break;
             }
             columnDepth[(round & 1) != 0 ? 768 + t : 512 + t] = left;
             if (round == NP_ROUNDS && columnDepth[c.npAt + t] != left) special[t] |= NP_UNSETTLED;
         }
      """;

   private NaturalPhilosophy() {
   }

   /**
    * The finished production source with the above in it. states: by code, the block states the rules give; anySolid: the
    * loop shows the context every solid block (FreeTerraForged's), not only the default block's (the game's); flags62: the
    * tree is FreeTerraForged's with its loop's shortcut.
    */
   static String live(String source, String root, List<BlockState> states, boolean anySolid, boolean flags62) {
      int words = Math.max(1, (states.size() + 31) / 32);
      int[] open = new int[words];
      for (int i = 0; i < states.size(); i++) {
         if (states.get(i) != null && !states.get(i).blocksMotion()) {
            open[i >> 5] |= 1 << (i & 31);
         }
      }

      StringBuilder table = new StringBuilder("__device__ const unsigned int np_open[").append(words).append("] = {");
      for (int i = 0; i < words; i++) {
         table.append(i == 0 ? "" : ", ").append(Integer.toUnsignedString(open[i])).append('u');
      }

      source = before(source, "    double secondary;\n    const float* strataDepth;\n", FIELDS);
      source = before(source, "// FreeTerraForged's StrataRule.Source.tryApply:", table.append("};\n") + HELPERS.replace("NP_ANY_SOLID", anySolid ? "true" : "false"));
      String entry = "extern \"C\" __global__ void surfaceBlocks(";
      int at = once(source, entry);
      String answer = "int r = " + root + "(c);";
      int ruleAt = once(source, answer);
      String blocks = source.substring(at, ruleAt);
      // surfaceFloors: surfaceBlocks' own set-up of a column, once per column.
      String columnFrom = "int lx = t / 16;";
      int setUp = once(blocks, columnFrom);
      String header = replaced(replaced(replaced(blocks.substring(0, blocks.indexOf('{')), "surfaceBlocks(", "surfaceFloors(int round, "), "const int* columnDepth", "int* columnDepth"),
         "const int* special, short* out", "int* special");
      String floors = header + "{\n    int t = blockIdx.x * blockDim.x + threadIdx.x;\n    if (t >= 256) return;\n    int ly = 0;\n    int i = t;\n    int stone = 1;\n    int ruleBad = 1;\n"
         + blocks.substring(setUp) + "\n" + COLUMN.replace("NP_LAZY", "(short*)(columnDepth + 1024 + t)") + FLOORS.replace("NP_WORDS", Integer.toString(words)).replace("NP_ROUNDS", Integer.toString(ROUNDS)).replace("NP_UNSETTLED", Integer.toString(UNSETTLED));
      String walk = WALK.replace("NP_ROOT", root).replace("NP_FLAGS\n", flags62 ? FLAGS_62 : "    c.fastFlags = flags;\n");
      return source.substring(0, at) + walk + floors + blocks + "\n" + COLUMN.replace("NP_LAZY", "out + i") + ANSWER.replace("NP_ROOT", root) + source.substring(ruleAt + answer.length());
   }

   private static int once(String source, String text) {
      int at = source.indexOf(text);
      if (at < 0 || source.indexOf(text, at + 1) >= 0) {
         throw new IllegalStateException("the surface source does not have \"" + text.strip() + "\" once");
      }

      return at;
   }

   private static String before(String source, String mark, String text) {
      int at = once(source, mark);
      return source.substring(0, at) + text + source.substring(at);
   }

   private static String replaced(String source, String from, String to) {
      once(source, from);
      return source.replace(from, to);
   }
}
