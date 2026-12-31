package com.wgaccel.gpu;

import static com.wgaccel.gpu.GpuApi.*;

import com.wgaccel.Config;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.LongAdder;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

/**
 * GPU step G3.4: the surface for production. Two programs in the shared context: FreeTerraForged's strata
 * ({@link StrataGpu#productionSource}: strataSelect, strataLayers, strataFinish) and the production surface ({@link SurfaceCodegen#productionSource}:
 * surfacePrepass per column, then surfaceBlocks per block). Run by the generation threads themselves, each on its own
 * lane (a non-blocking stream, device buffers and page-locked host buffers), like {@link FillGpu}. Uses no Minecraft
 * classes.
 */
public final class SurfaceGpu {
   /**
    * One chunk's inputs, as {@code SurfaceTap} works them out before the surface. {@code height} may be less than the
    * chunk's: only blocks from minY up to the highest column start are read and written.
    */
   public static final class Job {
      /** Per y from minY, per column (t = lx * 16 + lz), at (y - minY) * 256 + t: the block kind byte. */
      public byte[] kinds;
      public int minY;
      public int height;
      public int minX;
      public int minZ;
      public final int[] tops = new int[256];
      public final int[] heights = new int[256];
      /** How much of a column's height the surface step itself adds (Nature's Spirit's pillars): height - raised is before it. */
      public final int[] raised = new int[256];
      public final int[] minBase = new int[256];
      /** The quart biome ids and their count. */
      public int[] quarts = new int[1];
      public int quartCount;
      /** The quart grid: origin and sizes, as the check kernels take it. */
      public final int[] grid = new int[6];
      public long zoomSeed;
      /** {@link SurfaceGpu#steepBits} of the chunk; read with {@link #steepKnown} only (else vanilla's test of the heights). */
      public final int[] steep = new int[STEEP_INTS];
      public boolean steepKnown;

      /**
       * The heights as the kernels take them: the height plus raised << 16. The plain height where nothing is raised;
       * SurfaceCodegen's sf_height and sf_height_before read the two back.
       */
      void putHeights(IntBuffer ints, int at) {
         for (int t = 0; t < 256; t++) {
            ints.put(at + t, this.heights[t] + (this.raised[t] << 16));
         }
      }
   }

   private final long context;
   private final long strataModule;
   private final long productionModule;
   private final int strataMax;
   /** The strata layers ({@link StrataGpu#table}). */
   private final long strataTable;
   private final long nd;
   private final long np;
   private final long ind;
   private final long inp;
   private final long sd;
   private final long sp;
   private final long temperature;
   private final long modifier;
   private final ThreadLocal<BatchLane> batchLanes = ThreadLocal.withInitial(BatchLane::new);
   private final ConcurrentLinkedQueue<BatchLane> allBatchLanes = new ConcurrentLinkedQueue<>();
   private final long strataSelectBatch;
   private final long strataLayersBatch;
   private final long strataFinishBatch;
   private final long prepassBatch;
   private final long prepassWarpBatch;
   private final long blocksBatch;
   /** {@link NaturalPhilosophy}'s kernel (0: not in this world's source). */
   private final long floorsBatch;
   /** Chunks left to the CPU because their columns' heights did not settle in its rounds. */
   public static final LongAdder UNSETTLED = new LongAdder();
   /** Longs per chunk in a batch's parameter table (see {@link #strataBatchSource}). */
   private static final int PARAMS = 24;
   public final LongAdder batches = new LongAdder();
   public final LongAdder batchChunks = new LongAdder();

   /**
    * Config gpuSurfaceWarpPrepass: CUDA uses warp ballot/shuffle; OpenCL uses workgroup shared memory ({@code PREPASS_SHARED_BODY})
    * so all GPUs run 32 threads per column safely regardless of hardware sub-group width.
    */
   private static boolean warpPrepass() {
      return Config.GPU_SURFACE_WARP_PREPASS.get();
   }

   private static String bodies(String source, String... names) {
      for (String name : names) {
         String entry = "extern \"C\" __global__ void " + name + "(";
         if (!source.contains(entry)) {
            throw new IllegalStateException("the surface source has no " + name + " kernel");
         }

         source = source.replace(entry, "__device__ __forceinline__ void " + name + "_body(");
      }

      return source;
   }

