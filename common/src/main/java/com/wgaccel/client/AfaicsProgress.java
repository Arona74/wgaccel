package com.wgaccel.client;

import com.afaics.api.FarProgress;
import com.wgaccel.WorldgenAccelerator;
import com.wgaccel.gen.VoxyProgress;
import com.wgaccel.platform.Platform;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.Minecraft;

/**
 * AFAICS's far land (its own mod, in Voxy's place) as the LOD panel's progress: its parts asked of it ({@code
 * com.afaics.api.FarProgress}, 0.2.2 and later) and their chunks/s worked out here. The render thread's.
 */
final class AfaicsProgress {
   private static final long EVERY = 250_000_000L;
   /** Samples kept: the rates are over the last 10 s. */
   private static final int SAMPLES = 41;
   private static final int KINDS = 3;
   /** Once all is there: what a player on the way uncovers is not shown until it is more than this. */
   private static final double MUCH = 0.1;
   private static Boolean there;
   private static Object level;
   private static long at;
   private static VoxyProgress current;
   private static boolean complete;
   /** When kinds of ground were last being learnt, and how many were known: said a little longer, they come in bursts. */
   private static long learntAt;
   private static int learnt;
   /** What came of each kind so far, and the last samples of it. */
   private static final long[] last = new long[KINDS];
   private static final long[] came = new long[KINDS];
   private static final long[][] samples = new long[SAMPLES][KINDS];
   private static final long[] times = new long[SAMPLES];
   private static int count;

   private AfaicsProgress() {
   }

   /** Whether AFAICS has a page of settings we can open (0.2.2 and later). */
   static boolean settingsPage() {
      try {
         Class.forName("com.afaics.api.FarSettings", false, AfaicsProgress.class.getClassLoader());
         return true;
      } catch (ClassNotFoundException | LinkageError older) {
         return false;
      }
   }

   static void openSettings() {
      com.afaics.api.FarSettings.open();
   }

   private static int chunks(int blocks) {
      return Math.round(blocks / 16.0F);
   }

   /** Null: no AFAICS, one without this, or no far land here. */
   static VoxyProgress current() {
      if (there == null) {
         there = Platform.get().isModLoaded("afaics");
      }

      if (!there) {
         return null;
      }

      long now = System.nanoTime();
      if (current != null && now - at < EVERY && level == Minecraft.getInstance().level) {
         return current;
      }

      try {
         current = Asked.progress(now);
      } catch (LinkageError older) {
         there = false;
         current = null;
         WorldgenAccelerator.LOG.info("WGA LOD panel: this AFAICS does not say how far it is (0.2.2 and later do): no panel for it");
      }

      at = now;
      return current;
   }

   /** Apart: an AFAICS without the class it asks fails here only. */
   private static final class Asked {
      static VoxyProgress progress(long now) {
         Object here = Minecraft.getInstance().level;
         List<FarProgress.Part> parts = here == null ? List.of() : FarProgress.parts();
         if (parts.isEmpty() || here != level) {
            level = here;
            count = 0;
            complete = false;
            java.util.Arrays.fill(last, Long.MAX_VALUE);
            java.util.Arrays.fill(came, 0L);
         }

         if (parts.isEmpty()) {
            return null;
         }

         boolean all = true;
         boolean much = false;
         for (FarProgress.Part part : parts) {
            int kind = part.kind().ordinal();
            // (Less than before: the player moved on.)
            came[kind] += Math.max(0L, part.done() - last[kind]);
            last[kind] = part.done();
            all &= part.done() >= part.total();
            much |= part.total() - part.done() > MUCH * part.total();
         }

         int sample = count++ % SAMPLES;
         times[sample] = now;
         samples[sample] = came.clone();
         int oldest = count > SAMPLES ? count % SAMPLES : 0;
         double seconds = (now - times[oldest]) / 1.0e9;
         boolean waiting = FarProgress.waiting();
         complete = !waiting && (all || complete && !much);
         double[] rates = new double[KINDS];
         int busy = 0;
         double sum = 0.0;
         for (FarProgress.Part part : parts) {
            int kind = part.kind().ordinal();
            rates[kind] = seconds > 0.4 && !complete && !waiting ? (came[kind] - samples[oldest][kind]) / seconds : 0.0;
            if (part.kind() != FarProgress.Kind.FAR && part.done() < part.total()) {
               busy += rates[kind] > 0.0 ? 1 : 0;
               sum += rates[kind];
            }
         }

         List<VoxyProgress.Ring> rings = new ArrayList<>();
         List<VoxyProgress.Ring> far = new ArrayList<>();
         int inner = 0;
         for (FarProgress.Part part : parts) {
            double rate = rates[part.kind().ordinal()];
            boolean active = rate > 0.0 && part.done() < part.total();
            if (part.kind() == FarProgress.Kind.FAR) {
               far.add(new VoxyProgress.Ring(part.blocks() >> 4, com.wgaccel.gen.VoxyHorizon.STRIDE, part.done(), part.total(), 0.0, rate, active,
                  String.format(Locale.ROOT, "Horizon to %,d chunks", chunks(part.blocks()))));
            } else {
               // Alone it would get the threads of all (the time left adds the lines up).
               rings.add(new VoxyProgress.Ring(part.blocks() >> 4, 1, part.done(), part.total(), rate * Math.max(1, busy), rate, active,
                  String.format(Locale.ROOT, "%,d-%,d chunks  %s", chunks(inner), chunks(part.blocks()), part.kind() == FarProgress.Kind.BLOCKS ? "single blocks" : "exact detail")));
               inner = part.blocks();
            }
         }

         VoxyProgress.State state = waiting ? VoxyProgress.State.WAITING : complete ? VoxyProgress.State.DONE : VoxyProgress.State.RUNNING;
         // While most places are of a kind of ground not met before, the far land comes slowly and its time left says nothing.
         boolean unfinished = far.stream().anyMatch(ring -> !ring.finished());
         int known = com.wgaccel.gen.AfaicsLand.learning();
         if (known >= 0) {
            learnt = known;
            learntAt = now;
         }

         if (state == VoxyProgress.State.RUNNING && unfinished && learntAt != 0L && now - learntAt < 2_000_000_000L) {
            return new VoxyProgress(VoxyProgress.AFAICS, state, VoxyProgress.LEARNING, rings, far, sum, 0, now,
               String.format(Locale.ROOT, "Learning the land: %,d kinds of ground", learnt));
         }

         return new VoxyProgress(VoxyProgress.AFAICS, state, !waiting ? "" : com.wgaccel.gen.GpuSurface.compilingForLods() ? "the GPU surface is on its way"
            : "the far land is being opened", rings, far, sum, 0, now, "");
      }
   }
}
