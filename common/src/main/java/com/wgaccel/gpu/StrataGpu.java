package com.wgaccel.gpu;

import com.wgaccel.platform.Names;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.world.level.block.state.BlockState;

/**
 * GPU step G3.3b: FreeTerraForged's StrataRule.Source.initBuffer per block column on the GPU: the selector noise picks
 * the layer set ((int)(selector * sets), at most the last), each layer's depth noise (its own seed) is summed in floats,
 * and from the column's WORLD_SURFACE_WG height down each layer's depth is height minus Math.round(depth / sum * height)
 * in turn. The noises are FreeTerraForged's own trees through {@link NoiseCodegen} (bit-identical); a column where a
 * pow result lay too near a float rounding boundary is marked unsure (left to the CPU). Kernel strataColumns.
 * <p>
 * FreeTerraForged 1.0.0013 (deleteTiles) samples per 4 x 4 quart instead (its Source has quartRatios): the set and the
 * depth noises at the quart's centre (chunk origin + quart * 4 + 2), each depth times 1 / sum (all 1 / count when the sum
 * is not above 0), the index also kept from going below 0; the column's own height as before. 22 Oct 2026, RX 9070 XT:
 * the per-column code gave 4 of 48 checked chunks different rock layers there.
 */
public final class StrataGpu {
   private final String source;
   private final String productionSource;
   private final int maxLayers;
   private final int layers;
   private final int[] table;
   private final boolean quarts;