   /**
    * G6b: the strata source with batch entries. Each kernel becomes a device function with the same body, called by its
    * old entry (unchanged parameters) and by a batch entry running it for chunk blockIdx.y of a parameter table (PARAMS
    * longs per chunk: 0 minX, 1 minZ, 2 minY, 3 height, 4 zoomSeed; device addresses 5 index, 6 count, 7 unsure, 8 strata
    * depth, 9 strata state, 10 unsure layer, 11 kinds, 12 tops, 13 heights, 14 minBase, 15 grid, 16 quarts, 17 above,
    * 18 below, 19 water, 20 column depth, 21 column secondary, 22 special, 23 out). The bodies index their threads by
    * blockIdx.x and threadIdx.x only and return early past their own chunk's work.
    */
   public static String strataBatchSource(String source) {
      return bodies(VanillaKernels.withoutChecks(source), "strataSelect", "strataLayers", "strataFinish") + """
         extern "C" __global__ void strataSelectBatch(const long long* jobs, const int* table) {
             const long long* p = jobs + blockIdx.y * 24;
             strataSelect_body((int)p[0], (int)p[1], (int*)p[5], (int*)p[6], (int*)p[7], table);
         }
         extern "C" __global__ void strataLayersBatch(const long long* jobs, const int* table) {
             const long long* p = jobs + blockIdx.y * 24;
             strataLayers_body((int)p[0], (int)p[1], (const int*)p[5], (const int*)p[6], (float*)p[8], (int*)p[9], (int*)p[10], table);
         }
         extern "C" __global__ void strataFinishBatch(const long long* jobs, const int* table) {
             const long long* p = jobs + blockIdx.y * 24;
             strataFinish_body((const int*)p[13], (float*)p[8], (const int*)p[6], (int*)p[7], (const int*)p[10], table);
         }
         """;
   }

   private static final java.util.regex.Pattern SINGLE_WARP = java.util.regex.Pattern.compile("(?ms)^extern \"C\" __global__ void surfacePrepassWarp\\(.*?^\\}\\n");

   /** G6b: the production source with batch entries for surfacePrepass and surfaceBlocks (as {@link #strataBatchSource}). */
   public static String productionBatchSource(String source) {
      String warpScan = GpuBackend.OPENCL ? SurfaceCodegen.PREPASS_SHARED_BODY : """
             if (t >= 256) return;
             prepassWarpScan(kinds, minY, height, tops[t], t, lane, above, below, water);
         """;
      String floors = "";
      if (source.contains("void surfaceFloors(")) {
         source = bodies(source, "surfaceFloors");
         floors = FLOORS_ENTRIES;
      }

      source = VanillaKernels.called(VanillaKernels.withoutChecks(source), "mc_normal");
      // Its batch entry below has the same body with the chunk's parameters.
      source = SINGLE_WARP.matcher(source).replaceAll("");
      return bodies(source, "surfacePrepass", "surfaceBlocks") + floors + """
         extern "C" __global__ void surfacePrepassBatch(const long long* jobs, const double* ind, const int* inp) {
             const long long* p = jobs + blockIdx.y * 24;
             surfacePrepass_body((const unsigned char*)p[11], (int)p[2], (int)p[3], (const int*)p[12], (int)p[0], (int)p[1], (const int*)p[16],
                                 (const int*)p[15], p[4], ind, inp, (int*)p[17], (int*)p[18], (int*)p[19], (int*)p[20], (double*)p[21], (int*)p[22]);
         }
         extern "C" __global__ void surfacePrepassWarpBatch(const long long* jobs, const double* ind, const int* inp) {
             const long long* p = jobs + blockIdx.y * 24;
             const unsigned char* kinds = (const unsigned char*)p[11];
             int minY = (int)p[2];
             int height = (int)p[3];
             const int* tops = (const int*)p[12];
             int* above = (int*)p[17];
             int* below = (int*)p[18];
             int* water = (int*)p[19];
             int t = blockIdx.x * 8 + (threadIdx.x >> 5);
             int lane = threadIdx.x & 31;
             if (lane == 0 && t < 256) {
                 surfacePrepassWarpCols(kinds, minY, height, tops[t], t, (int)p[0], (int)p[1], (const int*)p[16],
                                        (const int*)p[15], p[4], ind, inp, (int*)p[20], (double*)p[21], (int*)p[22]);
             }
         """ + warpScan + """
         }
         extern "C" __global__ void surfaceBlocksBatch(const long long* jobs, int strataMax, const float* temperature, const int* modifier, const double* sd,
                                                       const int* sp, const double* nd, const int* np) {
             const long long* p = jobs + blockIdx.y * 24;
             surfaceBlocks_body((const unsigned char*)p[11], (int)p[2], (int)p[3], (int)p[0], (int)p[1], (const int*)p[13], (const int*)p[14], (const int*)p[17],
                                (const int*)p[18], (const int*)p[19], (const int*)p[20], (const double*)p[21], (const float*)p[8], (const int*)p[9],
                                (const int*)p[6], strataMax, (const int*)p[16], (const int*)p[15], p[4], temperature, modifier, sd, sp, nd, np,
                                (const int*)p[22], (short*)p[23]);
         }
         """;
   }

