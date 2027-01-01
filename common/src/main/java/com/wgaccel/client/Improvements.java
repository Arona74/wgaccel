package com.wgaccel.client;

import com.wgaccel.Config;
import com.wgaccel.Setting;
import java.util.List;

/**
 * The improvements the settings screen lists, each with a short name and a description for players (the config file's
 * comments are for benchmarking), and the improvement it needs, if any (listed under it).
 */
final class Improvements {
   record Improvement(Setting<?> setting, String name, String description, Setting<?> needs) {
   }

   static final List<Improvement> GPU = List.of(
      new Improvement(Config.GPU_NOISE_FILL, "Noise fill",
         "The 3D terrain (every block's density, water, lava and ore veins) worked out on the GPU. Chunks with old-world blending stay on the CPU.", null),
      new Improvement(Config.GPU_LOOK_AHEAD, "Noise fill ahead",
         "Chunks' noise fills sent to the GPU in batches before Minecraft asks for them, so they are ready when their step comes.", Config.GPU_NOISE_FILL),
      new Improvement(Config.GPU_STRUCTURES, "Structure terrain",
         "Chunks where villages, ancient cities and other structures shape the terrain fill on the GPU too.", Config.GPU_NOISE_FILL),
      new Improvement(Config.GPU_NOISE_FILL_OTHER_DIMENSIONS, "Other dimensions",
         "The GPU fill in modded dimensions too (the Nether and the End stay on the CPU, which was as fast there: config gpuNoiseFillCpuDimensions).",
         Config.GPU_NOISE_FILL),
      new Improvement(Config.GPU_NOISE_FILL_VANILLA, "Worlds without FreeTerraForged",
         "The GPU fill in vanilla and other worlds. On by default on Minecraft 26.1.2 (1.4x faster in vanilla on the test PC), off on 1.21.1 (slower there). Conquest ReTerraForged worlds always use it.", Config.GPU_NOISE_FILL),
      new Improvement(Config.GPU_SURFACE, "Surface",
         "The surface (grass, dirt, sand, deepslate, rock layers) placed from the GPU. Always on the CPU with Intel graphics.", null),
      new Improvement(Config.GPU_SURFACE_AHEAD, "Surface ahead",
         "A chunk's surface worked out on the GPU right after its noise fill, so it is ready when its step comes.", Config.GPU_SURFACE),
      new Improvement(Config.GPU_BIOMES, "Biomes",
         "The biome choice (each cell's climate and the search of the climate table) on the GPU.", null),
      new Improvement(Config.GPU_BIOMES_AHEAD, "Biomes ahead",
         "The biome work done ahead of the chunk's biome step; a chunk whose result is not ready in time is worked out on the CPU.", Config.GPU_BIOMES),
      new Improvement(Config.GPU_BIOME_DECORATION, "Biome decoration",
         "FreeTerraForged's cave biomes and rivers on the GPU too, in the same run as the biome choice.", Config.GPU_BIOMES),
      new Improvement(Config.GPU_BIOMES_VANILLA, "Worlds without FreeTerraForged",
         "The GPU biomes in vanilla and other worlds. Off by default: the CPU was faster there on the test PC.", Config.GPU_BIOMES),
      new Improvement(Config.GPU_LITHOS_NOISE, "Lithos noise",
         "Minecraft 26.1.2 with Lithos: its rock layers' noise worked out on the GPU for each chunk before Lithos asks for it.", null),
      new Improvement(Config.DH_GENERATOR, "Distant Horizons LODs (in development)",
         "Distant Horizons' far terrain made from the GPU's terrain heights instead of generated chunks. No surface blocks, structures or trees yet.",
         Config.GPU_NOISE_FILL),
      new Improvement(Config.GPU_LIGHT, "Lighting",
         "Chunk light worked out on the GPU, every 64th chunk checked. Off by default: slower than the CPU's in the tests; stays off with ScalableLux.", null),
      new Improvement(Config.GPU_REUSE_POPULATOR_BUFFERS, "Reuse GPU buffers",
         "The GPU's terrain buffers kept for the next chunks (at most six sets) instead of made again for each.", null),
      new Improvement(Config.GPU_TILE_NOISE, "Terrain noise",
         "FreeTerraForged's terrain noise (mostly the mountains' erosion noise) worked out on the GPU for many columns at once.", null),
      new Improvement(Config.GPU_EROSION_FILTER, "Erosion filter",
         "FreeTerraForged's erosion filter on the GPU; the few cells it cannot be sure of are redone on the CPU.", null),
      new Improvement(Config.GPU_CLIFF_RELAXATION, "Cliff relaxation",
         "FreeTerraForged's cliff filter on the GPU. Off by default: exact, but slower than the CPU in tests.", Config.GPU_EROSION_FILTER),
      new Improvement(Config.GPU_AREA_STEP, "4 x 4 area step (in development)",
         "With C2ME: the GPU work of a 4 x 4 chunk area done once for its 16 chunks. Also turns on the GPU fill and biomes in worlds without FreeTerraForged.",
         null));

