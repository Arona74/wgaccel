package com.wgaccel.gpu;

import com.wgaccel.platform.Mc;
import com.wgaccel.platform.Names;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.synth.NormalNoise;

/**
 * GPU step G3.2: the overworld's surface rule source (vanilla's SurfaceRules as FreeTerraForged builds them) as CUDA:
 * every rule node a {@code __device__ int rK(const SCtx& c)} giving a block state index or -1 (null, the next rule),
 * every condition a {@code bool qK(const SCtx& c)}, written as each kind's Java does it. The rule context's values
 * (stone depths, water height, surface depth and secondary, min surface level, the block's biome, steepness and
 * temperature, FreeTerraForged's strata layers for the column) are inputs; the conditions' lazy caches change no result,
 * as every condition is a pure function of them. Vanilla noises at (x, 0, z) and positional random draws are worked
 * out on the GPU. Reads nodes by reflection (kinds by class name).
 */
public final class SurfaceCodegen {
   private final StringBuilder code = new StringBuilder();
   private final Map<Object, String> rules = new IdentityHashMap<>();
   private final Map<Object, String> conditions = new IdentityHashMap<>();
   /** Functions and tables already written, by their text without the name: big mod mixes repeat about half of them, and drivers compile each copy. */
   private final Map<String, String> written = new java.util.HashMap<>();
   private final Map<BlockState, Integer> states = new IdentityHashMap<>();
   private final List<BlockState> stateList = new ArrayList<>();
   private final Map<String, Integer> kinds = new java.util.TreeMap<>();
   private final DensityCodegen noises = new DensityCodegen();
   private final RandomState random;
   private final WorldGenerationContext context;
   private final Registry<Biome> biomes;
   private final Object system;
   private int next;
   private String root;
   /**
    * FreeTerraForged's FastStrataSequenceRule (its 740a69e3 build, 23 Oct 2026): its surface wraps the rule tree, deep
    * stone short-cut to deepslate or straight to the strata, and its StrataRule gives no block (the stone stays) where its
    * layer is plain stone. Both followed here when FreeTerraForged has the class.
    */
   private final boolean fastStrata;
   /** The tree has the Still Life FTF bridge's surface_layer: the kernels work out each column's highest solid block. */
   private boolean solidTop;
   /**
    * FreeTerraForged 1.0.0014's FastStrataSequenceRule (72c60c35): deepslate only past 10 blocks of stone above and 4
    * below, the strata asked first there; strata straight past 20 above and 4 below, desert or not. Until then 2 / 1
    * and 5 (12 in deserts) / 3, deepslate as is. Same class and fields, so told by FreeTerraForged's version.
    */
   private final boolean strata14 = ftfAtLeast("1.0.0014");
   /** FreeTerraForged 1.0.0023's FastStrataSequenceRule: its deepslate zone down to 5 above the world's lowest y, not -59. */
   private final boolean strata23 = ftfAtLeast("1.0.0023");
   /**
    * FreeTerraForged 1.0.0060's surface loop and FastStrataSequenceRule ({@link #strata60Helpers}): badlands take the deepslate
    * shortcut too (20 blocks of stone above), and whether a block is in badlands is asked twice, by the loop (the biome at
    * the column's first solid block) and by the rule (the biome at the last block above that went through the base rules).
    */
   private final boolean strata60 = ftfAtLeast("1.0.0060");
   /** 1.0.0062: the rule's own flag, once set, stays set down the column (it was the last asked block's). */
   private static final boolean STRATA_62 = ftfAtLeast("1.0.0062");
   private boolean[] badlands60;
   /** The prepass's flags of the column's first stone's biome (2 badlands, 4 desert): its expression of fb, or none. */
   private String firstFlags = null;
   /** Early surfaceBlocks fast-path when root is FastStrataSequenceRule$Source (runs before steep/slope/biome lookup). */
   private String earlyStrataFastPath = null;

   private final ColumnConditions columns;
   /** Lithostitched's visitor that gives a density function this world's noises, made at its first sample_density. */
   private DensityFunction.Visitor densityWrapper;
   /** The tree has Natural Philosophy's conditions that read the chunk as the column loop leaves it ({@link NaturalPhilosophy}). */
   private boolean live;

   /** Whether the kernel surfaceFloors is in {@link #productionSource} and has to run before surfaceBlocks. */
   public boolean live() {
      return this.live;
   }

   /** The column conditions the tree reads (answered per column on the CPU, in minBase's high bits), null when none. */
   public ColumnConditions columns() {
      return this.columns.isEmpty() ? null : this.columns;
   }

   public SurfaceCodegen(RandomState random, WorldGenerationContext context, Registry<Biome> biomes, Object surfaceSystem) {
      this.random = random;
      this.context = context;
      this.biomes = biomes;
      this.system = surfaceSystem;
      this.columns = new ColumnConditions(random, context, biomes, surfaceSystem);
      boolean fast;
      try {
         Names.forName("etcodehome.freeterraforged.world.worldgen.surface.rule.FastStrataSequenceRule");
         Class<?> ftfRandom = Names.forName("etcodehome.freeterraforged.world.worldgen.FTFRandomState");
         fast = ftfRandom.isInstance(random) && Names.method(ftfRandom, "generatorContext").invoke(random) != null;
      } catch (ReflectiveOperationException | LinkageError absent) {
         fast = false;
      }

      this.fastStrata = fast;
   }

   /** Whether the installed FreeTerraForged is this version or later (false without one, or outside the game). */
   private static boolean ftfAtLeast(String version) {
      try {
         return com.wgaccel.platform.Platform.get().modAtLeast("freeterraforged", version);
      } catch (RuntimeException | LinkageError outsideTheGame) {
         return false;
      }
   }

   /** {@link #strata60Helpers}' sf60_fast, for the rule check's own record. */
   public static boolean fast60(boolean bad, int y, int above, int below, int bedrockY) {
      if (below > 0 && below <= 4) {
         return false;
      }

      return y <= 0 ? y > bedrockY && above > (bad ? 20 : 10) : !bad && y > 8 && above > 20;
   }

   /** By biome id, whether it is in badlands, for {@link #strata60}'s kernels (null: this tree does not ask for it). */
   public boolean[] badlands60() {
      return this.badlands60;
   }

   public int minGenY() {
      return this.context.getMinGenY();
   }

   /** Whether this FreeTerraForged wraps its surface rules in FastStrataSequenceRule (the tree to generate is then its optimize()). */
   public boolean fastStrata() {
      return this.fastStrata;
   }

   /** Generates the whole tree under the rule source; returns the root rule's function name. */
   public String generate(Object ruleSource) throws ReflectiveOperationException {
      if (this.fastStrata) {
         // FastStrataSequenceRule.tryApply's per-column flags, from the biome at the column's first rule call (its first
         // stone, top down): badlands (BiomeTags.IS_BADLANDS) and desert (Biomes.DESERT or a key path holding "desert").
         List<Object> badlands = new java.util.ArrayList<>();
         List<Object> deserts = new java.util.ArrayList<>();
         for (Map.Entry<ResourceKey<Biome>, Biome> entry : this.biomes.entrySet()) {
            net.minecraft.core.Holder<Biome> holder = Mc.holder(this.biomes, entry.getKey());
            if (holder.is(net.minecraft.tags.BiomeTags.IS_BADLANDS)) {
               badlands.add(entry.getKey());
            }

            if (holder.is(net.minecraft.world.level.biome.Biomes.DESERT) || Mc.path(entry.getKey()).contains("desert")) {
               deserts.add(entry.getKey());
            }
         }

         int words = Math.max(1, (this.biomes.size() + 31) / 32);
         this.firstFlags = String.format(Locale.ROOT, "(sf_in(fb, %s, %d) ? 2 : 0) | (sf_in(fb, %s, %d) ? 4 : 0)", this.maskTable(badlands), words,
            this.maskTable(deserts), words);
         if (this.strata60) {
            this.code.append(strata60Helpers(this.maskTable(badlands), words, this.context.getMinGenY() + 5));
            this.firstFlags = FLAGS_60;
            this.badlands60 = new boolean[words * 32];
            for (Object key : badlands) {
               @SuppressWarnings("unchecked")
               Biome biome = Mc.value(this.biomes, (ResourceKey<Biome>)key);
               if (biome != null) {
                  this.badlands60[this.biomes.getId(biome)] = true;
               }
            }
         }
      }

      this.root = this.rule(ruleSource);
      this.earlyStrataFastPath = this.buildEarlyStrataFastPath(ruleSource);
      return this.root;
   }

   private static final String RULE_FLAG_60 = """
                     // Quart layer by quart layer: a block's biome is one of the eight quarts around it, so between two layers
                     // all in badlands there is nothing to ask (a biome per block made this kernel three times slower).
                     int layer = min((solidY - 2) >> 2, g[1] + topOther);
                     int upper = topOther < 0 ? 1 : sf60_layer(grid, g, x, layer + 1, z);
                     for (int found = topOther < 0; !found && layer * 4 + 5 >= minY; layer--) {
                         int lower = sf60_layer(grid, g, x, layer, z);
                         if (!(upper & lower & 1)) {
                             for (int y = min(layer * 4 + 5, solidY); y >= max(layer * 4 + 2, minY); y--) {
                                 if ((kinds[(y - minY) * 256 + t] & 3) == 2 && ((upper & lower) == 2 || !sf60_bad(bm_biome(grid, g, zoomSeed, x, y, z)))) {
                                     special[t] |= 4 | ((y - minY) << 3);
                                     found = 1;
                                     break;
                                 }
                             }
                         }
                         upper = lower;
                     }
      """;
   /** 1.0.0062: 4 the rule's flag starts unset in a column whose first solid block is in badlands, set below the y - minY from bit 3 on. */
   private static final String RULE_FLAG_62 = """
                     // The rule's flag starts from the first default stone's biome. In badlands (nearly always: the first solid
                     // block itself): set for the whole column. Else until the first block asked (not short-cut) in badlands.
                     int ruleY = solidY;
                     while (ruleY >= minY && (kinds[(ruleY - minY) * 256 + t] & 3) != 2) ruleY--;
                     if (ruleY >= minY && ruleY < solidY && !sf60_bad(bm_biome(grid, g, zoomSeed, x, ruleY, z))) {
                         special[t] |= 4;
                         int depth = 0;
                         int bottom = 2147483647;
                         for (int y = solidY; y >= minY; y--) {
                             int k = kinds[(y - minY) * 256 + t] & 3;
                             if (k == 0) depth = 0;
                             if (k < 2) continue;
                             if (bottom >= y) {
                                 bottom = y;
                                 while (bottom > minY && (kinds[(bottom - 1 - minY) * 256 + t] & 3) >= 2) bottom--;
                             }
                             depth++;
                             if (k == 2 && !sf60_fast(0, y, depth, y - bottom + 1) && sf60_bad(bm_biome(grid, g, zoomSeed, x, y, z))) {
                                 special[t] |= (y - minY) << 3;
                                 break;
                             }
                         }
                     }
      """;

   /** {@link #strata60}'s column flags: 2 the first solid block is in badlands, 4 and a stone below it is not (the rule's own answer then changes down the column), its first one's y - minY from bit 3 on. */
   private static final String FLAGS_60 = """
             {
                 int solidY = (-2147483647 - 1);
                 for (int y = min(top, minY + height - 1); y >= minY; y--) {
                     if ((kinds[(y - minY) * 256 + t] & 3) >= 2) {
                         solidY = y;
                         break;
                     }
                 }
                 // SurfaceGpu.putQuarts' summary after the quarts: the highest quart outside badlands and the highest inside, over
                 // the four quart columns this column takes its biomes from.
                 const int* tops60 = grid + g[3] * g[4] * g[5] + STEEP_INTS + (((x - 2) >> 2) - g[0]) * g[5] + ((z - 2) >> 2) - g[2];
                 int topOther = max(max(tops60[0], tops60[1]), max(tops60[g[5]], tops60[g[5] + 1]));
                 tops60 += g[3] * g[5];
                 int topBad = max(max(tops60[0], tops60[1]), max(tops60[g[5]], tops60[g[5] + 1]));
                 if (solidY != (-2147483647 - 1) && topBad >= 0
                         && (min(max(((solidY - 2) >> 2) - g[1], 0), g[4] - 1) > topOther || sf60_bad(bm_biome(grid, g, zoomSeed, x, solidY, z)))) {
                     special[t] |= 2;
WGA_RULE_FLAG
                 }
             }
      """.replace("STEEP_INTS", Integer.toString(SurfaceGpu.STEEP_INTS)).replace("WGA_RULE_FLAG\n", STRATA_62 ? RULE_FLAG_62 : RULE_FLAG_60);

