package com.wgaccel.gpu;

import com.wgaccel.platform.Names;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * GPU step G1.3, whole trees: turns FreeTerraForged's noise trees into CUDA C. Every distinct node becomes one
 * {@code __device__} function {@code nK(x, z, seed, u, ns)} calling its children's functions (constants and holders are
 * written in place), each kind written operation for operation like its Java compute, using the leaf noises and
 * helpers in {@link NoiseKernels}. Values FreeTerraForged works out from the children's ranges on every call
 * (minValue, maxValue) are worked out once here with the same float operations and written in as exact hex floats.
 * {@code u} is set when a pow result might round differently from Java's (see {@link NoiseKernels#TREES}); such values
 * are worked out on the CPU instead.
 * <p>
 * A function's text holds only what the node is, not which node it is: the seeds of a node and of everything below it are
 * one block of ints, {@code ns} points at the block, and a call hands a child its part of it ({@code ns + 5}). Nodes that
 * differ only in their seeds so share one function (FreeTerraForged's terrain: 770 nodes, 436 functions), which
 * is that much less for the driver to compile.
 * <p>
 * The seeds ({@link #seeds}) are not in the text but read from the array {@code ns}: the compiled program is kept on disk
 * by its text, and with the world's seed in it every new world compiled it again (31 Dec 2026: 9 s on an RX 9070 XT, 26 s
 * through NVIDIA's OpenCL).
 * <p>
 * It reads the nodes only by reflection (kinds by simple class name, fields by record component name), so the
 * standalone check can drive it with stand-in records; the tables come from FreeTerraForged's NoiseUtil.
 */
public final class NoiseCodegen {
   /** A kind with no CUDA version yet (a node, a domain or a curve function), so its node and those above it stay on the CPU. */
   public static final class Unsupported extends RuntimeException {
      public final String kind;

      Unsupported(String kind) {
         super(kind, null, false, false);
         this.kind = kind;
      }
   }

   /** A node's function (or a domain's two) and the seeds of the node and everything below it, as the function reads them. */
   private record Emitted(String[] names, int[] seeds) {
   }

   /** The seeds of the node being written: its own and its children's blocks, each child's once. */
   private static final class Block {
      final IntArrayList seeds = new IntArrayList();
      final Map<Object, Integer> children = new IdentityHashMap<>();

      String at(Object child, int[] block) {
         int at = this.children.computeIfAbsent(child, key -> {
            int start = this.seeds.size();
            this.seeds.addElements(start, block);
            if (this.seeds.size() > MAX_SEEDS) {
               throw new Unsupported("over " + MAX_SEEDS + " seeds in one tree");
            }

            return start;
         });
         return block.length == 0 || at == 0 ? "ns" : "ns + " + at;
      }
   }

   private static final int MAX_SEEDS = 1 << 18;
   private final Map<Object, Emitted> emitted = new IdentityHashMap<>();
   /** The names of the functions and constant arrays already written, by their text. */
   private final Map<String, String[]> written = new HashMap<>();
   private final IntArrayList seeds = new IntArrayList();
   private Block block;
   private final Map<Object, Integer> ids = new IdentityHashMap<>();
   private final Map<Object, String> failed = new IdentityHashMap<>();
   private final Map<Object, Long> costs = new IdentityHashMap<>();
   private final Set<Object> children = Collections.newSetFromMap(new IdentityHashMap<>());
   private final StringBuilder code = new StringBuilder();
   private final String tables;
   private int next;
   private int arrays;

   /**
    * @param grad24 FTF's GRAD_2D_24 as x, y pairs (64 floats)
    * @param cell FTF's CELL_2D as x, y pairs (512 floats)
    * @param sin FTF's sine table (a power of two long)
    * @param radToIndex FTF's radians-to-index factor for the sine table
    */
   public NoiseCodegen(float[] grad24, float[] cell, float[] sin, float radToIndex) {
      if (Integer.bitCount(sin.length) != 1) {
         throw new IllegalArgumentException("sine table length " + sin.length);
      }

      this.tables = array("FTF_G24", grad24) + array("FTF_CELL", cell) + array("FTF_SIN", sin)
         + "#define FTF_SIN_MASK " + (sin.length - 1) + "\n#define FTF_RAD_TO_INDEX " + lit(radToIndex) + "\n";
   }

   private NoiseCodegen(String tables) {
      this.tables = tables;
   }

   /**
    * The code these trees would get alone, the same for every world seed: to put groups of trees in an order of their own
    * when the list they come from is shuffled by the seed (FreeTerraForged's terrain types). Groups with the same shape
    * give the same text either way round.
    */
   public String shape(List<?> nodes) throws ReflectiveOperationException {
      NoiseCodegen alone = new NoiseCodegen(this.tables);
      for (Object node : nodes) {
         try {
            alone.code.append(alone.root(node, "x", "z", "seed")).append('\n');
         } catch (Unsupported missing) {
            alone.code.append("no ").append(missing.kind).append('\n');
         }
      }

      return alone.code.toString();
   }

   /** The array ns the kernels take: the seeds of the {@link #root} calls made so far. */
   public int[] seeds() {
      return this.seeds.isEmpty() ? new int[1] : this.seeds.toIntArray();
   }

   /**
    * A kernel's call of a tree at (x, z, seed), given as C expressions, with u and ns in scope. Each one adds the tree's
    * seeds to {@link #seeds} (also for a tree called before: the text must not tell which trees are the same object).
    */
   public String root(Object node, String x, String z, String seed) throws ReflectiveOperationException {
      Emitted function = this.emit(node);
      int at = function.seeds.length == 0 ? 0 : this.seeds.size();
      this.seeds.addElements(this.seeds.size(), function.seeds);
      return function.names[0] + "(" + x + ", " + z + ", " + seed + ", u, ns" + (at == 0 ? "" : " + " + at) + ")";
   }

   /** A seed as an expression reading it from the node's block. */
   private String seed(Map<String, Object> c, String name) {
      this.block.seeds.add((int)(Integer)c.get(name));
      return "ns[" + (this.block.seeds.size() - 1) + "]";
   }

   /**
    * The whole CUDA source: the leaf noises, the tables, the helpers, every node emitted so far and the check kernel
    * (row first + blockIdx.y is the entry of roots, {@link #root} calls at x, z, seed; points from offset on; out and unsure point at the first row).
    */
   public String source(List<String> roots) {
      StringBuilder kernel = new StringBuilder("""
         extern "C" __global__ void treeCheck(const float* xs, const float* zs, const int* seeds, int points, int first, int offset, float* out,
                                              int* unsure, const int* ns) {
             int p = offset + blockIdx.x * blockDim.x + threadIdx.x;
             if (p >= points) return;
             int u = 0;
             float x = xs[p];
             float z = zs[p];
             int seed = seeds[p];
             float v;
             switch (first + (int)blockIdx.y) {
         """);
      for (int i = 0; i < roots.size(); i++) {
         kernel.append("    case ").append(i).append(": v = ").append(roots.get(i)).append("; break;\n");
      }

      kernel.append("""
                 default: v = 0.0f;
             }
             out[blockIdx.y * points + p] = v;
             unsure[blockIdx.y * points + p] = u;
         }
         """);
      return NoiseKernels.LATTICE + NoiseKernels.NOISE_UTIL + NoiseKernels.PERLIN + NoiseKernels.RIDGE + NoiseKernels.SIMPLEX + NoiseKernels.PERLIN2 + NoiseKernels.WORLEY
         + NoiseKernels.JAVA_MATH + this.tables + NoiseKernels.TREES + this.code + kernel;
   }

   /** Writes the node's function and everything below it, once; throws {@link Unsupported}. */
   public void function(Object node) throws ReflectiveOperationException {
      this.emit(node);
   }

   private Emitted emit(Object node) throws ReflectiveOperationException {
      Emitted known = this.emitted.get(node);
      if (known != null) {
         return known;
      }

      String missing = this.failed.get(node);
      if (missing != null) {
         throw new Unsupported(missing);
      }

      Block outer = this.block;
      this.block = new Block();
      try {
         String[] names = this.write("n", this.body(node));
         Emitted made = new Emitted(names, this.block.seeds.toIntArray());
         this.emitted.put(node, made);
         this.ids.put(node, this.ids.size());
         return made;
      } catch (Unsupported unsupported) {
         this.failed.put(node, unsupported.kind);
         throw unsupported;
      } finally {
         this.block = outer;
      }
   }

   /** Writes a function per body (a node's one, a domain's two), unless the same text was written before; their names. */
   private String[] write(String prefix, String... bodies) {
      return this.written.computeIfAbsent(prefix + String.join("\0", bodies), key -> {
         String name = prefix + this.next++;
         String[] names = new String[bodies.length];
         for (int i = 0; i < bodies.length; i++) {
            names[i] = bodies.length == 1 ? name : name + (i == 0 ? "x" : "z");
            this.code.append("__device__ __noinline__ float ").append(names[i]).append("(float x, float z, int seed, int& u, const int* ns) {\n")
               .append(bodies[i]).append("}\n");
         }

         return names;
      });
   }

   /** The node's function number (emission order: children before parents), or -1. */
   public int id(Object node) {
      return this.ids.getOrDefault(node, -1);
   }

   /** Whether another emitted node or domain uses this node (if not, it is the top of a tree). */
   public boolean isChild(Object node) {
      return this.children.contains(node);
   }

   /** A rough count of noise samples per evaluation (to size the CPU's share of a check). */
   public long cost(Object node) throws ReflectiveOperationException {
      Long known = this.costs.get(node);
      if (known != null) {
         return known;
      }

      long cost = 1;
      String kind = kind(node);
      if (kind.equals("Constant")) {
         cost = 0;
      } else {
         Map<String, Object> c = components(node);
         long multiplier = kind.equals("Erosion") ? 1 + 25L * (Integer)c.get("octaves") : 1;
         if (c.get("octaves") instanceof Integer octaves) {
            cost += octaves;
         }

         for (Object value : c.values()) {
            if (value != null && (value.getClass().isRecord() || kind(value).equals("Reference"))) {
               cost += multiplier * this.cost(value instanceof Record ? value : invoke(value, "value"));
            }
         }
      }

      this.costs.put(node, cost);
      return cost;
   }

   /** A class's simple name (an enum constant's enum name). */
   public static String kind(Object object) {
      if (object instanceof Enum<?> constant) {
         return Names.simpleName(constant.getDeclaringClass());
      }

      String name = Names.simpleName(object.getClass());
      return name.isEmpty() ? Names.className(object.getClass()) : name;
   }

   /** The C expression for a node at (x, z, seed): a constant or holder in place, otherwise a call. */
   private String call(Object node, String x, String z, String seed) throws ReflectiveOperationException {
      String kind = kind(node);
      if (kind.equals("Constant")) {
         return lit((Float)components(node).get("value"));
      }

      if (kind.equals("HolderHolder")) {
         Object holder = components(node).get("holder");
         if (!(Boolean)invoke(holder, "isBound")) {
            throw new Unsupported("unbound holder");
         }

         return this.call(invoke(holder, "value"), x, z, seed);
      }

      this.children.add(node);
      Emitted function = this.emit(node);
      return function.names[0] + "(" + x + ", " + z + ", " + seed + ", u, " + this.block.at(node, function.seeds) + ")";
   }

   private String call(Object node) throws ReflectiveOperationException {
      return this.call(node, "x", "z", "seed");
   }

   private String body(Object node) throws ReflectiveOperationException {
      String kind = kind(node);
      Map<String, Object> c = components(node);
      return switch (kind) {
         // A tree that is only a constant or a holder (a populator's noise can be): as call() places them inline.
         case "Constant", "HolderHolder" -> line("return %s;", this.call(node));
         case "Perlin" -> line("return ftf_perlin(x, z, %s, %s, %s, %s, %s, %d, %s, %s);", this.seed(c, "seed"), f(c, "frequency"), i(c, "octaves"),
            f(c, "lacunarity"), f(c, "gain"), ordinal(c, "interpolation"), f(c, "min"), f(c, "max"));
         case "Perlin2" -> line("return ftf_perlin2(FTF_G24, x, z, %s, %s, %s, %s, %s, %d, %s, %s);", this.seed(c, "seed"), f(c, "frequency"),
            i(c, "octaves"), f(c, "lacunarity"), f(c, "gain"), ordinal(c, "interpolation"), f(c, "min"), f(c, "max"));
         case "PerlinRidge", "Billow" -> line("return ftf_ridge(x, z, seed, %s, %s, %s, %s, %d, %s, %s, %s, %d);", f(c, "frequency"),
            i(c, "octaves"), f(c, "lacunarity"), f(c, "gain"), ordinal(c, "interpolation"), this.constArray((float[])c.get("spectralWeights")),
            f(c, "min"), f(c, "max"), kind.equals("Billow") ? 1 : 0);
         case "Simplex", "Simplex2" -> line("return ftf_simplex(FTF_G24, x, z, seed, %s, %s, %s, %s, %s, %s, %s);", f(c, "frequency"),
            i(c, "octaves"), f(c, "lacunarity"), f(c, "gain"), f(c, "min"), f(c, "max"), lit(kind.equals("Simplex") ? 79.869484F : 99.83685F));
         case "Worley" -> this.worley(c);
         case "WorleyEdge" -> {
            Object edge = c.get("edgeFunction");
            yield line("return ftf_worley_edge(FTF_CELL, x, z, seed, %s, %s, %d, %d, %s, %s, %s);", f(c, "frequency"), f(c, "distance"),
               ordinal(c, "distanceFunction"), ((Enum<?>)edge).ordinal(), lit((Float)invoke(edge, "min")), lit((Float)invoke(edge, "max")),
               lit((Float)invoke(edge, "range")));
         }
         case "Cubic" -> line("return ftf_cubic(x, z, seed, %s, %s, %s, %s, %s, %s);", f(c, "frequency"), i(c, "octaves"), f(c, "lacunarity"),
            f(c, "gain"), f(c, "minValue"), f(c, "maxValue"));
         case "Add" -> line("return %s + %s;", this.call(c.get("input1")), this.call(c.get("input2")));
         case "Multiply" -> line("float a = %s;", this.call(c.get("input1"))) + line("return a != 0.0f ? a * %s : 0.0f;", this.call(c.get("input2")));
         case "Min" -> line("return java_minf(%s, %s);", this.call(c.get("input1")), this.call(c.get("input2")));
         case "Max" -> line("return java_maxf(%s, %s);", this.call(c.get("input1")), this.call(c.get("input2")));
         case "Clamp" -> line("float v = %s;", this.call(c.get("input"))) + line("float lo = %s;", this.call(c.get("min")))
            + line("float hi = %s;", this.call(c.get("max"))) + line("return ftf_clamp(v, lo, hi);");
         case "Map" -> {
            Object alpha = c.get("alpha");
            float alphaMin = minValue(alpha);
            float alphaMax = maxValue(alpha);
            yield line("float v = %s;", this.call(alpha)) + line("float a = (v - %s) / %s;", lit(alphaMin), lit(alphaMax - alphaMin))
               + line("float lo = %s;", this.call(c.get("from"))) + line("float hi = %s;", this.call(c.get("to"))) + line("return lo + a * (hi - lo);");
         }
         case "Blend" -> this.blend(c);
         case "Alpha" -> line("float i = %s;", this.call(c.get("input"))) + line("float a = %s;", this.call(c.get("alpha")))
            + line("return i * a + (1.0f - a);");
         case "Threshold" -> line("float v = %s;", this.call(c.get("input"))) + line("float t = %s;", this.call(c.get("threshold")))
            + line("return v > t ? %s : %s;", this.call(c.get("upper")), this.call(c.get("lower")));
         case "Power" -> line("return ftf_pow(%s, %s, u);", this.call(c.get("input")), f(c, "power"));
         case "ShiftSeed" -> line("return %s;", this.call(c.get("input"), "x", "z", "ftf_add(seed, " + this.seed(c, "shift") + ")"));
         case "Cache2d" -> line("return %s;", this.call(c.get("noise")));
         case "Warp" -> {
            String[] domain = this.domain(c.get("domain"), "x", "z");
            yield line("float wx = x + %s;", domain[0]) + line("float wz = z + %s;", domain[1])
               + line("return %s;", this.call(c.get("input"), "wx", "wz", "seed"));
         }
         // Not one of FreeTerraForged's: 1.0.0083's climate warp (com.wgaccel.ftf.FtfClimateGpu.ClimateWarp).
         case "ClimateWarp" -> line("float wx = x + %s * %s + %s * %s;", this.call(c.get("warpX")), f(c, "strength"), this.call(c.get("fineX")), f(c, "fineStrength"))
            + line("float wz = z + %s * %s + %s * %s;", this.call(c.get("warpZ")), f(c, "strength"), this.call(c.get("fineZ")), f(c, "fineStrength"))
            + line("return %s;", this.call(c.get("input"), "wx", "wz", "seed"));
         case "Erosion" -> this.erosion(c);
         case "PowerCurve" -> {
            float mid = (Float)c.get("mid");
            float min = (Float)c.get("min");
            float max = (Float)c.get("max");
            yield line("float v = %s;", this.call(c.get("input")))
               + line("if (v >= %s) { v = %s + ftf_pow(v - %s, %s, u); } else { v = %s - ftf_pow(%s - v, %s, u); }", lit(mid), lit(mid), lit(mid),
                  f(c, "power"), lit(mid), lit(mid), f(c, "power"))
               + line("return ftf_map(v, %s, %s, %s);", lit(min), lit(max), lit(max - min));
         }
         case "Invert" -> {
            Object input = c.get("input");
            float min = minValue(input);
            float max = maxValue(input);
            yield line("return %s - ftf_clamp(%s, %s, %s);", lit(max), this.call(input), lit(min), lit(max));
         }
         case "Boost" -> line("float v = %s;", this.call(c.get("input"))) + line("for (int i = 0; i < %s; i++) v = ftf_pow(v, 1.0f - v, u);",
            i(c, "iterations")) + line("return v;");
         case "Steps" -> line("float nv = %s;", this.call(c.get("input"))) + line("float mn = %s;", this.call(c.get("slopeMin")))
            + line("float mx = %s;", this.call(c.get("slopeMax"))) + line("float sc = %s;", this.call(c.get("steps")))
            + line("float range = mx - mn;") + line("if (range <= 0.0f) return (float)__float2int_rz(nv * sc) / sc;")
            + line("nv = 1.0f - nv;") + line("float value = (float)__float2int_rz(nv * sc) / sc;") + line("float delta = nv - value;")
            + line("float alpha = ftf_map(delta * sc, mn, mx, range);")
            + line("return 1.0f - ftf_lerp(value, nv, %s);", this.curve(c.get("slopeCurve"), "alpha"));
         case "Terrace" -> this.terrace(c);
         case "AdvancedTerrace" -> this.advancedTerrace(c, smoothSteps(node));
         case "Curve" -> line("float v = %s;", this.call(c.get("input"))) + line("return %s;", this.curve(c.get("curveFunction"), "v"));
         case "Gradient" -> line("float nv = %s;", this.call(c.get("input"))) + line("float ub = %s;", this.call(c.get("upper")))
            + line("if (nv > ub) return nv;") + line("float amount = %s;", this.call(c.get("strength")))
            + line("float lb = %s;", this.call(c.get("lower"))) + line("if (nv < lb) return ftf_pow(nv, 1.0f - amount, u);")
            + line("float alpha = 1.0f - (nv - lb) / (ub - lb);") + line("return ftf_pow(nv, 1.0f - amount * alpha, u);");
         case "Frequency" -> line("float fx = %s;", this.call(c.get("xFreq"))) + line("float fz = %s;", this.call(c.get("zFreq")))
            + line("return %s;", this.call(c.get("input"), "x * fx", "z * fz", "seed"));
         case "LegacyMoisture" -> {
            int power = (Integer)c.get("power");
            String source = this.call(c.get("source"));
            yield power < 2 ? line("return %s;", source) : line("float n = %s;", source) + line("n = (n - 0.5f) * 2.0f;")
               + line("float v = ftf_copysign(ftf_powi(n, %d), n);", power) + line("return ftf_map(v, -1.0f, 1.0f, 2.0f);");
         }
         case "LegacyTemperature" -> line("float s = ftf_clamp(ftf_sin(z * %s), -1.0f, 1.0f);", f(c, "frequency"))
            + line("float v = ftf_copysign(ftf_powi(s, %s), s);", i(c, "power")) + line("return ftf_map(v, -1.0f, 1.0f, 2.0f);");
         // 1.0.0052's climate bands: 1 at z 0 (or the origin), 0 a band away, there and back again when repeating.
         case "Equator" -> line("float d = fabsf(z * %s);", f(c, "frequency")) + band(c);
         case "Radial" -> line("double r = sqrt((double)x * (double)x + (double)z * (double)z);")
            + line("float d = (float)(r * (double)%s);", lit(Math.abs((Float)c.get("frequency")))) + band(c);
         // 1.0.0104: 1 in the far north, 0 in the far south, once (z * frequency is exact in doubles).
         case "NorthSouth" -> line("double v = (double)z * (double)%s;", lit(Math.abs((Float)c.get("frequency"))))
            + line("float t = ftf_clamp((float)((v + 1.0) * 0.5), 0.0f, 1.0f);") + line("return 1.0f - ftf_interp(1, t);");
         default -> throw new Unsupported(kind);
      };
   }

   /** Equator's and Radial's end: d % 2 folded back (exact in floats without a fmod), or clamped; then 1 - CURVE3. */
   private static String band(Map<String, Object> c) {
      return ((Boolean)c.get("repeating") ? line("float m = d - 2.0f * floorf(d * 0.5f);") + line("float t = m <= 1.0f ? m : 2.0f - m;")
         : line("float t = ftf_clamp(d, 0.0f, 1.0f);")) + line("return 1.0f - ftf_interp(1, t);");
   }

   private String worley(Map<String, Object> c) throws ReflectiveOperationException {
      String cellFunction = ((Enum<?>)c.get("cellFunction")).name();
      if (!cellFunction.equals("NOISE_LOOKUP")) {
         return line("return ftf_worley(FTF_CELL, x, z, seed, %s, %s, %d, %d, %s, %s);", f(c, "frequency"), f(c, "distance"),
            ordinal(c, "distanceFunction"), ordinal(c, "cellFunction"), f(c, "min"), f(c, "max"));
      }

      return line("auto lookup = [&](float lx, float lz, int ls) { return %s; };", this.call(c.get("lookup"), "lx", "lz", "ls"))
         + line("return ftf_worley_lookup(lookup, x, z, seed, %s, %s, %d);", f(c, "frequency"), f(c, "distance"), ordinal(c, "distanceFunction"));
   }

   private String blend(Map<String, Object> c) throws ReflectiveOperationException {
      Object alpha = c.get("alpha");
      float alphaMin = minValue(alpha);
      float alphaMax = maxValue(alpha);
      float mid = alphaMin + (alphaMax - alphaMin) * (Float)c.get("mid");
      float range = (Float)c.get("range");
      float blendLower = Math.max(alphaMin, mid - range / 2.0F);
      float blendUpper = Math.min(alphaMax, mid + range / 2.0F);
      float blendRange = blendUpper - blendLower;
      String lower = this.call(c.get("lower"));
      String upper = this.call(c.get("upper"));
      return line("float a = %s;", this.call(alpha)) + line("if (a < %s) return %s;", lit(blendLower), lower)
         + line("if (a > %s) return %s;", lit(blendUpper), upper) + line("float t = (a - %s) / %s;", lit(blendLower), lit(blendRange))
         + line("return ftf_lerp(%s, %s, %s);", lower, upper, this.curve(c.get("interpolation"), "t"));
   }

   private String erosion(Map<String, Object> c) throws ReflectiveOperationException {
      Object input = c.get("input");
      String strength = f(c, "strength");
      String blend = switch (((Enum<?>)c.get("blendMode")).name()) {
         case "CONSTANT" -> "1.0f - " + strength;
         case "INPUT_LINEAR" -> "1.0f - " + strength + " * value";
         case "OUTPUT_LINEAR" -> "1.0f - " + strength + " * erosion";
         default -> throw new Unsupported("Erosion blend " + c.get("blendMode"));
      };
      return line("float value = %s;", this.call(input)) + line("auto input = [&](float px, float pz) { return %s; };", this.call(input, "px", "pz", "0"))
         + line("float erosion = ftf_erosion_value(input, %s, %s, %s, %s, %s, %s, x, z);", this.seed(c, "seed"), i(c, "octaves"), f(c, "gridSize"),
            f(c, "amplitude"), f(c, "lacunarity"), f(c, "distanceFallOff"))
         + line("return ftf_lerp(erosion, value, %s);", blend);
   }

   private String terrace(Map<String, Object> c) throws ReflectiveOperationException {
      Object[] steps = (Object[])c.get("steps");
      float[] values = new float[steps.length];
      float[] lower = new float[steps.length];
      float[] upper = new float[steps.length];
      for (int s = 0; s < steps.length; s++) {
         Map<String, Object> step = components(steps[s]);
         values[s] = (Float)step.get("value");
         lower[s] = (Float)step.get("lowerBound");
         upper[s] = (Float)step.get("upperBound");
      }

      String v = this.constArray(values);
      String lo = this.constArray(lower);
      String hi = this.constArray(upper);
      int n = steps.length;
      return line("float in = ftf_clamp(%s, 0.0f, %s);", this.call(c.get("input")), lit(0.999999F))
         + line("int index = ftf_floor(in * (float)%d);", n)
         + line("if (index < 0 || index >= %d) return __int_as_float(0x7fc00000);", n)
         + line("if (index == %d) return %s[index];", n - 1, v)
         + line("if (in < %s[index]) return %s[index];", lo, v)
         + line("if (in > %s[index]) return %s[index + 1];", hi, v)
         + line("float ramp = 1.0f - %s * 0.5f;", this.call(c.get("ramp")))
         + line("float cliff = 1.0f - %s * 0.5f;", this.call(c.get("cliff")))
         + line("float alpha = (in - %s[index]) / (%s[index] - %s[index]);", lo, hi, lo)
         + line("float value = %s[index];", v)
         + line("if (alpha > ramp) {")
         + line("float rampAlpha = (alpha - ramp) / (1.0f - ramp);")
         + line("float rampHeight = %s;", this.call(c.get("rampHeight")))
         + line("value += (%s[index + 1] - value) * rampAlpha * rampHeight;", v)
         + line("}")
         + line("if (alpha > cliff) {")
         + line("float cliffAlpha = (alpha - cliff) / (1.0f - cliff);")
         + line("value = ftf_lerp(value, %s[index + 1], cliffAlpha);", v)
         + line("}")
         + line("return value;");
   }

   /**
    * FreeTerraForged 1.0.0054's AdvancedTerrace: its steps are ramps (smoothstep over the middle half), not rounded; told by
    * its STEP_SMOOTH_HALF_WIDTH, which must be the one ported.
    */
   private static boolean smoothSteps(Object terrace) throws ReflectiveOperationException {
      java.lang.reflect.Field width;
      try {
         width = com.wgaccel.platform.Names.declaredField(terrace.getClass(), "STEP_SMOOTH_HALF_WIDTH");
      } catch (NoSuchFieldException older) {
         return false;
      }

      width.setAccessible(true);
      if (width.getFloat(null) != 0.25F) {
         throw new Unsupported("AdvancedTerrace step width " + width.getFloat(null));
      }

      return true;
   }

   private String advancedTerrace(Map<String, Object> c, boolean smoothSteps) throws ReflectiveOperationException {
      Object source = c.get("source");
      Object modulation = c.get("modulation");
      float blendMin = (Float)c.get("blendMin");
      float blendMax = (Float)c.get("blendMax");
      return line("float value = %s;", this.call(source)) + line("if (value <= %s) return value;", lit(blendMin))
         + line("float mask = %s;", this.call(c.get("mask"))) + line("if (mask == 0.0f) return value;")
         + line("float result = value;") + line("float slope = %s;", this.call(c.get("slope")))
         + line("float modulation = %s;", this.call(modulation))
         + line("for (int i = 1; i <= %s; i++) {", i(c, "octaves"))
         + line("int steps = %s * i;", i(c, "steps"))
         + (smoothSteps ? line("float scaled = result * (float)steps;") + line("float base = floorf(scaled);")
            + line("float t = ftf_clamp((scaled - base - 0.25f) / 0.5f, 0.0f, 1.0f);")
            + line("result = (base + t * t * (3.0f - 2.0f * t)) / (float)steps;")
            : line("result = (float)ftf_round(result * (float)steps) / (float)steps;"))
         + line("result = result + (value - result) * slope;")
         + line("}")
         + line("result = (result + modulation) / %s;", lit(maxValue(source) + maxValue(modulation)))
         + line("float alpha = value > %s ? 1.0f : (value - %s) / %s;", lit(blendMax), lit(blendMin), lit(blendMax - blendMin))
         + line("if (mask != 1.0f) alpha *= mask;")
         + line("return ftf_lerp(value, result, alpha);");
   }

   /** The C expression applying a CurveFunction to a variable. */
   private String curve(Object function, String variable) throws ReflectiveOperationException {
      String kind = kind(function);
      if (kind.equals("Interpolation")) {
         return "ftf_interp(" + ((Enum<?>)function).ordinal() + ", " + variable + ")";
      }

      if (kind.equals("SCurveFunction")) {
         Map<String, Object> c = components(function);
         return "ftf_pow(" + variable + ", " + f(c, "lower") + " + " + f(c, "upper") + " * " + variable + ", u)";
      }

      throw new Unsupported("curve " + kind);
   }

   /** The calls of a Domain's two offset functions (x, then z) at (x, z), writing them and their nodes first. */
   private String[] domain(Object domain, String x, String z) throws ReflectiveOperationException {
      Emitted made = this.emitted.get(domain);
      if (made == null) {
         Block outer = this.block;
         this.block = new Block();
         try {
            made = new Emitted(this.write("d", this.offsets(domain)), this.block.seeds.toIntArray());
            this.emitted.put(domain, made);
         } finally {
            this.block = outer;
         }
      }

      String rest = "(" + x + ", " + z + ", seed, u, " + this.block.at(domain, made.seeds) + ")";
      return new String[] {made.names[0] + rest, made.names[1] + rest};
   }

   private String[] offsets(Object domain) throws ReflectiveOperationException {
      String kind = kind(domain);
      Map<String, Object> c = components(domain);
      String offsetX;
      String offsetZ;
      switch (kind) {
         case "DomainWarp" -> {
            offsetX = line("return %s * %s;", this.call(c.get("mappedX")), this.call(c.get("distance")));
            offsetZ = line("return %s * %s;", this.call(c.get("mappedZ")), this.call(c.get("distance")));
         }
         case "DirectionWarp" -> {
            String angle = line("float angle = %s * %s;", this.call(c.get("direction")), lit((float)(Math.PI * 2)));
            String strength = this.call(c.get("strength"));
            offsetX = angle + line("return ftf_sin(angle) * %s;", strength);
            offsetZ = angle + line("return ftf_sin(angle + %s) * %s;", lit(1.5708F), strength);
         }
         case "AddWarp" -> {
            String[] a = this.domain(c.get("input1"), "x", "z");
            String[] b = this.domain(c.get("input2"), "x", "z");
            offsetX = line("return %s + %s;", a[0], b[0]);
            offsetZ = line("return %s + %s;", a[1], b[1]);
         }
         case "CompoundWarp" -> {
            String[] a = this.domain(c.get("input1"), "x", "z");
            String[] b = this.domain(c.get("input2"), "ax", "az");
            String warped = line("float ax = x + %s;", a[0]) + line("float az = z + %s;", a[1]);
            offsetX = warped + line("return %s;", b[0]);
            offsetZ = warped + line("return %s;", b[1]);
         }
         case "DirectWarp" -> {
            offsetX = line("return 0.0f;");
            offsetZ = offsetX;
         }
         default -> throw new Unsupported("domain " + kind);
      }

      return new String[] {offsetX, offsetZ};
   }

   /** Writes a constant float array (before the function being built), once, and returns its name. */
   private String constArray(float[] values) {
      return this.written.computeIfAbsent("a" + java.util.Arrays.toString(values), key -> {
         String name = "a" + this.arrays++;
         this.code.append(array(name, values.length == 0 ? new float[] {0.0F} : values));
         return new String[] {name};
      })[0];
   }

   private static String array(String name, float[] values) {
      StringBuilder text = new StringBuilder("__device__ const float ").append(name).append('[').append(values.length).append("] = {");
      for (int i = 0; i < values.length; i++) {
         text.append(i % 8 == 0 ? "\n    " : " ").append(lit(values[i])).append(i + 1 < values.length ? "," : "");
      }

      return text.append("\n};\n").toString();
   }

   private static String line(String format, Object... arguments) {
      return "    " + (arguments.length == 0 ? format : String.format(java.util.Locale.ROOT, format, arguments)) + "\n";
   }

   /** An exact C float literal (hex), in parentheses. */
   static String lit(float value) {
      if (Float.isNaN(value) || Float.isInfinite(value)) {
         return String.format(java.util.Locale.ROOT, "__int_as_float((int)0x%08xu)", Float.floatToRawIntBits(value));
      }

      return "(" + Float.toHexString(value) + "f)";
   }

   static String lit(int value) {
      return value == Integer.MIN_VALUE ? "((int)0x80000000u)" : value < 0 ? "(" + value + ")" : Integer.toString(value);
   }

   private static String f(Map<String, Object> c, String name) {
      return lit((Float)c.get(name));
   }

   private static String i(Map<String, Object> c, String name) {
      return lit((Integer)c.get(name));
   }

   private static int ordinal(Map<String, Object> c, String name) {
      return ((Enum<?>)c.get(name)).ordinal();
   }

   private static float minValue(Object node) throws ReflectiveOperationException {
      return (Float)invoke(node, "minValue");
   }

   private static float maxValue(Object node) throws ReflectiveOperationException {
      return (Float)invoke(node, "maxValue");
   }

   static Object invoke(Object target, String method) throws ReflectiveOperationException {
      Method found = Names.method(target.getClass(), method);
      found.setAccessible(true);
      return found.invoke(target);
   }

   /** A record's components by name (FTF's modules are package-private records). */
   static Map<String, Object> components(Object record) throws ReflectiveOperationException {
      Map<String, Object> values = new HashMap<>();
      RecordComponent[] components = record.getClass().getRecordComponents();
      if (components == null) {
         return values;
      }

      for (RecordComponent component : components) {
         values.put(Names.name(component), Names.value(component, record));
      }

      return values;
   }
}
