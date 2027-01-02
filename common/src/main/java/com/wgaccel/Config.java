package com.wgaccel;


/** The mod's switches (config/wgaccel-common.toml), so every speedup can be benchmarked off and on in one instance. */
public final class Config {
   public static final ConfigSpec SPEC;
   public static final Setting<Boolean> FILL_TO_GROUND;
   public static final Setting<Integer> TILE_CACHE_TILES;
   public static final Setting<Boolean> FASTER_BIOME_CHOICE;
   public static final Setting<Boolean> FAST_BIOME_ZOOM;
   public static final Setting<GpuMode> GPU_MODE;
   public static final Setting<GpuFilterMode> GPU_EROSION_FILTER;
   public static final Setting<GpuFilterMode> GPU_NOISE_FILL;
   public static final Setting<GpuFilterMode> GPU_SURFACE;
   public static final Setting<GpuFilterMode> GPU_LIGHT;
   public static final Setting<Integer> GPU_QUEUE_LIMIT;
   public static final Setting<GpuFilterMode> GPU_TILE_NOISE;
   public static final Setting<Boolean> GPU_REUSE_POPULATOR_BUFFERS;
   public static final Setting<Boolean> GPU_SURFACE_MAPS_AFTER;
   public static final Setting<Boolean> GPU_SURFACE_BUILDERS;
   public static final Setting<Boolean> GPU_QUEUE_ADAPTIVE;
   public static final Setting<Double> GPU_QUEUE_OPEN_BELOW;
   public static final Setting<Integer> GPU_DEVICE_CONNECTIONS;
   public static final Setting<Boolean> GPU_CARVER_BIOMES;
   public static final Setting<Boolean> FAST_ORES;
   public static final Setting<Boolean> FAST_LAYER_PLACEMENT;
   public static final Setting<Boolean> FAST_JIGSAW;
   public static final Setting<Boolean> FAST_STRONGHOLDS;
   public static final Setting<Boolean> KEEP_FIXED_STRUCTURES;
   public static final Setting<Boolean> FAST_CONQUEST_LANDFORMS;
   public static final Setting<Boolean> FAST_REGION_CHUNKS;
   public static final Setting<Boolean> FAST_REGION_HEIGHTS;
   public static final Setting<Boolean> FAST_REGION_SECTIONS;
   public static final Setting<Boolean> FAST_ARBOREA_CELLS;
   public static final Setting<Boolean> FAST_LITHOS_ROCKS;
   public static final Setting<Boolean> FAST_SURFACE_LEVELS;
   public static final Setting<Boolean> FAST_CLIMATE_SEARCH;
   public static final Setting<Boolean> FAST_CLIMATE_COLUMNS;
   public static final Setting<Boolean> FAST_LITHOSTITCHED_CRITERIA;
   public static final Setting<Boolean> FAST_CHUNK_PACK;
   public static final Setting<Boolean> FAST_MULTIFACE_SPREAD;
   public static final Setting<Boolean> FAST_SCULK_MOVES;
   public static final Setting<Boolean> FAST_ORE_BLOCKS;
   public static final Setting<Boolean> FAST_DISK_COLUMNS;
   public static final Setting<Boolean> FAST_TREES;
   public static final Setting<Boolean> GPU_LITHOS_NOISE;
   public static final Setting<Boolean> DH_GENERATOR;
   public static final Setting<Boolean> VOXY_GENERATOR;
   public static final Setting<java.util.List<? extends String>> VOXY_RINGS;
   public static final Setting<VoxyPerformance> VOXY_PERFORMANCE;
   public static final Setting<Integer> VOXY_THREADS;
   public static final Setting<Boolean> VOXY_REAL_CHUNKS;
   public static final Setting<VoxyWithVwg> VOXY_WITH_VWG;
   public static final Setting<Integer> VOXY_VWG_TASKS;
   public static final Setting<Integer> VOXY_VWG_AFTER_RADIUS;
   public static final Setting<VoxyDither> VOXY_HEIGHT_DITHER;
   public static final Setting<Boolean> VOXY_STEP_SIDES;
   public static final Setting<Boolean> VOXY_COARSE_FAR;
   public static final Setting<Integer> VOXY_HORIZON;
   public static final Setting<Integer> VOXY_HORIZON_FINE;
   public static final Setting<Boolean> VOXY_SPYGLASS;
   public static final Setting<VoxyFeature> VOXY_TREES;
   public static final Setting<VoxyFeature> VOXY_LITHOS;
   public static final Setting<Boolean> VOXY_LITHOS_STRATA;
   public static final Setting<Boolean> VOXY_LITHOS_LAYERED_STONE;
   public static final Setting<Boolean> VOXY_LITHOS_CLIFF_STONE;
   public static final Setting<Boolean> VOXY_LITHOS_GROUND_COVER;
   public static final Setting<Boolean> VOXY_LITHOS_VEGETATION_FILL;
   public static final Setting<Boolean> VOXY_ARBOREA_FORESTS;
   public static final Setting<VoxyFeature> VOXY_PLANTS;
   public static final Setting<VoxyFeature> VOXY_ARONA_LAYERS;
   public static final Setting<VoxyFeature> VOXY_STRUCTURES;
   public static final Setting<VoxyFeature> VOXY_TERRAIN_FEATURES;
   public static final Setting<VoxyFeature> VOXY_SKY_ISLANDS;
   public static final Setting<Integer> VOXY_TERRAIN_COST_LIMIT;
   public static final Setting<VoxyFeature> VOXY_SNOW_DEPTH;
   public static final Setting<Boolean> VOXY_KEEP_SNOW;
   public static final Setting<Integer> VOXY_HAZE;
   public static final Setting<Integer> VOXY_CURVATURE;
   public static final Setting<Integer> VOXY_SMOOTH;
   public static final Setting<Integer> VOXY_REAL_CHUNKS_RADIUS;
   public static final Setting<Boolean> VOXY_FOR_VSS;
   public static final Setting<Integer> VOXY_VSS_REAL_RADIUS;
   public static final Setting<java.util.List<? extends String>> VOXY_VSS_RINGS;
   public static final Setting<Boolean> VOXY_SERVER_LODS;
   public static final Setting<java.util.List<? extends String>> VOXY_SERVER_RINGS;
   public static final Setting<VoxyPregen> VOXY_PREGEN;
   public static final Setting<Boolean> VOXY_FROM_SERVER;
   public static final Setting<Integer> VOXY_SERVER_PLAYER_KBPS;
   public static final Setting<Integer> VOXY_SERVER_TOTAL_KBPS;
   public static final Setting<Integer> VOXY_PAUSE_ABOVE_MSPT;
   public static final Setting<VoxyCpu> VOXY_CPU;
   public static final Setting<VoxyProgressDisplay> VOXY_PROGRESS;
   public static final Setting<VoxyOverlayCorner> VOXY_OVERLAY_CORNER;
   public static final Setting<Boolean> VOXY_OVERLAY_HIDE_WHEN_DONE;
   public static final Setting<Boolean> VOXY_OVERLAY_CIRCLES;
   public static final Setting<Boolean> VOXY_OVERLAY_VIEW_STRIP;
   public static final Setting<VoxyOverlayRingScale> VOXY_OVERLAY_RING_SCALE;
   public static final Setting<GackleMode> GACKLE_MODE;
   public static final Setting<Boolean> VOXY_OVERLAY_COMPACT;
   public static final Setting<Integer> VOXY_OVERLAY_SCALE;
   public static final Setting<LodViewLegendSide> VOXY_VIEW_LEGEND_SIDE;
   public static final Setting<Integer> DH_FAST_FROM;
   public static final Setting<Boolean> FAST_SURFACE_READS;
   public static final Setting<Boolean> FAST_SURFACE_SEQUENCES;
   public static final Setting<Boolean> CPU_IMPROVEMENTS;
   public static final Setting<Boolean> GPU_IMPROVEMENTS;
   public static final Setting<Boolean> FTF_FAST_PLACEMENT_SCOPES;
   public static final Setting<Boolean> FTF_SHARED_CHUNK_CELLS;
   public static final Setting<Integer> FTF_RAW_CHUNK_CACHE;
   public static final Setting<Boolean> FTF_COALESCE_RAW_CHUNKS;
   public static final Setting<Boolean> FTF_FAST_RIVERS;
   public static final Setting<Boolean> FTF_FAST_CONTINENTS;
   public static final Setting<Boolean> FTF_COLUMN_SEARCH;
   public static final Setting<Boolean> FTF_LAND_VALUES;
   public static final Setting<Boolean> FTF_TERRAIN_REUSE;
   public static final Setting<Boolean> FTF_CLIMATE_GPU;
   public static final Setting<Boolean> FTF_REGION_PREFETCH;
   public static final Setting<Boolean> FTF_REGIONS_AHEAD;
   public static final Setting<Integer> FTF_FILTERED_CHUNK_CACHE;
   public static final Setting<Boolean> FAST_CHUNK_COMPRESSION;
   public static final Setting<Boolean> FAST_BLOCK_PREDICATES;
   public static final Setting<Boolean> FAST_PLACEMENT_STREAMS;
   public static final Setting<Boolean> FAST_GEODES;
   public static final Setting<Boolean> FAST_DRIPSTONE;
   public static final Setting<Boolean> FAST_CARVERS;
   public static final Setting<Boolean> FAST_NOISE_INTERPOLATION;
   public static final Setting<Boolean> FAST_COMPILED_PREDICATES;
   public static final Setting<Boolean> NS_FAST_PILLARS;
   public static final Setting<Boolean> DISABLE_ATL_CHUNK_MONITOR;
   public static final Setting<Integer> CHUNKY_MAX_WORKING_COUNT;
   public static final Setting<Boolean> MEMORY_REPORT;
   public static final Setting<DebugInfoLevel> DEBUG_INFO_LEVEL;
   public static final Setting<Boolean> WARN_UNSUPPORTED_VERSIONS;
   public static final Setting<Integer> GPU_BATCH_CHUNKS;
   public static final Setting<Integer> GPU_SURFACE_BATCH_CHUNKS;
   public static final Setting<Integer> GPU_SURFACE_BATCH_THREADS;
   public static final Setting<Boolean> GPU_SURFACE_WARP_PREPASS;
   public static final Setting<Boolean> GPU_SURFACE_SMALL_BLOCKS;
   public static final Setting<Boolean> GPU_EROSION_PRIORITY;
   public static final Setting<Boolean> GPU_BIOMES_AHEAD_AT_REFERENCES;
   public static final Setting<Boolean> GPU_CLIFF_RELAXATION;
   public static final Setting<Integer> GPU_SERVICE_THREADS;
   public static final Setting<Boolean> GPU_STREAM_PRIORITIES;
   public static final Setting<Integer> GPU_STREAM_POOL;
   public static final Setting<Boolean> GPU_NOISE_FILL_VANILLA;
   public static final Setting<Boolean> GPU_NOISE_FILL_OTHER_DIMENSIONS;
   public static final Setting<java.util.List<? extends String>> GPU_NOISE_FILL_CPU_DIMENSIONS;
   public static final Setting<Boolean> GPU_BIOMES_VANILLA;
   public static final Setting<Boolean> GPU_AREA_STEP;
   public static final Setting<Boolean> GPU_TESTED_WARNING;
   public static final Setting<Integer> GPU_DEVICE;
   public static final Setting<GpuBackendChoice> GPU_BACKEND;
   public static final Setting<Boolean> GPU_SURFACE_KINDS_FROM_CODES;
   public static final Setting<GpuFilterMode> GPU_LOOK_AHEAD;
   public static final Setting<Integer> GPU_LOOK_AHEAD_CHUNKS;
   public static final Setting<GpuFilterMode> GPU_BIOMES;
   public static final Setting<Boolean> GPU_BIOMES_AHEAD;
   public static final Setting<GpuFilterMode> GPU_BIOME_DECORATION;
   public static final Setting<Boolean> GPU_SURFACE_AHEAD;
   public static final Setting<Boolean> GPU_BULK_SECTIONS;
   public static final Setting<Boolean> GPU_AREA_BATCHES;
   public static final Setting<Boolean> GPU_STRUCTURES;
   public static final Setting<Boolean> GPU_CUBIN_CACHE;
   public static final Setting<Integer> GPU_FILL_CHECK_EVERY;
   public static final Setting<java.util.List<? extends String>> GPU_FILL_DEBUG_CHUNKS;
   public static final Setting<java.util.List<? extends String>> OVERRIDES;

   public enum GpuMode {
      OFF,
      SELFTEST,
      CHECK
   }

   /** Which GPU API: AUTO (OpenCL; HIP on Linux with ROCm), or one of them. */
   public enum GpuBackendChoice {
      AUTO,
      CUDA,
      HIP,
      OPENCL
   }

   /** Where the Voxy LOD generator's progress shows (client). */
   public enum VoxyProgressDisplay {
      OFF,
      OVERLAY,
      F3,
      BOTH
   }

   /**
    * How much of the CPU the Voxy LOD generator takes: its threads (a share of the CPU's threads), how many of them write
    * into Voxy at once, and their priority.
    */
   public enum VoxyPerformance {
      LOW(8, 1, 2, 1, Thread.MIN_PRIORITY),
      MEDIUM(4, 2, 4, 1, Thread.NORM_PRIORITY - 2),
      HIGH(2, 2, 8, 2, Thread.NORM_PRIORITY),
      EXTREME(1, 2, 16, 4, Thread.NORM_PRIORITY),
      /** By the ring being made: HIGH for the first, MEDIUM for the second, LOW after (see VoxyAuto). */
      DYNAMIC(2, 2, 8, 2, Thread.NORM_PRIORITY);

      private final int divisor;
      private final int least;
      private final int most;
      public final int writers;
      public final int priority;

      VoxyPerformance(int divisor, int least, int most, int writers, int priority) {
         this.divisor = divisor;
         this.least = least;
         this.most = most;
         this.writers = writers;
         this.priority = priority;
      }