   /** The same, block after block, in the check's own walk ({@link #loopSource}): c.fastFlags as the rule tree wants it. */
   private static final String LOOP_FLAGS_60 = """
                         if (!firstStoneSet) {
                             firstStoneSet = 1;
                             int solidY = i3;
                             for (int y = min(top, minY + height - 1); y > i3; y--) {
                                 if ((kind[y - minY] & 3) >= 2) {
                                     solidY = y;
                                     break;
                                 }
                             }
                             columnBad = sf60_bad(bm_biome(grid, g, zoomSeed, x, solidY, z));
                         }
                         if (sf60_fast(columnBad, i3, i2, k3)) {
                             c.fastFlags = 0;
                         } else {
                             if (ruleBad < 0) ruleBad = sf60_bad(c.biome);
                             c.fastFlags = ruleBad;
                             if (!sf60_fast(ruleBad, i3, i2, k3)) ruleBad = WGA_KEEP sf60_bad(c.biome);
                         }
      """.replace("WGA_KEEP", STRATA_62 ? "ruleBad ||" : "");

   /** Whether a stone goes straight to the strata (deepslate at y 0 and below), in badlands or not; and the badlands test. */
   private static String strata60Helpers(String badlands, int words, int bedrockY) {
      return """
         __device__ int sf60_bad(int biome) {
             return sf_in(biome, %s, %d) ? 1 : 0;
         }
         // The four quarts of a layer that a column's blocks can take their biome from: 1 all in badlands, 2 none, 0 some.
         __device__ int sf60_layer(const int* grid, const int* g, int x, int quartY, int z) {
             int qx = ((x - 2) >> 2) - g[0];
             int qz = ((z - 2) >> 2) - g[2];
             int qy = min(max(quartY - g[1], 0), g[4] - 1);
             if (qx < 0 || qx + 1 >= g[3] || qz < 0 || qz + 1 >= g[5]) return 0;
             const int* q = grid + (qx * g[5] + qz) * g[4] + qy;
             int a = sf60_bad(q[0]);
             if (sf60_bad(q[g[4]]) != a) return 0;
             q += g[5] * g[4];
             return sf60_bad(q[0]) != a || sf60_bad(q[g[4]]) != a ? 0 : a ? 1 : 2;
         }
         __device__ int sf60_fast(int bad, int y, int above, int below) {
             if (below > 0 && below <= 4) return 0;
             if (y <= 0) return y > %d && above > (bad ? 20 : 10) ? 1 : 0;
             return !bad && y > 8 && above > 20 ? 1 : 0;
         }
         """.formatted(badlands, words, bedrockY);
   }

   /** 1.0.0060 and 1.0.0061: the rule's own flag at a block, from the blocks above it. */
   private static final String RULE_BAD_60 = """
                     int firstOther = columnFlags >> 2;
                     if ((columnFlags & 2) != 0 && ly <= firstOther && sf60_fast(0, fastY, stone, below[i])) {
                         int bx = minX + t / 16;
                         int bz = minZ + t % 16;
                         int asked = 0;
                         int layer = 2147483647;
                         int same = 0;
                         for (int j = ly + 1; j < height; j++) {
                             if (j > firstOther && asked) break;
                             int aboveJ = above[j * 256 + t];
                             if (aboveJ == 0) continue;
                             int belowJ = below[j * 256 + t];
                             if (sf60_fast(1, minY + j, aboveJ, belowJ)) continue;
                             asked = 1;
                             int layerJ = (minY + j - 2) >> 2;
                             if (layerJ != layer) {
                                 layer = layerJ;
                                 same = sf60_layer(grid, g, bx, layer, bz) & sf60_layer(grid, g, bx, layer + 1, bz);
                             }
                             if (j <= firstOther && same != 1 && (same == 2 || !sf60_bad(bm_biome(grid, g, zoomSeed, bx, minY + j, bz)))) {
                                 ruleBad = 0;
                                 break;
                             }
                             if (!sf60_fast(0, minY + j, aboveJ, belowJ)) break;
                         }
                         if (!asked) ruleBad = sf60_bad(bm_biome(grid, g, zoomSeed, bx, fastY, bz));
                     }
      """;

   private String buildEarlyStrataFastPath(Object ruleSource) throws ReflectiveOperationException {
      if (!this.fastStrata) {
         return null;
      }

      Object node = ruleSource;
      while (node != null && kind(node).equals("AcquiredSurfaceRule")) {
         node = field(node, "root");
      }
      if (node == null || !kind(node).equals("FastStrataSequenceRule$Source")) {
         return null;
      }

      Object strataSource = field(node, "strata");
      if (strataSource != null && !kind(strataSource).equals("StrataRule")) {
         return null;
      }

      int deepslate = this.state(net.minecraft.world.level.block.Blocks.DEEPSLATE.defaultBlockState());
      int stoneState = strataSource == null ? -1 : this.state(net.minecraft.world.level.block.Blocks.STONE.defaultBlockState());
      String svEval = strataSource == null
         ? "int sv = -1;"
         : String.format(Locale.ROOT,
            "int sv = -1; int sc = strataCount[t]; int sOff = t * strataMax; "
               + "for (int si = 0; si < sc; si++) { sv = strataState[sOff + si]; if ((float)fastY > strataDepth[sOff + si]) break; } "
               + "if (sv == %d) sv = -1;",
            stoneState);
      if (this.strata60) {
         // The loop's shortcut; then, in a badlands column with other biomes below, the rule's own flag: from the blocks above,
         // up to the last one sure to go through the base rules (none between them left badlands: still badlands).
         return """
                 int ruleBad = 1;
                 {
                     int columnFlags = special[t] >> 1;
                     int fastY = minY + ly;
                     if (sf60_fast(columnFlags & 1, fastY, stone, below[i])) {
                         %s
                         out[i] = (short)(sv >= 0 ? sv : fastY <= 0 ? %d : -1);
                         return;
                     }
WGA_RULE_BAD
                 }
            """.replace("WGA_RULE_BAD\n", STRATA_62 ? "if ((columnFlags & 2) != 0 && ly >= columnFlags >> 2) ruleBad = 0;\n" : RULE_BAD_60)
            .replaceFirst("%s", java.util.regex.Matcher.quoteReplacement(svEval)).replaceFirst("%d", Integer.toString(deepslate));
      }

      if (this.strata14) {
         int bedrockY = this.strata23 ? this.context.getMinGenY() + 5 : -59;
         return """
                 {
                     int fastFlags = special[t] >> 1;
                     if ((fastFlags & 1) == 0) {
                         int fastY = minY + ly;
                         int sb = below[i];
                         if (fastY <= 0 && fastY > %d && stone > 10 && (sb <= 0 || sb > 4)) {
                             %s
                             int fastRes = sv >= 0 ? sv : %d;
                             out[i] = (short)fastRes;
                             return;
                         }
                         if (fastY > 8 && stone > 20 && (sb <= 0 || sb > 4)) {
                             %s
                             int fastRes = sv < 0 && kinds[i] == 6 && WGA_DEFAULT_CODE >= 0 ? WGA_DEFAULT_CODE : sv;
                             out[i] = (short)fastRes;
                             return;
                         }
                     }
                 }
            """.formatted(bedrockY, svEval, deepslate, svEval);
      }

      return """
              {
                  int fastFlags = special[t] >> 1;
                  if ((fastFlags & 1) == 0) {
                      int fastY = minY + ly;
                      int sb = below[i];
                      if (fastY <= 0 && fastY > -59 && stone > 2 && (sb <= 0 || sb > 1)) {
                          out[i] = (short)%d;
                          return;
                      }
                      int minAbove = (fastFlags & 2) != 0 ? 12 : 5;
                      if (fastY > 8 && stone > minAbove && (sb <= 0 || sb > 3)) {
                          %s
                          int fastRes = sv < 0 && kinds[i] == 6 && WGA_DEFAULT_CODE >= 0 ? WGA_DEFAULT_CODE : sv;
                          out[i] = (short)fastRes;
                          return;
                      }
                  }
              }
         """.formatted(deepslate, svEval);
   }

   /** A block state's index (the GPU's output codes); states met only at run time (strata materials) are added too. */
   public synchronized int state(BlockState state) {
      Integer known = this.states.get(state);
      if (known == null) {
         known = this.stateList.size();
         this.states.put(state, known);
         this.stateList.add(state);
      }

      return known;
   }

   public synchronized BlockState stateAt(int index) {
      return index < 0 || index >= this.stateList.size() ? null : this.stateList.get(index);
   }

   public Map<String, Integer> kinds() {
      return this.kinds;
   }

   public double[] noiseData() {
      return this.noises.noiseData();
   }

   public int[] permutations() {
      return this.noises.permutations();
   }

   /** The debug checks' kernels do not follow the chunk's changes (the sampled checks of the surface itself do). */
   private void noLive() {
      if (this.live) {
         throw new DensityCodegen.Unsupported("this check with Natural Philosophy's surface rules");
      }
   }

   /** The whole CUDA source: helpers, the tree and the check kernel surfaceCheck (one thread per recorded rule call). */
   public String source() {
      this.noLive();
      return VanillaKernels.NOISE + VanillaKernels.RANDOM + HELPERS + this.code + """
         extern "C" __global__ void surfaceCheck(const int* calls, int count, const double* secondary, const float* strataDepth, const int* strataState,
                                                 const int* strataCount, int strataMax, const double* nd, const int* np, int* out) {
             int t = blockIdx.x * blockDim.x + threadIdx.x;
             if (t >= count) return;
             const int* r = calls + t * 15;
             SCtx c;
             c.fastFlags = ((unsigned int)r[11]) >> 24;
             c.solidTop = r[13];
             c.x = r[0];
             c.y = r[1];
             c.z = r[2];
             c.stoneAbove = r[3];
             c.stoneBelow = r[4];
             c.water = r[5];
             c.depth = r[6];
             c.biome = r[7];
             c.cold = r[8];
             c.steep = r[9];
             c.slope = r[12];
             c.rise = r[14];
             c.minSurface = r[10];
             // The column (bits 0..7), ColumnConditions' bits (bits 8..23), and fastFlags (bits 24..31).
             int column = r[11] & 255;
             c.colFlags = (((unsigned int)r[11]) >> 8) & 65535u;
             c.secondary = secondary[column];
             c.strataDepth = strataDepth + column * strataMax;
             c.strataState = strataState + column * strataMax;
             c.strataCount = strataCount[column];
             c.nd = nd;
             c.np = np;
             out[t] = %s(c);
         }
         """.formatted(this.root);
   }

   /**
    * GPU step G3.3c: the whole column loop of SurfaceSystem.buildSurface, one thread per block column, with every input
    * from the GPU ({@link SurfaceInputs}' helpers and code; the strata layers from {@link StrataGpu}): from the column's
    * top (WORLD_SURFACE_WG + 1) down to the world's floor, air resets the stone depth above and the water height, fluid
    * sets the water height, stone counts the depth above and (scanning down to the next non-stone) below, and every
    * default-block stone tries the rule tree. Block kinds per block: 0 air, 1 fluid, 2 the default block, 3 other stone
    * ((column * height) + y - minY); out the same, the rule's state index or -1. special marks columns whose biome at the
    * top is eroded badlands or a frozen ocean (vanilla's extensions, left to the CPU).
    */
   public String loopSource(SurfaceInputs inputs, int wayBelowMinY, int erodedBadlands, int frozenOcean, int deepFrozenOcean) {
      this.noLive();
      return loopSource(inputs.helpers(), inputs.surfaceDepthCode(), this.code.toString(), this.root, wayBelowMinY, erodedBadlands, frozenOcean, deepFrozenOcean,
         this.firstFlags, -1);
   }

   /** Overload including {@code defaultBlockCode} (>= 0) for NS pillar writeback. */
   public String loopSource(SurfaceInputs inputs, int wayBelowMinY, int erodedBadlands, int frozenOcean, int deepFrozenOcean, int defaultBlockCode) {
      this.noLive();
      return loopSource(inputs.helpers(), inputs.surfaceDepthCode(), this.code.toString(), this.root, wayBelowMinY, erodedBadlands, frozenOcean, deepFrozenOcean,
         this.firstFlags, defaultBlockCode);
   }

