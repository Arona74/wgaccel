package com.wgaccel.cudacheck;

import com.wgaccel.gpu.ErosionKernels;
import com.wgaccel.gpu.FillGpu;
import com.wgaccel.gpu.Gpu;
import com.wgaccel.gpu.GpuDevice;
import com.wgaccel.gpu.LightKernels;
import com.wgaccel.gpu.SurfaceGpu;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Whether the noise as real functions (one copy each) instead of copied into every place it is used is worth it on a card:
 * the compile time of the noise fill and of the surface, and the noise fill's speed on chunks a game saved, whose blocks
 * must come out the same. Then the compile time of each of the mod's other programs. All through the mod's own OpenCL code,
 * outside the game, on any PC with Java 21 (`gradlew.bat fillProbeJar`; tools/compile-probe). Writes
 * wgaccel-fillprobe-result.txt.
 */
public final class FillProbe {
   private static final int BATCH = 8;
   private static final int PASSES = 5;
   private static final double PASS_SECONDS = Double.parseDouble(System.getProperty("probe.pass", "1.0"));
   private static final Map<String, List<String>> VARIANTS = new LinkedHashMap<>();

   static {
      VARIANTS.put("noise copied everywhere", List.of());
      VARIANTS.put("whole noise a function", List.of("mc_normal", "mc_blended"));
      VARIANTS.put("each noise layer a function", List.of("mc_normal", "mc_blended", "mc_perlin"));
      VARIANTS.put("every noise step a function", List.of("mc_normal", "mc_blended", "mc_perlin", "mc_improved", "mc_improved_smear"));
   }

   private FillProbe() {
   }

   public static void main(String[] args) throws Exception {
      System.setProperty("wgaccel.gpuBackend", "opencl");
      if (args.length > 1 && args[0].equals("--device")) {
         System.setProperty("wgaccel.gpuDevice", args[1]);
      }

      CompileProbe.logged("wgaccel-fillprobe-result.txt", FillProbe::run);
      // The driver's threads would keep Java open.
      System.exit(0);
   }