   static final List<Improvement> CPU = List.of(
      new Improvement(Config.FILL_TO_GROUND, "Fill to the ground",
         "FreeTerraForged's 3D terrain filled only up to the highest ground, sea level and structures instead of the whole world height (the air above stays air).",
         null),
      new Improvement(Config.FASTER_BIOME_CHOICE, "Faster biome choice", "Skips FreeTerraForged's repeated work while choosing biomes.", null),
      new Improvement(Config.FTF_SHARED_CHUNK_CELLS, "Shared chunk cells",
         "FreeTerraForged 1.0.0013 and later: a chunk's heightmap and terrain filters worked out once and shared instead of three times, and its minimum"
            + " surface heights shared by all threads.", null),
      new Improvement(Config.FTF_RAW_CHUNK_CACHE, "Bigger raw chunk cache",
         "FreeTerraForged 1.0.0013 and later: keeps more chunks' raw heightmaps (about 47 KB each) than its own 1,024, so fewer are made again.", null),
      new Improvement(Config.FTF_FILTERED_CHUNK_CACHE, "Bigger filtered chunk cache",
         "FreeTerraForged 1.0.0013 and later: keeps more chunks' filtered cells (about 60 KB each) than its own 2,048, so fewer regions are made again.", null),
      new Improvement(Config.FTF_REGION_PREFETCH, "Region prefetch",
         "FreeTerraForged 1.0.0013 and later: a region's 36 chunks made on 4 threads at once instead of one after another.", null),
      new Improvement(Config.FTF_REGIONS_AHEAD, "Regions ahead",
         "FreeTerraForged 1.0.0013 and later: its 4 x 4 chunk regions made ahead on 3 threads, each a different one, instead of chunks waiting for one thread.", null),
      new Improvement(Config.FAST_CHUNK_COMPRESSION, "Fast chunk compression",
         "Saved chunks compressed in large blocks at zlib's fastest level: less CPU while saving, region files somewhat larger, the same world.", null),
      new Improvement(Config.FTF_FAST_CONTINENTS, "Fast continents",
         "FreeTerraForged 1.0.0024 and later: the coasts a column measures its distance to gathered once per continent instead of for every column.", null),
      new Improvement(Config.FTF_FAST_RIVERS, "Fast rivers", "FreeTerraForged's river carving skips the rivers too far away to touch a column.", null),
      new Improvement(Config.TILE_CACHE_TILES, "Bigger tile cache",
         "FreeTerraForged 1.0.0010 (tiles): keeps more of its terrain tiles (4 to 6 MB each) than its own 4 to 32, so they are not made again and again.",
         null),
      new Improvement(Config.FTF_FAST_PLACEMENT_SCOPES, "Fast placement scopes",
         "A quicker way to end FreeTerraForged's per-feature placement scopes (about 4% with Still Life).", null),
      new Improvement(Config.FAST_ORES, "Fast ores", "Ores placed without looking their chunk up again for every column.", null),
      new Improvement(Config.FAST_LAYER_PLACEMENT, "Fast every-layer placement",
         "Features placed on every ground layer (No Man's Land's roots, icicles, shelf mushrooms) scan each column once instead of once per layer;"
            + " No Man's Land's ore veins share each column's blocks and noises; replace-blob features skip sections without their block; two-noise blocks (CliffTree's surface patches) work out only the noises they use.", null),
      new Improvement(Config.FAST_JIGSAW, "Fast jigsaw structures",
         "Villages and other jigsaw structures rotate each piece's connection blocks once instead of for every connection they try.", null),
      new Improvement(Config.KEEP_FIXED_STRUCTURES, "Keep converted structures",
         "Mods' structures made for an older game version are converted once and kept on disk, instead of at each start.", null),
      new Improvement(Config.FAST_STRONGHOLDS, "Strongholds when asked for",
         "The game places all 128 strongholds when a world opens and every new chunk waits for it (10 s with Conquest); only the ones near a new chunk are placed now, the rest while idle.", null),
      new Improvement(Config.FAST_CONQUEST_LANDFORMS, "Fast Conquest landforms",
         "Conquest ReTerraForged: each column's landform worked out once for the trees that ask for it again and again, and rivers searched only where they can be.", null),
      new Improvement(Config.FAST_ARBOREA_CELLS, "Fast Arborea forest cells",
         "Conquest of Arborea (26.1.2): each forest cell its trees look up worked out once instead of for every column around it.", null),
      new Improvement(Config.FAST_LITHOS_ROCKS, "Fast Lithos rock types",
         "Lithos (26.1.2): each block's rock type worked out once instead of by building and comparing names for every block it places.", null),
      new Improvement(Config.FAST_CLIMATE_SEARCH, "Fast climate search",
         "Biome tables searched on a flat copy of their search tree: the same biomes, about twice as fast.", null),
      new Improvement(Config.FAST_CHUNK_PACK, "Fast chunk packing",
         "Minecraft 26.1.2: saving numbers each section's blocks for its palette with one look-up per block kind instead of per change.", null),
      new Improvement(Config.FAST_DISK_COLUMNS, "Fast disk features",
         "Disk features (terrain fixes, crusts, cliffs) skip the columns whose blocks cannot match: much faster with William Wythers' Overhauled Overworld.", null),
      new Improvement(Config.FAST_TREES, "Fast trees",
         "Each placed tree's leaves and edges settled with one read of its blocks instead of up to six: the same trees, in less time.", null),
      new Improvement(Config.FAST_MULTIFACE_SPREAD, "Fast sculk spreading",
         "Sculk veins spreading over all their faces (the deep dark's sculk patches) with plain loops instead of streams: the same world.", null),
      new Improvement(Config.FAST_CLIMATE_COLUMNS, "Fast climate columns",
         "A chunk's temperature and humidity worked out once per column instead of at every height, where they cannot change.", null),
      new Improvement(Config.FAST_LITHOSTITCHED_CRITERIA, "Fast Lithostitched criteria",
         "FreeTerraForged with Lithostitched biome injections: their density functions worked out once per point, and once per column where they cannot change with height.", null),
      new Improvement(Config.FAST_SURFACE_LEVELS, "Fast surface levels",
         "Minecraft 26.1.2: the terrain's rough height, which aquifers ask for around each chunk, worked out once per column instead of by every chunk around it.", null),
      new Improvement(Config.FAST_REGION_CHUNKS, "Fast region chunks",
         "Features find the chunk of each block they read or write without looking it up again every time.", null),
      new Improvement(Config.FAST_REGION_HEIGHTS, "Fast region heights",
         "Features read the ground heights of the terrain (which no longer change at that step) once per column instead of every time.", null),
      new Improvement(Config.FAST_REGION_SECTIONS, "Fast region sections",
         "Features read the blocks of the chunk being generated straight from its sections.", null),
      new Improvement(Config.FAST_SURFACE_READS, "Fast surface reads", "Minecraft's surface step reads blocks straight from the chunk's sections.", null),
      new Improvement(Config.GPU_CARVER_BIOMES, "Carver biomes from the chunk",
         "Caves and canyons read nearby biomes from the chunks that already hold them instead of working them out again.", null),
      new Improvement(Config.FAST_BLOCK_PREDICATES, "Fast block predicates",
         "Placement filters read each block once per check. Off by default: slower in the Still Life test.", null),
      new Improvement(Config.FAST_PLACEMENT_STREAMS, "Fast placement streams",
         "Placed features walk their placement modifiers directly instead of through stacked streams. No live check: on by default on 1.21.1, off on 26.1.2.", null),
      new Improvement(Config.FAST_COMPILED_PREDICATES, "Compiled block predicates",
         "Placement filters and rule-based block choices compiled once into direct block reads; every 64th answer checked.", null),
      new Improvement(Config.FAST_DRIPSTONE, "Fast dripstone",
         "Dripstone clusters and pointed dripstone read chunk sections directly; every 64th answer checked.", null),
      new Improvement(Config.FAST_GEODES, "Fast geodes",
         "Amethyst geodes skip the noise where it cannot reach the shell. No live check: on by default on 1.21.1, off on 26.1.2.", null),
      new Improvement(Config.FAST_CARVERS, "Fast carvers",
         "Caves and canyons skip air they cannot carve and reuse their lookups (carve states checked). No live check: on by default on 1.21.1, off on 26.1.2.", null),
      new Improvement(Config.FAST_ORE_BLOCKS, "Fast ore blocks",
         "Ore blobs written with whole section runs (with Fast ores on). No live check: on by default on 1.21.1, off on 26.1.2.", null),
      new Improvement(Config.FAST_SCULK_MOVES, "Fast sculk moves",
         "Sculk charges in the deep dark pick their next block with direct section reads. No live check: on by default on 1.21.1, off on 26.1.2.", null),
      new Improvement(Config.FAST_NOISE_INTERPOLATION, "Fast noise interpolation",
         "The CPU noise fill interpolates without making a lambda per cell. On by default on 1.21.1, off on 26.1.2 (the GPU fills there).", null),
      new Improvement(Config.FAST_SURFACE_SEQUENCES, "Fast surface rule lists",
         "Minecraft 1.21.1: the surface rules' lists turned into arrays once instead of walked as lists for every block.", null),
      new Improvement(Config.FAST_BIOME_ZOOM, "Fast biome zoom",
         "Minecraft 1.21.1: the small random offsets of the biome blending around a block remembered instead of worked out again.", null),
      new Improvement(Config.FTF_COALESCE_RAW_CHUNKS, "Shared raw chunks",
         "FreeTerraForged: threads asking for the same missing raw chunk at once share one calculation.", null),
      new Improvement(Config.NS_FAST_PILLARS, "Fast Nature's Spirit pillars",
         "Nature's Spirit: its sugi and stratified-desert pillars placed with the GPU surface instead of sending whole chunks back to the CPU.", null),
      new Improvement(Config.DISABLE_ATL_CHUNK_MONITOR, "Quiet All The Leaks",
         "All The Leaks: its per-chunk leak tracking, summary scans and forced garbage collections switched off during world generation.", null));

