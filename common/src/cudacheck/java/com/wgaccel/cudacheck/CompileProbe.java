package com.wgaccel.cudacheck;

import java.io.File;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.zip.CRC32;
import org.lwjgl.PointerBuffer;
import org.lwjgl.opencl.CL10;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

/**
 * How long a card's driver takes to compile the mod's largest program (FreeTerraForged's terrain noises), and whether it is
 * faster in several smaller ones compiled at the same time: some drivers let only one compile at a time in a process.
 * Runs on any PC with Java 21 (`gradlew.bat compileProbeJar`; tools/compile-probe). Then runs the whole and the split
 * program on the same points and compares the values with each other and with an AMD card's, which equal Java's. Writes
 * wgaccel-compileprobe-result.txt. Every program gets a number of its own at its end, so that no driver's cache has it.
 */
public final class CompileProbe {
   private static final int POINTS = 1024;
   private static final int ROWS = 172;
   private static final int SEEDS = 1 << 14;
   private static final String OPTIONS = System.getProperty("probe.options", "") + " -cl-fp32-correctly-rounded-divide-sqrt";
   static PrintStream out = System.out;
   private static long device;
   private static long context;
   private static String deviceName;

   private CompileProbe() {
   }

   public static void main(String[] args) throws Exception {
      if (args.length == 3 && args[0].equals("--child")) {
         open(Integer.parseInt(args[1]));
         long start = System.currentTimeMillis();
         build(args[2]);
         System.out.println("BUILT " + start + " " + System.currentTimeMillis());
         return;
      }

      logged("wgaccel-compileprobe-result.txt", () -> run(args));
   }

   interface Work {
      void run() throws Exception;
   }

   /** Runs it with {@link #out} going to the console and this file. */
   static void logged(String name, Work work) throws Exception {
      File file = new File(name);
      try (PrintStream result = new PrintStream(file, StandardCharsets.UTF_8)) {
         out = new PrintStream(new java.io.OutputStream() {
            @Override
            public void write(int b) {
               System.out.write(b);
               result.write(b);
            }

            @Override
            public void flush() {
               System.out.flush();
               result.flush();
            }
         }, true, StandardCharsets.UTF_8);
         try {
            work.run();
         } catch (Throwable failure) {
            out.println("STOPPED: " + failure);
            for (StackTraceElement at : failure.getStackTrace()) {
               out.println("   at " + at);
            }
         }
      }

      System.out.println("Written to " + file.getAbsolutePath());
   }

   /** Writes the PC's and card's names; opens the card (--device N, else the likeliest) and returns its number. */
   static int start(String title, String[] args) {
      out.println(title + ", Java " + System.getProperty("java.version") + ", " + System.getProperty("os.name") + ", "
         + Runtime.getRuntime().availableProcessors() + " CPU threads, " + System.getenv("PROCESSOR_IDENTIFIER"));
      int chosen = open(args.length > 1 && args[0].equals("--device") ? Integer.parseInt(args[1]) : -1);
      out.println("Testing GPU " + chosen + ": " + deviceName);
      out.println();
      return chosen;
   }

   private static void run(String[] args) throws Exception {
      if (args.length > 0 && args[0].equals("--values")) {
         open(-1);
         values();
         return;
      }

      int chosen = start("WGA compile probe 1", args);

      // The first build in a process also loads the compiler: not counted.
      out.printf(Locale.ROOT, "warm-up (a small part): %.1f s%n", timed(List.of("split8-7"), 1));
      single("old tile noise (0.77.0)", "old");
      double whole = single("merged tile noise", "new");
      for (int parts : new int[] {2, 4, 8}) {
         List<String> names = new ArrayList<>();
         for (int i = 0; i < parts; i++) {
            names.add("split" + parts + "-" + i);
         }

         if (parts == 4) {
            show("merged, 4 parts one after another", timed(names, 1), whole);
         }

         show("merged, " + parts + " parts at the same time (threads)", timed(names, parts), whole);
         if (parts == 4) {
            try {
               show("merged, 4 parts at the same time (processes)", processes(names, chosen), whole);
            } catch (Exception failure) {
               out.println("processes: not run (" + failure + ")");
            }
         }
      }

      show("merged tile noise again (how much times vary)", timed(List.of("new"), 1), whole);
      out.println();
      // What the game compiles at the same time; a program that does not build in this form (AMD: surface) is left out.
      List<String> built = new ArrayList<>(List.of("new"));
      double sum = whole;
      double slowest = whole;
      for (String[] program : new String[][] {{"noise fill", "fill"}, {"surface", "surface"}}) {
         try {
            double seconds = single(program[0], program[1]);
            built.add(program[1]);
            sum += seconds;
            slowest = Math.max(slowest, seconds);
         } catch (java.util.concurrent.ExecutionException failure) {
            String message = String.valueOf(failure.getCause().getMessage());
            out.println(program[0] + ": left out, " + message.lines().findFirst().orElse(""));
         }
      }

      out.printf(Locale.ROOT, "%-52s %6.1f s (one after another would be %.1f s, the slowest alone %.1f s)%n", "together: " + built, timed(built, built.size()), sum, slowest);
      out.println();
      values();
      out.println("DONE");
   }