   /** As {@link #loopSource(SurfaceInputs, int, int, int, int)} from its parts (the standalone check passes stand-ins). */
   public static String loopSource(String inputHelpers, String surfaceDepthCode, String ruleCode, String root, int wayBelowMinY, int erodedBadlands,
         int frozenOcean, int deepFrozenOcean) {
      return loopSource(inputHelpers, surfaceDepthCode, ruleCode, root, wayBelowMinY, erodedBadlands, frozenOcean, deepFrozenOcean, null, -1);
   }

   /** As {@link #loopSource(SurfaceInputs, int, int, int, int)} from its parts with optional FastStrataSequenceRule first-stone flags. */
   public static String loopSource(String inputHelpers, String surfaceDepthCode, String ruleCode, String root, int wayBelowMinY, int erodedBadlands,
         int frozenOcean, int deepFrozenOcean, String firstFlags) {
      return loopSource(inputHelpers, surfaceDepthCode, ruleCode, root, wayBelowMinY, erodedBadlands, frozenOcean, deepFrozenOcean, firstFlags, -1);
   }

   public static String loopSource(String inputHelpers, String surfaceDepthCode, String ruleCode, String root, int wayBelowMinY, int erodedBadlands,
         int frozenOcean, int deepFrozenOcean, String firstFlags, int defaultBlockCode) {
      String depthCode = surfaceDepthCode.replace("(nd + ", "(ind + ").replace(", np + ", ", inp + ");
      String loopFastFlags = firstFlags == null ? "" : firstFlags.equals(FLAGS_60) ? LOOP_FLAGS_60 : """
                         if (!firstStoneSet) {
                             firstStoneSet = 1;
                             int fb = c.biome;
                             c.fastFlags = (%s) >> 1;
                         }
         """.formatted(firstFlags);
      return SurfaceInputs.steep(VanillaKernels.NOISE + VanillaKernels.RANDOM + inputHelpers + HELPERS + ruleCode + """
         extern "C" __global__ void surfaceLoop(const unsigned char* kinds, int minY, int height, const int* tops, int minX, int minZ, const int* heights,
                                                const int* minBase, const float* strataDepth, const int* strataState, const int* strataCount, int strataMax,
                                                const int* grid, const int* g, long long zoomSeed, const float* temperature, const int* modifier,
                                                const double* sd, const int* sp, const double* ind, const int* inp, const double* nd, const int* np, int* out,
                                                int* special) {
             int t = blockIdx.x * blockDim.x + threadIdx.x;
             if (t >= 256) return;
             int lx = t / 16;
             int lz = t - lx * 16;
             int x = minX + lx;
             int z = minZ + lz;
             const unsigned char* kind = kinds + t * height;
             int* result = out + t * height;
             for (int i = 0; i < height; i++) result[i] = -1;
         %s
             int hn = heights[lx * 16 + max(lz - 1, 0)];
             int hs = heights[lx * 16 + min(lz + 1, 15)];
             int steep;
             if (abs(hs - hn) >= 4) {
                 steep = 1;
             } else {
                 int hw = heights[max(lx - 1, 0) * 16 + lz];
                 int he = heights[min(lx + 1, 15) * 16 + lz];
                 steep = abs(hw - he) >= 4 ? 1 : 0;
             }
             int top = tops[t];
             int columnBiome = bm_biome(grid, g, zoomSeed, x, top, z);
             special[t] = columnBiome == %d || columnBiome == %d || columnBiome == %d || columnBiome < 0 ? 1 : 0;
             SxData sx;
             sx.nd = sd;
             sx.np = sp;
             SCtx c;
             c.fastFlags = 0;
             c.x = x;
             c.z = z;
             c.depth = depth;
             c.secondary = secondary;
             c.steep = steep;
             {
                 // C1: Lithostitched's SlopeCondition: the highest minus the lowest of the four neighbours' heights.
                 int sn = heights[lx * 16 + max(lz - 1, 0)];
                 int ss = heights[lx * 16 + min(lz + 1, 15)];
                 int se = heights[min(lx + 1, 15) * 16 + lz];
                 int sw = heights[max(lx - 1, 0) * 16 + lz];
                 c.slope = max(max(sn, ss), max(se, sw)) - min(min(sn, ss), min(se, sw));
                 // Nature's Spirit's Slope: the larger of the two differences across the column.
                 c.rise = max(abs(ss - sn), abs(se - sw));
             }
             // minBase: the preliminary surface base in its low 16 bits (signed), ColumnConditions' bits above.
             c.minSurface = (int)(short)(minBase[t] & 65535) + depth - 8;
             c.colFlags = ((unsigned int)minBase[t]) >> 16;
             c.strataDepth = strataDepth + t * strataMax;
             c.strataState = strataState + t * strataMax;
             c.strataCount = strataCount[t];
             c.nd = nd;
             c.np = np;
             c.solidTop = minY - 1;
         #ifdef WGA_SOLID_TOP
             for (int y = min(top, minY + height - 1); y >= minY; y--) {
                 if ((kind[y - minY] & 3) >= 2) {
                     c.solidTop = y;
                     break;
                 }
             }
         #endif
             int i2 = 0;
             int j2 = (-2147483647 - 1);
             int k2 = 2147483647;
             int firstStoneSet = 0;
             int columnBad = 0;
             int ruleBad = -1;
             for (int i3 = top; i3 >= minY; i3--) {
                 int k = i3 >= minY && i3 < minY + height ? kind[i3 - minY] : 0;
                 if (k == 0) {
                     i2 = 0;
                     j2 = (-2147483647 - 1);
                 } else if (k == 1) {
                     if (j2 == (-2147483647 - 1)) j2 = i3 + 1;
                 } else {
                     if (k2 >= i3) {
                         k2 = %d;
                         for (int j3 = i3 - 1; j3 >= minY - 1; j3--) {
                             int kk = j3 >= minY && j3 < minY + height ? kind[j3 - minY] : 0;
                             if ((kk & 3) < 2) {
                                 k2 = j3 + 1;
                                 break;
                             }
                         }
                     }
                     i2++;
                     int k3 = i3 - k2 + 1;
                     if ((k & 3) == 2) {
                         c.y = i3;
                         c.stoneAbove = i2;
                         c.stoneBelow = k3;
                         c.water = j2;
                         c.biome = bm_biome(grid, g, zoomSeed, x, i3, z);
                         c.cold = c.biome >= 0 ? bm_cold(sx, temperature, modifier, c.biome, x, i3, z) : 0;
%s
                         int r = %s(c);
                         if (r < 0 && k == 6 && %d >= 0) r = %d;
                         result[i3 - minY] = r;
                     }
                 }
             }
         }
         """.formatted(depthCode, erodedBadlands, frozenOcean, deepFrozenOcean, wayBelowMinY, loopFastFlags, root, defaultBlockCode, defaultBlockCode));
   }

   /**
    * GPU step G3.4: the surface for use, in two kernels on the noise fill's shared context: surfacePrepass (one thread
    * per column, vanilla's walk without the rules: for every default-block stone it reaches, the stone depth above (at
    * least 1), below and the water height; the column's top biome for vanilla's extensions) and surfaceBlocks (one
    * thread per block: the rule tree for each stone the walk reached). The strata layers come from {@link StrataGpu}'s
    * kernels in their own module. Layout per block (y - minY) * 256 + column, so neighbouring threads read neighbouring
    * memory.
    */
   public static String productionSource(String inputHelpers, String surfaceDepthCode, String ruleCode, String root, int wayBelowMinY, int erodedBadlands,
         int frozenOcean, int deepFrozenOcean) {
      return productionSource(inputHelpers, surfaceDepthCode, ruleCode, root, wayBelowMinY, erodedBadlands, frozenOcean, deepFrozenOcean, null, -1, -1, null);
   }

   private String production(String inputHelpers, String surfaceDepthCode, String ruleCode, String root, int wayBelowMinY, int erodedBadlands, int frozenOcean,
         int deepFrozenOcean, String firstFlags, int defaultBlockCode, int skipDefaultCode, String earlyStrataFastPath) {
      String source = productionSource(inputHelpers, surfaceDepthCode, ruleCode, root, wayBelowMinY, erodedBadlands, frozenOcean, deepFrozenOcean, firstFlags,
         defaultBlockCode, skipDefaultCode, earlyStrataFastPath);
      if (!this.live) {
         return source;
      }

      List<BlockState> made;
      synchronized (this) {
         made = List.copyOf(this.stateList);
      }

      return NaturalPhilosophy.live(source, root, made, this.strata60, FLAGS_60.equals(firstFlags) && earlyStrataFastPath != null);
   }

   /** Overload preserving backward compatibility without NS pillar defaultBlock writeback. */
   public String productionSource(SurfaceInputs inputs, int wayBelowMinY, int erodedBadlands, int frozenOcean, int deepFrozenOcean) {
      return this.production(inputs.helpers(), inputs.surfaceDepthCode(), this.code.toString(), this.root, wayBelowMinY, erodedBadlands, frozenOcean,
         deepFrozenOcean, this.firstFlags, -1, -1, this.earlyStrataFastPath);
   }

   /** Overload specifying {@code defaultBlockCode} (>= 0) so pillar-placed stone ({@code kind == 6}) writes out. */
   public String productionSource(SurfaceInputs inputs, int wayBelowMinY, int erodedBadlands, int frozenOcean, int deepFrozenOcean, int defaultBlockCode) {
      return this.production(inputs.helpers(), inputs.surfaceDepthCode(), this.code.toString(), this.root, wayBelowMinY, erodedBadlands, frozenOcean,
         deepFrozenOcean, this.firstFlags, defaultBlockCode, -1, this.earlyStrataFastPath);
   }

   /** Overload including {@code skipDefaultCode} (>= 0) to skip redundant defaultBlock writes on kinds==2 voxels. */
   public String productionSource(SurfaceInputs inputs, int wayBelowMinY, int erodedBadlands, int frozenOcean, int deepFrozenOcean, int defaultBlockCode,
         int skipDefaultCode) {
      return this.production(inputs.helpers(), inputs.surfaceDepthCode(), this.code.toString(), this.root, wayBelowMinY, erodedBadlands, frozenOcean,
         deepFrozenOcean, this.firstFlags, defaultBlockCode, skipDefaultCode, this.earlyStrataFastPath);
   }

   /**
    * I3: the prepass's column walk done by a warp of 32 threads per column (the old kernel walks each column on one
    * thread, ~450 dependent steps). The same above, below and water: below is the length of the run of solid blocks
    * (kind 2 or more) ending at y, counted upwards from minY; above and water come from a downward scan in steps of 32
    * blocks with ballots (above: solid blocks since the last air, y included; water: the highest fluid since the last air,
    * plus one). above is written everywhere (0 but at stone), below and water at stone only, as the old walk does.
    */
   public static final String PREPASS_WARP = """
      __device__ void prepassWarpScan(const unsigned char* kinds, int minY, int height, int top, int t, int lane, int* above, int* below, int* water) {
          const unsigned int all = 0xffffffffu;
          const int none = (-2147483647 - 1);
          int last = minY + height - 1;
          for (int y = max(top + 1, minY) + lane; y <= last; y += 32) above[(y - minY) * 256 + t] = 0;
          int high = min(top, last);
          int run = 0;
          for (int base = minY; base <= high; base += 32) {
              int y = base + lane;
              int k = y <= high ? kinds[(y - minY) * 256 + t] : 0;
              unsigned int solid = __ballot_sync(all, (k & 3) >= 2);
              unsigned int breaks = ~solid & ((2u << lane) - 1u);
              int r = breaks != 0u ? lane - (31 - __clz(breaks)) : run + lane + 1;
              if ((k & 3) == 2) below[(y - minY) * 256 + t] = r;
              run = __shfl_sync(all, r, 31);
          }
          int i2 = 0;
          int j2 = none;
          for (int base = high; base >= minY; base -= 32) {
              int y = base - lane;
              int k = y >= minY ? kinds[(y - minY) * 256 + t] : 0;
              unsigned int air = __ballot_sync(all, k == 0);
              unsigned int solid = __ballot_sync(all, (k & 3) >= 2);
              unsigned int fluid = __ballot_sync(all, k == 1);
              unsigned int upTo = (2u << lane) - 1u;
              unsigned int airs = air & upTo;
              int count;
              int w;
              if (airs != 0u) {
                  int a = 31 - __clz(airs);
                  unsigned int after = upTo & ~((2u << a) - 1u);
                  count = __popc(solid & after);
                  unsigned int f = fluid & after;
                  w = f != 0u ? base - (__ffs(f) - 1) + 1 : none;
              } else {
                  count = i2 + __popc(solid & upTo);
                  unsigned int f = fluid & upTo;
                  w = j2 != none ? j2 : (f != 0u ? base - (__ffs(f) - 1) + 1 : none);
              }
              if (y >= minY) {
                  int at = (y - minY) * 256 + t;
                  if ((k & 3) == 2) {
                      above[at] = count;
                      water[at] = w;
                  } else {
                      above[at] = 0;
                  }
              }
              i2 = __shfl_sync(all, count, 31);
              j2 = __shfl_sync(all, w, 31);
          }
      }
      """;