   public StrataGpu(Object strataSource, SurfaceCodegen states) throws ReflectiveOperationException {
      NoiseCodegen codegen = new NoiseCodegen(pairs(NoiseUtil.GRAD_2D_24), pairs(NoiseUtil.CELL_2D), (float[])noiseUtil("SIN"), (Float)noiseUtil("radToIndex"));
      String selector = codegen.root(SurfaceCodegen.field(strataSource, "selector"), "fx", "fz", "0");
      List<?> sets = (List<?>)SurfaceCodegen.field(strataSource, "strata");
      this.quarts = quarts(strataSource);
      // The column's sample point and the layers' share of the height, as the rule makes them (see the class comment).
      String sampleX = this.quarts ? "(float)(minX + ((lx >> 2) << 2) + 2)" : "(float)(minX + lx)";
      String sampleZ = this.quarts ? "(float)(minZ + ((lz >> 2) << 2) + 2)" : "(float)(minZ + lz)";
      String lowest = this.quarts ? "index = max(0, index);" : "";
      String share = this.quarts
         ? "float inv = sum > 0.0f ? 1.0f / sum : 0.0f;\n             float even = 1.0f / (float)n;\n             "
         : "";
      String part = this.quarts ? "(sum > 0.0f ? d[i] * inv : even)" : "d[i] / sum";
      // The layers are the world seed's (FreeTerraForged's default has some 2,170 of them, all one noise times a depth with
      // a seed of its own): a table, not code. As code (until 0.76.8, 885 KB) every new world compiled them again, 25 to 30
      // s on an RX 9070 XT.
      int max = 1;
      List<String> bases = new ArrayList<>();
      Map<Object, Integer> numbers = new java.util.IdentityHashMap<>();
      List<Integer> rows = new ArrayList<>();
      int[] counts = new int[sets.size()];
      int layerCount = 0;
      for (int s = 0; s < sets.size(); s++) {
         List<?> layers = (List<?>)sets.get(s);
         max = Math.max(max, layers.size());
         counts[s] = layers.size();
         layerCount += layers.size();
         for (Object layer : layers) {
            Object noise = record(layer, "depth");
            int seed = (Integer)record(layer, "seed");
            Float factor = null;
            // shiftSeed(mul(noise, depth), shift), as FreeTerraForged makes every layer; any other tree gets its own code.
            if (NoiseCodegen.kind(noise).equals("ShiftSeed")) {
               Map<String, Object> shifted = NoiseCodegen.components(noise);
               Object product = shifted.get("input");
               if (NoiseCodegen.kind(product).equals("Multiply")) {
                  Map<String, Object> multiply = NoiseCodegen.components(product);
                  if (NoiseCodegen.kind(multiply.get("input2")).equals("Constant")) {
                     factor = (Float)NoiseCodegen.components(multiply.get("input2")).get("value");
                     noise = multiply.get("input1");
                     seed += (Integer)shifted.get("shift");
                  }
               }
            }

            Integer base = numbers.get(noise);
            if (base == null) {
               base = bases.size();
               bases.add(codegen.root(noise, "fx", "fz", "row[3]"));
               numbers.put(noise, base);
            }

            rows.add(base);
            rows.add(factor == null ? 0 : 1);
            rows.add(factor == null ? 0 : Float.floatToRawIntBits(factor));
            rows.add(seed);
            rows.add(states.state((BlockState)record(layer, "material")));
         }
      }

      this.maxLayers = max;
      this.layers = layerCount;
      int[] seeds = codegen.seeds();
      int head = 3 + 2 * sets.size();
      this.table = new int[head + rows.size() + seeds.length];
      this.table[0] = sets.size();
      this.table[1] = max;
      this.table[2] = head + rows.size();
      for (int s = 0, at = head; s < sets.size(); at += 5 * counts[s++]) {
         this.table[3 + 2 * s] = counts[s];
         this.table[4 + 2 * s] = at;
      }

      for (int i = 0; i < rows.size(); i++) {
         this.table[head + i] = rows.get(i);
      }

      System.arraycopy(seeds, 0, this.table, head + rows.size(), seeds.length);
      StringBuilder cases = new StringBuilder();
      for (int i = 0; i < bases.size(); i++) {
         cases.append("        case ").append(i).append(": v = ").append(bases.get(i)).append("; break;\n");
      }

      // table: the sets, the most layers, where the noises' seeds start; per set its layers and where they start; per
      // layer its noise's number, 1 when times a depth, the depth's bits, its seed, its block.
      String helpers = """
         // Java's Math.round(float) (round half up; exact as v - floor(v) has no rounding error) and (int) of a float.
         __device__ __forceinline__ int st_round(float v) {
             if (isnan(v)) return 0;
             float f = floorf(v);
             float r = v - f >= 0.5f ? f + 1.0f : f;
             if (r >= 2147483647.0f) return 2147483647;
             if (r <= -2147483648.0f) return (-2147483647 - 1);
             return (int)r;
         }
         __device__ __forceinline__ int st_f2i(float v) {
             if (isnan(v)) return 0;
             if (v >= 2147483647.0f) return 2147483647;
             if (v <= -2147483648.0f) return (-2147483647 - 1);
             return (int)v;
         }
         __device__ __forceinline__ int st_index(float fx, float fz, int& u, const int* table) {
             const int* ns = table + table[2];
             float sel = %1$s;
             int index = st_f2i(sel * (float)table[0]);
             index = min(table[0] - 1, index);
             %2$s
             return index;
         }
         __device__ __forceinline__ int st_count(int index, const int* table) {
             return index >= 0 && index < table[0] ? table[3 + 2 * index] : -1;
         }
         __device__ __forceinline__ float st_layer(int index, int l, float fx, float fz, int& u, const int* table) {
             const int* ns = table + table[2];
             const int* row = table + (table[4 + 2 * index] + 5 * l);
             float v = 0.0f;
             switch (row[0]) {
         %3$s
             }
             return row[1] == 0 ? v : v != 0.0f ? v * __int_as_float(row[2]) : 0.0f;
         }
         """.formatted(selector, lowest, cases);
      this.source = codegen.source(List.of()) + helpers + """
         extern "C" __global__ void strataColumns(const int* heights, int minX, int minZ, float* depthOut, int* stateOut, int* countOut, int* unsureOut,
                                                  const int* table) {
             int t = blockIdx.x * blockDim.x + threadIdx.x;
             if (t >= 256) return;
             int lx = t / 16;
             int lz = t - lx * 16;
             float fx = %1$s;
             float fz = %2$s;
             int u = 0;
             int index = st_index(fx, fz, u, table);
             int n = st_count(index, table);
             int max = table[1];
             float* d = depthOut + t * max;
             for (int i = 0; i < n; i++) {
                 d[i] = st_layer(index, i, fx, fz, u, table);
                 stateOut[t * max + i] = table[table[4 + 2 * index] + 5 * i + 4];
             }
             countOut[t] = n;
             unsureOut[t] = u;
             if (n <= 0) return;
             int height = heights[t];
             float sum = 0.0f;
             for (int i = 0; i < n; i++) sum += d[i];
             %3$sint y = height;
             for (int i = 0; i < n; i++) {
                 y -= st_round(%4$s * (float)height);
                 d[i] = (float)y;
             }
         }
         """.formatted(sampleX, sampleZ, share, part);
      // Production (G3.4): the same in three steps so the layers' depth noises (the bulk) run one thread per column and
      // layer instead of one per column: strataSelect (per column: the selector, the set, its layer count and the
      // selector's unsure flag), strataLayers (per column and layer: its depth and block), strataFinish (per column:
      // the unsure flags joined, then the sum and the depths from the top as initBuffer makes them, in place).
      this.productionSource = codegen.source(List.of()) + helpers + """
         extern "C" __global__ void strataSelect(int minX, int minZ, int* indexOut, int* countOut, int* unsureOut, const int* table) {
             int t = blockIdx.x * blockDim.x + threadIdx.x;
             if (t >= 256) return;
             int lx = t / 16;
             int lz = t %% 16;
             float fx = %1$s;
             float fz = %2$s;
             int u = 0;
             int index = st_index(fx, fz, u, table);
             indexOut[t] = index;
             countOut[t] = st_count(index, table);
             unsureOut[t] = u;
         }
         extern "C" __global__ void strataLayers(int minX, int minZ, const int* indexIn, const int* countIn, float* depthOut, int* stateOut, int* unsureLayer,
                                                 const int* table) {
             int i = blockIdx.x * blockDim.x + threadIdx.x;
             int max = table[1];
             if (i >= 256 * max) return;
             int t = i / max;
             int l = i - t * max;
             if (l >= countIn[t]) {
                 unsureLayer[i] = 0;
                 return;
             }
             int lx = t / 16;
             int lz = t %% 16;
             float fx = %1$s;
             float fz = %2$s;
             int u = 0;
             int index = indexIn[t];
             depthOut[i] = st_layer(index, l, fx, fz, u, table);
             stateOut[i] = table[table[4 + 2 * index] + 5 * l + 4];
             unsureLayer[i] = u;
         }
         extern "C" __global__ void strataFinish(const int* heights, float* depthOut, const int* countIn, int* unsureOut, const int* unsureLayer,
                                                 const int* table) {
             int t = blockIdx.x * blockDim.x + threadIdx.x;
             if (t >= 256) return;
             int max = table[1];
             int n = countIn[t];
             int u = unsureOut[t];
             for (int l = 0; l < max; l++) u |= unsureLayer[t * max + l];
             unsureOut[t] = u;
             if (n <= 0) return;
             // SurfaceGpu.Job.putHeights: the column's height is its low 16 bits.
             int height = (int)(short)(heights[t] & 65535);
             float* d = depthOut + t * max;
             float sum = 0.0f;
             for (int i = 0; i < n; i++) sum += d[i];
             %3$sint y = height;
             for (int i = 0; i < n; i++) {
                 y -= st_round(%4$s * (float)height);
                 d[i] = (float)y;
             }
         }
         """.formatted(sampleX, sampleZ, share, part);
   }

