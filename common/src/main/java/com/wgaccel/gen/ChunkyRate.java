package com.wgaccel.gen;

import com.wgaccel.WorldgenAccelerator;

/** Chunky's own chunks per second (the rate of its console line), read by reflection for its boss bar's title. */
public final class ChunkyRate {
   private static volatile boolean failed;

   private ChunkyRate() {
   }

   /** " | 123.4 chunks/s" for a Chunky GenerationTaskUpdateEvent (safe inside a format string; decimals as Chunky writes its own), or "" when not readable. */
   public static String suffix(Object event) {
      if (failed) {
         return "";
      }

      try {
         Object task = event.getClass().getMethod("generationTask").invoke(event);
         Object progress = task.getClass().getMethod("getProgress").invoke(task);
         double rate = (Double)progress.getClass().getMethod("getRate").invoke(progress);
         return Double.isFinite(rate) ? String.format(" | %.1f chunks/s", rate) : "";
      } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
         failed = true;
         WorldgenAccelerator.LOG.warn("WGA Chunky: chunks per second not shown on the progress bar ({})", failure.toString());
         return "";
      }
   }
}
