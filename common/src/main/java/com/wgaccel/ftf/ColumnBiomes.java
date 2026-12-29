package com.wgaccel.ftf;

import com.mojang.datafixers.util.Pair;
import com.wgaccel.WorldgenAccelerator;
import etcodehome.freeterraforged.world.worldgen.FTFRandomState;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenBiomeSelection;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenPlan;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenPlans;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;

/**
 * Whether a column of FreeTerraForged's biomes keeps one answer from just under the surface up to the sky (config
 * {@code fasterBiomeChoice}). FreeTerraForged fills whole columns that way itself, but only when each surface biome is
 * listed at both depth 0 and depth 1; one mod listing biomes at depth 0 alone (VanillaBackport) turns that off for the
 * whole world. Above half of depth 1 the entries at depth 0 are all as far away in depth and nearer than their twins, so
 * the climate alone decides: it is enough that every entry deeper than 0 has a twin at depth 0.
 */
public final class ColumnBiomes {
   /** Depth (in the table's units) under which the entries at depth 0 are the nearest ones: half way to depth 1. */
   public static final long MAX_DEPTH = 5000L;
   private static final long FULL_DEPTH = 10000L;

   private record Known(java.lang.ref.WeakReference<WorldgenBiomeSelection.Executable> selection, boolean fits) {
   }

   private record Flat(java.lang.ref.WeakReference<Object> random, boolean is) {
   }

   private static volatile Known known;
   private static volatile Flat flat;

   private record Entry(List<Climate.Parameter> climate, long offset, Holder<Biome> biome) {
      static Entry of(Pair<Climate.ParameterPoint, Holder<Biome>> value) {
         Climate.ParameterPoint at = value.getFirst();
         return new Entry(List.of(at.temperature(), at.humidity(), at.continentalness(), at.erosion(), at.weirdness()), at.offset(), value.getSecond());
      }
   }

   private ColumnBiomes() {
   }

   /** Whether this world's climate depends on the column alone and its depth is FreeTerraForged's. */
   public static boolean flatClimate(Object random) {
      Flat last = flat;
      if (last == null || last.random.get() != random) {
         boolean is = false;
         try {
            is = random instanceof FTFRandomState && (Boolean)FTFRandomState.class.getMethod("has2DClimateAndFtfDepth").invoke(random);
         } catch (ReflectiveOperationException | LinkageError otherVersion) {
            WorldgenAccelerator.LOG.info("WGA biomes: not chosen per column ({})", otherVersion.toString());
         }

         last = new Flat(new java.lang.ref.WeakReference<>(random), is);
         flat = last;
      }

      return last.is;
   }

   public static boolean fits(WorldgenBiomeSelection.Executable selection) {
      Known last = known;
      if (last == null || last.selection.get() != selection) {
         boolean fits = false;
         try {
            fits = check(selection.plan());
         } catch (ReflectiveOperationException | RuntimeException | LinkageError otherVersion) {
            WorldgenAccelerator.LOG.info("WGA biomes: not chosen per column ({})", otherVersion.toString());
         }

         last = new Known(new java.lang.ref.WeakReference<>(selection), fits);
         known = last;
         WorldgenAccelerator.LOG.info("WGA biomes: {}", fits ? "sky and surface chosen once per column" : "chosen cell by cell");
      }

      return last.fits;
   }

   private static boolean check(WorldgenPlan plan) throws ReflectiveOperationException {
      // Not in the FreeTerraForged version this is compiled against.
      Object replacement = WorldgenPlan.class.getMethod("biomeReplacement").invoke(plan);
      Object replaced = replacement.getClass().getMethod("plan").invoke(replacement);
      Set<?> removals = (Set<?>)replaced.getClass().getMethod("removals").invoke(replaced);
      WorldgenPlans.ProviderSelection providers = plan.providerSelection();
      if (providers.directInput().isPresent() || !plan.samplerDecoration().stages().isEmpty() || !removals.isEmpty()
            || plan.selectionDecoration().stages().size() != 1
            || !plan.selectionDecoration().stages().getFirst().decorator().getClass().getSimpleName().equals("FtfUndergroundPolicyDecorator")
            || providers.providers().isEmpty()) {
         return false;
      }

      for (WorldgenPlans.ProviderDomain domain : providers.providers()) {
         if (!fits(domain.candidates())) {
            return false;
         }
      }

      return providers.fallback().isEmpty() || fits(providers.fallback().get());
   }

   private static boolean fits(Climate.ParameterList<Holder<Biome>> table) {
      Set<Entry> atSurface = new HashSet<>();
      for (Pair<Climate.ParameterPoint, Holder<Biome>> value : table.values()) {
         Climate.Parameter depth = value.getFirst().depth();
         if (depth.min() == 0L && depth.max() == 0L) {
            atSurface.add(Entry.of(value));
         }
      }

      for (Pair<Climate.ParameterPoint, Holder<Biome>> value : table.values()) {
         Climate.Parameter depth = value.getFirst().depth();
         if (depth.min() == 0L && depth.max() == 0L) {
            if (etcodehome.freeterraforged.world.worldgen.biome.UndergroundBiomeTags.isCave(value.getSecond())) {
               return false;
            }
         } else if (etcodehome.freeterraforged.world.worldgen.biome.UndergroundBiomeTags.isCave(value.getSecond())) {
            if (depth.min() <= 0L) {
               return false;
            }
         } else if (depth.min() < FULL_DEPTH || !atSurface.contains(Entry.of(value))) {
            return false;
         }
      }

      return !atSurface.isEmpty();
   }
}
