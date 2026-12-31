package com.wgaccel.cudacheck;

import java.util.List;
import java.util.Locale;

/**
 * Which part of the surface program (the pack's surface rules) takes a card's driver so long to compile: the whole program
 * before and after its equal rules were merged, each kernel alone, and copies with one part left out or compiled another way.
 * Runs on any PC with Java 21 (`gradlew.bat surfaceProbeJar`; tools/compile-probe). Only compiles, runs nothing on the card.
 * Writes wgaccel-surfaceprobe-result.txt; what is left after {@link #LIMIT} seconds is skipped.
 */
public final class SurfaceProbe {
   private static final int LIMIT = Integer.getInteger("probe.limit", 720);
   /** Program, compiler options, what it is; the most telling first. */
   private static final String[][] PROGRAMS = {
      {"new", "", "merged rules (next version)"},
      {"old", "", "before merging (0.77.0)"},
      {"blocks", "", "rules kernel alone"},
      {"prepass", "", "column kernel alone"},
      {"warp", "", "column kernel alone, NVIDIA's version"},
      {"nocheck", "", "all kernels, without the unused check"},
      {"norules", "", "rules kernel, no rules at all"},
      {"noisecalls", "", "rules kernel, noise as real functions"},
      {"helpercalls", "", "rules kernel, larger helpers as real functions"},
      {"rulesfree", "", "rules kernel, driver may inline rules"},
      {"noconditions", "", "rules kernel, conditions trivial"},
      {"nonoise", "", "rules kernel, noise trivial"},
      {"nodensity", "", "rules kernel, density functions trivial"},
      {"blocks", "-cl-nv-opt-level=1", "rules kernel, optimisation level 1"},
      {"blocks", "-cl-nv-opt-level=0", "rules kernel, optimisation level 0"},
      {"blocks", "-cl-opt-disable", "rules kernel, optimisation off"},
      {"new", "", "merged rules again (how much times vary)"},
   };

   private SurfaceProbe() {
   }

   public static void main(String[] args) throws Exception {
      CompileProbe.logged("wgaccel-surfaceprobe-result.txt", () -> run(args));
   }

   private static void run(String[] args) throws Exception {
      long start = System.nanoTime();
      int chosen = CompileProbe.start("WGA surface compile probe 1", args);
      try {
         CompileProbe.out.printf(Locale.ROOT, "warm-up (column kernel): %.1f s%n", CompileProbe.timed(List.of("prepass"), 1));
      } catch (Exception failure) {
         CompileProbe.out.println("warm-up failed");
      }

      double whole = 0.0;
      for (String[] program : PROGRAMS) {
         String label = program[2] + (program[1].isEmpty() ? "" : " (" + program[1] + ")");
         if ((System.nanoTime() - start) / 1000000000L > LIMIT) {
            CompileProbe.out.printf("%-74s skipped, over %d s already%n", label, LIMIT);
            continue;
         }

         try {
            double seconds = CompileProbe.timed(List.of(program[0]), 1, program[1]);
            whole = whole == 0.0 ? seconds : whole;
            CompileProbe.out.printf(Locale.ROOT, "%-74s %6.1f s (%.2f x the merged one)%n", label, seconds, seconds / whole);
         } catch (java.util.concurrent.ExecutionException failure) {
            String message = String.valueOf(failure.getCause().getMessage());
            CompileProbe.out.println(label + ": did not build, " + message.lines().limit(4).map(line -> line.strip().substring(0, Math.min(200, line.strip().length()))).toList());
         }
      }

      CompileProbe.out.println();
      List<String> game = List.of("new", "tile", "fill");
      if ((System.nanoTime() - start) / 1000000000L <= LIMIT) {
         try {
            CompileProbe.out.printf(Locale.ROOT, "%-74s %6.1f s%n", "surface, tile noise and noise fill together (threads, as the game)", CompileProbe.timed(game, 3));
            CompileProbe.out.printf(Locale.ROOT, "%-74s %6.1f s%n", "surface, tile noise and noise fill together (processes)", CompileProbe.processes(game, chosen));
         } catch (Exception failure) {
            CompileProbe.out.println("together: not run (" + failure + ")");
         }
      } else {
         CompileProbe.out.println("together: skipped");
      }

      CompileProbe.out.printf(Locale.ROOT, "DONE in %.0f s%n", (System.nanoTime() - start) / 1.0e9);
   }
}