   private Improvements() {
   }

   /** Whether a value means on: true, a mode other than OFF, a number other than 0. */
   static boolean on(Object value) {
      if (value instanceof Boolean on) {
         return on;
      } else if (value instanceof Number number) {
         return number.intValue() != 0;
      } else if (value instanceof Enum<?> mode) {
         return !mode.name().equals("OFF");
      }

      return false;
   }

   /** The value a toggle sets: off for an on value, else what on means (the preset's value, ON, or true). */
   @SuppressWarnings({"unchecked", "rawtypes"})
   static Object flipped(Setting<?> setting) {
      Object value = setting.chosen();
      if (value instanceof Boolean on) {
         return !on;
      } else if (value instanceof Integer number) {
         if (number != 0) {
            return 0;
         }

         Object normal = setting.normal();
         Object on = normal instanceof Integer known && known != 0 ? known : setting.fileDefault();
         return on instanceof Integer known && known != 0 ? known : 1;
      } else if (value instanceof Enum<?> mode) {
         return Enum.valueOf((Class)mode.getDeclaringClass(), on(value) ? "OFF" : "ON");
      }

      return value;
   }

   /** The toggle's label: ON, OFF, CHECK (set in the config file), or a cache's size. */
   static String label(Object value) {
      if (value instanceof Integer number) {
         return number == 0 ? "OFF" : String.format(java.util.Locale.ROOT, "%,d", number);
      } else if (value instanceof Enum<?> mode) {
         return mode.name();
      }

      return on(value) ? "ON" : "OFF";
   }

   @SuppressWarnings("unchecked")
   static void choose(Setting<?> setting, Object value) {
      ((Setting<Object>)setting).choose(value);
   }
}