   /** The layers, for every strata kernel's last argument. */
   public int[] table() {
      return this.table;
   }

   /** The layers in all sets, for the log. */
   public int layers() {
      return this.layers;
   }

   /** The production kernels strataSelect, strataLayers and strataFinish (the same results as strataColumns). */
   public String productionSource() {
      return this.productionSource;
   }

   public String source() {
      return this.source;
   }

   public int maxLayers() {
      return this.maxLayers;
   }

   /** Whether the rule samples per quart (FreeTerraForged 1.0.0013), for the log. */
   public boolean quarts() {
      return this.quarts;
   }

   /** FreeTerraForged 1.0.0013's StrataRule.Source keeps its per-quart ratios in quartRatios; 1.0.0010's has no such field. */
   private static boolean quarts(Object strataSource) {
      for (Field field : strataSource.getClass().getDeclaredFields()) {
         if (Names.name(field).equals("quartRatios")) {
            return true;
         }
      }

      return false;
   }

   private static Object record(Object target, String name) throws ReflectiveOperationException {
      Method accessor = Names.declaredMethod(target.getClass(), name);
      accessor.setAccessible(true);
      return accessor.invoke(target);
   }

   private static float[] pairs(NoiseUtil.Vec2f[] table) {
      float[] values = new float[table.length * 2];
      for (int i = 0; i < table.length; i++) {
         values[i * 2] = table[i].x();
         values[i * 2 + 1] = table[i].y();
      }

      return values;
   }

   private static Object noiseUtil(String name) throws ReflectiveOperationException {
      Field field = Names.declaredField(NoiseUtil.class, name);
      field.setAccessible(true);
      return field.get(null);
   }
}