   /** {@link NaturalPhilosophy}'s kernel, the same way: one block of 256 threads per chunk, once per round. */
   private static final String FLOORS_ENTRIES = """
         extern "C" __global__ void surfaceFloorsBatch(int round, const long long* jobs, int strataMax, const float* temperature, const int* modifier,
                                                       const double* sd, const int* sp, const double* nd, const int* np) {
             const long long* p = jobs + blockIdx.y * 24;
             surfaceFloors_body(round, (const unsigned char*)p[11], (int)p[2], (int)p[3], (int)p[0], (int)p[1], (const int*)p[13], (const int*)p[14],
                                (const int*)p[17], (const int*)p[18], (const int*)p[19], (int*)p[20], (const double*)p[21], (const float*)p[8],
                                (const int*)p[9], (const int*)p[6], strataMax, (const int*)p[16], (const int*)p[15], p[4], temperature, modifier, sd, sp,
                                nd, np, (int*)p[22]);
         }
         """;

   private static long align16(long bytes) {
      return (bytes + 15L) & ~15L;
   }

   /** A lane for batches (the surface look-ahead): per buffer one region per chunk at a fixed stride, grow-only. */
   private final class BatchLane {
      private final long stream;
      private int chunks;
      private int height;
      private int quarts;
      private long inSlabDevice;
      private long inSlabHost;
      private long outSlabDevice;
      private long outSlabHost;
      private long index;
      private long count;
      private long strataDepth;
      private long strataState;
      private long unsureLayer;
      private long above;
      private long below;
      private long water;
      private long columnDepth;
      private long columnSecondary;
      /** Every 16th batch timed: before the copies in, after them, after strata, prepass, blocks, the copies out. */
      private final long[] events = new long[6];
      private int batches;

      BatchLane() {
         GpuSelfTest.check(cuCtxSetCurrent(SurfaceGpu.this.context), "cuCtxSetCurrent");
         try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pointer = stack.mallocPointer(1);
            this.stream = GpuStreams.create();
            for (int i = 0; i < this.events.length; i++) {
               GpuSelfTest.check(cuEventCreate(pointer, CU_EVENT_DEFAULT), "cuEventCreate");
               this.events[i] = pointer.get(0);
            }
         }
         SurfaceGpu.this.allBatchLanes.add(this);
      }

      private void free() {
         if (GpuBackend.OPENCL && this.stream != 0L) {
            cuStreamSynchronize(this.stream);
         }
         long[] devices = {this.inSlabDevice, this.outSlabDevice, this.index, this.count, this.strataDepth, this.strataState,
            this.unsureLayer, this.above, this.below, this.water, this.columnDepth, this.columnSecondary};
         for (long device : devices) {
            if (device != 0L) {
               cuMemFree(device);
            }
         }
         this.inSlabDevice = this.outSlabDevice = this.index = this.count = 0L;
         this.strataDepth = this.strataState = this.unsureLayer = this.above = this.below = this.water = 0L;
         this.columnDepth = this.columnSecondary = 0L;

         long[] hosts = {this.inSlabHost, this.outSlabHost};
         for (long host : hosts) {
            if (host != 0L) {
               ncuMemFreeHost(host);
            }
         }
         this.inSlabHost = this.outSlabHost = 0L;
         this.chunks = 0;
         this.height = 0;
         this.quarts = 0;
      }

      private synchronized void destroy() {
         this.free();
         for (int i = 0; i < this.events.length; i++) {
            if (this.events[i] != 0L) {
               cuEventDestroy(this.events[i]);
               this.events[i] = 0L;
            }
         }
         GpuStreams.destroy(this.stream);
      }