      /** Threads for this many CPU threads (EXTREME: all but two). */
      public int threads(int cpus) {
         int share = this == EXTREME ? cpus - 2 : cpus / this.divisor;
         return Math.max(Math.min(this.least, Math.max(1, cpus - 1)), Math.min(this.most, share));
      }
   }

   /** Which of the Voxy LOD generator's rings get a random +-1 block on each dry column's height (against moire). */
   /** Saved finished chunks (a pregenerated map) as LODs: OFF, SURFACE (near the surface), ALL (every section). */
   public enum VoxyPregen {
      OFF,
      SURFACE,
      ALL
   }

   public enum VoxyDither {
      OFF,
      FAR,
      ALL
   }

   /**
    * The LOD columns on the CPU (LodCpu): AUTO when the GPU noise fill or the GPU surface will not come (no GPU, Intel
    * graphics, compile failed), ALWAYS, or OFF (the GPU's, else bare heights from getBaseHeight).
    */
   public enum VoxyCpu {
      AUTO,
      ALWAYS,
      OFF
   }

   /** Which of the Voxy LOD generator's rings get an added feature (trees...): none, the full-detail ones, all. */
   /** Which Voxy LOD rings get a feature: none, the full-detail ones (stride 16 or finer), all but the outermost, all. */
   public enum VoxyFeature {
      OFF,
      NEAR,
      FAR,
      ALL;

      /** On for a tile: far (stride over 16), in the outermost ring. */
      public boolean on(boolean far, boolean lastRing) {
         return switch (this) {
            case OFF -> false;
            case NEAR -> !far;
            case FAR -> !lastRing;
            case ALL -> true;
         };
      }
   }

   /** How the Voxy LOD generator works with Voxy World Gen V2 (real chunks around the players). */
   public enum VoxyWithVwg {
      /** Ours first everywhere; VWG held until our rings within its radius are done, then let run at voxyVwgTasks tasks. */
      AFTER,
      /** VWG's circle left to it (ours does not write there). */
      AVOID,
      /** Neither looks at the other. */
      IGNORE
   }

   /** The screen corner of the Voxy LOD generator's progress panel. */
   public enum LodViewLegendSide {
      LEFT,
      RIGHT
   }

   public enum VoxyOverlayCorner {
      TOP_LEFT,
      TOP_RIGHT,
      BOTTOM_LEFT,
      BOTTOM_RIGHT
   }

   public enum VoxyOverlayRingScale {
      AREA,
      LOG,
      LINEAR,
      VIEW
   }

   /** Whether Gackle the Grackle visits WGAccel screens and panels. */
   public enum GackleMode {
      DEFAULT,
      ALWAYS_ON,
      OFF
   }

   /** How much the mod logs (LevelLogger). */
   public enum DebugInfoLevel {
      VERBOSE,
      NORMAL,
      SILENT
   }

   public enum GpuFilterMode {
      OFF,
      CHECK,
      ON
   }

   /** Which values the settings below take: see the preset's comment in the config file. */
   public enum Preset {
      AUTO,
      CLIENT,
      SERVER,
      CUSTOM
   }

   public static final ConfigSpec.EnumValue<Preset> PRESET;

   /** The preset in force: AUTO is SERVER on a dedicated server, CLIENT in the game. */
   public static Preset preset() {
      Preset preset = PRESET.get();
      if (preset != Preset.AUTO) {
         return preset;
      }

      return com.wgaccel.platform.Platform.get().isDedicatedServer() ? Preset.SERVER : Preset.CLIENT;
   }