   /** OpenCL-portable 32-lane per-column scan using workgroup shared memory instead of 32-wide warp shuffles. */
   public static final String PREPASS_SHARED_BODY = """
          __shared__ unsigned int sm_a[256];
          __shared__ unsigned int sm_s[256];
          __shared__ unsigned int sm_f[256];
          __shared__ int sm_c[24];
          if (t < 256) {
              int top = tops[t];
              int last = minY + height - 1;
              int high = min(top, last);
              int w = threadIdx.x >> 5;
              int idx = threadIdx.x;
              int baseW = idx & ~31;
              unsigned int b = 1u << lane;
              unsigned int upTo = lane == 31 ? 0xffffffffu : (2u << lane) - 1u;
              for (int y = max(top + 1, minY) + lane; y <= last; y += 32) above[(y - minY) * 256 + t] = 0;
              int run = 0;
              for (int base = minY; base <= last; base += 32) {
                  int y = base + lane;
                  int k = y <= high ? kinds[(y - minY) * 256 + t] : 0;
                  sm_s[idx] = ((k & 3) >= 2) ? b : 0u;
                  __syncthreads();
                  if (lane < 16) sm_s[idx] |= sm_s[idx + 16];
                  __syncthreads();
                  if (lane < 8) sm_s[idx] |= sm_s[idx + 8];
                  __syncthreads();
                  if (lane < 4) sm_s[idx] |= sm_s[idx + 4];
                  __syncthreads();
                  if (lane < 2) sm_s[idx] |= sm_s[idx + 2];
                  __syncthreads();
                  unsigned int solid = sm_s[baseW] | sm_s[baseW + 1];
                  unsigned int breaks = (~solid) & upTo;
                  int r = breaks != 0u ? lane - (31 - __clz(breaks)) : run + lane + 1;
                  if (y <= high && (k & 3) == 2) below[(y - minY) * 256 + t] = r;
                  if (lane == 31) sm_c[w] = r;
                  __syncthreads();
                  run = sm_c[w];
              }
              int i2 = 0;
              int j2 = (-2147483647 - 1);
              const int none = (-2147483647 - 1);
              for (int base = last; base >= minY; base -= 32) {
                  int y = base - lane;
                  int k = (y >= minY && y <= high) ? kinds[(y - minY) * 256 + t] : 0;
                  sm_a[idx] = (k == 0) ? b : 0u;
                  sm_s[idx] = ((k & 3) >= 2) ? b : 0u;
                  sm_f[idx] = (k == 1) ? b : 0u;
                  __syncthreads();
                  if (lane < 16) { sm_a[idx] |= sm_a[idx + 16]; sm_s[idx] |= sm_s[idx + 16]; sm_f[idx] |= sm_f[idx + 16]; }
                  __syncthreads();
                  if (lane < 8) { sm_a[idx] |= sm_a[idx + 8]; sm_s[idx] |= sm_s[idx + 8]; sm_f[idx] |= sm_f[idx + 8]; }
                  __syncthreads();
                  if (lane < 4) { sm_a[idx] |= sm_a[idx + 4]; sm_s[idx] |= sm_s[idx + 4]; sm_f[idx] |= sm_f[idx + 4]; }
                  __syncthreads();
                  if (lane < 2) { sm_a[idx] |= sm_a[idx + 2]; sm_s[idx] |= sm_s[idx + 2]; sm_f[idx] |= sm_f[idx + 2]; }
                  __syncthreads();
                  unsigned int air = sm_a[baseW] | sm_a[baseW + 1];
                  unsigned int solid = sm_s[baseW] | sm_s[baseW + 1];
                  unsigned int fluid = sm_f[baseW] | sm_f[baseW + 1];
                  unsigned int airs = air & upTo;
                  int count;
                  int wt;
                  if (airs != 0u) {
                      int a = 31 - __clz(airs);
                      unsigned int after = a == 31 ? 0u : (upTo & ~((2u << a) - 1u));
                      count = __popc(solid & after);
                      unsigned int fl = fluid & after;
                      wt = fl != 0u ? base - (__ffs(fl) - 1) + 1 : none;
                  } else {
                      count = i2 + __popc(solid & upTo);
                      unsigned int fl = fluid & upTo;
                      wt = j2 != none ? j2 : (fl != 0u ? base - (__ffs(fl) - 1) + 1 : none);
                  }
                  if (y >= minY && y <= high) {
                      int at = (y - minY) * 256 + t;
                      if ((k & 3) == 2) {
                          above[at] = count;
                          water[at] = wt;
                      } else {
                          above[at] = 0;
                      }
                  }
                  if (lane == 31) {
                      sm_c[8 + w] = count;
                      sm_c[16 + w] = wt;
                  }
                  __syncthreads();
                  i2 = sm_c[8 + w];
                  j2 = sm_c[16 + w];
              }
          }
      """;

   public static String productionSource(String inputHelpers, String surfaceDepthCode, String ruleCode, String root, int wayBelowMinY, int erodedBadlands,
         int frozenOcean, int deepFrozenOcean, String firstFlags) {
      return productionSource(inputHelpers, surfaceDepthCode, ruleCode, root, wayBelowMinY, erodedBadlands, frozenOcean, deepFrozenOcean, firstFlags, -1, -1, null);
   }

   public static String productionSource(String inputHelpers, String surfaceDepthCode, String ruleCode, String root, int wayBelowMinY, int erodedBadlands,
         int frozenOcean, int deepFrozenOcean, String firstFlags, int defaultBlockCode) {
      return productionSource(inputHelpers, surfaceDepthCode, ruleCode, root, wayBelowMinY, erodedBadlands, frozenOcean, deepFrozenOcean, firstFlags, defaultBlockCode, -1, null);
   }

   public static String productionSource(String inputHelpers, String surfaceDepthCode, String ruleCode, String root, int wayBelowMinY, int erodedBadlands,
         int frozenOcean, int deepFrozenOcean, String firstFlags, int defaultBlockCode, String earlyStrataFastPath) {
      return productionSource(inputHelpers, surfaceDepthCode, ruleCode, root, wayBelowMinY, erodedBadlands, frozenOcean, deepFrozenOcean, firstFlags, defaultBlockCode, -1, earlyStrataFastPath);
   }

   public static String productionSource(String inputHelpers, String surfaceDepthCode, String ruleCode, String root, int wayBelowMinY, int erodedBadlands,
         int frozenOcean, int deepFrozenOcean, String firstFlags, int defaultBlockCode, int skipDefaultCode, String earlyStrataFastPath) {
      String depthCode = surfaceDepthCode.replace("(nd + ", "(ind + ").replace(", np + ", ", inp + ");
      // FastStrataSequenceRule's flags (special's bits 2 and 4) from the biome at the column's first stone, top down.
      boolean flags60 = FLAGS_60.equals(firstFlags);
      String firstSingle = firstFlags == null ? "" : flags60 ? FLAGS_60 : """
             if (firstStone != (-2147483647 - 1)) {
                 int fb = bm_biome(grid, g, zoomSeed, x, firstStone, z);
                 special[t] |= FLAGS;
             }
         """.replace("FLAGS", firstFlags);
      String firstWarp = firstFlags == null ? "" : flags60 ? FLAGS_60 : """
                 int firstStone = (-2147483647 - 1);
                 for (int y = min(top, minY + height - 1); y >= minY; y--) {
                     if ((kinds[(y - minY) * 256 + t] & 3) == 2) {
                         firstStone = y;
                         break;
                     }
                 }
                 if (firstStone != (-2147483647 - 1)) {
                     int fb = bm_biome(grid, g, zoomSeed, x, firstStone, z);
                     special[t] |= FLAGS;
                 }
         """.replace("FLAGS", firstFlags);
      return SurfaceInputs.steep(VanillaKernels.NOISE + VanillaKernels.RANDOM + inputHelpers + HELPERS + ruleCode + """
         extern "C" __global__ void surfacePrepass(const unsigned char* kinds, int minY, int height, const int* tops, int minX, int minZ, const int* grid,
                                                   const int* g, long long zoomSeed, const double* ind, const int* inp, int* above, int* below,
                                                   int* water, int* columnDepth, double* columnSecondary, int* special) {
             int t = blockIdx.x * blockDim.x + threadIdx.x;
             if (t >= 256) return;
             int x = minX + t / 16;
             int z = minZ + t %% 16;
         %s
             columnDepth[t] = depth;
             columnSecondary[t] = secondary;
             int top = tops[t];
             int columnBiome = bm_biome(grid, g, zoomSeed, x, top, z);
             special[t] = columnBiome == %d || columnBiome == %d || columnBiome == %d || columnBiome < 0 ? 1 : 0;
             for (int i = 0; i < height; i++) above[i * 256 + t] = 0;
             int i2 = 0;
             int j2 = (-2147483647 - 1);
             int k2 = 2147483647;
             int firstStone = (-2147483647 - 1);
             for (int i3 = top; i3 >= minY; i3--) {
                 int k = i3 >= minY && i3 < minY + height ? kinds[(i3 - minY) * 256 + t] : 0;
                 if (k == 0) {
                     i2 = 0;
                     j2 = (-2147483647 - 1);
                 } else if (k == 1) {
                     if (j2 == (-2147483647 - 1)) j2 = i3 + 1;
                 } else {
                     if (k2 >= i3) {
                         k2 = %d;
                         for (int j3 = i3 - 1; j3 >= minY - 1; j3--) {
                             int kk = j3 >= minY && j3 < minY + height ? kinds[(j3 - minY) * 256 + t] : 0;
                             if ((kk & 3) < 2) {
                                 k2 = j3 + 1;
                                 break;
                             }
                         }
                     }
                     i2++;
                     if ((k & 3) == 2) {
                         if (firstStone == (-2147483647 - 1)) firstStone = i3;
                         int at = (i3 - minY) * 256 + t;
                         above[at] = i2;
                         below[at] = i3 - k2 + 1;
                         water[at] = j2;
                     }
                 }
             }
         WGA_FIRST_SINGLE
         }
         extern "C" __global__ void surfaceBlocks(const unsigned char* kinds, int minY, int height, int minX, int minZ, const int* heights, const int* minBase,
                                                  const int* above, const int* below, const int* water, const int* columnDepth, const double* columnSecondary,
                                                  const float* strataDepth, const int* strataState, const int* strataCount, int strataMax, const int* grid,
                                                  const int* g, long long zoomSeed, const float* temperature, const int* modifier, const double* sd,
                                                  const int* sp, const double* nd, const int* np, const int* special, short* out) {
             int i = blockIdx.x * blockDim.x + threadIdx.x;
             if (i >= 256 * height) return;
             int ly = i >> 8;
             int t = i & 255;
             int stone = above[i];
             if (stone == 0) {
                 out[i] = -1;
                 return;
             }
         WGA_EARLY_FAST
             int lx = t / 16;
             int lz = t - lx * 16;
             int x = minX + lx;
             int z = minZ + lz;
             int y = minY + ly;
             // The heights as vanilla's column loop leaves them when it reaches this column (x, then z): the pillars of the
             // columns before it and its own are there, those to the south and east are not yet (SurfaceGpu.Job.raised).
             int heightNorth = sf_height(heights[lx * 16 + max(lz - 1, 0)]);
             int heightSouth = lz < 15 ? sf_height_before(heights[lx * 16 + lz + 1]) : sf_height(heights[t]);
             int heightWest = sf_height(heights[max(lx - 1, 0) * 16 + lz]);
             int heightEast = lx < 15 ? sf_height_before(heights[(lx + 1) * 16 + lz]) : sf_height(heights[t]);
             int hn = heightNorth;
             int hs = heightSouth;
             int steep;
             if (abs(hs - hn) >= 4) {
                 steep = 1;
             } else {
                 int hw = heightWest;
                 int he = heightEast;
                 steep = abs(hw - he) >= 4 ? 1 : 0;
             }
             SxData sx;
             sx.nd = sd;
             sx.np = sp;
             SCtx c;
             c.fastFlags = 0;
             c.x = x;
             c.y = y;
             c.z = z;
             c.stoneAbove = stone;
             c.stoneBelow = below[i];
             c.water = water[i];
             c.depth = columnDepth[t];
             c.secondary = columnSecondary[t];
             c.steep = steep;
             {
                 // C1: Lithostitched's SlopeCondition: the highest minus the lowest of the four neighbours' heights.
                 int sn = heightNorth;
                 int ss = heightSouth;
                 int se = heightEast;
                 int sw = heightWest;
                 c.slope = max(max(sn, ss), max(se, sw)) - min(min(sn, ss), min(se, sw));
                 // Nature's Spirit's Slope: the larger of the two differences across the column.
                 c.rise = max(abs(ss - sn), abs(se - sw));
             }
             c.minSurface = (int)(short)(minBase[t] & 65535) + c.depth - 8;
             c.colFlags = ((unsigned int)minBase[t]) >> 16;
             c.fastFlags = WGA_FAST_FLAGS;
             c.strataDepth = strataDepth + t * strataMax;
             c.strataState = strataState + t * strataMax;
             c.strataCount = strataCount[t];
             c.nd = nd;
             c.np = np;
             c.biome = bm_biome(grid, g, zoomSeed, x, y, z);
             c.cold = c.biome >= 0 ? bm_cold(sx, temperature, modifier, c.biome, x, y, z) : 0;
             c.solidTop = minY - 1;
         #ifdef WGA_SOLID_TOP
             for (int y2 = min(sf_height(heights[t]), minY + height - 1); y2 >= minY; y2--) {
                 if ((kinds[(y2 - minY) * 256 + t] & 3) >= 2) {
                     c.solidTop = y2;
                     break;
                 }
             }
         #endif
             int r = %s(c);
             if (r < 0 && kinds[i] == 6 && %d >= 0) r = %d;
             if (r >= 0 && r == %d && kinds[i] == 2) r = -1;
             out[i] = (short)r;
         }
         """.formatted(depthCode, erodedBadlands, frozenOcean, deepFrozenOcean, wayBelowMinY, root, defaultBlockCode, defaultBlockCode, skipDefaultCode) + PREPASS_WARP + """
         __device__ void surfacePrepassWarpCols(const unsigned char* kinds, int minY, int height, int top, int t, int minX, int minZ, const int* grid,
                                                const int* g, long long zoomSeed, const double* ind, const int* inp, int* columnDepth,
                                                double* columnSecondary, int* special) {
             int x = minX + t / 16;
             int z = minZ + t %% 16;
         %s
             columnDepth[t] = depth;
             columnSecondary[t] = secondary;
             int columnBiome = bm_biome(grid, g, zoomSeed, x, top, z);
             special[t] = columnBiome == %d || columnBiome == %d || columnBiome == %d || columnBiome < 0 ? 1 : 0;
         WGA_FIRST_WARP
         }
         """.formatted(depthCode, erodedBadlands, frozenOcean, deepFrozenOcean) + """
         extern "C" __global__ void surfacePrepassWarp(const unsigned char* kinds, int minY, int height, const int* tops, int minX, int minZ, const int* grid,
                                                       const int* g, long long zoomSeed, const double* ind, const int* inp, int* above, int* below,
                                                       int* water, int* columnDepth, double* columnSecondary, int* special) {
             int t = blockIdx.x * 8 + (threadIdx.x >> 5);
             int lane = threadIdx.x & 31;
             if (lane == 0 && t < 256) {
                 surfacePrepassWarpCols(kinds, minY, height, tops[t], t, minX, minZ, grid, g, zoomSeed, ind, inp, columnDepth, columnSecondary, special);
             }
         """ + (GpuBackend.OPENCL ? PREPASS_SHARED_BODY : """
             if (t >= 256) return;
             prepassWarpScan(kinds, minY, height, tops[t], t, lane, above, below, water);
         """) + """
         }
         """)
         .replace("WGA_FIRST_SINGLE", firstSingle)
         .replace("WGA_FIRST_WARP", firstWarp)
         .replace("WGA_FAST_FLAGS", flags60 && earlyStrataFastPath != null ? "ruleBad" : "special[t] >> 1")
         .replace("WGA_EARLY_FAST", earlyStrataFastPath == null ? "" : earlyStrataFastPath.replace("WGA_DEFAULT_CODE", Integer.toString(defaultBlockCode)));
   }