      /** Room for this many chunks of at most this many blocks per column and quarts. */
      void ensure(int chunks, int height, int quarts) {
         if (chunks <= this.chunks && height <= this.height && quarts <= this.quarts) {
            return;
         }

         this.free();
         this.chunks = Math.max(chunks, this.chunks);
         this.height = Math.max(64, Math.max(height + height / 4, this.height));
         this.quarts = Math.max(1024, Math.max(quarts + quarts / 4, this.quarts));
         long c = this.chunks;
         long blocks = 256L * this.height;
         int max = SurfaceGpu.this.strataMax;
         long inCap = align16(8L * PARAMS * c) + align16(blocks * c) + align16(4L * (3 * 256 + 6) * c) + align16(4L * this.quarts * c);
         long outCap = align16(4L * 256 * c) + align16(4L * 256 * c) + align16(2L * blocks * c);
         this.inSlabDevice = device(inCap);
         this.inSlabHost = host(inCap);
         this.outSlabDevice = device(outCap);
         this.outSlabHost = host(outCap);
         this.index = device(4L * 256 * c);
         this.count = device(4L * 256 * c);
         this.strataDepth = device(4L * 256 * max * c);
         this.strataState = device(4L * 256 * max * c);
         this.unsureLayer = device(4L * 256 * max * c);
         this.above = device(4L * blocks * c);
         this.below = device(4L * blocks * c);
         this.water = device(4L * blocks * c);
         this.columnDepth = device(4L * NaturalPhilosophy.DEPTH_INTS * c);
         this.columnSecondary = device(8L * 256 * c);
      }
   }

   private static final boolean HOST_TIMING = Boolean.getBoolean("wgaccel.surfaceTiming");

   /** A sampled batch's part ends here: an event (CUDA), or waited for and timed from the host (at, OpenCL), or nothing. */
   private void mark(long stream, long[] events, int k, boolean timed, long[] at) {
      if (timed) {
         GpuSelfTest.check(cuEventRecord(events[k], stream), "cuEventRecord");
      } else if (at != null) {
         GpuSelfTest.check(cuStreamSynchronize(stream), "cuStreamSynchronize");
         at[k] = System.nanoTime();
      }
   }

   /** The steep columns' bits after the quarts ({@link com.wgaccel.ftf.FtfVersion#STEEP_BORDERS}), 0 without them. */
   public static final int STEEP_INTS = com.wgaccel.ftf.FtfVersion.STEEP_BORDERS ? 8 : 0;

   /**
    * The steep surface condition per column (t = lx * 16 + lz) of a real chunk, a bit each, where the kernels read them:
    * FreeTerraForged's own in its worlds, else the game's. raised as {@link Job#raised}: the south and east neighbours
    * are read before the loop has added theirs.
    */
   public static void steepBits(net.minecraft.world.level.chunk.ChunkAccess chunk, net.minecraft.world.level.levelgen.RandomState random, int[] heights,
         int[] raised, int[] bits) {
      if (!com.wgaccel.ftf.FtfSteep.fill(chunk, random, heights, raised, bits)) {
         SurfaceInputs.steepBits(heights, raised, bits);
      }
   }

   /** The ints {@link #putQuarts} writes for a chunk. */
   private int quartInts(Job job) {
      return job.quartCount + STEEP_INTS + (this.badlands == null ? 0 : 2 * job.grid[3] * job.grid[5]);
   }

   /**
    * A chunk's quart biomes for the kernels, then its steep columns' bits ({@link #STEEP_INTS}), and after them (FreeTerraForged 1.0.0060's badlands rule only) per quart
    * column the highest quart outside badlands, then the highest inside (-1: none): SurfaceCodegen's FLAGS_60 reads them
    * instead of walking down every column.
    */
   private void putQuarts(Job job, long host) {
      IntBuffer ints = MemoryUtil.memIntBuffer(host, Math.max(1, this.quartInts(job)));
      ints.put(0, job.quarts, 0, job.quartCount);
      if (STEEP_INTS > 0) {
         if (!job.steepKnown) {
            SurfaceInputs.steepBits(job.heights, job.raised, job.steep);
         }

         ints.put(job.quartCount, job.steep, 0, STEEP_INTS);
      }

      if (this.badlands == null) {
         return;
      }

      int sy = job.grid[4];
      int columns = job.grid[3] * job.grid[5];
      for (int q = 0; q < columns; q++) {
         int other = -1;
         int bad = -1;
         for (int y = sy - 1; y >= 0 && (other < 0 || bad < 0); y--) {
            int id = job.quarts[q * sy + y];
            if (id >= 0 && id < this.badlands.length && this.badlands[id]) {
               bad = Math.max(bad, y);
            } else {
               other = Math.max(other, y);
            }
         }

         ints.put(job.quartCount + STEEP_INTS + q, other);
         ints.put(job.quartCount + STEEP_INTS + columns + q, bad);
      }
   }

   /**
    * G6b: several chunks' surfaces in one launch per kernel on this thread's batch lane, waited for. Per chunk as
    * {@link #run}: its blocks into its out array and whether it may be used (false: a column needs the CPU).
    */
   public boolean[] runBatch(java.util.List<Job> jobs, java.util.List<short[]> outs) {
      int chunks = jobs.size();
      boolean[] done = new boolean[chunks];
      if (chunks == 0) {
         return done;
      }

      int maxHeight = 1;
      int maxQuarts = 1;
      for (Job job : jobs) {
         maxHeight = Math.max(maxHeight, job.height);
         maxQuarts = Math.max(maxQuarts, this.quartInts(job));
      }

      long entered = System.nanoTime();
      BatchLane lane = this.batchLanes.get();
      GpuSelfTest.check(cuCtxSetCurrent(this.context), "cuCtxSetCurrent");
      lane.ensure(chunks, maxHeight, maxQuarts);
      long blocks = 256L * maxHeight;
      int quartsStride = Math.max(1, maxQuarts);
      int max = this.strataMax;
      long offKinds = align16(8L * PARAMS * chunks);
      long offInts = align16(offKinds + blocks * chunks);
      long offQuarts = align16(offInts + 4L * (3 * 256 + 6) * chunks);
      long inBytes = offQuarts + 4L * quartsStride * chunks;
      long offUnsure = align16(4L * 256 * chunks);
      long offOut = align16(offUnsure + 4L * 256 * chunks);
      long outBytes = offOut + 2L * blocks * chunks;
      java.nio.LongBuffer params = MemoryUtil.memLongBuffer(lane.inSlabHost, PARAMS * chunks);
      for (int c = 0; c < chunks; c++) {
         Job job = jobs.get(c);
         int n = 256 * job.height;
         MemoryUtil.memByteBuffer(lane.inSlabHost + offKinds + blocks * c, n).put(0, job.kinds, 0, n);
         IntBuffer ints = MemoryUtil.memIntBuffer(lane.inSlabHost + offInts + 4L * (3 * 256 + 6) * c, 3 * 256 + 6);
         ints.put(0, job.tops).put(512, job.minBase).put(768, job.grid);
         job.putHeights(ints, 256);
         this.putQuarts(job, lane.inSlabHost + offQuarts + 4L * quartsStride * c);
         long intsAt = lane.inSlabDevice + offInts + 4L * (3 * 256 + 6) * c;
         int base = PARAMS * c;
         params.put(base, job.minX);
         params.put(base + 1, job.minZ);
         params.put(base + 2, job.minY);
         params.put(base + 3, job.height);
         params.put(base + 4, job.zoomSeed);
         params.put(base + 5, lane.index + 4L * 256 * c);
         params.put(base + 6, lane.count + 4L * 256 * c);
         params.put(base + 7, lane.outSlabDevice + offUnsure + 4L * 256 * c);
         params.put(base + 8, lane.strataDepth + 4L * 256 * max * c);
         params.put(base + 9, lane.strataState + 4L * 256 * max * c);
         params.put(base + 10, lane.unsureLayer + 4L * 256 * max * c);
         params.put(base + 11, lane.inSlabDevice + offKinds + blocks * c);
         params.put(base + 12, intsAt);
         params.put(base + 13, intsAt + 4L * 256);
         params.put(base + 14, intsAt + 4L * 512);
         params.put(base + 15, intsAt + 4L * 768);
         params.put(base + 16, lane.inSlabDevice + offQuarts + 4L * quartsStride * c);
         params.put(base + 17, lane.above + 4L * blocks * c);
         params.put(base + 18, lane.below + 4L * blocks * c);
         params.put(base + 19, lane.water + 4L * blocks * c);
         params.put(base + 20, lane.columnDepth + 4L * NaturalPhilosophy.DEPTH_INTS * c);
         params.put(base + 21, lane.columnSecondary + 8L * 256 * c);
         params.put(base + 22, lane.outSlabDevice + 4L * 256 * c);
         params.put(base + 23, lane.outSlabDevice + offOut + 2L * blocks * c);
      }

      boolean sampled = lane.batches++ % 16 == 0;
      boolean timed = sampled && GpuBackend.TIMING;
      // Without event timing (OpenCL), -Dwgaccel.surfaceTiming=true times the sampled batches from here, waiting after
      // each part (slower batches, for finding the costly part only).
      boolean hostTimed = sampled && !GpuBackend.TIMING && HOST_TIMING;
      long[] at = hostTimed ? new long[6] : null;
      long submitted = System.nanoTime();
      this.mark(lane.stream, lane.events, 0, timed, at);

      GpuSelfTest.check(ncuMemcpyHtoDAsync(lane.inSlabDevice, lane.inSlabHost, inBytes, lane.stream), "copy in");
      this.mark(lane.stream, lane.events, 1, timed, at);

      try (MemoryStack stack = MemoryStack.stackPush()) {
         PointerBuffer jobsArg = stack.mallocPointer(2);
         jobsArg.put(0, stack.pointers(lane.inSlabDevice).address());
         jobsArg.put(1, stack.pointers(this.strataTable).address());
         // I3: the strata kernels in blocks of 32 threads (more, smaller blocks start sooner on a busy card; the same work).
         int columnThreads = Config.GPU_SURFACE_SMALL_BLOCKS.get() ? 32 : 256;
         int layerThreads = Config.GPU_SURFACE_SMALL_BLOCKS.get() ? 32 : 128;
         GpuSelfTest.check(cuLaunchKernel(this.strataSelectBatch, 256 / columnThreads, chunks, 1, columnThreads, 1, 1, 0, lane.stream, jobsArg, null), "cuLaunchKernel strataSelectBatch");
         GpuSelfTest.check(cuLaunchKernel(this.strataLayersBatch, (256 * max + layerThreads - 1) / layerThreads, chunks, 1, layerThreads, 1, 1, 0, lane.stream, jobsArg, null),
            "cuLaunchKernel strataLayersBatch");
         GpuSelfTest.check(cuLaunchKernel(this.strataFinishBatch, 256 / columnThreads, chunks, 1, columnThreads, 1, 1, 0, lane.stream, jobsArg, null), "cuLaunchKernel strataFinishBatch");
         this.mark(lane.stream, lane.events, 2, timed, at);

         PointerBuffer pre = stack.mallocPointer(3);
         pre.put(0, stack.pointers(lane.inSlabDevice).address());
         pre.put(1, stack.pointers(this.ind).address());
         pre.put(2, stack.pointers(this.inp).address());
         if (warpPrepass()) {
            // I3: a warp per column, 8 columns per block.
            GpuSelfTest.check(cuLaunchKernel(this.prepassWarpBatch, 32, chunks, 1, 256, 1, 1, 0, lane.stream, pre, null), "cuLaunchKernel surfacePrepassWarpBatch");
         } else {
            GpuSelfTest.check(cuLaunchKernel(this.prepassBatch, 1, chunks, 1, 256, 1, 1, 0, lane.stream, pre, null), "cuLaunchKernel surfacePrepassBatch");
         }
         this.mark(lane.stream, lane.events, 3, timed, at);

         PointerBuffer block = stack.mallocPointer(8);
         block.put(0, stack.pointers(lane.inSlabDevice).address());
         block.put(1, MemoryUtil.memAddress(stack.ints(max)));
         block.put(2, stack.pointers(this.temperature).address());
         block.put(3, stack.pointers(this.modifier).address());
         block.put(4, stack.pointers(this.sd).address());
         block.put(5, stack.pointers(this.sp).address());
         block.put(6, stack.pointers(this.nd).address());
         block.put(7, stack.pointers(this.np).address());
         if (this.floorsBatch != 0L) {
            for (int round = 0; round < NaturalPhilosophy.LAUNCHES; round++) {
               PointerBuffer floors = stack.mallocPointer(9);
               floors.put(0, MemoryUtil.memAddress(stack.ints(round)));
               for (int i = 0; i < 8; i++) {
                  floors.put(i + 1, block.get(i));
               }

               GpuSelfTest.check(cuLaunchKernel(this.floorsBatch, 1, chunks, 1, 256, 1, 1, 0, lane.stream, floors, null), "cuLaunchKernel surfaceFloorsBatch");
            }
         }

         GpuSelfTest.check(cuLaunchKernel(this.blocksBatch, (256 * maxHeight + 255) / 256, chunks, 1, 256, 1, 1, 0, lane.stream, block, null),
            "cuLaunchKernel surfaceBlocksBatch");
         this.mark(lane.stream, lane.events, 4, timed, at);
      }

      GpuSelfTest.check(ncuMemcpyDtoHAsync(lane.outSlabHost, lane.outSlabDevice, outBytes, lane.stream), "copy out");
      this.mark(lane.stream, lane.events, 5, timed, at);

      long started = 0L;
      long finished = 0L;
      if (timed) {
         // I3: when the card starts the batch and ends it, seen from here (polled; the timed batches only).
         long enqueued = System.nanoTime();
         while (cuEventQuery(lane.events[0]) == CUDA_ERROR_NOT_READY) {
            Thread.onSpinWait();
         }

         started = System.nanoTime();
         while (cuEventQuery(lane.events[5]) == CUDA_ERROR_NOT_READY) {
            Thread.onSpinWait();
         }

         finished = System.nanoTime();
         this.hostTimings[1].add(submitted - entered);
         this.hostTimings[2].add(enqueued - submitted);
         this.hostTimings[3].add(started - enqueued);
         this.hostTimings[4].add(finished - started);
      }

      GpuSelfTest.check(cuStreamSynchronize(lane.stream), "cuStreamSynchronize");
      if (hostTimed) {
         for (int i = 0; i < 5; i++) {
            this.batchTimings[i + 1].add((at[i + 1] - at[i]) / 1000L / chunks);
         }

         this.batchTimings[0].increment();
      }

      if (timed) {
         this.hostTimings[5].add(System.nanoTime() - finished);
         this.hostTimings[0].increment();
         try (MemoryStack stack = MemoryStack.stackPush()) {
            java.nio.FloatBuffer ms = stack.mallocFloat(1);
            for (int i = 0; i < 5; i++) {
               GpuSelfTest.check(cuEventElapsedTime(ms, lane.events[i], lane.events[i + 1]), "cuEventElapsedTime");
               // Per chunk of the batch, so the report reads like the single path's.
               this.batchTimings[i + 1].add((long)(ms.get(0) * 1000.0f / chunks));
            }

            this.batchTimings[0].increment();
         }
      }
      this.batches.increment();
      this.batchChunks.add(chunks);
      IntBuffer special = MemoryUtil.memIntBuffer(lane.outSlabHost, 256 * chunks);
      IntBuffer unsure = MemoryUtil.memIntBuffer(lane.outSlabHost + offUnsure, 256 * chunks);
      for (int c = 0; c < chunks; c++) {
         boolean ok = true;
         for (int t = 0; t < 256 && ok; t++) {
            ok = (special.get(256 * c + t) & 1) == 0 && unsure.get(256 * c + t) == 0;
            if (!ok && special.get(256 * c + t) >> 30 != 0) {
               UNSETTLED.increment();
            }
         }

         done[c] = ok;
         if (ok) {
            int n = 256 * jobs.get(c).height;
            MemoryUtil.memShortBuffer(lane.outSlabHost + offOut + 2L * blocks * c, n).get(0, outs.get(c), 0, n);
         }
      }

      return done;
   }
   /** Every 16th batch of a lane timed by events, per chunk: samples, then microseconds of copy in, strata, prepass, blocks, copy out. */
   private final LongAdder[] batchTimings = {new LongAdder(), new LongAdder(), new LongAdder(), new LongAdder(), new LongAdder(), new LongAdder()};
   /** I3: the timed batches seen from the batch thread: samples, then ns of host prep, enqueueing, waiting for the card to start it, on the card, the wake-up after. */
   private final LongAdder[] hostTimings = {new LongAdder(), new LongAdder(), new LongAdder(), new LongAdder(), new LongAdder(), new LongAdder()};

   /** Per timed batch in ms: host prep, enqueueing, waiting for the card to start it, on the card, waking up after; or null. */
   public double[] batchHostMillis() {
      long samples = this.hostTimings[0].sum();
      if (samples == 0) {
         return null;
      }

      double[] out = new double[5];
      for (int i = 0; i < 5; i++) {
         out[i] = this.hostTimings[i + 1].sum() / 1.0e6 / samples;
      }

      return out;
   }

   /** The timed batches' GPU time per chunk in ms (copy in, strata, prepass, blocks, copy out), or null before the first sample. */
   public double[] batchKernelMillis() {
      long samples = this.batchTimings[0].sum();
      if (samples == 0) {
         return null;
      }

      double[] out = new double[5];
      for (int i = 0; i < 5; i++) {
         out[i] = this.batchTimings[i + 1].sum() / 1000.0 / samples;
      }

      return out;
   }

   /** Compiles both programs into the context (made current on this thread) and uploads the constant arrays. */
   /** By biome id, whether it is in badlands (null: no kernel asks). */
   private final boolean[] badlands;

   public SurfaceGpu(long context, String strataSource, int strataMax, int[] strataTable, String productionSource, double[] ruleNoise, int[] rulePermutations,
         double[] inputNoise, int[] inputPermutations, double[] simplexNoise, int[] simplexPermutations, float[] temperature, int[] modifier,
         boolean[] badlands) {
      this.context = context;
      this.badlands = badlands;
      this.strataMax = Math.max(1, strataMax);
      GpuSelfTest.check(cuCtxSetCurrent(context), "cuCtxSetCurrent");
      this.strataModule = Gpu.loadModule(strataBatchSource(strataSource), "surface_strata.cu");
      this.productionModule = Gpu.loadModule(productionBatchSource(productionSource), "surface.cu");
      this.strataSelectBatch = function(this.strataModule, "strataSelectBatch");
      this.strataLayersBatch = function(this.strataModule, "strataLayersBatch");
      this.strataFinishBatch = function(this.strataModule, "strataFinishBatch");
      this.prepassBatch = function(this.productionModule, "surfacePrepassBatch");
      this.prepassWarpBatch = function(this.productionModule, "surfacePrepassWarpBatch");
      this.blocksBatch = function(this.productionModule, "surfaceBlocksBatch");
      boolean live = productionSource.contains("void surfaceFloors(");
      this.floorsBatch = live ? function(this.productionModule, "surfaceFloorsBatch") : 0L;
      this.strataTable = upload(strataTable);
      this.nd = upload(ruleNoise);
      this.np = upload(rulePermutations);
      this.ind = upload(inputNoise);
      this.inp = upload(inputPermutations);
      this.sd = upload(simplexNoise);
      this.sp = upload(simplexPermutations);
      this.temperature = upload(temperature);
      this.modifier = upload(modifier);
   }

   /**
    * Works one chunk's surface out on this thread's lane and waits for it. Fills {@code out} (256 * height shorts, at
    * (y - minY) * 256 + t) with a state index or -1 (no change). Returns false when a column needs the CPU (eroded
    * badlands, frozen oceans or an unknown biome at the top, or strata the GPU is unsure of); then {@code out} is not
    * to be used.
    */
   public boolean run(Job job, short[] out) {
      // A batch of one: kernels of its own had the driver compile the whole rule tree twice.
      return this.runBatch(java.util.List.of(job), java.util.List.of(out))[0];
   }

   private static long function(long module, String name) {
      try (MemoryStack stack = MemoryStack.stackPush()) {
         PointerBuffer function = stack.mallocPointer(1);
         GpuSelfTest.check(cuModuleGetFunction(function, module, stack.ASCII(name)), "cuModuleGetFunction " + name);
         return function.get(0);
      }
   }

   private static long device(long bytes) {
      try (MemoryStack stack = MemoryStack.stackPush()) {
         PointerBuffer pointer = stack.mallocPointer(1);
         GpuSelfTest.check(cuMemAlloc(pointer, Math.max(4L, bytes)), "cuMemAlloc");
         return pointer.get(0);
      }
   }

   private static long host(long bytes) {
      try (MemoryStack stack = MemoryStack.stackPush()) {
         PointerBuffer pointer = stack.mallocPointer(1);
         GpuSelfTest.check(cuMemAllocHost(pointer, Math.max(4L, bytes)), "cuMemAllocHost");
         return pointer.get(0);
      }
   }

   private static long upload(double[] values) {
      ByteBuffer buffer = MemoryUtil.memAlloc(8 * Math.max(1, values.length));
      try {
         buffer.asDoubleBuffer().put(0, values);
         long device = device(buffer.remaining());
         GpuSelfTest.check(cuMemcpyHtoD(device, buffer), "copy in");
         return device;
      } finally {
         MemoryUtil.memFree(buffer);
      }
   }

   private static long upload(int[] values) {
      ByteBuffer buffer = MemoryUtil.memAlloc(4 * Math.max(1, values.length));
      try {
         buffer.asIntBuffer().put(0, values);
         long device = device(buffer.remaining());
         GpuSelfTest.check(cuMemcpyHtoD(device, buffer), "copy in");
         return device;
      } finally {
         MemoryUtil.memFree(buffer);
      }
   }

   private static long upload(float[] values) {
      ByteBuffer buffer = MemoryUtil.memAlloc(4 * Math.max(1, values.length));
      try {
         buffer.asFloatBuffer().put(0, values);
         long device = device(buffer.remaining());
         GpuSelfTest.check(cuMemcpyHtoD(device, buffer), "copy in");
         return device;
      } finally {
         MemoryUtil.memFree(buffer);
      }
   }

   /** Releases all BatchLane device/host allocations and CUDA/OpenCL events on world stop. */
   public void close() {
      try {
         cuCtxSetCurrent(this.context);
      } catch (Throwable ignored) {
      }

      BatchLane batch;
      while ((batch = this.allBatchLanes.poll()) != null) {
         batch.destroy();
      }
   }
}