   static {
      ConfigSpec.Builder builder = new ConfigSpec.Builder();
      PRESET = builder
         .comment("Worldgen Accelerator: faster world generation, the same world block for block. AI-generated (written by Claude, an",
            "AI, under a person's direction): back up your worlds and report problems.",
            "",
            "Sections: [general]; [cpu] the CPU improvements (any PC); [gpu] the GPU improvements (through OpenCL on NVIDIA, AMD and",
            "Intel GPUs; CUDA or HIP when chosen);",
            "[gpu.tuning] how the GPU work is queued (the defaults are the measured best). cpuImprovements and gpuImprovements",
            "turn a whole section on or off.",
            "",
            "Every \"Gain\" below was measured on the test PC: Ryzen 9 7900X (24 threads), RTX 3080 10 GB, 32 GB DDR5, Java 25,",
            "16 GB heap, C2ME (19 threads), Chunky radius 1000 (16,129 chunks) with FreeTerraForged 1.0.0010 unless it says",
            "otherwise; each gain is over the run before it, the whole chain 2:23 -> 0:46 (3.1x). Your PC and mods will differ.",
            "",
            "Needed for the GPU parts: a GPU and its driver, whose OpenCL compiler the mod uses (nothing else to install). Chosen by",
            "hand (gpuBackend, or the settings screen): CUDA needs NVRTC from the NVIDIA CUDA Toolkit 12.x or 13.x (found through",
            "CUDA_PATH; or -Dwgaccel.nvrtc=<path to nvrtc64_*.dll>), HIP (AMD, Windows) hipRTC from the AMD HIP SDK 6.4 or newer",
            "(found through HIP_PATH or C:/Program Files/AMD/ROCm; or -Dwgaccel.hiprtc=<path to hiprtc*.dll>).",
            "Without a GPU the mod still runs, with only the CPU section. A dedicated server also needs LWJGL: see the README.",
            "",
            "With C2ME's OpenCL module installed this mod turns itself off (the two do the same work).",
            "",
            "preset: which values the settings below take.",
            "  AUTO   (default) CLIENT in the game, SERVER on a dedicated server.",
            "  CLIENT the values found best on a client (the card also draws the game).",
            "  SERVER the values found best on a dedicated server (the card free).",
            "  CUSTOM every setting as written in this file.",
            "With CLIENT or SERVER the values written below are kept but not used (switch to CUSTOM to use them); the section",
            "switches, gpuTestedWarning, fastBlockPredicates, gpuAreaStep and gpuNoiseFillCpuDimensions always follow this file.",
            "The improvements switched in the settings screen (general.overrides) win over the preset and over the values below.")
         .defineEnum("preset", Preset.AUTO);
      builder.comment("General settings.").push("general");
      CHUNKY_MAX_WORKING_COUNT = Setting.of(builder
         .comment("How many chunks Chunky keeps in flight while pregenerating (its chunky.maxWorkingCount; Chunky's own default is 50,",
            "which leaves the generation threads and the GPU waiting). 0: automatic, from the heap and the world's height (each chunk in",
            "flight keeps ~220 chunks loaded; kept under ~45% of the heap: 16 GB with a 768-block FreeTerraForged world ~300, a",
            "vanilla-height world or a bigger heap 512; 512 on 16 GB filled the heap in a radius 2000 run and slowed it; at most 24",
            "per CPU thread, as a CPU that cannot keep up also falls behind unloading them).",
            "-1: leave Chunky's setting alone. A value set on the command line (-Dchunky.maxWorkingCount) always wins.",
            "Takes effect for a pregeneration started after the world has loaded.")
         .defineInRange("chunkyMaxWorkingCount", 0, -1, 65536), 0, 0);
      MEMORY_REPORT = Setting.custom(builder
         .comment("For a bug report about memory: while the heap is above 80% of its maximum, once a minute and 8 times at most per",
            "world, log what still holds it (a class histogram after a full collection, a pause of about a second each time, and",
            "the mod's cache sizes). Off by default.")
         .define("memoryReport", false));
      DEBUG_INFO_LEVEL = Setting.custom(builder
         .comment("How much the mod writes to the log (set by the settings screen's Config tab): VERBOSE every line (for a bug report),",
            "NORMAL each kind of line the first time and every 10th time after (about ten times fewer lines), SILENT warnings",
            "and errors only. Applies at once.")
         .defineEnum("debugInfoLevel", DebugInfoLevel.NORMAL));
      OVERRIDES = Setting.custom(builder
         .comment("The improvements switched in the settings screen (Options, the WGA button, or the mods list's Config), as",
            "\"key=value\" (\"fastOres=false\", \"gpuSurface=OFF\"): each wins over the preset and over the value written for that",
            "setting below, whatever the preset. A choice that is what the preset gives anyway is taken out. Empty: none (the",
            "screen's Defaults button empties its tab's).")
         .defineListAllowEmpty("overrides", java.util.List.of(), () -> "fastOres=false", value -> value instanceof String));
      builder.pop();
      builder.comment("Version support: verified FreeTerraForged, terrain, and biome mod versions for Worldgen Accelerator:",
         "  Terrain / Shaping Mods:",
         "    - FreeTerraForged (freeterraforged): 1.0.0010 to 1.0.0034 (MC 1.21.1; tested 1.0.0010, 1.0.0013, 1.0.0014, 1.0.0024-1.0.0034)",
         "    - Conquest ReTerraForged (reterraforged): 0.1.0 (Fabric 26.1.2, with Conquest of Arborea & Lithos)",
         "    - Lithosphere (lithosphere): 1.8.2 (supported with Still Life 0.3 / 0.3.5 1.21.1 backport)",
         "    - RoadWeaver (roadweaver): 2.3.2",
         "  Biome & Worldgen Mods:",
         "    - William Wythers' Overhauled Overworld (wwoo): 2.6.7",
         "    - Nature's Spirit (natures_spirit): 2.3.1 - 2.4.3 (with Lithostitched 1.8.0 - 1.8.1)",
         "    - Biomes O' Plenty (biomesoplenty): 21.1.0.14 (with TerraBlender 4.1.0.8, GlitchCore 2.1.0.2)",
         "    - Regions Unexplored (regions_unexplored): 0.6.2 - 0.6.3 (with Lithostitched 1.8.0 - 1.8.1)",
         "    - Terralith (terralith): 2.6.2 (with Lithostitched 1.8.0 - 1.8.1)",
         "    - Natural Philosophy (naturalphilosophy): 4.1.0 (with Lithostitched 1.8.1)",
         "    - Still Life (mr_still_life / still_life): 0.3-ftf - 0.3.8-ftf (with Lifeforged / stilllife_ftf_bridge 3.3.0, 5.5.0, 5.6.0 or 6.0.0; the original 0.3 with 6.1.2 - 6.1.4; Still Life: Naturalized 1.3.2-ftf or 1.4.0-ftf, VanillaBackport 1.2.1 - 1.2.2) or 0.3 / 0.3.5 (with Lithosphere 1.8.2)",
         "    - No Man's Land (nomansland): 1.6.2 (with Biolith 3.0.14)",
         "    - [Let's Do] Blooming Nature (bloomingnature): 1.1.15 (with Biolith 3.0.14), Meadow (meadow): 1.4.13, Beachparty (beachparty): 2.1.7",
         "    - Supporting / Companion Worldgen Mods: TerraBlender 4.1.0.8, Lithostitched 1.8.0 - 1.8.1, Biolith 3.0.14,",
         "      VanillaBackport 1.2.1 - 1.2.2 (with Platform 1.4.2), Worldgen Patches 1.1.0, Streams Reflowing 2.15.2,",
         "      3.0.0-pre339, 3.0.0-pre383, Sky Lands: Reimagined 0.9.6.3").push("version_support");
      WARN_UNSUPPORTED_VERSIONS = Setting.custom(builder
         .comment("Log a warning at startup and show a yellow chat notice on join if an unsupported FreeTerraForged, terrain,",
            "or biome mod version (or an untested terrain/biome mod) is installed. false: silence version-support warnings.")
         .define("warnUnsupportedVersions", true));
      builder.pop();
      builder.comment("CPU improvements: exact speed-ups of FreeTerraForged's and Minecraft's own CPU work (no GPU needed; any PC).").push("cpu");
      CPU_IMPROVEMENTS = Setting.custom(builder
         .comment("All CPU improvements on or off at once (false: every setting in this section is off, whatever it says).")
         .define("cpuImprovements", true));
      FILL_TO_GROUND = Setting.of(builder
         .comment("Gain: Chunky r1000 with FreeTerraForged 2:23 -> 1:55 (1.24x).",
            "Fill FreeTerraForged's 3D terrain only up to the chunk's highest ground, sea level and structures,",
            "instead of the whole configured height (the air above is left as air). The same blocks either way;",
            "every chunk is checked and any chunk whose blocks reach the cut is logged as a warning.")
         .define("fillToGround", true), true, true).under(CPU_IMPROVEMENTS, false);
      TILE_CACHE_TILES = Setting.of(builder
         .comment("Gain: 1:48 -> 1:28 (1.23x) with FreeTerraForged 1.0.0010 (no effect on 1.0.0013, which has no tiles).",
            "How many of FreeTerraForged's terrain tiles (8 x 8 chunks each, about 4 to 6 MB) stay cached.",
            "FreeTerraForged keeps 4 to 32, fewer than a pregeneration front spans, so tiles get made again and again.",
            "The tiles are the same either way; 0 keeps FreeTerraForged's own size.")
         .defineInRange("tileCacheTiles", 256, 0, 4096), 256, 256).under(CPU_IMPROVEMENTS, 0);
      FASTER_BIOME_CHOICE = Setting.of(builder
         .comment("Gain: 1:28 -> 1:19 with its cave-biome stage memo (1.11x).",
            "Skip FreeTerraForged's repeated work while choosing biomes: its terrain-role step reads each column's",
            "terrain from the tile once per chunk instead of once per 4-block cell, and reuses the coverage check it just",
            "made. The same biomes; every 64th reuse is checked against the normal answer.",
            "Also which mod's region a biome region cell is in, and which Lithostitched rules aim at a biome, worked out once",
            "instead of for every 4-block cell (every 4096th checked). Since 0.74.11.",
            "Since 0.76.0, FreeTerraForged 1.0.0060 and later: a column's biome from just under the surface up to the sky chosen",
            "once, where a mod's biomes keep FreeTerraForged from doing so itself (494 -> 510 chunks/s); every 64th reuse checked.")
         .define("fasterBiomeChoice", true), true, true).under(CPU_IMPROVEMENTS, false);
      FAST_ORES = Setting.of(builder
         .comment("Gain: ores were 7.5% of the CPU; vanilla r2000 1:27 -> 1:22 after its 0.9.91 fix.",
            "Ores (and other features' section access) without a chunk lookup per column of an ore's box or the level's height",
            "range asked per block: the same answers from a cached chunk and the range read once (ores were 7.5% of the CPU).",
            "Ores above the ground skip their search for a column high enough when no chunk their box touches has ground that",
            "high (each chunk's highest ground worked out once: features 3.75 -> 3.35 ms per chunk in vanilla 26.1.2).",
            "Every 256th answer is compared with the game's call; a difference turns it off. The same world. Since 0.9.67.")
         .define("fastOres", true), true, true).under(CPU_IMPROVEMENTS, false);
      FAST_LAYER_PLACEMENT = Setting.of(builder
         .comment("Gain: No Man's Land 1.6.2's features were 40 ms a chunk, nearly all of it this placement.",
            "Minecraft's count_on_every_layer placement scans a column from its top down to the n-th ground for every layer",
            "n, again for every layer (in FreeTerraForged's 768-block world the columns with fewer layers to the bottom each",
            "time). Here each column is scanned once per placement and its grounds remembered: the same positions, as nothing",
            "is placed while they are found. Every 256th answer is compared with the game's scan. Since 0.22.0.",
            "Also No Man's Land's ore veins: their noise fields filled once per layer (its fill loop refilled each run of",
            "layers once per layer in it: 30 of their 37 ms a chunk). The same noise values. And their target test answered",
            "from the block they just read instead of reading it again through the level (every 256th compared).",
            "Also Minecraft's dual_noise_provider (CliffTree's surface patches, meadow flowers): it works out up to 64 slow",
            "noises per block and uses one; here only that one. The same blocks (every 256th compared). Since 0.74.10.",
            "And the surface step's extra work with other mods: No Man's Land's vein noise interpolated once per layer of a",
            "column, and Oh The Biomes We've Gone's search for its crag gardens and basalt barrera asking each biome cell",
            "once instead of every column. The same blocks (every 1024th compared). Since 0.74.10.",
            "And: a column's blocks and noises shared by all No Man's Land veins through it (its alchemist ruins and bell",
            "sanctuaries put dozens there; every 256th chunk filled both ways and compared); replace-blob features (Nature's",
            "Spirit's chert and kaolin) and every-layer features pass over the 16-block sections that cannot hold what they",
            "look for; nether fossils ask for the biome before working out the terrain column. Since 0.74.11.")
         .define("fastLayerPlacement", true), true, true).under(CPU_IMPROVEMENTS, false);
      FAST_JIGSAW = Setting.of(builder
         .comment("Gain: Conquest ReTerraForged 0.1.0's walled town, the same 3 attempts: 8.47 -> 7.02 s (1.2x).",
            "Jigsaw structures (villages, outposts, trial chambers, modded towns) ask every candidate piece for its jigsaw",
            "blocks in all four rotations, again for every jigsaw they try to attach to; each time the template's jigsaw blocks",
            "were rotated anew. Here they are rotated once per piece and rotation and copied; the copy is shuffled and sorted",
            "with the structure's random as before: the same pieces. Every 256th list is compared with a newly made one.",
            "Since 0.76.0 also Structure Layout Optimizer's own shuffle, in one go where all jigsaws of a piece have the same",
            "priority (Conquest, Minecraft 26.1.2: 206 -> 229 chunks/s together with fastChunkPack's reused arrays).")
         .define("fastJigsaw", true), true, true).under(CPU_IMPROVEMENTS, false);
      KEEP_FIXED_STRUCTURES = Setting.of(builder
         .comment("Mods' structure files saved by an older game version are converted by the game each time a world is opened and the",
            "structure first tried (Conquest on Minecraft 26.1.2: 18 s of CPU per session). Here what it made of them is kept on",
            "disk (wgaccel-gpu-cache/structures-...), until the mods or the game version change. One in 32 is converted again and",
            "compared. The files are the same once converted, so the structures are too.")
         .define("keepConvertedStructures", true), true, true).under(CPU_IMPROVEMENTS, false);
      FAST_STRONGHOLDS = Setting.of(builder
         .comment("Gain: Conquest ReTerraForged, each time a world opens: 9.6 s in which no chunk was generated, and 73 s of CPU.",
            "The game places all 128 strongholds when a world opens (some 416,000 biome lookups), and every new chunk waits for",
            "the last one. Here a chunk too far from every ring point to hold one is answered at once, a chunk near one waits",
            "for that one only, and the rest are placed when no chunk was generated for 20 s, or when /locate or an eye of",
            "ender asks for them. The same strongholds: each is searched with its own random.")
         .define("fastStrongholds", true), true, true).under(CPU_IMPROVEMENTS, false);
      FAST_CONQUEST_LANDFORMS = Setting.of(builder
         .comment("Gain: Conquest of Arborea's tree_forest 5.28 -> 3.17 ms a call (1.7x, two 300 s runs; Conquest ReTerraForged, 26.1.2).",
            "Conquest ReTerraForged's landform answers (a column's landform and height, which Conquest of Arborea's trees ask",
            "for column after column, 90% of the time a column asked before) remembered per column: the same answers. Also its",
            "surface height, scree and river answers (Arborea's beach_gradient 1.07 -> 0.35 ms a call). Every 256th kept answer",
            "is compared with Conquest's own. Since 0.76.0 also its river search: for each square of 8 x 8 blocks, only the pieces",
            "of river that can matter there are looked at (Conquest: 227 -> 248 chunks/s); one in 256 results is compared.")
         .define("fastConquestLandforms", true), true, true).under(CPU_IMPROVEMENTS, false);
      FAST_REGION_CHUNKS = Setting.of(builder
         .comment("Gain: Lithos 1.0.0 (26.1.2) strata 4.92 -> 3.64 ms a call, ground_cover 1.91 -> 1.58; all features ~5% (two 300 s runs, noisy).",
            "Features read and write every block through their world-generation region, which looks the block's chunk up",
            "again each time (its distance, allowed status and holder). Here each region keeps the chunks it has handed out:",
            "the same chunks, as they are finished before the region's step and do not change during it. Every 256th kept",
            "chunk is compared with the region's own answer. A neighbour that has reached the spawn step is asked for again",
            "each time (it may be finished and swapped for its full chunk). C2ME run: 6 billion kept chunks, identical.")
         .define("fastRegionChunks", true), true, true).under(CPU_IMPROVEMENTS, false);
      FAST_REGION_HEIGHTS = Setting.of(builder
         .comment("Features read the worldgen heightmaps (WORLD_SURFACE_WG, OCEAN_FLOOR_WG; Lithos's cliff tests read 450 a column)",
            "through their region, which looks the chunk up each time. Those heightmaps no longer change from the carvers step",
            "on (block writes then update only the final ones), so each features region keeps the heights it has read. Every",
            "256th kept height is compared with the region's own answer.")
         .define("fastRegionHeights", true), true, true).under(CPU_IMPROVEMENTS, false);
      FAST_REGION_SECTIONS = Setting.of(builder
         .comment("Features read and write most blocks in the chunk their region is generating (Lithos's strata: its whole chunk,",
            "column after column). Here a features region hands out that chunk without a look-up and reads its blocks and",
            "fluids straight from the chunk's sections (no height checks or section look-ups through the chunk each time).",
            "Every 256th chunk and every 256th read are compared with the game's own; a difference turns this off. A JFR",
            "profile (7 Dec 2026, Conquest EA-5) put the look-ups it skips at ~2% of worker CPU: a small gain, the same world.",
            "Since 0.76.0 also: a section of one block that gets its second one no longer copies the first 4,096 times, and rock",
            "put in place of rock (Lithos's strata) goes straight into its section (Conquest: 255 -> 258 chunks/s).")
         .define("fastRegionSections", true), true, true).under(CPU_IMPROVEMENTS, false);
      FAST_ARBOREA_CELLS = Setting.of(builder
         .comment("Minecraft 26.1.2 with Conquest of Arborea: its forest cells (each a new Random seeded from the world seed and the",
            "cell, asked for every cell around a column, column after column: 22.5% of Arborea's time) kept once made and handed",
            "out again; the same answers, as they depend on the seed and the cell alone. Every 256th kept cell is compared with",
            "Arborea's own.")
         .define("fastArboreaCells", true), true, true).under(CPU_IMPROVEMENTS, false);
      FAST_LITHOS_ROCKS = Setting.of(builder
         .comment("Minecraft 26.1.2 with Lithos: the rock type of a block (Lithos looks the block's id up and builds a string for",
            "every rock type it compares, block after block: 8% of all memory allocated in a Conquest run, 25 Nov 2026) kept once",
            "worked out per block and handed out again; the same answers, as they depend on the block alone. Every 256th kept",
            "answer is compared with Lithos's own.")
         .define("fastLithosRocks", true), true, true).under(CPU_IMPROVEMENTS, false);
      FAST_SURFACE_LEVELS = Setting.of(builder
         .comment("Minecraft 26.1.2: the preliminary surface levels (the terrain's rough height every 4 blocks, which aquifers ask for",
            "around their cells, past the chunk's edges) shared by the chunks of a world instead of worked out again by every chunk",
            "around a column (8% of the CPU in vanilla). Chunks blended with old terrain keep their own. Every 256th kept level is",
            "compared with the chunk's own.")
         .define("fastSurfaceLevels", true), true, true).under(CPU_IMPROVEMENTS, false);
      FAST_CLIMATE_SEARCH = Setting.of(builder
         .comment("Biome tables (Minecraft's multi-noise climate tables, also FreeTerraForged's on the CPU) searched on a flat copy of their",
            "own search tree, in vanilla's order and from vanilla's last answer, so ties come out the same (the tree search was 10% of",
            "the CPU in vanilla 26.1.2). Every 256th answer is compared with vanilla's search.")
         .define("fastClimateSearch", true), true, true).under(CPU_IMPROVEMENTS, false);
      FAST_CLIMATE_COLUMNS = Setting.of(builder
         .comment("A chunk's biome fill works out the climate at every quart of the chunk (16 columns of 96); temperature and humidity",
            "are worked out once per column when the world's density functions prove they depend on x and z only (vanilla's do: 4% of",
            "the CPU in vanilla 26.1.2). Every 64th kept value is compared with the function's own.")
         .define("fastClimateColumns", true), true, true).under(CPU_IMPROVEMENTS, false);
      FAST_LITHOSTITCHED_CRITERIA = Setting.of(builder
         .comment("FreeTerraForged with Lithostitched biome injections (Regions Unexplored and others): every injection rule with density",
            "criteria works its density function out at each biome cell it is asked about (9.4% of the CPU with Regions Unexplored and",
            "Oh The Biomes We've Gone). Values are kept per point, and per column for functions proven to depend on x and z only;",
            "every 256th value kept per column is compared with the function's own.")
         .define("fastLithostitchedCriteria", true), true, true).under(CPU_IMPROVEMENTS, false);
      FAST_CHUNK_PACK = Setting.of(builder
         .comment("Minecraft 26.1.2: saving a chunk numbers each section's blocks anew for its palette; each old number is now asked once",
            "instead of at every change along the section (pack was 3.3% of the CPU in vanilla 26.1.2). The same palette and numbers;",
            "every 256th section is checked against the palette's own answers.")
         .define("fastChunkPack", true), true, true).under(CPU_IMPROVEMENTS, false);
      FAST_MULTIFACE_SPREAD = Setting.of(builder
         .comment("Sculk veins (and other many-faced blocks) spreading over all their faces with two plain loops instead of streams,",
            "the same calls in the same order (the deep dark's sculk patches were 5% of the CPU in a Conquest profile, 40% of it the",
            "streams). The same world.")
         .define("fastMultifaceSpread", true), true, true).under(CPU_IMPROVEMENTS, false);
      FAST_SCULK_MOVES = Setting.of(builder
         .comment("Sculk charges moving through the deep dark (SculkSpreader's cursor) pick their next block with direct section reads",
            "and a reused neighbour list (0.64.1).",
            "No live check (it uses the feature's random or writes blocks): on by default on 1.21.1, off on 26.1.2, where the",
            "0.64.2 A/B (Conquest, r500) found no gain from it.")
         .define("fastSculkMoves", com.wgaccel.platform.Mc.UNCHECKED_REWRITES), com.wgaccel.platform.Mc.UNCHECKED_REWRITES, com.wgaccel.platform.Mc.UNCHECKED_REWRITES).under(CPU_IMPROVEMENTS, false);
      FAST_ORE_BLOCKS = Setting.of(builder
         .comment("Ore blobs written with whole section runs and hoisted block reads (0.64.1's FastOreDoPlace; fastOres must be on too).",
            "Since 0.77.7 the blobs of an ore with many in a chunk (Terralith's caldera rock: 256) skip the blocks an earlier one",
            "has been through; 1 such blob in 4096 is checked against the game's own loops. Needs fastPlacementStreams.",
            "No live check (it uses the feature's random or writes blocks): on by default on 1.21.1, off on 26.1.2, where the",
            "0.64.2 A/B (Conquest, r500) found no gain from it.")
         .define("fastOreBlocks", com.wgaccel.platform.Mc.UNCHECKED_REWRITES), com.wgaccel.platform.Mc.UNCHECKED_REWRITES, com.wgaccel.platform.Mc.UNCHECKED_REWRITES).under(CPU_IMPROVEMENTS, false);
      FAST_DISK_COLUMNS = Setting.of(builder
         .comment("Disk features (terrain fixes, crusts, cliffs) skip the columns that cannot pass their target: when the target",
            "needs the position's own block to be one of a few, a column whose chunk sections hold none of them is not tested.",
            "William Wythers' Overhauled Overworld places such disks 100 to 256 times a chunk (42% of all CPU in a 7 Nov 2026",
            "profile, 1.21.1). About 1 skipped column in 256 is tested anyway; a position that passes turns this off. The same world.")
         .define("fastDiskColumns", true), true, true).under(CPU_IMPROVEMENTS, false);
      FAST_TREES = Setting.of(builder
         .comment("What Minecraft does to each tree it has placed (its leaves' distances to the logs, telling its edges of their",
            "neighbours) with each block read once: three quarters of the time trees take. The same world: about 1 tree in 256",
            "is compared with the game's own answers; a difference turns this off.")
         .define("fastTrees", true), true, true).under(CPU_IMPROVEMENTS, false);
      FAST_SURFACE_READS = Setting.of(builder
         .comment("Gain: vanilla's surface block reads were ~5% of the CPU (0.9.91 profile).",
            "Minecraft's surface step reads every block of every column through the chunk's getBlockState (height checks and",
            "section look-ups each time); here the column reads its section directly. About 1 in 256 reads is compared with the",
            "game's own; a difference turns it off. The same world. Since 0.9.94.")
         .define("fastSurfaceReads", true), true, true).under(CPU_IMPROVEMENTS, false);
      FAST_SURFACE_SEQUENCES = Setting.of(builder
         .comment("Minecraft 1.21.1 surface sequences: compile immutable rule lists to arrays once, then keep the same lazy",
            "rule calls in the same order. Mutable/unknown list implementations retain their original evaluation.",
            "No surface result, world read, predicate or random draw is skipped.")
         .define("fastSurfaceSequences", true), true, true).under(CPU_IMPROVEMENTS, false);
      FAST_BIOME_ZOOM = Setting.of(builder
         .comment("Minecraft 1.21.1 biome zoom: remember the three deterministic corner-jitter values, keyed by the full",
            "seed and quart coordinates. Bounded per-thread storage holds no world or biome references. Distance arithmetic",
            "and winning-corner order stay unchanged; initial and periodic calls are checked against Minecraft.")
         .define("fastBiomeZoom", true), true, true).under(CPU_IMPROVEMENTS, false);
      GPU_CARVER_BIOMES = Setting.of(builder
         .comment("Gain: carvers 1.7-2.0 -> 1.19 ms per chunk (30% of the carvers' time was these biome look-ups).",
            "The carvers' biome of each chunk within 8 read from the chunk when it already holds its biomes, instead of asking the",
            "biome source again (30% of the carvers' time with FreeTerraForged). Every 64th read is compared; other carvers turn",
            "it off. The same world. Since 0.9.66.")
         .define("carverBiomesFromChunk", true), true, true).under(CPU_IMPROVEMENTS, false);
      FTF_FAST_PLACEMENT_SCOPES = Setting.of(builder
         .comment("Gain: with Still Life 74.4 s -> 71.2 s (4%).",
            "FreeTerraForged's per-placement scopes (its surface-feature rescue and chunk-local placement) end with",
            "ThreadLocal.set(null) instead of remove(): the same to everything that reads them, without a slow look-up at the next",
            "placement (~15% of feature time with Still Life). Checked to be plain ThreadLocals first. The same world. Since 0.10.9.")
         .define("ftfFastPlacementScopes", true), true, true).under(CPU_IMPROVEMENTS, false);
      FTF_SHARED_CHUNK_CELLS = Setting.of(builder
         .comment("Gain: FreeTerraForged 1.0.0013 (deleteTiles) r1000 60-90 chunks/s -> 1:53 (152 chunks/s).",
            "FreeTerraForged 1.0.0013 and later (no tiles): a chunk's cells (its heightmap and terrain filters) worked out once and",
            "shared by the look-aheads' stand-in chunks and the chunk itself, instead of once each (three times per chunk: 28% of",
            "the CPU); and FreeTerraForged's minimum surface heights (its cache is per thread) shared by all threads (~23%). Checked",
            "copies are worked out again and compared; a difference turns it off. Each part turns itself off when FreeTerraForged",
            "no longer has the slow path (a cache of its own; see the log at the first chunk). The same world. Since 0.10.21.")
         .define("ftfSharedChunkCells", true), true, true).under(CPU_IMPROVEMENTS, false);
      FTF_RAW_CHUNK_CACHE = Setting.of(builder
         .comment("FreeTerraForged 1.0.0013 and later (no tiles): how many chunks' raw heightmap cells (before its terrain filters, about",
            "47 KB a chunk) its RawChunkCache keeps. It keeps 1,024, fewer than a pregeneration front spans: the 23 Oct 2026 profile",
            "(r1000, 15,680 chunks) had 22,745 misses, about 6,000 of them chunks made again after being dropped (~4% of the CPU).",
            "The cells are the same either way; 0 keeps FreeTerraForged's own size.")
         .defineInRange("ftfRawChunkCache", 4096, 0, 65536), 4096, 4096).under(CPU_IMPROVEMENTS, 0);
      FTF_COALESCE_RAW_CHUNKS = Setting.of(builder
         .comment("Concurrent requests for the same missing raw FTF chunk share one calculation. Cache hits keep FTF's own",
            "path; completed values stay in FTF's cache, not a second cache. Nested requests never wait on another owner.",
            "Terrain arithmetic, cache capacity and the original CPU/GPU fallback are unchanged.")
         .define("ftfCoalesceRawChunks", true), true, true).under(CPU_IMPROVEMENTS, false);
      FTF_FILTERED_CHUNK_CACHE = Setting.of(builder
         .comment("FreeTerraForged 1.0.0013 and later: how many chunks' filtered cells (after its terrain filters, about 60 KB a chunk)",
            "its FilteredChunkCache keeps. It keeps 2,048, and a chunk asked for after its drop makes its whole 4 x 4 region again:",
            "the 1 Nov 2026 runs (1.0.0018, r1000, about 1,100 regions needed) made 1,479. The cells are the same either way; 0",
            "keeps FreeTerraForged's own size.")
         .defineInRange("ftfFilteredChunkCache", 4096, 0, 65536), 4096, 4096).under(CPU_IMPROVEMENTS, 0);
      FTF_FAST_RIVERS = Setting.of(builder
         .comment("FreeTerraForged's river carving without the noise of rivers too far away to touch a column: its carver samples",
            "four noises for every river of a network before finding the column out of reach (~9% of all CPU in a 1.0.0013",
            "profile). A safe upper bound of the reach is worked out first; about 1 skip in 2,048 is carved anyway and compared, and a",
            "difference turns this off. The same world (FreeTerraForged 1.0.0010 and 1.0.0013).")
         .define("ftfFastRivers", true), true, true).under(CPU_IMPROVEMENTS, false);
      FTF_FAST_CONTINENTS = Setting.of(builder
         .comment("FreeTerraForged 1.0.0024's continents: the closed coast segments a column's distance to the coast is measured to",
            "gathered once per continent cell instead of for every column (near bridged continents from the 25 cells around it,",
            "asking each whether it is an ocean: 31% of all CPU in a 3 Nov 2026 profile, r1000). They depend on the cell alone;",
            "about 1 column in 4,096 is also worked out FreeTerraForged's way and compared, and a difference turns this off. The",
            "same world.")
         .define("ftfFastContinents", true), true, true).under(CPU_IMPROVEMENTS, false);
      FTF_COLUMN_SEARCH = Setting.of(builder
         .comment("FreeTerraForged 1.0.0036+'s underground biome layout: its climate tables searched once per quart column instead of",
            "for every cell (8% of all CPU in a 14 Dec 2026 profile, r1000). Down a column only the depth changes; per column each",
            "depth range's best entry is found once and each cell compares those few at its own depth: FreeTerraForged's own",
            "answer (smallest distance, then earliest entry). Every 256th answer is also searched FreeTerraForged's way and",
            "compared, and a difference turns this off. The same world.")
         .define("ftfColumnSearch", true), true, true).under(CPU_IMPROVEMENTS, false);
      FTF_LAND_VALUES = Setting.of(builder
         .comment("FreeTerraForged's climate: the continent's land value at a biome cell's centre (the same for every column of the",
            "cell, yet asked for each: a continent warp and coast distance, 1.5% of all CPU in a 14 Dec 2026 profile, r1000) kept",
            "per thread. Every 256th kept answer is also asked from the continent and compared, and a difference turns this off.",
            "The same world.")
         .define("ftfLandValues", true), true, true).under(CPU_IMPROVEMENTS, false);
      FTF_TERRAIN_REUSE = Setting.of(builder
         .comment("FreeTerraForged's raw chunks with the GPU's populators (gpuTileNoise): each column's terrain runs twice, once in its",
            "block's dry pass and once for real. The continent and region parts come first and do not use the populators: the real",
            "pass starts from the dry pass's cell after them instead of running them again. Every 64th column is also run",
            "FreeTerraForged's way and every field compared, and a difference turns this off. The same world.")
         .define("ftfTerrainReuse", true), true, true).under(CPU_IMPROVEMENTS, false);
      FTF_CLIMATE_GPU = Setting.of(builder
         .comment("FreeTerraForged's climate noises (macro biome, moisture, temperature, erosion, with their warps) made on the GPU",
            "with the raw chunk blocks' populators (gpuTileNoise), at every column; the climate of the column being made takes",
            "them (2.7% of all CPU in a 14 Dec 2026 profile, r1000). Every 64th column is also worked out by FreeTerraForged and",
            "compared bit for bit, and a difference turns this off. Read when the GPU program is made (a world's start). The same world.")
         .define("ftfClimateGpu", true), true, true).under(CPU_IMPROVEMENTS, false);
      FTF_REGION_PREFETCH = Setting.of(builder
         .comment("FreeTerraForged 1.0.0013's region filter grids (4 x 4 chunks, from its 23 Oct 2026 build): the region's 36 raw",
            "chunks made in parallel on 4 threads of our own before its one thread walks them, while every other thread wanting",
            "a chunk of the region waits for it. The same cells.")
         .define("ftfRegionPrefetch", true), true, true).under(CPU_IMPROVEMENTS, false);
      FTF_REGIONS_AHEAD = Setting.of(builder
         .comment("FreeTerraForged 1.0.0013 and later: its filtered regions (4 x 4 chunks) made ahead on 3 threads of our own, from",
            "their chunks' structure starts, each thread a different region. FreeTerraForged makes a region on the first thread",
            "asking for one of its chunks and every other one asking waits: in the 31 Oct 2026 profile (1.0.0018, C2ME 12 workers)",
            "the look-aheads and workers waited there ~50 s in a 35 s window. Off by default: the 1 Nov 2026 runs (r1000) halved the",
            "biome step's wait but the time stayed the same (the GPU surface waited longer instead), with ~20% more regions made",
            "(chunks that only get their structure starts, at the edge of what is generated, and more dropped from FreeTerraForged's",
            "cache before their chunks came). The same cells.")
         .define("ftfRegionsAhead", false), false, false).under(CPU_IMPROVEMENTS, false);
      FAST_CHUNK_COMPRESSION = Setting.of(builder
         .comment("Saved chunks compressed in large blocks at zlib's fastest level (1) instead of 8 bytes at a time (Minecraft writes",
            "the chunk straight into the compressor, one native call per number) at its default (6). The same deflate format, so",
            "the world opens without the mod, and the same blocks; region files somewhat larger. The 0.50.1 profiles",
            "(FreeTerraForged, C2ME, 12 workers): compressing was 7-13% of the generation threads' time.")
         .define("fastChunkCompression", true), true, true).under(CPU_IMPROVEMENTS, false);
      FAST_BLOCK_PREDICATES = Setting.custom(builder
         .comment("Block predicates (placement filters, rule-based block choices) read each block once per evaluation: a block read",
            "again in the same evaluation comes from that evaluation's own reads (nothing writes blocks while a predicate runs).",
            "About 1 in 256 such answers is compared with the world; a difference turns it off. The same world. Since 0.10.10.",
            "Off by default: in the Still Life A/B (2026-10-22) it was slower (78.6 s on, 72.9 s off); its mixins are skipped",
            "at startup unless enabled here in wgaccel-common.toml (restart required after enabling).",
            "The presets leave this one alone (being measured): always the value written here.")
         .define("fastBlockPredicates", false)).under(CPU_IMPROVEMENTS, false);
      FAST_PLACEMENT_STREAMS = Setting.of(builder
         .comment("Feature placement runs modifiers depth-first with direct sequential consumption instead of stacked Stream.flatMap",
            "pipelines, keeping the exact modifier call order, RNG sequence and close semantics.",
            "No live check (it uses the feature's random or writes blocks): on by default on 1.21.1, off on 26.1.2, where the",
            "0.64.2 A/B (Conquest, r500) found no gain from it.")
         .define("fastPlacementStreams", com.wgaccel.platform.Mc.UNCHECKED_REWRITES), com.wgaccel.platform.Mc.UNCHECKED_REWRITES, com.wgaccel.platform.Mc.UNCHECKED_REWRITES).under(CPU_IMPROVEMENTS, false);
      FAST_GEODES = Setting.of(builder
         .comment("Amethyst geodes skip the outer Perlin/NormalNoise evaluation when the point sum plus the noise bound is still below the outer shell.",
            "No live check (it uses the feature's random or writes blocks): on by default on 1.21.1, off on 26.1.2, where the",
            "0.64.2 A/B (Conquest, r500) found no gain from it.")
         .define("fastGeodes", com.wgaccel.platform.Mc.UNCHECKED_REWRITES), com.wgaccel.platform.Mc.UNCHECKED_REWRITES, com.wgaccel.platform.Mc.UNCHECKED_REWRITES).under(CPU_IMPROVEMENTS, false);
      FAST_DRIPSTONE = Setting.custom(builder
         .comment("Dripstone cluster and pointed dripstone helpers read chunk sections directly without intermediate BlockPos or",
            "Predicate allocations, keeping identical placement logic. Every 64th answer is compared with the game's own;",
            "a difference turns it off.")
         .define("fastDripstone", true)).under(CPU_IMPROVEMENTS, false);
      FAST_CARVERS = Setting.of(builder
         .comment("Cave and canyon carvers reuse section lookups and skip all-air sections when air is not replaceable, reusing",
            "one MutablePointContext and MutableBoolean per carve instead of allocating per voxel/column.",
            "No live check (it uses the feature's random or writes blocks): on by default on 1.21.1, off on 26.1.2, where the",
            "0.64.2 A/B (Conquest, r500) found no gain from it.")
         .define("fastCarvers", com.wgaccel.platform.Mc.UNCHECKED_REWRITES), com.wgaccel.platform.Mc.UNCHECKED_REWRITES, com.wgaccel.platform.Mc.UNCHECKED_REWRITES).under(CPU_IMPROVEMENTS, false);
      FAST_NOISE_INTERPOLATION = Setting.of(builder
         .comment("NoiseChunk cell/block interpolation uses cached arrays instead of allocating capturing Consumer lambdas",
            "in updateForX/Y/Z and selectCellYZ on CPU worldgen.",
            "No live check of its own: on by default on 1.21.1, off on 26.1.2, where the GPU noise fill does this work.")
         .define("fastNoiseInterpolation", com.wgaccel.platform.Mc.UNCHECKED_REWRITES), com.wgaccel.platform.Mc.UNCHECKED_REWRITES, com.wgaccel.platform.Mc.UNCHECKED_REWRITES).under(CPU_IMPROVEMENTS, false);
      FAST_COMPILED_PREDICATES = Setting.custom(builder
         .comment("Compiles vanilla BlockPredicate trees and placement modifier chains into allocation-free direct-section",
            "evaluators for PlacementStreams, DiskFeature, and BlockColumnFeature (WWOO and Nature's Spirit heavy features).",
            "Every 64th block test and rule choice is compared with the game's own; a difference turns it off.")
         .define("fastCompiledPredicates", true)).under(CPU_IMPROVEMENTS, false);
      NS_FAST_PILLARS = Setting.custom(builder
         .comment("Accelerates Nature's Spirit sugi and stratified-desert surface pillars directly on the GPU surface path",
            "(instead of falling whole chunks back to the CPU) and removes dead scans on CPU fallback columns.")
         .define("nsFastPillars", true)).under(CPU_IMPROVEMENTS, false);
      DISABLE_ATL_CHUNK_MONITOR = Setting.custom(builder
         .comment("Disables AllTheLeaks' per-chunk unload WeakReference tracking, leak summary scans, and explicit System.gc/EmptyWorkingSet calls during worldgen.")
         .define("disableAllTheLeaksChunkMonitor", true)).under(CPU_IMPROVEMENTS, false);
      builder.pop();
      builder.comment("GPU improvements: world generation work done on the GPU (OpenCL; CUDA or HIP when chosen). Every GPU",
         "result is checked against the CPU's now and then; a part that differs turns itself off.").push("gpu");
      GPU_IMPROVEMENTS = Setting.custom(builder
         .comment("All GPU improvements on or off at once (false: the GPU is never touched; the CPU section still applies).")
         .define("gpuImprovements", true));
      GPU_TESTED_WARNING = Setting.custom(builder
         .comment("A chat line to each player joining a world: the GPU and the API (OpenCL, CUDA or HIP) the GPU parts use. false: no",
            "message.")
         .define("gpuTestedWarning", true));
      GPU_DEVICE = Setting.custom(builder
         .comment("Which GPU to use when the PC has more than one, as the log's \"WGA GPU self-test: device\" line lists them (0, 1, ...).",
            "-1: automatic, the card with the most compute units, a separate card before an integrated one (a desktop Ryzen's own",
            "small Radeon beside the graphics card is skipped). Read when the GPU is first used: a change takes a restart of the game.")
         .defineInRange("gpuDevice", -1, -1, 15));
      GPU_BACKEND = Setting.custom(builder
         .comment("Which GPU API: OPENCL (default — faster than CUDA, which did not receive the latest optimizations; runs through the GPU driver's",
            "OpenCL compiler with nothing else to install), AUTO (OpenCL, or HIP on Linux with ROCm), CUDA (NVIDIA, legacy/unoptimized relative",
            "to OpenCL; needs the CUDA Toolkit), or HIP (AMD, needs the HIP SDK on Windows, ROCm on Linux). gpuDevice then counts that API's devices.",
            "Both are set by the settings screen's Config tab (Options, the WGA button, or the mods list's Config). Read when the GPU is first used:",
            "a change takes a restart of the game. -Dwgaccel.gpuBackend=opencl, cuda or hip still wins.")
         .defineEnum("gpuBackend", GpuBackendChoice.OPENCL));
      GPU_MODE = Setting.of(builder
         .comment("The GPU (OpenCL, CUDA or HIP, through LWJGL). OFF: never touched. SELFTEST: when a world starts,",
            "compile and run a small kernel and check its maths is bit-identical to Java's, then log the result; world",
            "generation itself does not use the GPU yet. CHECK: the self-test, plus FreeTerraForged's noise worked out on the GPU",
            "and compared bit for bit with its own results at world load (logged as WGA GPU noise check).")
         .defineEnum("gpuMode", GpuMode.CHECK), GpuMode.SELFTEST, GpuMode.SELFTEST).under(GPU_IMPROVEMENTS, GpuMode.OFF);
      GPU_REUSE_POPULATOR_BUFFERS = Setting.of(builder
         .comment("Reuse at most six sets of terrain-populator input/output buffers. A set is returned only after its GPU",
            "results have been downloaded. Larger-than-65536-column sets and failed jobs are discarded. No terrain math changes.")
         .define("gpuReusePopulatorBuffers", true), true, true).under(GPU_IMPROVEMENTS, false);
      GPU_TILE_NOISE = Setting.of(builder
         .comment("Gain: 0:51 -> 0:46 (the best client time, 3.1x the 2:23 start; a dedicated server 0:47).",
            "FreeTerraForged's tile terrain noise (the terrain populators' noise trees, mostly the mountains' erosion noise) worked",
            "out on the GPU for a whole tile at once; a populator asked at a column takes the GPU's values (unsure ones stay on the",
            "CPU). OFF: never. CHECK: made on the GPU, but FreeTerraForged works every column out too and they are compared. ON: the",
            "GPU's values are used; every 64th use is compared (a difference turns it off).")
         .defineEnum("gpuTileNoise", GpuFilterMode.ON), GpuFilterMode.ON, GpuFilterMode.ON).under(GPU_IMPROVEMENTS, GpuFilterMode.OFF);
      GPU_EROSION_FILTER = Setting.of(builder
         .comment("Gain: 1:19 -> 1:13 (1.08x); with the tile noise on the GPU, part of 0:51 -> 0:46.",
            "FreeTerraForged's tile erosion filter (about two thirds of each terrain tile's time) on the GPU. OFF: on",
            "the CPU as usual. CHECK: the GPU works every tile out, FreeTerraForged's own filter still runs and every cell",
            "is compared bit for bit (logged as WGA GPU erosion filter check; no speedup). ON: the GPU's result is used;",
            "the few cells it cannot be sure of are redone on the CPU. Any GPU trouble switches it back to the CPU.")
         .defineEnum("gpuErosionFilter", GpuFilterMode.CHECK), GpuFilterMode.ON, GpuFilterMode.ON).under(GPU_IMPROVEMENTS, GpuFilterMode.OFF);
      GPU_CLIFF_RELAXATION = Setting.of(builder
         .comment("FreeTerraForged's CliffRelaxation filter (its FTF of 21 Oct and later) on the GPU, with gpuErosionFilter's mode. Off by",
            "default: bit-identical, but in the run of 0.9.58 it took 27 ms per call on the GPU (waiting its turn on the GPU",
            "thread) against FreeTerraForged's 3.7 ms on the CPU.")
         .define("gpuCliffRelaxation", false), false, false).under(GPU_IMPROVEMENTS, false);
      GPU_NOISE_FILL = Setting.of(builder
         .comment("Gain: 1:13 -> 1:07 (1.09x), more with the look-ahead.",
            "The 3D noise fill (every block's density, aquifer water and lava, ore veins) on the GPU. OFF: on the CPU as",
            "usual. CHECK: the GPU works every chunk out and writes it into copies, the CPU fills the chunk as usual, and the",
            "sections (byte for byte), heightmaps and fluid marks are compared (logged as WGA GPU noise fill check; slower).",
            "ON: the GPU's blocks are written into the chunk instead; every 64th chunk is still checked. Chunks with structure",
            "terrain or old-world blending stay on the CPU. Any GPU trouble switches it back to the CPU.")
         .defineEnum("gpuNoiseFill", GpuFilterMode.CHECK), GpuFilterMode.ON, GpuFilterMode.ON).under(GPU_IMPROVEMENTS, GpuFilterMode.OFF);
      GPU_LOOK_AHEAD = Setting.of(builder
         .comment("Gain: 1:06 -> 1:01 (with gpuBiomesAheadAtReferences).",
            "Noise fills worked out ahead of Minecraft's requests. Each new chunk is noted at its structure references step;",
            "two threads make its fill's inputs from a stand-in chunk (its own noise chunk, aquifer and FreeTerraForged tile",
            "stage, the same inputs as the real chunk's) and send up to 64 chunks to the GPU in one launch; at its noise step the",
            "chunk takes the ready blocks (chunks with structure terrain or blending, or not ready yet, go the usual way). OFF:",
            "never. CHECK: nothing ahead; for every 8th chunk the GPU fills, its inputs are also made the stand-in way and",
            "compared with the real chunk's. ON: the look-ahead (needs gpuNoiseFill ON; every 64th chunk is still checked).")
         .defineEnum("gpuLookAhead", GpuFilterMode.OFF), GpuFilterMode.ON, GpuFilterMode.ON).under(GPU_IMPROVEMENTS, GpuFilterMode.OFF);
      GPU_STRUCTURES = Setting.of(builder
         .comment("S7: chunks with structure terrain (villages, ancient cities, trail ruins...) fill on the GPU too: the",
            "Beardifier's pieces and junctions are worked out on the GPU as Minecraft (and C2ME) sums them.")
         .define("gpuStructures", true), true, true).under(GPU_IMPROVEMENTS, false);
      GPU_BIOMES = Setting.of(builder
         .comment("Gain: with gpuBiomesAhead and gpuBiomeDecoration 1:01 -> 0:59.",
            "The biome step on the GPU (its climate and climate-table search so far; FreeTerraForged's decoration stays on the",
            "CPU). OFF: never. CHECK: in the first 16 overworld chunks every cell's climate and search are worked out again on the",
            "GPU and compared with the game's (logged as WGA GPU biome check). ON: each chunk's climate and search come from the",
            "GPU; every 64th chunk the CPU runs too and the results are compared (logged as WGA GPU biomes).")
         .defineEnum("gpuBiomes", GpuFilterMode.OFF), GpuFilterMode.ON, GpuFilterMode.ON).under(GPU_IMPROVEMENTS, GpuFilterMode.OFF);
      GPU_BIOMES_AHEAD = Setting.of(builder
         .comment("With gpuBiomes ON: the biome step's GPU work done ahead. Each new chunk is noticed at its structure starts; three",
            "threads make its inputs from a stand-in chunk and run it on the GPU, and its biome step takes the ready result (one",
            "not ready in time is worked out on the CPU, so no chunk waits for the GPU). false: each chunk runs on the GPU at its",
            "biome step and waits for it (run V). Every 64th chunk is still checked against the CPU.")
         .define("gpuBiomesAhead", false), true, true).under(GPU_IMPROVEMENTS, false);
      GPU_BIOME_DECORATION = Setting.of(builder
         .comment("With gpuBiomes ON: FreeTerraForged's biome decoration (cave biomes and rivers) on the GPU too, in the same run as",
            "the climate and search (cells needing a cave region's stage choice, and ties, stay the CPU's). OFF: the CPU decorates.",
            "CHECK: the GPU decorates every cell too and every chunk compares it with the CPU's (logged with WGA GPU biomes). ON:",
            "the GPU's decorated biomes are used; every 64th chunk is still compared.")
         .defineEnum("gpuBiomeDecoration", GpuFilterMode.OFF), GpuFilterMode.ON, GpuFilterMode.ON).under(GPU_IMPROVEMENTS, GpuFilterMode.OFF);
      GPU_SURFACE = Setting.of(builder
         .comment("Gain: 1:07 -> 1:06 alone, the base for the surface look-ahead and the later 0:46.",
            "The surface (grass, dirt, sand, deepslate, rock layers: the surface rules) of the overworld from the GPU. OFF: never.",
            "CHECK: when the world loads the rule tree is made into GPU code; every chunk's surface is worked out on the GPU too and",
            "compared block for block with the game's (logged as WGA GPU surface), nothing written; the first 16 chunks also get",
            "the older per-rule checks. ON: the GPU's blocks are written instead; every 64th chunk is still checked. Chunks with",
            "eroded badlands or frozen ocean columns stay on the CPU. Any GPU trouble switches it back to the CPU.")
         .defineEnum("gpuSurface", GpuFilterMode.CHECK), GpuFilterMode.ON, GpuFilterMode.ON).under(GPU_IMPROVEMENTS, GpuFilterMode.OFF);
      GPU_SURFACE_AHEAD = Setting.of(builder
         .comment("With gpuSurface ON: a chunk's surface worked out on the GPU right after its noise fill (from the fill's blocks and",
            "the recorded biomes of the chunk and its neighbours), so its surface step takes the ready blocks instead of waiting",
            "for the card or doing it on the CPU. Only chunks filled from the GPU whose neighbours' biomes are known; the rest go",
            "the usual way. Every 64th chunk's inputs are also made the usual way and compared.")
         .define("gpuSurfaceAhead", false), false, false).under(GPU_IMPROVEMENTS, false);
      GPU_NOISE_FILL_OTHER_DIMENSIONS = Setting.of(builder
         .comment("The GPU noise fill in the other dimensions with a noise generator (the Nether, the End, modded ones), each with its",
            "own GPU code made when it loads; every 64th chunk checked as in the overworld. A dimension whose terrain has something",
            "the GPU does not know stays on the CPU (the log names it).")
         .define("gpuNoiseFillOtherDimensions", true), true, true).under(GPU_IMPROVEMENTS, false);
      GPU_NOISE_FILL_CPU_DIMENSIONS = Setting.custom(builder
         .comment("Dimensions whose noise fill stays on the CPU even with gpuNoiseFillOtherDimensions on. The Nether and the End by",
            "default: C2ME's CPU fill was as fast or faster there on the test PC (End radius 2000: 0:48 on the GPU against 0:31;",
            "Nether radius 1000 with biome mods: 0:30 against 0:23); and Create Riftborne's rift, whose terrain has no GPU version.")
         .defineListAllowEmpty("gpuNoiseFillCpuDimensions", java.util.List.of("minecraft:the_nether", "minecraft:the_end", "create_riftborne:rift"), () -> "minecraft:the_end",
            value -> value instanceof String));
      GPU_NOISE_FILL_VANILLA = Setting.of(builder
         .comment("Measured: vanilla r2000 on 26.1.2 2:23 -> 1:41 (on); on 1.21.1 2:15 without the mod, 2:29 with it (off).",
            "The GPU noise fill in worlds that are not FreeTerraForged's (vanilla and others). On by default on Minecraft 26.1.2",
            "(radius 2000 with C2ME: 2:23 without, 1:41 with it), off on 1.21.1, where C2ME's compiled CPU fill was faster (2:15",
            "without this mod, 2:29 with the GPU fill). FreeTerraForged and Conquest ReTerraForged worlds always use it (gpuNoiseFill).")
         .define("gpuNoiseFillVanilla", com.wgaccel.platform.Mc.GPU_FILL_VANILLA_DEFAULT), com.wgaccel.platform.Mc.GPU_FILL_VANILLA_DEFAULT,
            com.wgaccel.platform.Mc.GPU_FILL_VANILLA_DEFAULT).under(GPU_IMPROVEMENTS, false);
      GPU_BIOMES_VANILLA = Setting.of(builder
         .comment("Measured: vanilla r2000 2:13 with, 1:58 without (slower, so off).",
            "The GPU biomes in worlds that are not FreeTerraForged's (vanilla's MultiNoiseBiomeSource). Off by default: exact,",
            "but the overworld was slower with it on the test PC (radius 2000: 2:13 against 1:58; vanilla's biome step is",
            "cheap and chunks waited on the look-ahead). FreeTerraForged worlds always use it (gpuBiomes).")
         .define("gpuBiomesVanilla", false), false, false).under(GPU_IMPROVEMENTS, false);
      GPU_LITHOS_NOISE = Setting.of(builder
         .comment("Minecraft 26.1.2 with Lithos: Lithos's rock noise (one NormalNoise, five scales, about 4 samples per stone block",
            "96 blocks deep in every column) worked out on the GPU for each chunk as its features step starts, and read from",
            "that table when Lithos asks. Every 64th answer is compared with Lithos's own; a difference turns this off.")
         .define("gpuLithosNoise", true), true, true).under(GPU_IMPROVEMENTS, false);
      DH_GENERATOR = Setting.of(builder
         .comment("With Distant Horizons: its overworld LODs made from the GPU noise fill (the ground's height, water and biome of",
            "one column every 1 to 4,096 blocks) instead of generated chunks. In development: no surface blocks yet (the ground",
            "shows as stone), no structures or trees; the chunks the player generates replace them. Off by default.")
         .define("distantHorizonsGenerator", false), false, false).under(GPU_IMPROVEMENTS, false);
      DH_FAST_FROM = Setting.of(builder
         .comment("With the Distant Horizons generator in a FreeTerraForged world: from this LOD detail level on (a column every",
            "2^level blocks), FreeTerraForged's terrain is worked out only for the columns the level shows, without its region",
            "filters (erosion, cliff smoothing, beaches), instead of for whole 4 x 4-chunk regions: much faster far away, but",
            "those columns' heights are the unfiltered ones (1.0.0018 test world: 85-92% of grounds the same, 99% within 2",
            "blocks). Below level 6 it was not faster (the exact regions use the GPU's tile noise, the few columns not):",
            "detail 6 2.4x faster. -1: every level exact.")
         .defineInRange("distantHorizonsFastFrom", 6, -1, 12), 6, 6).under(GPU_IMPROVEMENTS, -1);
      GPU_AREA_STEP = Setting.custom(builder
         .comment("Gain: FreeTerraForged 1.0.0010 r1000 0:46 -> 0:44; vanilla r2000 1:58 -> 1:53. Off by default (in development).",
            "The 4 x 4 area step (with C2ME): every chunk's biome step waits for its aligned 4 x 4 area's GPU work, done once",
            "for the 16 chunks, so their GPU results are ready when their steps come. On, it also turns on the GPU fill and biomes in",
            "worlds that are not FreeTerraForged's (gpuNoiseFillVanilla, gpuBiomesVanilla). In development: off by default.")
         .define("gpuAreaStep", false)).under(GPU_IMPROVEMENTS, false);
      GPU_LIGHT = Setting.of(builder
         .comment("Measured (without ScalableLux, FTF r1000 16 GB C2ME=19): 30.70 s / 525.41 CPS on CPU vs 34.87 s / 462.49 CPS on CUDA",
            "(38.55 s OpenCL); Trace 12.64 s CPU vs 16.28 s CUDA. Bit-identical (0 diffs across 338 checked chunks), but slower than",
            "C2ME-threaded Vanilla/ScalableLux CPU lighting due to 3x3 section gather and GPU contention, so OFF by default.",
            "Automatically stays off when ScalableLux is installed. CHECK: compares every chunk nibble-for-nibble against an isolated",
            "3x3 CPU light engine. ON: uses the GPU light result and checks every 64th chunk.")
         .defineEnum("gpuLight", GpuFilterMode.OFF), GpuFilterMode.OFF, GpuFilterMode.OFF).under(GPU_IMPROVEMENTS, GpuFilterMode.OFF);
      builder.comment("GPU tuning: how the GPU work is queued and batched. The defaults are the measured best on the test PC; every value",
         "gives the same world.").push("tuning");
      GPU_SURFACE_MAPS_AFTER = Setting.of(builder
         .comment("With gpuSurface ON: the surface writer works each column's heightmaps out once after its writes (the highest block",
            "each map counts, as Minecraft's per-block updates end up) instead of updating them for every block. Checked chunks",
            "verify the rule against Minecraft's own updates; a difference turns this off. false: per-block updates.")
         .define("gpuSurfaceMapsAfter", true), true, true);
      GPU_SURFACE_BUILDERS = Setting.of(builder
         .comment("With gpuSurface ON and Biolith: the surface builders of mods such as Blooming Nature run on the CPU first, then the GPU",
            "applies the surface rules. Checked chunks compare the result with the game's; a difference turns this off. false:",
            "chunks with a builder's biome get their whole surface on the CPU.")
         .define("gpuSurfaceBuilders", true), true, true);
      GPU_QUEUE_ADAPTIVE = Setting.of(builder
         .comment("With a gpuQueueLimit above 0: the limit follows the measured times. The surface step times both ways of doing a",
            "chunk (the GPU's, and the CPU's when the card was busy); while the GPU way is clearly faster and chunks still went to",
            "the CPU, one more place opens, and when the GPU way is as slow as the CPU's, one closes (2 to 32). gpuQueueLimit is",
            "where it starts. false: the limit stays as set.")
         .define("gpuQueueAdaptive", true), true, true);
      GPU_QUEUE_OPEN_BELOW = Setting.of(builder
         .comment("With gpuQueueAdaptive: one more place opens while the GPU way takes less than this share of the CPU way (and chunks",
            "still went to the CPU). Was 0.7 until 0.9.63 (0.9.60's run stopped at 15 places with the GPU way at 0.72 of the CPU's",
            "and 22% of the chunks' surfaces on the CPU). The same blocks either way.")
         .defineInRange("gpuQueueOpenBelow", 0.9, 0.5, 1.0), 0.9, 0.9);
      GPU_DEVICE_CONNECTIONS = Setting.of(builder
         .comment("How many hardware work queues the card gives our GPU streams (CUDA_DEVICE_MAX_CONNECTIONS, set for the game before",
            "the driver starts; 0: the driver's 8). With 8, streams share queues and a waited-for launch can sit behind another",
            "stream's work whatever its priority: offline 10 ms with 8 against 0.08 ms with 32. Takes effect at the game's start",
            "(the first world). The same results either way. Since 0.9.64.")
         .defineInRange("gpuDeviceConnections", 32, 0, 32), 32, 32);
      GPU_QUEUE_LIMIT = Setting.of(builder
         .comment("With gpuNoiseFill or gpuSurface ON: how many chunks may be on the GPU at once. A chunk that finds the card busy",
            "does that step on the CPU instead (the same blocks either way), so the generation threads never stand waiting for a",
            "card that is behind (it also draws the game). The noise fill goes first; the surface only takes a place while one",
            "more stays free. 0: no limit (every chunk waits for the GPU).")
         .defineInRange("gpuQueueLimit", 4, 0, 256), 4, 4);
      GPU_BATCH_CHUNKS = Setting.of(builder
         .comment("The noise fill on the GPU in batches: the chunks the generation threads ask for at about the same time go to the",
            "card in one launch, at most this many (the same blocks as one at a time). While more than twice this many wait, a",
            "chunk fills on the CPU instead. 0: one chunk per launch (then gpuQueueLimit applies to the fill too).")
         .defineInRange("gpuBatchChunks", 16, 0, 256), 0, 0);
      GPU_SURFACE_BATCH_CHUNKS = Setting.of(builder
         .comment("The surface on the GPU in batches, as gpuBatchChunks does for the noise fill: the surfaces asked for at about the",
            "same time go to the card in one launch, at most this many (the same blocks as one at a time; gpuQueueLimit still",
            "decides how many may wait). 0: one chunk per launch.")
         .defineInRange("gpuSurfaceBatchChunks", 16, 0, 256), 16, 16);
      GPU_SURFACE_BATCH_THREADS = Setting.of(builder
         .comment("With gpuSurfaceBatchChunks above 0: how many threads gather and launch the surface batches (1 keeps",
            "batches bigger with lower driver overhead; the same blocks either way).")
         .defineInRange("gpuSurfaceBatchThreads", 1, 1, 16), 1, 1);
      GPU_SURFACE_WARP_PREPASS = Setting.of(builder
         .comment("The surface's column walk (stone above and below each block, water above it) by 32 GPU threads per column instead of",
            "one (shorter batches on the card; the same results). Since 0.9.61.")
         .define("gpuSurfaceWarpPrepass", true), true, true);
      GPU_SURFACE_SMALL_BLOCKS = Setting.of(builder
         .comment("The surface's strata kernels in blocks of 32 GPU threads instead of 256 and 128 (spread over more of the card; the",
            "same results). Since 0.9.62.")
         .define("gpuSurfaceSmallBlocks", true), true, true);
      GPU_EROSION_PRIORITY = Setting.of(builder
         .comment("FreeTerraForged's tile erosion filter on the GPU on its own stream of the card's highest priority (the tile threads",
            "and the chunks behind them wait for each tile), instead of the legacy stream, which the card serves last. The same",
            "tiles either way. Read when the GPU starts (the first world of a game).")
         .define("gpuErosionPriority", true), true, true);
      GPU_BIOMES_AHEAD_AT_REFERENCES = Setting.of(builder
         .comment("The biome look-ahead notices a chunk at its structure references (only chunks that are going to be generated get",
            "there; it goes to the front of the queue) instead of its structure starts (which also run in a ring of chunks that",
            "never get further: ~29% of the look-ahead's GPU work unused in 0.9.55's run), at the price of less time ahead. The same",
            "biomes either way.")
         .define("gpuBiomesAheadAtReferences", true), true, true);
      GPU_SERVICE_THREADS = Setting.of(builder
         .comment("How many threads run FreeTerraForged's tile filters on the GPU (each tile its own, on its own stream). Was 1 until",
            "0.9.60 (tiles waited their turn: 29 ms per erosion tile for ~1.7 ms of kernels). Read when the GPU starts (the",
            "first world of a game). The same tiles either way.")
         .defineInRange("gpuServiceThreads", 3, 1, 8), 3, 3);
      GPU_STREAM_PRIORITIES = Setting.of(builder
         .comment("GPU work a generation thread waits for runs at the card's highest priority, the look-ahead's (nobody waits yet)",
            "at its lowest (the same blocks either way; only the order the card runs them in changes). CUDA and HIP only: OpenCL's",
            "priority hints gave wrong results on AMD's driver (1 Nov 2026), so its queues have none.")
         .define("gpuStreamPriorities", true), true, true);
      GPU_STREAM_POOL = Setting.custom(builder
         .comment("AMD (HIP) and OpenCL: how many GPU streams (OpenCL queues) each of the 3 priorities shares (0: one per thread and GPU part, as until",
            "0.18.0). Each HIP stream keeps RAM of its own: ~16 MB, plus scratch for the largest kernel run on it (~40-80 MB per",
            "KB a thread spills; the biome search spills 1.1 KB). RX 9070 XT, HIP 6.4: a stream per thread and part was ~3 GB",
            "more RAM than without the mod. The card has only a few hardware queues, so sharing costs little. Read when the GPU",
            "starts (the first world of a game). The same blocks either way.")
         .defineInRange("gpuStreamPool", 2, 0, 64));
      GPU_SURFACE_KINDS_FROM_CODES = Setting.of(builder
         .comment("The surface's inputs (which blocks are air, fluid, the default block) from the noise fill's codes instead of",
            "reading the chunk's blocks for sections untouched since noise fill (dirty section bitmask falls back per section).")
         .define("gpuSurfaceKindsFromCodes", false), false, false);
      GPU_LOOK_AHEAD_CHUNKS = Setting.of(builder
         .comment("With gpuLookAhead ON: how many finished chunks' blocks may wait in memory for their noise step (about 120 KB",
            "each); past that the oldest are dropped.")
         .defineInRange("gpuLookAheadChunks", 2048, 64, 65536), 2048, 2048);
      GPU_BULK_SECTIONS = Setting.of(builder
         .comment("S3: sections the noise fill covers completely, and sections the surface changes for the most part, are made at",
            "once from their blocks (palette and packed data in one go) instead of block by block. The same blocks either way.")
         .define("gpuBulkSections", true), true, true);
      GPU_AREA_BATCHES = Setting.of(builder
         .comment("S5: the look-ahead (fill and biomes) takes whole aligned 4 x 4 chunk areas at once when it notices a chunk,",
            "so the GPU gets fewer, bigger launches. The same blocks either way (an area chunk is only used if it is the same).")
         .define("gpuAreaBatches", true), true, true);
      GPU_CUBIN_CACHE = Setting.of(builder
         .comment("S2: the GPU programs are kept on disk also as the driver's finished machine code (cubin), so a world loads them",
            "without the driver translating them again (the same code the driver would make).")
         .define("gpuCubinCache", true), true, true);
      GPU_FILL_CHECK_EVERY = Setting.custom(builder
         .comment("Every how many GPU noise fills one is also done the normal way and compared (64: about 1.5%; 1: every chunk, much",
            "slower, for finding a difference). The first difference turns the GPU fill off.")
         .defineInRange("gpuFillCheckEvery", 64, 1, 4096));
      GPU_FILL_DEBUG_CHUNKS = Setting.custom(builder
         .comment("Chunks whose GPU noise fill is always checked, diagnosed in the log and saved (logs/wgaccel/wgaccel-noise-fill-sample-1NN.bin)",
            "with the game's own blocks, as \"x,z\" chunk coordinates (as the log's chunk [x, z]). Empty: none.")
         .defineListAllowEmpty("gpuFillDebugChunks", java.util.List.of(), () -> "0,0", value -> value instanceof String));
      builder.pop();
      builder.pop();
      builder.comment("Voxy LOD generator (with Voxy installed): Voxy's distant terrain made from the GPU columns instead of generated",
         "chunks, in rings around the players, nearest first: ground, surface blocks, water, snow and ice, plus the trees,",
         "structures, terrain features and plants turned on in [voxy.features]; the chunks players really generate replace it in",
         "Voxy. Chunks already generated (in the world's region files) are never written over. Overworld only; without the GPU",
         "noise fill or surface, on the CPU (voxyCpu). /wgaccel lod voxy runs it once by hand.").push("voxy");
      VOXY_GENERATOR = Setting.custom(builder
         .comment("The automatic Voxy LOD generator on or off (only does anything with Voxy installed). On by default since 0.70.3;",
            "a config written by an older version keeps its value. Always off with Farland installed, which draws Voxy's distant land.")
         .define("voxyGenerator", true));
      VOXY_RINGS = Setting.custom(builder
         .comment("The rings, nearest first, as \"radius:stride\": radius in chunks from the player, stride the blocks between the",
            "columns worked out. Stride 1, 2, 4, 8 or 16: every chunk (1 = every column, full detail; above 1 it is no faster:",
            "the cost is per chunk). Stride 32, 64, 128 or 256: one column every stride / 16 chunks, the heights between them",
            "interpolated (FreeTerraForged's fast cells): about 10x faster at 64, blotchier blocks. Measured (FreeTerraForged",
            "1.0.0033, RX 9070 XT, 8 threads): stride 1 ~1,000 chunks/s, stride 32 ~3,000, stride 64 ~9,000.",
            "Default: full detail to 64 chunks (1,024 blocks), one column per 2 x 2 chunks to 192 chunks (3,072 blocks), then",
            "one column per 4 x 4 chunks to 512 chunks (8,192 blocks): about 1 million chunks in 2 minutes.")
         .defineListAllowEmpty("voxyRings", java.util.List.of("64:1", "192:32", "512:64"), () -> "512:64", value -> value instanceof String));
      VOXY_COARSE_FAR = Setting.custom(builder
         .comment("PROTOTYPE, off by default: the far rings (stride 32 and up) written straight at Voxy's coarse levels, a voxel of",
            "stride / 16 blocks (32: 2 blocks, 64: 4), instead of block by block: much less to write, save and load. Each",
            "ring then starts when the one inside it is 66% done, instead of waiting for all of it (not with",
            "voxyPerformance DYNAMIC, nor while Voxy World Gen V2 waits for the near rings). Chunks",
            "generated or made in full there later replace them as before. Singleplayer. Try it on a new world, or delete the",
            "world's Voxy folder and run /wgaccel lod voxy reset. Once used, Voxy worlds made with it need this mod.")
         .define("voxyCoarseFar", false));
      VOXY_HORIZON = Setting.custom(builder
         .comment("With voxyCoarseFar, in a FreeTerraForged or Conquest ReTerraForged world: a very rough land (blocks of 16, heights",
            "every 64 blocks, forests as blocks of leaves; of 8 near you, voxyHorizonFine) made out to this many chunks before the rings, which then replace it from the player outwards. Never further than",
            "Voxy draws (its render distance; its slider goes to 4096 chunks instead of 2048 when the game starts with this and",
            "voxyCoarseFar on), nor than 1024 in Conquest's worlds (its far continents take it seconds each), in blocks of",
            "8 there. Needs the GPU surface. What it learns of each kind of place is kept in wgaccel-gpu-cache (horizon-*.txt) for",
            "the next worlds with the same mods, settings and packs. 0: off.")
         .defineInRange("voxyHorizon", 4096, 0, 4096));
      VOXY_HORIZON_FINE = Setting.custom(builder
         .comment("The horizon in blocks of 8 instead of 16 out to this many chunks (no further than voxyHorizon), made first; blocks of 16",
            "only past it. 0, or no further than the last ring: off. Conquest's worlds: all of it is, whatever this says.")
         .defineInRange("voxyHorizonFine", 1024, 0, 4096));
      VOXY_SPYGLASS = Setting.custom(builder
         .comment("Looking through a spyglass, or zoomed in with a zoom mod (WI Zoom, Ok Zoomer...): the distant land in its view is made",
            "next, in full detail out to 12,000 blocks (as the first ring's), in blocks of 2 further out with voxyCoarseFar. It stays",
            "that way. Singleplayer.")
         .define("voxySpyglass", true));
      VOXY_PERFORMANCE = Setting.custom(builder
         .comment("How much of the CPU the generator takes (changes apply at once):",
            "LOW: an eighth of the CPU's threads (1-2), low priority, one writing into Voxy at a time;",
            "MEDIUM: a quarter (2-4), below normal priority, one writing at a time;",
            "HIGH: half (2-8), two writing at a time;",
            "EXTREME: all but two (up to 16), four writing at a time;",
            "DYNAMIC: HIGH for the first ring, MEDIUM for the second, LOW after; with voxyWithVwg AFTER, Voxy World Gen V2 gets",
            "the CPU back the other way: half of voxyVwgTasks during our first ring, all of it during the second, twice from the",
            "third, and its own maxActiveTasks once our rings are done.",
            "Writing into Voxy is limited because many threads writing while Voxy draws and unloads the same sections can hit a race",
            "in Voxy (Voxy 0.2.16: \"Section freed while marked as dirty\", then its threads wait for ever).")
         .defineEnum("voxyPerformance", VoxyPerformance.MEDIUM));
      VOXY_THREADS = Setting.custom(builder
         .comment("Threads the generator works on. 0: from voxyPerformance.")
         .defineInRange("voxyThreads", 0, 0, 64));
      VOXY_PAUSE_ABOVE_MSPT = Setting.custom(builder
         .comment("The generator waits while the server's average tick takes longer than this (milliseconds; 50 is a full tick), so",
            "the game stays smooth while other work runs. 0: never waits.")
         .defineInRange("voxyPauseAboveMspt", 40, 0, 1000));
      VOXY_CPU = Setting.custom(builder
         .comment("The LOD columns made on the CPU: the game's own biomes, noise fill and surface rules on a stand-in of each chunk",
            "(the real ground and surface blocks, FreeTerraForged's rivers included), several times slower than the GPU.",
            "AUTO: when the GPU noise fill or the GPU surface will not come (no GPU, Intel graphics, where the GPU surface is",
            "off, a compile that failed); ALWAYS; OFF: the GPU's columns only (without the GPU surface: bare ground; without",
            "the GPU fill: bare heights for the commands, nothing for the automatic generator). Applies to LODs made from now on.")
         .defineEnum("voxyCpu", VoxyCpu.AUTO));
      builder.comment("How the LODs look (tests against moire far away; off by default).").push("visuals");
      VOXY_HEIGHT_DITHER = Setting.custom(builder
         .comment("Against moire far away (smooth slopes make perfectly regular 1-block steps, thin lines that shimmer as the view turns):",
            "a random -1, 0 or +1 block on each dry column's height, so the steps are irregular. FAR: the interpolated rings only",
            "(stride 32 and up); ALL: every ring; OFF. Applies to LODs made from now on (/wgaccel lod voxy reset to make them again).")
         .defineEnum("voxyHeightDither", VoxyDither.OFF));
      VOXY_STEP_SIDES = Setting.custom(builder
         .comment("Against moire far away: the blocks a step shows on its side take the surface's block (grass, sand, snow) instead",
            "of what lies under it (dirt), so slopes are not striped green and brown. LODs then differ a little from the real chunks",
            "that replace them. Applies to LODs made from now on.")
         .define("voxyStepSides", false));
      VOXY_HAZE = Setting.custom(builder
         .comment("Air over the distant land: it turns bluer, then fades into the sky's colour, as real land does far away; thinner high",
            "up. The distance, in chunks, at which land at sea level has all but melted into the sky. To start with: 2000 with",
            "FreeTerraForged, 1500 with Conquest; more for clearer air. 0: off. Applies at once. Not with a shader pack (it draws",
            "its own).")
         .defineInRange("voxyHaze", 0, 0, 65536));
      VOXY_CURVATURE = Setting.custom(builder
         .comment("The world's curve: Voxy's land sinks with distance as it does on a round planet, in percent of the Earth's curve (100:",
            "84 blocks lower 2,048 chunks away, too little to see). To start with: 2000 with FreeTerraForged, 3000 with Conquest,",
            "whose land ends nearer; 10000 is a small planet, and hides land past some 400 chunks. 0: off. Applies when the",
            "renderer is reloaded (F3+A). Plain Voxy only: Neo-Voxy has its own setting.")
         .defineInRange("voxyCurvature", 0, 0, 10000));
      VOXY_SMOOTH = Setting.custom(builder
         .comment("Against moire far away: the dark sides and corners of blocks make stripes and rings on slopes that flicker as the view",
            "moves; they fade with distance, from some 130 blocks away, gone from 400 (at 1080p). Far relief looks flatter. Depends on",
            "the distance only: the same moving or standing still, and nothing is blurred. In percent. 0: off.",
            "Applies at once. Not with a shader pack.")
         .defineInRange("voxySmooth", 0, 0, 100));
      builder.pop();
      builder.comment("What the LODs show besides the terrain. Each: OFF, NEAR (the rings of stride 16 and under), FAR (every ring but the",
         "outermost: the costly features skip the biggest ring), ALL (every ring).",
         "Applies to LODs made from now on (/wgaccel lod voxy reset to make them again). With AFAICS instead of Voxy these set its",
         "land too, from the next time the world is opened (NEAR, FAR and ALL are the same there, but voxyTrees NEAR leaves out the far forests).").push("features");
      VOXY_TREES = Setting.custom(builder
         .comment("Trees: each biome's own trees and huge mushrooms, grown by the game's own trunk and leaf placers",
            "(FreeTerraForged: its tree templates), about as many as the game makes and in its pattern, not its exact spots.",
            "Real chunks replace them. Conquest of Arborea's forests: its own feature, run as it is (its real trees; it costs",
            "what it costs the game, a lot slower far rings: FAR, the default, leaves the outermost ring without them, NEAR all far",
            "rings). FAR and ALL: the horizon shows forests as blocks of leaves, with FAR the outermost ring too when there is a",
            "horizon. Other mods' own tree features are left out.",
            "About 6% slower in the far rings.")
         .defineEnum("voxyTrees", VoxyFeature.FAR));
      VOXY_LITHOS = Setting.custom(builder
         .comment("Lithos (when installed): its own features run as they are, its rock strata, cliff stone and ground cover on the",
            "LODs' ground. A run costs what it costs the game (about 25 ms a chunk in Conquest): about 3 times slower near",
            "rings. ALL: the far rings too, one run per sample (one per 2 x 2 chunks at stride 32, 4 x 4 at stride 64) laid on",
            "the chunks around it.")
         .defineEnum("voxyLithos", VoxyFeature.NEAR));
      VOXY_LITHOS_STRATA = Setting.custom(builder
         .comment("Lithos's strata in the LODs (with voxyLithos on): its rock layers. Changes no top block, only the sides of steps",
            "and slopes (about 270 blocks a chunk), and is its costliest feature (about 20 ms a chunk): off by default.")
         .define("voxyLithosStrata", false));
      VOXY_LITHOS_LAYERED_STONE = Setting.custom(builder
         .comment("Lithos's layered stone in the LODs (with voxyLithos on): its stone bands, mostly under the surface the LODs show",
            "(about 5 ms a chunk): off by default.")
         .define("voxyLithosLayeredStone", false));
      VOXY_LITHOS_CLIFF_STONE = Setting.custom(builder
         .comment("Lithos's cliff stone in the LODs (with voxyLithos on): stone on steep ground.")
         .define("voxyLithosCliffStone", true));
      VOXY_LITHOS_GROUND_COVER = Setting.custom(builder
         .comment("Lithos's ground cover in the LODs (with voxyLithos on): the surface blocks and what lies on them.")
         .define("voxyLithosGroundCover", true));
      VOXY_LITHOS_VEGETATION_FILL = Setting.custom(builder
         .comment("Lithos's vegetation fill in the LODs (with voxyLithos on): the plants it adds.")
         .define("voxyLithosVegetationFill", true));
      VOXY_ARBOREA_FORESTS = Setting.custom(builder
         .comment("Conquest of Arborea's forests in the LODs (with voxyTrees on): its own tree feature run as it is.")
         .define("voxyArboreaForests", true));
      VOXY_PLANTS = Setting.custom(builder
         .comment("Plants: each biome's own plant features (flowers, grass, bushes; Conquest's ground cover and shore plants), run",
            "as they are with their own placement, into the empty cells over the ground (under trees and rock). A run costs what",
            "it costs the game. ALL: the far rings too, once per sample (with Lithos's) laid on the chunks around it.")
         .defineEnum("voxyPlants", VoxyFeature.NEAR));
      VOXY_ARONA_LAYERS = Setting.custom(builder
         .comment("AronaLayers (with its LayersApi.placeLayers, API version 2): its layers on the LODs' ground, placed by",
            "AronaLayers itself on a stand-in chunk of each LOD chunk (its own settings and backend: TerraForged, Tellus or the",
            "vanilla density). Layer Supported LOD (LSL) then draws them at their real height. ALL: the far rings too (their",
            "ground is interpolated, so AronaLayers may leave many far columns bare).")
         .defineEnum("voxyAronaLayers", VoxyFeature.NEAR));
      VOXY_STRUCTURES = Setting.custom(builder
         .comment("Structures in the LODs (villages, temples, outposts, ruins...): where they start from the seed (the game's own",
            "structure starts), their pieces placed by their own code on a stand-in of each LOD chunk. Underground ones are left",
            "out. The full-detail rings for now (FAR and ALL act as NEAR).")
         .defineEnum("voxyStructures", VoxyFeature.NEAR));
      VOXY_TERRAIN_FEATURES = Setting.custom(builder
         .comment("Terrain features in the LODs: each biome's features in its local-modifications, surface-structures and top-layer",
            "steps (ice spikes and ice patches, icebergs, mossy boulders, desert wells, Still Life's mountain snow, a mod's there),",
            "run as they are (the game's own freezing is the LODs' snow already). One that costs",
            "time and never shows is left out. FAR: all rings but the outermost; ALL: every ring (once per chunk).")
         .defineEnum("voxyTerrainFeatures", VoxyFeature.NEAR));
      VOXY_SKY_ISLANDS = Setting.custom(builder
         .comment("Sky Lands: Reimagined's floating islands in the LODs, made by the mod's own code, only where one of its sky regions is",
            "near. FAR: all rings but the outermost; ALL: every ring; NEAR: the full-detail rings.")
         .defineEnum("voxySkyIslands", VoxyFeature.FAR));
      VOXY_TERRAIN_COST_LIMIT = Setting.custom(builder
         .comment("A terrain feature that costs more than this (milliseconds a chunk run, averaged over its first 256 runs) is left out",
            "of the LODs from then on (logged): Still Life's cliff and slope rock costs 12 to 30 ms a chunk, as much as the rest of the",
            "LOD chunk; its peak snow about 9 ms. 0: no limit.")
         .defineInRange("voxyTerrainCostLimit", 10, 0, 1000));
      VOXY_SNOW_DEPTH = Setting.custom(builder
         .comment("FreeTerraForged's deep snow in the LODs (its snow decorator's smoothing, when its preset has it on): 1 to 8",
            "layers, or a snow block, from its terrain's height, so snowy slopes are smooth as in the real chunks; with its",
            "cover_plants, small plants under 2 layers or more are snowed over. Off: one layer, as vanilla. Cheap (no feature",
            "run); FAR, the default, leaves the outermost ring at one layer.")
         .defineEnum("voxySnowDepth", VoxyFeature.FAR));
      VOXY_KEEP_SNOW = Setting.custom(builder
         .comment("Snow layers kept in the distance: Voxy's coarser levels keep the ground under thin snow, not the snow, so snowy",
            "land turns green or brown a few hundred blocks away. On: they show snow, for real chunks too. Land already in Voxy",
            "changes once it is written again. Does nothing with Layer Supported LOD, which keeps layers itself.")
         .define("voxyKeepSnow", true));
      builder.pop();
      VOXY_WITH_VWG = Setting.custom(builder
         .comment("With Voxy World Gen V2 (VWG) installed and on (its config/voxyworldgenv2.json, only read):",
            "AFTER: our LODs first everywhere; VWG is held (its runtime 'enabled', never its file) until our rings within its",
            "generationRadius are done, then runs at voxyVwgTasks tasks and replaces our LODs with real chunks; held again when",
            "the player moves and new LODs are needed there. AVOID: its circle is left to it. IGNORE: neither looks at the other.",
            "Your own VWG settings come back when our generator stops or is turned off.")
         .defineEnum("voxyWithVwg", VoxyWithVwg.AFTER));
      VOXY_VWG_TASKS = Setting.custom(builder
         .comment("AFTER: how many chunks VWG works on at once once it runs (a low number keeps it from fighting ours). 0: its own",
            "maxActiveTasks.")
         .defineInRange("voxyVwgTasks", 4, 0, 128));
      VOXY_VWG_AFTER_RADIUS = Setting.custom(builder
         .comment("AFTER: VWG starts once our rings within this many chunks of the player are done. 0: VWG's own generationRadius.")
         .defineInRange("voxyVwgAfterRadius", 0, 0, 4096));
      VOXY_REAL_CHUNKS = Setting.custom(builder
         .comment("When the rings around a player are done, generate the real chunks (trees, structures and all) near them with",
            "Chunky (needs Chunky installed), and hand each one to Voxy as it is saved so it replaces the LOD. One Chunky task at",
            "a time; none while another Chunky task runs in the overworld.")
         .define("voxyRealChunks", false));
      VOXY_REAL_CHUNKS_RADIUS = Setting.custom(builder
         .comment("How far the real chunks go, in chunks from the player (a square). 0: the first ring's radius.")
         .defineInRange("voxyRealChunksRadius", 0, 0, 1024));
      VOXY_FOR_VSS = Setting.custom(builder
         .comment("On a server with Voxy Server Side (LOD Server Support) installed: the chunks it would generate to send its players'",
            "distant LODs are made from the GPU columns instead (as the generator above makes Voxy's: voxyVssRings' strides by the",
            "distance from the player, the features as set below), much faster than generating them. Chunks already generated",
            "are still sent as they are, and a chunk generated later replaces its LOD. Needs VSS's generation.enabled (its",
            "default); raising its generation.concurrency lets more go at once. Overworld only; needs the GPU noise fill.")
         .define("voxyForVss", true));
      VOXY_VSS_REAL_RADIUS = Setting.custom(builder
         .comment("voxyForVss: within this many chunks of the player VSS still generates the real chunks (trees, structures and all).",
            "0: everything VSS asks for is made from the GPU columns.")
         .defineInRange("voxyVssRealRadius", 0, 0, 4096));
      VOXY_VSS_RINGS = Setting.custom(builder
         .comment("voxyForVss: the rings as voxyRings (\"radius:stride\", chunks from the player when VSS asks). Full detail everywhere by",
            "default: VSS sends a column once and keeps it (the client is not sent it again when the player comes closer), so a",
            "coarse far column would stay coarse; VSS's own pace (a few hundred columns a second) is well under full detail's.")
         .defineListAllowEmpty("voxyVssRings", java.util.List.of("2048:1"), () -> "2048:1", value -> value instanceof String));
      VOXY_SERVER_LODS = Setting.custom(builder
         .comment("PROTOTYPE. On a dedicated server without Voxy Server Side: players whose game has this mod and Voxy are sent Voxy LODs",
            "made from the GPU columns, ring by ring as voxyServerRings sets (the same tiles as the generator above in",
            "singleplayer). Overworld only; needs the GPU noise fill. Off by default while it is a prototype.")
         .define("voxyServerLods", false));
      VOXY_SERVER_RINGS = Setting.custom(builder
         .comment("voxyServerLods: the rings sent to players, as voxyRings (\"radius:stride\", chunks from the player).")
         .defineListAllowEmpty("voxyServerRings", java.util.List.of("64:1", "192:32", "512:64"), () -> "512:64", value -> value instanceof String));
      VOXY_PREGEN = Setting.custom(builder
         .comment("Chunks the world has saved finished (a pregenerated map, places explored) become LODs as they are: their real",
            "blocks, trees, structures and builds, read from the region files, instead of the GPU columns. Near rings only (stride",
            "16 and under; the far rings stay GPU samples). The automatic generator in singleplayer and voxyServerLods on a server.",
            "SURFACE: from a little under the lowest ground around each chunk up to over its top (most of the bytes saved, what",
            "Voxy shows from afar); ALL: every section up to over the top, as Voxy's own import; OFF: the GPU columns everywhere.")
         .defineEnum("voxyPregen", VoxyPregen.SURFACE));
      VOXY_SERVER_PLAYER_KBPS = Setting.custom(builder
         .comment("voxyServerLods: the most each player is sent, in KB a second (0: no cap). A player's first LODs are a few hundred MB",
            "with the default rings (the trees' ring is sent whole; the outermost only as samples): 4096 (about 32 Mbit/s) takes",
            "a minute or two. The LOD threads wait for it, so a capped player costs the server no more than that.")
         .defineInRange("voxyServerPlayerKBps", 4096, 0, 1_000_000));
      VOXY_SERVER_TOTAL_KBPS = Setting.custom(builder
         .comment("voxyServerLods: the most sent to all players together, in KB a second (0: no cap): the server's upload kept for the",
            "game itself.")
         .defineInRange("voxyServerTotalKBps", 0, 0, 1_000_000));
      VOXY_FROM_SERVER = Setting.custom(builder
         .comment("In the game, on a server that offers it (voxyServerLods): take its Voxy LODs into Voxy.")
         .define("voxyFromServer", true));
      VOXY_PROGRESS = Setting.custom(builder
         .comment("Where the generator's progress shows in the game: OVERLAY a panel in a corner of the screen (rings, chunks/s, time",
            "left), F3 lines in the debug screen, BOTH, or OFF. In the game only (on a dedicated server, the log). With AFAICS (0.2.2",
            "and later) instead of Voxy, its far land.")
         .defineEnum("voxyProgress", VoxyProgressDisplay.BOTH));
      VOXY_OVERLAY_CORNER = Setting.custom(builder
         .comment("The panel's corner: TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT or BOTTOM_RIGHT.")
         .defineEnum("voxyOverlayCorner", VoxyOverlayCorner.TOP_LEFT));
      VOXY_OVERLAY_HIDE_WHEN_DONE = Setting.custom(builder
         .comment("Hide the panel 10 seconds after the rings are done (it comes back when there is work again, as the player moves).")
         .define("voxyOverlayHideWhenDone", true));
      VOXY_OVERLAY_CIRCLES = Setting.custom(builder
         .comment("Isometric ring radar beside the panel's ring lines: you in the middle, each ring sized by its chunk limit (the nearest",
            "innermost, the horizon outermost), filling radially from the inside out in its line's colour.")
         .define("voxyOverlayCircles", true));
      VOXY_OVERLAY_VIEW_STRIP = Setting.custom(builder
         .comment("Vertical perspective view strip below the ring radar when there is spare height (4+ rings): detail bands filling",
            "bottom to top, and the horizon filling inside a 3-peak mountain silhouette.")
         .define("voxyOverlayViewStrip", true));
      VOXY_OVERLAY_RING_SCALE = Setting.custom(builder
         .comment("How the ring radar sizes rings from their chunk limits: VIEW (camera perspective, atan — default), AREA (square root,",
            "keeps near rings readable even with a huge horizon), LOG (logarithmic, spreads every ring out evenly) or LINEAR (true world radius).")
         .defineEnum("voxyOverlayRingScale", VoxyOverlayRingScale.VIEW));
      GACKLE_MODE = Setting.custom(builder
         .comment("Gackle the Grackle mascot: DEFAULT (10% chance per screen/panel), ALWAYS_ON or OFF.")
         .defineEnum("gackleMode", GackleMode.DEFAULT));
      VOXY_OVERLAY_COMPACT = Setting.custom(builder
         .comment("A small panel: only the circles (voxyOverlayCircles on or off), the chunks/s, the time left (or why the generator",
            "is paused or waits) and the CPU and GPU use.")
         .define("voxyOverlayCompact", false));
      VOXY_OVERLAY_SCALE = Setting.custom(builder
         .comment("The panel's size, as a GUI scale: each of its pixels drawn as this many screen pixels (its text stays sharp). 0: half",
            "the game's GUI scale, rounded up (4 -> 2, 3 -> 2, 6 -> 3). Never bigger than the game's GUI scale, so setting it to",
            "the game's GUI scale (or above) gives the old size.")
         .defineInRange("voxyOverlayScale", 0, 0, 8));
      VOXY_VIEW_LEGEND_SIDE = Setting.custom(builder
         .comment("The LOD view's legend (/wgaccel lod view): LEFT or RIGHT side of the screen, halfway down (under or over the",
            "progress panel when it is on the same side).")
         .defineEnum("voxyViewLegendSide", LodViewLegendSide.LEFT));
      builder.pop();
      SPEC = builder.build();
      SPEC.onLoad(Setting::invalidate);
   }

   private Config() {
   }
}