   /** The number of block states the rules can give (indexes fit a short while under 32,767). */
   public synchronized int stateCount() {
      return this.stateList.size();
   }

   private static final String HELPERS = """
      struct SCtx {
          int x;
          int y;
          int z;
          int stoneAbove;
          int stoneBelow;
          int water;
          int depth;
          int biome;
          int cold;
          int steep;
          int slope;
          int rise;
          int minSurface;
          int fastFlags;
          // The column's highest solid block (the Still Life FTF bridge's surface_layer; minY - 1 when none).
          int solidTop;
          // ColumnConditions' bits for the column.
          unsigned int colFlags;
          double secondary;
          const float* strataDepth;
          const int* strataState;
          int strataCount;
          const double* nd;
          const int* np;
      };
      // A column's height from SurfaceGpu.Job.putHeights: with the pillar the surface step puts on it, and before it.
      __device__ __forceinline__ int sf_height(int packed) {
          return (int)(short)(packed & 65535);
      }
      __device__ __forceinline__ int sf_height_before(int packed) {
          int now = (int)(short)(packed & 65535);
          return now - ((packed - now) >> 16);
      }
      // Mth.map: lerp(inverseLerp(v, a, b), c, d).
      __device__ __forceinline__ double sf_map(double v, double a, double b, double c, double d) {
          double t = (v - a) / (b - a);
          return c + t * (d - c);
      }
      // Java's (int) of a double: NaN 0, clamped.
      __device__ __forceinline__ int sf_d2i(double v) {
          if (isnan(v)) return 0;
          if (v >= 2147483647.0) return 2147483647;
          if (v <= -2147483648.0) return (-2147483647 - 1);
          return (int)v;
      }
      // Java's Math.round(double) for the values met here (exact: x - floor(x) has no rounding error).
      __device__ __forceinline__ long long sf_round(double v) {
          if (isnan(v)) return 0;
          double f = floor(v);
          long long r = (long long)f;
          return v - f >= 0.5 ? r + 1 : r;
      }
      __device__ __forceinline__ bool sf_in(int id, const unsigned int* mask, int words) {
          return id >= 0 && (id >> 5) < words && (mask[id >> 5] >> (id & 31) & 1u) != 0u;
      }
      // FreeTerraForged's StrataRule.Source.tryApply: the first layer whose depth lies below y, else the last one.
      __device__ int sf_strata(const SCtx& c) {
          int last = -1;
          for (int i = 0; i < c.strataCount; i++) {
              last = c.strataState[i];
              if ((float)c.y > c.strataDepth[i]) return last;
          }
          return last;
      }
      """;

   private static String kind(Object node) {
      String name = Names.className(node.getClass());
      return name.substring(name.lastIndexOf('.') + 1);
   }

   /**
    * The node's kind for the logs, with its registry id when it is not vanilla's ("a (conquest-reterraforged:conquest_beach)":
    * an obfuscated mod's class names say nothing).
    */
   @SuppressWarnings({"unchecked", "rawtypes"})
   private static String described(Object node, String kind) {
      try {
         Object codec = node instanceof net.minecraft.world.level.levelgen.SurfaceRules.ConditionSource condition ? condition.codec().codec()
            : node instanceof net.minecraft.world.level.levelgen.SurfaceRules.RuleSource rule ? rule.codec().codec() : null;
         Registry registry = node instanceof net.minecraft.world.level.levelgen.SurfaceRules.ConditionSource
            ? net.minecraft.core.registries.BuiltInRegistries.MATERIAL_CONDITION : net.minecraft.core.registries.BuiltInRegistries.MATERIAL_RULE;
         String id = codec != null ? Mc.name(registry, codec) : null;
         return id != null && !id.startsWith("minecraft:") ? kind + " (" + id + ")" : kind;
      } catch (RuntimeException failure) {
         return kind;
      }
   }