   private static double single(String label, String name) throws Exception {
      double seconds = timed(List.of(name), 1);
      out.printf(Locale.ROOT, "%-52s %6.1f s%n", label, seconds);
      return seconds;
   }

   private static void show(String label, double seconds, double whole) {
      out.printf(Locale.ROOT, "%-52s %6.1f s (%.2f x the whole)%n", label, seconds, seconds / whole);
   }

   static double timed(List<String> names, int threads) throws Exception {
      return timed(names, threads, "");
   }

   static double timed(List<String> names, int threads, String options) throws Exception {
      ExecutorService pool = Executors.newFixedThreadPool(threads);
      try {
         long start = System.nanoTime();
         List<Future<Long>> builds = new ArrayList<>();
         for (String name : names) {
            builds.add(pool.submit(() -> build(name, options)));
         }

         for (Future<Long> build : builds) {
            CL10.clReleaseProgram(build.get());
         }

         return (System.nanoTime() - start) / 1.0e9;
      } finally {
         pool.shutdown();
      }
   }

   /** From the first child's build start to the last one's end (Java's own start left out). */
   static double processes(List<String> names, int chosen) throws Exception {
      List<Process> children = new ArrayList<>();
      for (String name : names) {
         children.add(new ProcessBuilder(System.getProperty("java.home") + File.separator + "bin" + File.separator + "java", "-cp",
            System.getProperty("java.class.path"), CompileProbe.class.getName(), "--child", Integer.toString(chosen), name).redirectErrorStream(true).start());
      }

      long first = Long.MAX_VALUE;
      long last = 0L;
      for (Process child : children) {
         String text = new String(child.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
         int at = text.indexOf("BUILT ");
         if (at < 0) {
            throw new IllegalStateException("a child failed: " + text.strip());
         }

         String[] times = text.substring(at + 6).strip().split("\\s+");
         first = Math.min(first, Long.parseLong(times[0]));
         last = Math.max(last, Long.parseLong(times[1]));
      }

      return (last - first) / 1000.0;
   }

   // ---- OpenCL ----

   /** Opens the GPU of this number, or for -1 an NVIDIA one, else the one with the most compute units; its number. */
   private static int open(int wanted) {
      List<long[]> found = new ArrayList<>();
      List<String> names = new ArrayList<>();
      int best = -1;
      long bestScore = -1L;
      try (MemoryStack stack = MemoryStack.stackPush()) {
         IntBuffer count = stack.mallocInt(1);
         check(CL10.clGetPlatformIDs(null, count), "clGetPlatformIDs");
         PointerBuffer platforms = stack.mallocPointer(count.get(0));
         CL10.clGetPlatformIDs(platforms, (IntBuffer)null);
         for (int p = 0; p < platforms.capacity(); p++) {
            org.lwjgl.opencl.CL.createPlatformCapabilities(platforms.get(p));
            if (CL10.clGetDeviceIDs(platforms.get(p), CL10.CL_DEVICE_TYPE_GPU, null, count) != CL10.CL_SUCCESS || count.get(0) == 0) {
               continue;
            }

            PointerBuffer devices = stack.mallocPointer(count.get(0));
            check(CL10.clGetDeviceIDs(platforms.get(p), CL10.CL_DEVICE_TYPE_GPU, devices, (IntBuffer)null), "clGetDeviceIDs");
            for (int d = 0; d < devices.capacity(); d++) {
               long id = devices.get(d);
               String vendor = info(id, CL10.CL_DEVICE_VENDOR);
               IntBuffer units = stack.mallocInt(1);
               CL10.clGetDeviceInfo(id, CL10.CL_DEVICE_MAX_COMPUTE_UNITS, units, null);
               found.add(new long[] {platforms.get(p), id});
               names.add(info(id, CL10.CL_DEVICE_NAME) + ", " + vendor + ", " + info(id, CL10.CL_DEVICE_VERSION) + ", driver " + info(id, CL10.CL_DRIVER_VERSION) + ", "
                  + units.get(0) + " units");
               long score = units.get(0) + (vendor.toUpperCase(Locale.ROOT).contains("NVIDIA") ? 1L << 40 : 0L);
               if (score > bestScore) {
                  bestScore = score;
                  best = found.size() - 1;
               }
            }
         }

         if (wanted < 0) {
            for (int i = 0; i < names.size(); i++) {
               out.println("GPU " + i + ": " + names.get(i));
            }
         }

         int at = wanted < 0 ? best : wanted;
         if (at < 0) {
            throw new IllegalStateException("no OpenCL GPU found");
         }

         device = found.get(at)[1];
         deviceName = names.get(at);
         IntBuffer error = stack.mallocInt(1);
         context = CL10.clCreateContext(stack.pointers(CL10.CL_CONTEXT_PLATFORM, found.get(at)[0], 0L), device, null, 0L, error);
         check(error.get(0), "clCreateContext");
         return at;
      }
   }

   private static String info(long id, int what) {
      try (MemoryStack stack = MemoryStack.stackPush()) {
         PointerBuffer size = stack.mallocPointer(1);
         CL10.clGetDeviceInfo(id, what, (ByteBuffer)null, size);
         ByteBuffer text = stack.malloc((int)size.get(0));
         CL10.clGetDeviceInfo(id, what, text, null);
         return MemoryUtil.memUTF8(text, text.capacity() - 1).trim();
      }
   }

   /** A program's text; with -Dprobe.new=<file>, that one's for the whole tile noise (another translation, to compare). */
   private static String text(String name) throws Exception {
      String other = System.getProperty("probe.new");
      if (other != null && name.equals("new")) {
         return java.nio.file.Files.readString(java.nio.file.Path.of(other));
      }

      try (InputStream stream = CompileProbe.class.getResourceAsStream("/compileprobe/" + name + ".cl")) {
         return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
      }
   }

   private static long build(String name) throws Exception {
      return build(name, "");
   }

   private static long build(String name, String options) throws Exception {
      String text = text(name);
      text += "\n__constant long wga_probe_number = " + (new java.security.SecureRandom().nextLong() >>> 2) + "L;\n";
      try (MemoryStack stack = MemoryStack.stackPush()) {
         IntBuffer error = stack.mallocInt(1);
         long program = CL10.clCreateProgramWithSource(context, text, error);
         check(error.get(0), "clCreateProgramWithSource " + name);
         int built = CL10.clBuildProgram(program, device, (OPTIONS + " " + options).strip(), null, 0L);
         if (built != CL10.CL_SUCCESS) {
            PointerBuffer size = stack.mallocPointer(1);
            CL10.clGetProgramBuildInfo(program, device, CL10.CL_PROGRAM_BUILD_LOG, (ByteBuffer)null, size);
            ByteBuffer log = MemoryUtil.memAlloc((int)size.get(0));
            CL10.clGetProgramBuildInfo(program, device, CL10.CL_PROGRAM_BUILD_LOG, log, null);
            String message = MemoryUtil.memUTF8(log, log.capacity() - 1);
            throw new IllegalStateException(name + " did not build (" + built + "): " + message.substring(0, Math.min(3000, message.length())));
         }

         return program;
      }
   }

   private static void check(int result, String what) {
      if (result != CL10.CL_SUCCESS) {
         throw new IllegalStateException(what + " failed: " + result);
      }
   }

   // ---- The values ----

   private static void values() throws Exception {
      int[][] whole = new int[2][ROWS * POINTS];
      int[][] split = new int[2][ROWS * POINTS];
      int rows = launch("new", whole);
      int splitRows = 0;
      for (int i = 0; i < 4; i++) {
         splitRows += launch("split4-" + i, split);
      }

      int differ = 0;
      int unsure = 0;
      for (int i = 0; i < ROWS * POINTS; i++) {
         differ += whole[0][i] != split[0][i] || whole[1][i] != split[1][i] ? 1 : 0;
         unsure += whole[1][i] != 0 ? 1 : 0;
      }

      out.printf(Locale.ROOT, "values: %d rows whole, %d split, %d points each, %d unsure; split against whole: %s%n", rows, splitRows, POINTS, unsure,
         differ == 0 && rows == ROWS && splitRows == ROWS ? "IDENTICAL" : differ + " DIFFER");
      StringBuilder sums = new StringBuilder();
      for (int row = 0; row < ROWS; row++) {
         CRC32 crc = new CRC32();
         ByteBuffer bytes = ByteBuffer.allocate(8 * POINTS);
         for (int p = 0; p < POINTS; p++) {
            int flag = whole[1][row * POINTS + p];
            bytes.putInt(flag != 0 ? 0 : whole[0][row * POINTS + p]).putInt(flag);
         }

         crc.update(bytes.array());
         sums.append(String.format("%08x%n", crc.getValue()));
      }

      java.nio.file.Files.writeString(java.nio.file.Path.of("wgaccel-compileprobe-values.txt"), sums);
      try (InputStream stream = CompileProbe.class.getResourceAsStream("/compileprobe/values.txt")) {
         if (stream == null) {
            out.println("no values to compare with in this jar");
            return;
         }

         String[] expected = new String(stream.readAllBytes(), StandardCharsets.UTF_8).strip().split("\\s+");
         String[] mine = sums.toString().strip().split("\\s+");
         List<Integer> wrong = new ArrayList<>();
         for (int row = 0; row < ROWS; row++) {
            if (!expected[row].equals(mine[row])) {
               wrong.add(row);
            }
         }

         out.println("against the AMD card's values: " + (wrong.isEmpty() ? "IDENTICAL" : wrong.size() + " of " + ROWS + " rows DIFFER: " + wrong));
      }
   }

   /** Runs the program's rows into into (values, unsure flags); how many rows it has. */
   private static int launch(String name, int[][] into) throws Exception {
      java.util.Set<Integer> rows = new java.util.TreeSet<>();
      java.util.regex.Matcher cases = java.util.regex.Pattern.compile("case (\\d+)\\s*:\\s*v = ").matcher(text(name));
      while (cases.find()) {
         rows.add(Integer.parseInt(cases.group(1)));
      }

      Random random = new Random(7L);
      FloatBuffer xs = MemoryUtil.memAllocFloat(POINTS);
      FloatBuffer zs = MemoryUtil.memAllocFloat(POINTS);
      IntBuffer seeds = MemoryUtil.memCallocInt(POINTS);
      IntBuffer ns = MemoryUtil.memAllocInt(SEEDS);
      IntBuffer values = MemoryUtil.memAllocInt(POINTS);
      for (int p = 0; p < POINTS; p++) {
         xs.put(p, (random.nextFloat() - 0.5F) * 40_000.0F);
         zs.put(p, (random.nextFloat() - 0.5F) * 40_000.0F);
      }

      for (int i = 0; i < SEEDS; i++) {
         ns.put(i, random.nextInt());
      }

      long program = build(name);
      try (MemoryStack stack = MemoryStack.stackPush()) {
         IntBuffer error = stack.mallocInt(1);
         long queue = CL10.clCreateCommandQueue(context, device, 0L, error);
         check(error.get(0), "clCreateCommandQueue");
         long kernel = CL10.clCreateKernel(program, "treeCheck", error);
         check(error.get(0), "clCreateKernel");
         int read = CL10.CL_MEM_READ_ONLY | CL10.CL_MEM_COPY_HOST_PTR;
         long[] memory = {CL10.clCreateBuffer(context, read, xs, error), CL10.clCreateBuffer(context, read, zs, error), CL10.clCreateBuffer(context, read, seeds, error),
            CL10.clCreateBuffer(context, CL10.CL_MEM_READ_WRITE, 4L * POINTS, error), CL10.clCreateBuffer(context, CL10.CL_MEM_READ_WRITE, 4L * POINTS, error),
            CL10.clCreateBuffer(context, read, ns, error)};
         check(error.get(0), "clCreateBuffer");
         for (int row : rows) {
            check(CL10.clSetKernelArg1p(kernel, 0, memory[0]), "argument 0");
            check(CL10.clSetKernelArg1p(kernel, 1, memory[1]), "argument 1");
            check(CL10.clSetKernelArg1p(kernel, 2, memory[2]), "argument 2");
            check(CL10.clSetKernelArg1i(kernel, 3, POINTS), "argument 3");
            check(CL10.clSetKernelArg1i(kernel, 4, row), "argument 4");
            check(CL10.clSetKernelArg1i(kernel, 5, 0), "argument 5");
            check(CL10.clSetKernelArg1p(kernel, 6, memory[3]), "argument 6");
            check(CL10.clSetKernelArg1p(kernel, 7, memory[4]), "argument 7");
            check(CL10.clSetKernelArg1p(kernel, 8, memory[5]), "argument 8");
            check(CL10.clEnqueueNDRangeKernel(queue, kernel, 2, null, stack.pointers(POINTS, 1L), stack.pointers(256L, 1L), null, null), "clEnqueueNDRangeKernel");
            for (int part = 0; part < 2; part++) {
               check(CL10.clEnqueueReadBuffer(queue, memory[3 + part], true, 0L, values, null, null), "clEnqueueReadBuffer");
               values.get(0, into[part], row * POINTS, POINTS);
            }
         }

         for (long each : memory) {
            CL10.clReleaseMemObject(each);
         }

         CL10.clReleaseKernel(kernel);
         CL10.clReleaseCommandQueue(queue);
      } finally {
         CL10.clReleaseProgram(program);
         MemoryUtil.memFree(xs);
         MemoryUtil.memFree(zs);
         MemoryUtil.memFree(seeds);
         MemoryUtil.memFree(ns);
         MemoryUtil.memFree(values);
      }

      return rows.size();
   }
}
