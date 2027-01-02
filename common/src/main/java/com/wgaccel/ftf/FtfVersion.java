package com.wgaccel.ftf;

/** What the installed FreeTerraForged's version changes for the ports that copy its code. */
public final class FtfVersion {
   /**
    * FreeTerraForged 1.0.0025 and later: a cell's erosion comes from the climate (ClimateModule's own erosion noise), not
    * from the terrain populators, whose erosion noise is no longer worked out (TerrainPopulator.apply leaves cell.erosion
    * alone, until {@link #POPULATOR_EROSION}); and the chunk grids' erosion filter ends by setting each cell's weirdness from its sediment (sediment -0.5 and
    * weirdness 0 where masked or at ground level or below).
    */
   public static final boolean CLIMATE_EROSION = atLeast("1.0.0025");
   /**
    * FreeTerraForged 1.0.0026 and later: the chunk grids' erosion filter leaves cells at ground level or below alone, still
    * updates the sediment where the modifier is 0 or less (only the carve is skipped), counts river, lake and wetland
    * cells at or below their water level as water in its last step, and ReferenceWeirdness.fromSediment's magnitude is at
    * least 0.055; UpliftRiverCarver.updateValleyMask takes only the distance to the current point.
    */
   public static final boolean GRID_WATER = atLeast("1.0.0026");
   /**
    * FreeTerraForged 1.0.0027 and later: ReferenceWeirdness.fromSediment scales magnitude from [0.35 + 0.45 * sediment] and
    * macroBiomeId bias * 1.33334F, and UpliftRiverCarver adds maxZone4RadiusSq early exit plus mountain vertical fadeout.
    */
   public static final boolean MOUNTAIN_FADES = atLeast("1.0.0027");
   /**
    * FreeTerraForged 1.0.0036 and later: biome searches go through DeterministicParameterIndex (ties to the earliest table
    * entry), so the GPU settles ties itself and GPU biomes pay off on the tileless preset too (r1000 0:38 -> 0:34, 14 Dec 2026).
    */
   public static final boolean DETERMINISTIC_BIOMES = atLeast("1.0.0036");
   /**
    * FreeTerraForged 1.0.0041 and later: ReferenceWeirdness.fromSediment's magnitude goes from 0.055 to 2/3 (sediment -0.6 to
    * 0.55) with macroBiomeId only its sign, and river, lake and wetland water cells get an erosion of at least -0.37.
    */
   public static final boolean PEAK_WEIRDNESS = atLeast("1.0.0041");
   /**
    * FreeTerraForged 1.0.0046 and later: the terrain roles give an ocean cell that touches dry land the shore's biome
    * (TerrainBiomeRoleSelection.resolveCoastalOceanQuart).
    */
   public static final boolean COASTAL_BIOMES = atLeast("1.0.0046");

   /**
    * The terrain populators work a cell's erosion out: before 1.0.0025, and again from FreeTerraForged 1.0.0054, whose climate
    * blends it (Cell.terrainErosion) with its own erosion noise.
    */
   public static final boolean POPULATOR_EROSION = !CLIMATE_EROSION || atLeast("1.0.0054");

   /**
    * FreeTerraForged 1.0.0059 and later: land weirdness also reads the cell's erosion and terrain
    * (ReferenceWeirdness.forLandCell: dry mountain valleys down to 0, extreme crests and volcano pipes past the peaks), and
    * sea water gets one from macroBiomeId (forOcean) instead of 0.
    */
   public static final boolean CELL_WEIRDNESS = atLeast("1.0.0059");

   /**
    * FreeTerraForged 1.0.0060 and later: its worlds' noise fill, surface and biome steps run its own loops in place of the
    * game's (mixin/ftf/FastDoFillMixin, FastBuildSurfaceMixin; gen/GpuBiomes stays off), so other mods' code inside the
    * game's loops is not reached there; and the erosion filter reads its exp from a table (ErosionKernels.EXP_WEIGHT).
    */
   public static final boolean OWN_LOOPS = atLeast("1.0.0060");

   /**
    * FreeTerraForged 1.0.0061 and later: its worlds' steep surface condition looks past the chunk's border ({@link FtfSteep}),
    * and volcano calderas are carved at the start of the surface step (VolcanoCalderaBuilder), after the noise fill's codes.
    */
   public static final boolean STEEP_BORDERS = atLeast("1.0.0061");

   /**
    * FreeTerraForged 1.0.0062 and later: the surface goes through the game's loop again, each column's rows worked out by
    * FreeTerraForged (mixin/ftf/FastSurfaceColumnMixin), so other mods' code in that loop runs again; and its strata rule's
    * badlands flag, once set, stays for the rest of the column.
    */
   public static final boolean COLUMN_LOOP = atLeast("1.0.0062");

   /**
    * FreeTerraForged 1.0.0073 and later: a lake's rim floor only stops the erosion and cliff filters from lowering a cell; one
    * above the cell's own height no longer lifts it ({@link com.wgaccel.gpu.LakeRim}).
    */
   public static final boolean RIM_NEVER_LIFTS = atLeast("1.0.0073");

   /**
    * FreeTerraForged 1.0.0076 and later: Perlin and cubic noise at 2^31 lattice cells or more from the origin wrap around
    * (NoiseLattice) instead of stopping at the last cell (NoiseKernels, FTF_LATTICE_WRAP).
    */
   public static final boolean LATTICE_WRAP = atLeast("1.0.0076");

   /**
    * FreeTerraForged 1.0.0090 and later: glaciers and waterfalls laid over the filtered chunk grids (glacier.Tiles) and into the
    * blocks after the surface ({@link FtfLodIce}); a river's column is cleared above its water; the desert's scree stays out of rivers.
    */
   public static final boolean GLACIERS = atLeast("1.0.0090");

   /**
    * FreeTerraForged 1.0.0097 and later: ravines stay below a part of the land's depth. Its guard answers "carved already" in
    * WorldCarver.carveEllipsoid without marking the block, so the caves after it still carve there (mixin/WorldCarverMixin).
    */
   public static final boolean RAVINE_GUARD = atLeast("1.0.0097");

   /** FreeTerraForged 1.0.0106 and later: no deep snow in the river valleys Reflowing Core cuts (DecorateSnowFeature.isCut). */
   public static final boolean CUT_VALLEYS = atLeast("1.0.0106");

   private FtfVersion() {
   }

   /** Whether the installed FreeTerraForged is this version or later (false without one, or outside the game). */
   public static boolean atLeast(String version) {
      try {
         return com.wgaccel.platform.Platform.get().modAtLeast("freeterraforged", version);
      } catch (RuntimeException | LinkageError outsideTheGame) {
         return false;
      }
   }
}