   private String rule(Object node) throws ReflectiveOperationException {
      String known = this.rules.get(node);
      if (known != null) {
         return known;
      }

      String kind = kind(node);
      this.kinds.merge(kind, 1, Integer::sum);
      String body;
      switch (kind) {
         // C1: Lithostitched's TransientMergedRule (Terralith and other mods' rules merged in): its one rule, or its rules as a
         // vanilla sequence (TransientMergedRule.apply), the same as a SequenceRuleSource of them.
         case "SurfaceRules$SequenceRuleSource", "TransientMergedRule" -> {
            StringBuilder text = new StringBuilder();
            for (Object child : (List<?>)field(node, kind.equals("TransientMergedRule") ? "rules" : "sequence")) {
               text.append(line("{ int v = %s(c); if (v >= 0) return v; }", this.rule(child)));
            }

            body = text + line("return -1;");
         }
         // FreeTerraForged 1.0.0107's SurfaceRuleSanitizer.EMPTY_RULE: no base rules left, none answers.
         case "SurfaceRuleSanitizer$1" -> body = line("return -1;");
         // C1: Lithostitched's ReferenceRule (rules from its registry, the first that answers) and Regions Unexplored's
         // ConfigRuleSource (its config, read once: the branch the world uses).
         case "ReferenceRule" -> {
            StringBuilder text = new StringBuilder();
            for (Object holder : (Iterable<?>)field(node, "rules")) {
               text.append(line("{ int v = %s(c); if (v >= 0) return v; }", this.rule(((net.minecraft.core.Holder<?>)holder).value())));
            }

            body = text + line("return -1;");
         }
         // C1: TerraBlender's NamespacedSurfaceRuleSource (terrablender:merged; NamespacedRule.tryApply): the rule of the
         // biome's namespace when there is one (Biomes O' Plenty's for biomesoplenty:...), the base rule when that gives
         // no block or the namespace has none. A biome is in one namespace, so: each namespace's rule behind a test of
         // its biomes, then the base.
         case "NamespacedSurfaceRuleSource" -> {
            StringBuilder text = new StringBuilder();
            int words = Math.max(1, (this.biomes.size() + 31) / 32);
            for (Map.Entry<?, ?> entry : ((Map<?, ?>)field(node, "sources")).entrySet()) {
               text.append(line("if (sf_in(c.biome, %s, %d)) { int v = %s(c); if (v >= 0) return v; }", this.namespaceMask(String.valueOf(entry.getKey())), words,
                  this.rule(entry.getValue())));
            }

            body = text + line("return %s(c);", this.rule(field(node, "base")));
         }
         case "ConfigRuleSource" -> body = line("return %s(c);", this.rule(configBranch(node)));
         case "SurfaceRules$TestRuleSource" -> body = line("if (!%s(c)) return -1;", this.condition(field(node, "ifTrue"))) + line("return %s(c);", this.rule(field(node, "thenRun")));
         case "SurfaceRules$BlockRuleSource" -> body = line("return %d;", this.state((BlockState)field(node, "resultState")));
         case "SurfaceRules$Bandlands" -> body = this.bandlands();
         case "BandlandsRule" -> body = this.lithostitchedBands(node);
         case "StrataRule" -> body = !this.fastStrata ? line("return sf_strata(c);")
            : line("int v = sf_strata(c);") + line("return v == %d ? -1 : v;", this.state(net.minecraft.world.level.block.Blocks.STONE.defaultBlockState()));
         // FreeTerraForged's FastStrataSequenceRule.tryApply: outside badlands, deep stone below y 0 is deepslate and deep
         // stone above y 8 goes straight to the strata; else its base rules, then the strata. Flags from the prepass.
         case "FastStrataSequenceRule$Source" -> {
            Object strataSource = field(node, "strata");
            String strata = strataSource == null ? "-1" : this.rule(strataSource) + "(c)";
            int deepslate = this.state(net.minecraft.world.level.block.Blocks.DEEPSLATE.defaultBlockState());
            int bedrockY = this.strata23 ? this.context.getMinGenY() + 5 : -59;
            body = this.strata60 ? line("if (sf60_fast(c.fastFlags & 1, c.y, c.stoneAbove, c.stoneBelow)) {")
               + line("    int v = %s;", strata)
               + line("    return v >= 0 ? v : c.y <= 0 ? %d : -1;", deepslate)
               + line("}")
               + line("{ int v = %s(c); if (v >= 0) return v; }", this.rule(field(node, "base")))
               + line("return %s;", strata)
               : this.strata14 ? line("if ((c.fastFlags & 1) == 0) {")
               + line("    if (c.y <= 0 && c.y > %d && c.stoneAbove > 10 && (c.stoneBelow <= 0 || c.stoneBelow > 4)) {", bedrockY)
               + line("        int v = %s;", strata)
               + line("        return v >= 0 ? v : %d;", deepslate)
               + line("    }")
               + line("    if (c.y > 8 && c.stoneAbove > 20 && (c.stoneBelow <= 0 || c.stoneBelow > 4)) return %s;", strata)
               + line("}")
               + line("{ int v = %s(c); if (v >= 0) return v; }", this.rule(field(node, "base")))
               + line("return %s;", strata)
               : line("if ((c.fastFlags & 1) == 0) {")
               + line("    if (c.y <= 0 && c.y > -59 && c.stoneAbove > 2 && (c.stoneBelow <= 0 || c.stoneBelow > 1)) return %d;",
                  this.state(net.minecraft.world.level.block.Blocks.DEEPSLATE.defaultBlockState()))
               + line("    int minAbove = (c.fastFlags & 2) != 0 ? 12 : 5;")
               + line("    if (c.y > 8 && c.stoneAbove > minAbove && (c.stoneBelow <= 0 || c.stoneBelow > 3)) return %s;", strata)
               + line("}")
               + line("{ int v = %s(c); if (v >= 0) return v; }", this.rule(field(node, "base")))
               + line("return %s;", strata);
         }
         case "AcquiredSurfaceRule" -> body = line("return %s(c);", this.rule(field(node, "root")));
         // VanillaBackport's sulfur caves (NoiseGradientRule.tryApply): a 3D noise at the block, (v + 1) / 2 times the
         // gradient's size floored and clamped picks a state; an empty one (Optional.empty, null) gives no block.
         case "NoiseGradientRuleSource" -> {
            @SuppressWarnings("unchecked")
            NormalNoise noise = this.random.getOrCreateNoise((ResourceKey<NormalNoise.NoiseParameters>)field(node, "noise"));
            List<?> gradient = (List<?>)field(node, "gradient");
            StringBuilder table = new StringBuilder();
            for (int i = 0; i < gradient.size(); i++) {
               Object state = ((java.util.Optional<?>)gradient.get(i)).orElse(null);
               table.append(i == 0 ? "" : ", ").append(state == null ? -1 : this.state((BlockState)state));
            }

            body = gradient.isEmpty() ? line("return -1;")
               : line("double d = %s, (double)c.x, (double)c.y, (double)c.z);", this.noises.normalNoise(noise))
               + line("int i = mc_floor((d + 1.0) / 2.0 * (double)%d);", gradient.size())
               + line("return %s[i < 0 ? 0 : i > %d ? %d : i];", this.table("int", "gradient", gradient.size(), table), gradient.size() - 1, gradient.size() - 1);
         }
         // No Man's Land's StrataRuleSource: the clay band offset noise at the column (as Bandlands) times 4, rounded,
         // plus y picks an entry (floorMod), through its lowBiasHash when jumbled.
         case "StrataRuleSource" -> {
            noMansLand(node);
            List<?> entries = (List<?>)field(node, "strataEntries");
            if (entries.isEmpty()) {
               throw new DensityCodegen.Unsupported("surface rule StrataRuleSource without entries");
            }

            StringBuilder table = new StringBuilder();
            for (int i = 0; i < entries.size(); i++) {
               table.append(i == 0 ? "" : ", ").append(this.state((BlockState)entries.get(i)));
            }

            String name = this.table("int", "strata", entries.size(), table);
            String noise = this.noises.normalNoise(field(this.system, "clayBandsOffsetNoise"));
            String hash = (Boolean)field(node, "jumbleEntries")
               ? line("h ^= h >> 16;") + line("h = (int)((unsigned int)h * 2146121005u);") + line("h ^= h >> 15;")
                  + line("h = (int)((unsigned int)h * 2221713035u);") + line("h ^= h >> 16;")
               : "";
            body = line("int i = (int)sf_round(%s, (double)c.x, 0.0, (double)c.z) * 4.0);", noise) + line("int h = (int)((unsigned int)c.y + (unsigned int)i);")
               + hash + line("return %s[((h %% %d) + %d) %% %d];", name, entries.size(), entries.size(), entries.size());
         }
         case "BandsRuleSource" -> body = this.bwgBands(node);
         // Oh The Biomes We've Gone's BetweenRepeatingNoiseRange: it keeps the vanilla rule it stands for (a sequence of
         // noise-threshold tests, one per repetition) and answers with it.
         case "BetweenRepeatingNoiseRange" -> {
            bwgOnly(node, kind);
            body = line("return %s(c);", this.rule(field(node, "rule")));
         }
         case "WeightedRuleSource" -> body = this.bwgWeighted(node, kind);
         // Natural Philosophy's rules (NPSurfaceRules' tryApply).
         case "NPRuleSources$BilayerFillRuleSource" -> {
            int range = (Integer)field(node, "secondaryDepthRange");
            body = line("if (c.water %s (-2147483647 - 1)) return -1;", (Boolean)field(node, "land") ? "!=" : "==")
               + line("if (c.stoneAbove <= 1) return %s(c);", this.rule(field(node, "topRule")))
               + line("int k = %s;", range == 0 ? "0" : "sf_d2i(sf_map(c.secondary, -1.0, 1.0, 0.0, (double)" + range + "))")
               + line("return c.stoneAbove <= 1 + %d + c.depth + k ? %s(c) : -1;", (Integer)field(node, "surfaceOffset"), this.rule(field(node, "defaultRule")));
         }
         case "NPRuleSources$HeightThresholdSelectorRuleSource" -> {
            List<String> tests = new ArrayList<>();
            for (Object threshold : (List<?>)field(node, "lowerThresholds")) {
               tests.add("v > " + threshold);
            }

            body = line("int v = c.y + %s - c.depth * %d;", (Boolean)field(node, "addStoneDepth") ? "c.stoneAbove" : "0", (Integer)field(node, "surfaceDepthMultiplier"))
               + this.selector(node, tests);
         }
         case "NPRuleSources$NoiseThresholdSelectorRuleSource" -> {
            @SuppressWarnings("unchecked")
            NormalNoise noise = this.random.getOrCreateNoise((ResourceKey<NormalNoise.NoiseParameters>)field(node, "noise"));
            List<String> tests = new ArrayList<>();
            for (Object threshold : (List<?>)field(node, "lowerThresholds")) {
               tests.add("v > " + DensityCodegen.lit((Double)threshold));
            }

            body = line("double v = %s, (double)c.x, 0.0, (double)c.z);", this.noises.normalNoise(noise)) + this.selector(node, tests);
         }
         case "NPRuleSources$RandomThresholdSelectorRuleSource" -> {
            Object factory = Mc.randomFactory(this.random, field(node, "randomName"));
            if (!kind(factory).equals("XoroshiroRandomSource$XoroshiroPositionalRandomFactory")) {
               throw new DensityCodegen.Unsupported("positional random " + kind(factory));
            }

            // RandomSource.nextDouble: the top 53 bits times 2^-53.
            StringBuilder text = new StringBuilder(line("Xrs r = mc_random_at(mc_long_data(c.nd + %d), mc_long_data(c.nd + %d), c.x, c.y, c.z);",
               this.noises.longData((Long)field(factory, "seedLo")), this.noises.longData((Long)field(factory, "seedHi"))));
            text.append(line("double v = (double)(long long)(mc_next_long(r) >> 11) * 1.1102230246251565E-16;"));
            List<?> thresholds = (List<?>)field(node, "lowerThresholds");
            List<?> picked = (List<?>)field(node, "stateSet");
            for (int i = 0; i < Math.min(thresholds.size(), picked.size()); i++) {
               text.append(line("if (v > %s) return %d;", DensityCodegen.lit((Double)thresholds.get(i)), this.state((BlockState)picked.get(i))));
            }

            BlockState otherwise = (BlockState)((java.util.Optional<?>)field(node, "defaultState")).orElse(null);
            body = text + line("return %d;", otherwise == null ? -1 : this.state(otherwise));
         }
         case "NPRuleSources$StoneDepthThresholdSelectorRuleSource" -> {
            List<?> layers = (List<?>)field(node, "ruleset");
            StringBuilder text = new StringBuilder(line("int v = -1;"));
            for (int i = 0; i < layers.size(); i++) {
               text.append(line("if (c.stoneAbove == %d) v = %s(c);", i + 1, this.rule(layers.get(i))));
            }

            body = text + line("return v >= 0 ? v : %s(c);", this.rule(field(node, "defaultRule")));
         }
         case "NPRuleSources$PassthroughRuleSource" -> body = line("return -1;");
         default -> throw new DensityCodegen.Unsupported("surface rule " + described(node, kind));
      }

      String name = this.function("int", "r", body);
      this.rules.put(node, name);
      return name;
   }

   /**
    * Oh The Biomes We've Gone's bands (biomeswevegone:bands): a band table indexed by y plus the surface secondary noise
    * at (x * frequency, 0, z * frequency) times its scale, rounded, modulo the table's period. The table is the world's
    * (made from the seed by the mod): read here by asking the mod's own SurfaceSystem.getBandsState down a column at
    * x = z = 0, the period found from the answers, so nothing of the mod's code is copied. Checked by the sampled
    * surface checks like every other rule.
    */
   private String bwgBands(Object node) throws ReflectiveOperationException {
      if (!node.getClass().getName().startsWith("net.potionstudios.biomeswevegone.")) {
         throw new DensityCodegen.Unsupported("surface rule " + described(node, "BandsRuleSource"));
      }

      Object bandStates = field(node, "bandStates");
      Object size = field(node, "bandSizeProvider");
      Object count = field(node, "bandsCountProvider");
      float frequency = (Float)field(node, "frequency");
      int scale = (Integer)field(node, "noiseScale");
      java.lang.reflect.Method ask = null;
      for (java.lang.reflect.Method method : this.system.getClass().getMethods()) {
         if (method.getName().equals("getBandsState") && method.getParameterCount() == 9) {
            ask = method;
         }
      }

      if (ask == null) {
         throw new DensityCodegen.Unsupported("surface rule BandsRuleSource: the surface system has no getBandsState");
      }

      NormalNoise noise = (NormalNoise)field(this.system, "surfaceSecondaryNoise");
      // y + round(noise(0, 0) * scale) at the column x = z = 0: the answers there, shifted by that offset, are the table.
      long offset = Math.round(noise.getValue(0.0f * frequency, 0.0, 0.0f * frequency) * scale);
      // The longest table looked for (bands count x band size at most: 40 x 5 in the mod's own rules); a longer one is
      // reported as having no period and the GPU surface stays off.
      int most = 2048;
      int samples = 2 * most + 2;
      int[] answers = new int[samples];
      for (int k = 0; k < samples; k++) {
         BlockState state = (BlockState)ask.invoke(this.system, node, bandStates, size, count, 0, (int)(k - offset), 0, frequency, scale);
         answers[k] = this.state(state);
      }

      int period = -1;
      for (int p = 1; p <= most + 1 && period < 0; p++) {
         boolean repeats = true;
         for (int k = 0; k + p < samples && repeats; k++) {
            repeats = answers[k] == answers[k + p];
         }

         if (repeats) {
            period = p;
         }
      }

      if (period < 0) {
         throw new DensityCodegen.Unsupported("surface rule BandsRuleSource: no period in " + samples + " answers");
      }

      int at = this.noises.intData(java.util.Arrays.copyOf(answers, period));
      String freq = Float.toString(frequency) + "f";
      return line("double d = %s, (double)((float)c.x * %s), 0.0, (double)((float)c.z * %s)) * %d.0;", this.noises.normalNoise(noise), freq, freq, scale)
         + line("int k = (int)(((long long)c.y + (long long)sf_round(d)) %% %d);", period)
         + line("return c.np[%d + (k < 0 ? k + %d : k)];", at, period);
   }