   private static void run() throws Exception {
      long begun = System.nanoTime();
      CompileProbe.out.println("WGA noise probe 1, Java " + System.getProperty("java.version") + ", " + System.getProperty("os.name") + ", "
         + Runtime.getRuntime().availableProcessors() + " CPU threads, " + System.getenv("PROCESSOR_IDENTIFIER"));
      List<FillBench.Sample> samples = new ArrayList<>();
      Path temporary = Files.createTempFile("wgaccel-fillprobe", ".bin");
      for (int i = 0; i < BATCH; i++) {
         try (InputStream in = FillProbe.class.getResourceAsStream("/fillprobe/wgaccel-noise-fill-sample-" + i + ".bin")) {
            Files.copy(in, temporary, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
         }

         samples.add(FillBench.read(temporary));
      }

      Files.delete(temporary);
      long context = Gpu.createContext();
      // Its first launches of a kernel (on NVIDIA) go to the mod's log, which needs Minecraft.
      java.lang.reflect.Field checkLaunches = Class.forName("com.wgaccel.gpu.OpenCl").getDeclaredField("checkLaunches");
      checkLaunches.setAccessible(true);
      checkLaunches.setBoolean(null, false);
      CompileProbe.out.println("Testing " + GpuDevice.chosenName);
      load(LightKernels.SOURCE, "warm-up");
      CompileProbe.out.println();

      try {
         fill(context, samples);
      } catch (Throwable failure) {
         CompileProbe.out.println("noise fill stopped: " + failure);
         for (StackTraceElement at : failure.getStackTrace()) {
            CompileProbe.out.println("   at " + at);
         }
      }

      CompileProbe.out.println();
      List<String> names = new ArrayList<>(VARIANTS.keySet());
      String surface = SurfaceGpu.productionBatchSource(text("wgaccel-surface.cu"));
      for (String name : names) {
         timed("surface, " + name, noise(surface, VARIANTS.get(name)));
      }

      timed("surface strata", SurfaceGpu.strataBatchSource(text("wgaccel-surface-strata.cu")));
      timed("tile noise", text("wgaccel-tile-noise.cu"));
      timed("biomes", text("wgaccel-biomes.cu"));
      timed("erosion filter", ErosionKernels.SOURCE);
      timed("light", LightKernels.SOURCE);
      CompileProbe.out.printf(Locale.ROOT, "DONE in %.0f s%n", (System.nanoTime() - begun) / 1.0e9);
   }

   private static void fill(long context, List<FillBench.Sample> samples) throws Exception {
      String source = text("wgaccel-noise-fill.cu");
      FillBench.Sample first = samples.get(0);
      List<FillGpu> fills = new ArrayList<>();
      List<String> names = new ArrayList<>(VARIANTS.keySet());
      for (String name : names) {
         String variant = fresh(noise(source, VARIANTS.get(name)));
         long start = System.nanoTime();
         FillGpu gpu = new FillGpu(context, variant, first.noise(), first.permutations(), first.interpolators(), first.columns());
         double seconds = (System.nanoTime() - start) / 1.0e9;
         if (first.beardKernel() != null) {
            gpu.setBeardKernel(first.beardKernel());
         }

         fills.add(gpu);
         CompileProbe.out.printf(Locale.ROOT, "noise fill, %-30s compile %6.1f s, blocks %s%n", name, seconds, blocks(gpu, samples));
      }

      // In turn, so that a card that warms up or clocks down does so for all.
      double[][] times = new double[fills.size()][PASSES];
      for (int pass = -1; pass < PASSES; pass++) {
         for (int v = 0; v < fills.size(); v++) {
            double ms = speed(fills.get(v), samples);
            if (pass >= 0) {
               times[v][pass] = ms;
            }
         }
      }

      double base = 0.0;
      for (int v = 0; v < fills.size(); v++) {
         Arrays.sort(times[v]);
         double median = times[v][PASSES / 2];
         base = v == 0 ? median : base;
         CompileProbe.out.printf(Locale.ROOT, "noise fill, %-30s run %.3f ms a chunk (%.3f to %.3f), %.2f x the first%n", names.get(v), median, times[v][0], times[v][PASSES - 1],
            median / base);
      }

      for (FillGpu gpu : fills) {
         gpu.close();
      }
   }

   private static void timed(String label, String source) {
      try {
         CompileProbe.out.printf(Locale.ROOT, "%-42s compile %6.1f s%n", label, load(source, "probe"));
      } catch (Exception failure) {
         CompileProbe.out.println(label + ": did not build, " + String.valueOf(failure.getMessage()).lines().limit(3).map(String::strip).toList());
      }
   }

   private static double load(String source, String name) {
      String text = fresh(source);
      long start = System.nanoTime();
      Gpu.loadModule(text, name + ".cu");
      return (System.nanoTime() - start) / 1.0e9;
   }

   /** The program with a number of its own, so that no driver's cache has it. */
   private static String fresh(String source) {
      return source + "\n__device__ const int wga_probe_number[1] = {" + (new java.security.SecureRandom().nextInt() >>> 1) + "};\n";
   }

   /** The source with these noise functions as real ones and the others left to the driver. */
   private static String noise(String source, List<String> functions) {
      for (String name : VARIANTS.get("every noise step a function")) {
         String plain = "__device__ double " + name + "(";
         String called = "__device__ __noinline__ double " + name + "(";
         // Two spaces: FillGpu does not turn it into a function then.
         source = functions.contains(name) ? source.replace(plain, called) : source.replace(called, "__device__  double " + name + "(").replace(plain, "__device__  double " + name + "(");
         if (functions.contains(name) && !source.contains(called)) {
            throw new IllegalStateException("no function " + name);
         }
      }

      return source;
   }

   private static String blocks(FillGpu gpu, List<FillBench.Sample> samples) throws Exception {
      List<byte[]> codes = run(gpu, samples);
      int same = 0;
      for (int i = 0; i < samples.size(); i++) {
         same += Arrays.equals(codes.get(i), samples.get(i).codes()) ? 1 : 0;
      }

      return same == samples.size() ? "IDENTICAL" : (samples.size() - same) + " of " + samples.size() + " chunks DIFFER";
   }

   private static List<byte[]> run(FillGpu gpu, List<FillBench.Sample> samples) throws Exception {
      List<FillGpu.Job> jobs = new ArrayList<>();
      List<byte[]> codes = new ArrayList<>();
      for (FillBench.Sample sample : samples) {
         jobs.add(sample.job());
         codes.add(new byte[sample.codes().length]);
      }

      gpu.fillBatch(jobs, codes);
      return codes;
   }

   private static double speed(FillGpu gpu, List<FillBench.Sample> samples) throws Exception {
      int runs = 0;
      long start = System.nanoTime();
      long now;
      do {
         run(gpu, samples);
         runs++;
         now = System.nanoTime();
      } while (now - start < PASS_SECONDS * 1.0e9);

      return (now - start) / 1.0e6 / runs / samples.size();
   }

   private static String text(String name) throws Exception {
      try (InputStream in = FillProbe.class.getResourceAsStream("/fillprobe/" + name)) {
         return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
      }
   }
}