   /** Natural Philosophy's selectors: the first rule whose test holds (cascade: the next ones too, until one answers), else the default rule. */
   private String selector(Object node, List<String> tests) throws ReflectiveOperationException {
      List<?> picked = (List<?>)field(node, "ruleset");
      String otherwise = this.rule(field(node, "defaultRule"));
      boolean cascade = (Boolean)field(node, "cascade");
      StringBuilder text = new StringBuilder();
      for (int i = 0; i < Math.min(tests.size(), picked.size()); i++) {
         text.append(line(cascade ? "if (%s) { int w = %s(c); if (w >= 0) return w; }" : "if (%s) { int w = %s(c); return w >= 0 ? w : " + otherwise + "(c); }",
            tests.get(i), this.rule(picked.get(i))));
      }

      return text + line("return %s(c);", otherwise);
   }

   /** Natural Philosophy's condition reads the chunk: the kernels then follow what the column loop changes in it. */
   private String live(String body) {
      if (this.strata60 && !STRATA_62) {
         throw new DensityCodegen.Unsupported("Natural Philosophy's surface rules with FreeTerraForged 1.0.0060 and 1.0.0061");
      }

      this.live = true;
      return body;
   }

   private static void bwgOnly(Object node, String kind) {
      if (!node.getClass().getName().startsWith("net.potionstudios.biomeswevegone.")) {
         throw new DensityCodegen.Unsupported("surface rule " + described(node, kind));
      }
   }

   /**
    * Oh The Biomes We've Gone's WeightedRuleSource: a rule picked from its weighted list for each block column's
    * (x & 15, z & 15), with the surface system's noise random at (x & 15, 0, z & 15): the same 16 x 16 picks in every
    * chunk of a world. Picked here with the list's own getRandomValue; the picks are the world's (its seed), so they go
    * in the data, not the code.
    */
   private String bwgWeighted(Object node, String kind) throws ReflectiveOperationException {
      bwgOnly(node, kind);
      Object list = field(node, "ruleSources");
      java.lang.reflect.Method pick = null;
      for (java.lang.reflect.Method method : list.getClass().getMethods()) {
         if (method.getName().equals("getRandomValue") && method.getParameterCount() == 1) {
            pick = method;
         }
      }

      if (pick == null) {
         throw new DensityCodegen.Unsupported("surface rule WeightedRuleSource: its list has no getRandomValue");
      }

      net.minecraft.world.level.levelgen.PositionalRandomFactory random = (net.minecraft.world.level.levelgen.PositionalRandomFactory)field(this.system,
         "noiseRandom");
      List<Object> children = new java.util.ArrayList<>();
      int[] picks = new int[256];
      for (int x = 0; x < 16; x++) {
         for (int z = 0; z < 16; z++) {
            Object chosen = ((java.util.Optional<?>)pick.invoke(list, random.at(x, 0, z))).orElse(null);
            if (chosen == null) {
               throw new DensityCodegen.Unsupported("surface rule WeightedRuleSource: an empty list");
            }

            int index = -1;
            for (int i = 0; i < children.size() && index < 0; i++) {
               if (children.get(i) == chosen) {
                  index = i;
               }
            }

            if (index < 0) {
               index = children.size();
               children.add(chosen);
            }

            picks[x * 16 + z] = index;
         }
      }

      StringBuilder text = new StringBuilder(line("int w = c.np[%d + (((c.x & 15) << 4) | (c.z & 15))];", this.noises.intData(picks)));
      for (int i = 0; i < children.size(); i++) {
         text.append(line("if (w == %d) return %s(c);", i, this.rule(children.get(i))));
      }

      return text + line("return -1;");
   }

   /** SurfaceSystem.getBand with FreeTerraForged's safe y (Math.floorMod(y, 192) + 3840) and the clay band table. */
   private String bandlands() throws ReflectiveOperationException {
      BlockState[] bands = (BlockState[])field(this.system, "clayBands");
      String noise = this.noises.normalNoise(field(this.system, "clayBandsOffsetNoise"));
      // The bands come from the world's seed: data (DensityCodegen.intData), not a table in the code, so the program is
      // the same for every world and its compiled form is kept (VanillaKernels.mc_long_data).
      int[] states = new int[bands.length];
      for (int i = 0; i < bands.length; i++) {
         states[i] = this.state(bands[i]);
      }

      int at = this.noises.intData(states);
      return line("int y = ((c.y % 192) + 192) % 192 + 3840;") + line("int i = (int)sf_round(%s, (double)c.x, 0.0, (double)c.z) * 4.0);", noise)
         + line("return c.np[%d + (y + i + %d) %% %d];", at, bands.length, bands.length);
   }

   /**
    * Lithostitched's bandlands (lithostitched:bandlands, CliffTree's cliffs): a band table of its registry's, indexed as
    * vanilla's by y plus the clay band offset noise (Bandlands.getBand). The table is filled from the world's seed at the
    * first buildSurface, which may come after this: filled here with the mod's own method and the random its hook makes,
    * so the CPU's chunks read the very same table. An index below 0 (y under about -190, in worlds deeper than vanilla's)
    * makes the mod's own code throw; here it wraps around.
    */
   private String lithostitchedBands(Object node) throws ReflectiveOperationException {
      if (!node.getClass().getName().startsWith("dev.worldgen.lithostitched.")) {
         throw new DensityCodegen.Unsupported("surface rule " + described(node, "BandlandsRule"));
      }

      Object options = ((net.minecraft.core.Holder<?>)field(node, "options")).value();
      if (field(options, "filledBandlands") == null) {
         net.minecraft.world.level.levelgen.PositionalRandomFactory random =
            (net.minecraft.world.level.levelgen.PositionalRandomFactory)field(this.system, "noiseRandom");
         Names.method(options.getClass(), "fillBands", net.minecraft.util.RandomSource.class).invoke(options, random.fromHashOf("minecraft:clay_bands"));
      }

      BlockState[] bands = (BlockState[])field(options, "filledBandlands");
      int[] states = new int[bands.length];
      for (int i = 0; i < bands.length; i++) {
         states[i] = this.state(bands[i]);
      }

      String noise = this.noises.normalNoise(field(this.system, "clayBandsOffsetNoise"));
      int at = this.noises.intData(states);
      return line("int i = (c.y + (int)sf_round(%s, (double)c.x, 0.0, (double)c.z) * 4.0)) %% %d;", noise, bands.length)
         + line("return c.np[%d + (i < 0 ? i + %d : i)];", at, bands.length);
   }

   /**
    * Lithostitched's sample_density: a density function at the block, in a range. Its apply gives the function this world's
    * noises (its own DensityFunctionWrapper), wraps it for the chunk's NoiseChunk and asks it as a single point, so only a
    * FlatCache changes the answer ({@link DensityCodegen#flatCaches}). The range compares as Double.compareTo.
    */
   private String sampleDensity(Object node, String kind) throws ReflectiveOperationException {
      if (!node.getClass().getName().startsWith("dev.worldgen.lithostitched.")) {
         throw new DensityCodegen.Unsupported("surface condition " + described(node, kind));
      }

      boolean first = this.densityWrapper == null;
      if (first) {
         ClassLoader loader = node.getClass().getClassLoader();
         long seed = (Long)Class.forName("dev.worldgen.lithostitched.duck.SeedAccessor", false, loader).getMethod("getSeed").invoke(this.random);
         this.densityWrapper = (DensityFunction.Visitor)Class.forName("dev.worldgen.lithostitched.api.worldgen.util.DensityFunctionWrapper", true, loader)
            .getConstructor(long.class, boolean.class, RandomState.class, PositionalRandomFactory.class)
            .newInstance(seed, false, this.random, field(this.random, "random"));
         this.noises.flatCaches();
      }

      String function = this.noises.function(((DensityFunction)field(node, "densityFunction")).mapAll(this.densityWrapper));
      if (!this.noises.cellSamplers().isEmpty()) {
         throw new DensityCodegen.Unsupported("surface condition " + described(node, kind) + " over FreeTerraForged's cells");
      }

      if (first) {
         this.code.append(VanillaKernels.DENSITY);
      }

      this.code.append(this.noises.takeCode());
      Object range = field(node, "range");
      double min = ((Number)field(range, "minInclusive")).doubleValue();
      double max = ((Number)field(range, "maxInclusive")).doubleValue();
      if (Double.isNaN(min) || Double.isNaN(max)) {
         throw new DensityCodegen.Unsupported("surface condition " + described(node, kind) + " with a NaN range");
      }

      // compareTo puts -0.0 below 0.0, and NaN above everything.
      return line("DCtx d;") + line("d.cells = 0;") + line("d.point = 0;") + line("d.points = 0;") + line("d.grid = 0;") + line("d.x = c.x;") + line("d.y = c.y;") + line("d.z = c.z;") + line("d.nd = c.nd;") + line("d.np = c.np;")
         + line("double v = %s(d);", function)
         + (Double.doubleToRawLongBits(min) == 0L ? line("if (v == 0.0 && signbit(v)) return false;") : "")
         + (Double.doubleToRawLongBits(max) == Long.MIN_VALUE ? line("if (v == 0.0 && !signbit(v)) return false;") : "")
         + line("return v >= %s && v <= %s;", DensityCodegen.lit(min), DensityCodegen.lit(max));
   }

   private String condition(Object node) throws ReflectiveOperationException {
      String known = this.conditions.get(node);
      if (known != null) {
         return known;
      }

      String kind = kind(node);
      this.kinds.merge(kind, 1, Integer::sum);
      String body = switch (kind) {
         case "SurfaceRules$BiomeConditionSource" -> this.biomeCondition(node);
         // C1: Lithostitched's conditions: all of / any of (in order, stopping as Java's loops do), a biome HolderSet.
         case "AllOfCondition", "AnyOfCondition" -> {
            boolean all = kind.equals("AllOfCondition");
            StringBuilder text = new StringBuilder();
            for (Object child : (List<?>)field(node, "conditions")) {
               text.append(line(all ? "if (!%s(c)) return false;" : "if (%s(c)) return true;", this.condition(child)));
            }

            yield text + line(all ? "return true;" : "return false;");
         }
         case "BiomeCondition" -> this.biomeMask(holderKeys(field(node, "biomes")));
         case "SurfaceRules$NoiseThresholdConditionSource" -> {
            @SuppressWarnings("unchecked")
            NormalNoise noise = this.random.getOrCreateNoise((ResourceKey<NormalNoise.NoiseParameters>)field(node, "noise"));
            yield line("double d = %s, (double)c.x, 0.0, (double)c.z);", this.noises.normalNoise(noise))
               + line("return d >= %s && d <= %s;", DensityCodegen.lit((Double)field(node, "minThreshold")), DensityCodegen.lit((Double)field(node, "maxThreshold")));
         }
         // VanillaBackport's sulfur caves: the noise threshold of a 3D noise at the block (its context's sampler, cached per
         // block, is RandomState.getOrCreateNoise(key).getValue(x, y, z)).
         case "SpatialNoiseThresholdConditionSource" -> {
            @SuppressWarnings("unchecked")
            NormalNoise noise = this.random.getOrCreateNoise((ResourceKey<NormalNoise.NoiseParameters>)field(node, "noise"));
            yield line("double d = %s, (double)c.x, (double)c.y, (double)c.z);", this.noises.normalNoise(noise))
               + line("return d >= %s && d <= %s;", DensityCodegen.lit((Double)field(node, "minThreshold")), DensityCodegen.lit((Double)field(node, "maxThreshold")));
         }
         case "SurfaceRules$VerticalGradientConditionSource" -> {
            int i = ((VerticalAnchor)field(node, "trueAtAndBelow")).resolveY(this.context);
            int j = ((VerticalAnchor)field(node, "falseAtAndAbove")).resolveY(this.context);
            Object factory = Mc.randomFactory(this.random, field(node, "randomName"));
            if (!kind(factory).equals("XoroshiroRandomSource$XoroshiroPositionalRandomFactory")) {
               throw new DensityCodegen.Unsupported("positional random " + kind(factory));
            }

            yield line("int k = c.y;") + line("if (k <= %d) return true;", i) + line("if (k >= %d) return false;", j)
               + line("double d0 = sf_map((double)k, (double)%d, (double)%d, 1.0, 0.0);", i, j)
               + line("Xrs r = mc_random_at(mc_long_data(c.nd + %d), mc_long_data(c.nd + %d), c.x, k, c.z);", this.noises.longData((Long)field(factory, "seedLo")),
                  this.noises.longData((Long)field(factory, "seedHi")))
               + line("return (double)mc_next_float(r) < d0;");
         }
         case "SurfaceRules$YConditionSource" -> line("return c.y + (%s ? c.stoneAbove : 0) >= %d + c.depth * %d;", (Boolean)field(node, "addStoneDepth"),
            ((VerticalAnchor)field(node, "anchor")).resolveY(this.context), (Integer)field(node, "surfaceDepthMultiplier"));
         case "SurfaceRules$WaterConditionSource" -> line("return c.water == (-2147483647 - 1) || c.y + (%s ? c.stoneAbove : 0) >= c.water + %d + c.depth * %d;",
            (Boolean)field(node, "addStoneDepth"), (Integer)field(node, "offset"), (Integer)field(node, "surfaceDepthMultiplier"));
         case "SurfaceRules$StoneDepthCheck" -> {
            boolean ceiling = ((Enum<?>)field(node, "surfaceType")).name().equals("CEILING");
            int range = (Integer)field(node, "secondaryDepthRange");
            yield line("int i = %s;", ceiling ? "c.stoneBelow" : "c.stoneAbove") + line("int j = %s;", (Boolean)field(node, "addSurfaceDepth") ? "c.depth" : "0")
               + line("int k = %s;", range == 0 ? "0" : "sf_d2i(sf_map(c.secondary, -1.0, 1.0, 0.0, (double)" + range + "))")
               + line("return i <= 1 + %d + j + k;", (Integer)field(node, "offset"));
         }
         // C1: Lithostitched's SlopeCondition (InclusiveRange.isValueInRange of the neighbours' height difference).
         case "SlopeCondition" -> {
            Object range = field(node, "threshold");
            yield line("return c.slope >= %d && c.slope <= %d;", (Integer)field(range, "minInclusive"), (Integer)field(range, "maxInclusive"));
         }
         case "SampleDensityCondition" -> this.sampleDensity(node, kind);
         // Nature's Spirit 2.4's slope (cliff rock): the height difference north to south or west to east, either way, at
         // least this much; the neighbours clamped to the chunk as vanilla's steep test does.
         case "Slope" -> {
            if (!node.getClass().getName().equals("net.hibiscus.natures_spirit.world.misc.Slope")) {
               throw new DensityCodegen.Unsupported("surface condition " + described(node, kind));
            }

            int distance = (Integer)field(node, "sampleDistance");
            if (distance != 1) {
               throw new DensityCodegen.Unsupported("surface condition " + described(node, kind) + " with sample_distance " + distance);
            }

            yield line("return c.rise >= %d;", (Integer)field(node, "heightDifference"));
         }
         case "SurfaceRules$NotConditionSource" -> line("return !%s(c);", this.condition(field(node, "target")));
         case "SurfaceRules$Hole" -> line("return c.depth <= 0;");
         // ChunkBoundarySafeSteepCondition: FreeTerraForged 1.0.0061's own (ftf/FtfSteep).
         case "SurfaceRules$Steep", "ChunkBoundarySafeSteepCondition" -> line("return c.steep != 0;");
         case "SurfaceRules$Temperature" -> line("return c.cold != 0;");
         case "SurfaceRules$AbovePreliminarySurface" -> line("return c.y >= c.minSurface;");
         // The Still Life FTF bridge's surface_layer (its cave floor guard): in the solid run that reaches the column's
         // highest solid block (SurfaceLayer.Test: blockY + stoneDepthAbove - 1 >= the solid top).
         case "SurfaceLayer" -> {
            if (!node.getClass().getName().equals("stilllife.ftfbridge.SurfaceLayer")) {
               throw new DensityCodegen.Unsupported("surface condition " + described(node, kind));
            }

            if (!this.solidTop) {
               this.solidTop = true;
               this.code.insert(0, "#define WGA_SOLID_TOP 1\n");
            }

            yield line("return c.y + c.stoneAbove - 1 >= c.solidTop;");
         }
         // Natural Philosophy's conditions (NPSurfaceConditions).
         case "NPConditionSources$UnderwaterConditionSource" -> line("return c.water != (-2147483647 - 1)%s;",
            (Boolean)field(node, "shallow") ? " && c.y + c.stoneAbove >= c.water - 6 - c.depth" : "");
         case "NPConditionSources$CaveDepthConditionSource" -> this.live(line("return np_cave(c, %d);", (Integer)field(node, "depth")));
         case "NPConditionSources$CliffConditionSource" -> this.live(line("return np_cliff(c);"));
         case "NPConditionSources$FlatConditionSource" -> this.live(line("return c.npFlat != 0;"));
         case "NPConditionSources$FlatLiquidConditionSource" -> this.live(line("return np_flat_liquid(c);"));
         // No Man's Land's conditions: two conditions both / either (Java's && and ||), the biome in any of its tags, and
         // its y test in floats (BelowOrEqualToYConditionSource.YCondition.compute: the offset added twice, as there).
         case "AndConditionSource", "OrConditionSource" -> {
            noMansLand(node);
            yield line("return %s(c) %s %s(c);", this.condition(field(node, "target1")), kind.equals("AndConditionSource") ? "&&" : "||",
               this.condition(field(node, "target2")));
         }
         case "BiomeTagConditionSource" -> {
            noMansLand(node);
            List<Object> keys = new java.util.ArrayList<>();
            for (Map.Entry<ResourceKey<Biome>, Biome> entry : this.biomes.entrySet()) {
               net.minecraft.core.Holder<Biome> holder = Mc.holder(this.biomes, entry.getKey());
               for (Object tag : (List<?>)field(node, "biomeTags")) {
                  @SuppressWarnings("unchecked")
                  net.minecraft.tags.TagKey<Biome> biomeTag = (net.minecraft.tags.TagKey<Biome>)tag;
                  if (holder.is(biomeTag)) {
                     keys.add(entry.getKey());
                     break;
                  }
               }
            }

            yield this.biomeMask(keys);
         }
         case "BelowOrEqualToYConditionSource" -> {
            noMansLand(node);
            String offset = floatLit((Float)field(node, "offset"));
            yield line("float y = (float)c.y + %s;", offset) + ((Boolean)field(node, "useSurfacePosition") ? line("y += (float)c.stoneAbove;") : "")
               + line("y += ((float)c.depth - 2.5f) / 2.5f * %s;", floatLit((Float)field(node, "noiseMultiplier")))
               + line("return y + %s <= (float)%d;", offset, ((VerticalAnchor)field(node, "anchor")).resolveY(this.context));
         }
         default -> {
            // Column conditions the CPU answers ({@link ColumnConditions}: Conquest ReTerraForged's beach and sea), a bit each.
            String described = described(node, kind);
            String id = ColumnConditions.IDS.stream().filter(listed -> described.endsWith("(" + listed + ")")).findFirst().orElse(null);
            int bit = id != null ? this.columns.bit(node, id) : -1;
            if (bit < 0) {
               throw new DensityCodegen.Unsupported("surface condition " + described);
            }

            yield line("return ((c.colFlags >> %d) & 1u) != 0u;", bit);
         }
      };
      String name = this.function("bool", "q", body);
      this.conditions.put(node, name);
      return name;
   }

   /** Writes a rule's or condition's function, or finds the one with the same body (its children come first, so equal trees end up as one); returns its name. */
   private String function(String type, String prefix, String body) {
      String known = this.written.get(type + body);
      if (known != null) {
         return known;
      }

      String name = prefix + this.next++;
      this.code.append("__device__ __noinline__ ").append(type).append(' ').append(name).append("(const SCtx& c) {\n").append(body).append("}\n");
      this.written.put(type + body, name);
      return name;
   }

   /** Writes a table, or finds the one with the same values; returns its name. */
   private String table(String type, String prefix, int size, CharSequence values) {
      String key = type + " table " + values;
      String known = this.written.get(key);
      if (known != null) {
         return known;
      }

      String name = prefix + this.next++;
      this.code.append("__device__ const ").append(type).append(' ').append(name).append('[').append(size).append("] = {").append(values).append("};\n");
      this.written.put(key, name);
      return name;
   }

   /** No Man's Land's nodes have common names: another mod's class of the same name has no GPU version. */
   private static void noMansLand(Object node) {
      if (!Names.className(node.getClass()).startsWith("com.farcr.nomansland.")) {
         throw new DensityCodegen.Unsupported("surface node " + Names.className(node.getClass()));
      }
   }

   /** A float as a C float literal that reads back as the same float (Float.toString is the shortest that does). */
   private static String floatLit(float value) {
      if (!Float.isFinite(value)) {
         throw new DensityCodegen.Unsupported("surface condition with float " + value);
      }

      return Float.toString(value) + "f";
   }

   private String biomeCondition(Object node) throws ReflectiveOperationException {
      return this.biomeMask((List<?>)field(node, "biomes"));
   }

   /** C1: a HolderSet's biome keys (Lithostitched's BiomeCondition tests HolderSet.contains of the block's biome). */
   private static List<Object> holderKeys(Object set) {
      List<Object> keys = new java.util.ArrayList<>();
      for (Object holder : (Iterable<?>)set) {
         ((net.minecraft.core.Holder<?>)holder).unwrapKey().ifPresent(keys::add);
      }

      return keys;
   }

   /** C1: Regions Unexplored's ConfigRuleSource: its on_enabled or on_disabled rule, as RUConfigHandler.COMMON.test(key) says. */
   private static Object configBranch(Object node) throws ReflectiveOperationException {
      Class<?> handler = Names.forName("net.regions_unexplored.config.RUConfigHandler", true, node.getClass().getClassLoader());
      Object common = Names.field(handler, "COMMON").get(null);
      java.lang.reflect.Method test = Names.method(common.getClass(), "test", String.class);
      boolean enabled = (Boolean)test.invoke(common, (String)field(node, "key"));
      return field(node, enabled ? "onEnabled" : "onDisabled");
   }

   private String biomeMask(List<?> keys) {
      int words = Math.max(1, (this.biomes.size() + 31) / 32);
      return line("return sf_in(c.biome, %s, %d);", this.maskTable(keys), words);
   }

   /** A biome id bit table of the registry's biomes in this namespace (TerraBlender's per-namespace rules); returns its name. */
   private String namespaceMask(String namespace) {
      List<Object> keys = new ArrayList<>();
      String prefix = namespace + ":";
      for (int id = 0; id < this.biomes.size(); id++) {
         Biome biome = this.biomes.byId(id);
         String name = biome == null ? null : Mc.name(this.biomes, biome);
         if (name != null && name.startsWith(prefix)) {
            keys.add(Mc.key(net.minecraft.core.registries.Registries.BIOME, namespace, name.substring(prefix.length())));
         }
      }

      return this.maskTable(keys);
   }

   /** A biome id bit table of these keys; returns its name. */
   private String maskTable(List<?> keys) {
      int words = Math.max(1, (this.biomes.size() + 31) / 32);
      int[] mask = new int[words];
      for (Object key : keys) {
         @SuppressWarnings("unchecked")
         Biome biome = Mc.value(this.biomes, (ResourceKey<Biome>)key);
         if (biome != null) {
            int id = this.biomes.getId(biome);
            mask[id >> 5] |= 1 << (id & 31);
         }
      }

      StringBuilder table = new StringBuilder();
      for (int i = 0; i < words; i++) {
         table.append(i == 0 ? "" : ", ").append(Integer.toUnsignedString(mask[i])).append('u');
      }

      return this.table("unsigned int", "m", words, table);
   }

   private static String line(String format, Object... arguments) {
      return "    " + (arguments.length == 0 ? format : String.format(Locale.ROOT, format, arguments)) + "\n";
   }

   static Object field(Object target, String name) throws ReflectiveOperationException {
      for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
         try {
            Field field = Names.declaredField(type, name);
            field.setAccessible(true);
            return field.get(target);
         } catch (NoSuchFieldException ignored) {
         }
      }

      if (target.getClass().isRecord()) {
         Method accessor = Names.declaredMethod(target.getClass(), name);
         accessor.setAccessible(true);
         return accessor.invoke(target);
      }

      throw new NoSuchFieldException(Names.className(target.getClass()) + "." + name);
   }
}
