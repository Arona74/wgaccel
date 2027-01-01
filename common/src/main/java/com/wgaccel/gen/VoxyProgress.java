package com.wgaccel.gen;

import java.util.List;
import java.util.Locale;

/**
 * The Voxy LOD generator's progress as last published (by {@link VoxyAuto} or the {@code /wgaccel lod voxy} command),
 * for the client's panel and F3 lines (the integrated server runs in the same game) and the log. Immutable; null when
 * nothing runs.
 *
 * @param source "auto", "command", "server" or {@link #AFAICS}
 * @param state what the generator is doing (RUNNING, PAUSED with why, WAITING for the GPU or Voxy, DONE)
 * @param why the pause's or wait's reason, or ""
 * @param rings the rings, nearest first
 * @param horizon voxyHorizon's land as more rings: in blocks of 8 (voxyHorizonFine) and past it of 16, either or both; empty when there is none
 * @param chunksPerSecond the last seconds' rate of all the rings together (the horizon's rough land not counted)
 * @param threads the threads working
 * @param at when it was published (System.nanoTime)
 * @param extra one more line (the real chunks' Chunky task), or ""
 */
public record VoxyProgress(String source, State state, String why, List<Ring> rings, List<Ring> horizon, double chunksPerSecond, int threads, long at, String extra) {
   /** The source when it is AFAICS's far land, not Voxy's LODs. */
   public static final String AFAICS = "afaics";
   /** Why, while running: the kinds of ground are being learnt, the horizon comes slowly until then. */
   public static final String LEARNING = "learning";

   public enum State {
      RUNNING,
      PAUSED,
      WAITING,
      DONE,
      /** Stopped for this session (Voxy stopped answering). */
      STOPPED
   }

   public VoxyProgress(String source, State state, String why, List<Ring> rings, double chunksPerSecond, int threads, long at) {
      this(source, state, why, rings, List.of(), chunksPerSecond, threads, at, "");
   }

   /**
    * @param radius the ring's outer radius in chunks
    * @param stride blocks between the columns worked out (1-16 every chunk; 32-256 interpolated)
    * @param done chunks covered
    * @param total chunks in the ring's tiles
    * @param rate chunks/s at this ring's detail with all the threads (measured, or estimated from another ring's; for the time
    *    left), 0 when unknown
    * @param now the chunks/s it really gets now, beside the other rings
    * @param active being made now
    * @param name how the panel calls it, "": by its radius and detail
    */
   public record Ring(int radius, int stride, long done, long total, double rate, double now, boolean active, String name) {
      public Ring(int radius, int stride, long done, long total, double rate, double now, boolean active) {
         this(radius, stride, done, total, rate, now, active, "");
      }

      public boolean finished() {
         return this.done >= this.total;
      }

      /** voxyHorizon's rough land (voxyHorizonFine's too), made tile by tile so fast that its chunks/s say nothing beside a ring's. */
      public boolean horizon() {
         return this.stride >= VoxyHorizon.FINE_STRIDE;
      }

      /** Seconds left at the rate it gets now, -1 when unknown. */
      public long secondsLeft() {
         return this.now < 1.0 ? -1 : (long)Math.ceil((this.total - this.done) / this.now);
      }

      public double fraction() {
         return this.total <= 0 ? 1.0 : Math.min(1.0, (double)this.done / this.total);
      }

      /** "full detail", "1 column / 4 blocks", "1 column / 4x4 chunks". */
      public String detail() {
         if (this.stride <= 1) {
            return "full detail";
         }

         if (this.stride <= 16) {
            return "1 column / " + this.stride + " blocks";
         }

         if (this.stride == VoxyHorizon.FINE_STRIDE) {
            return "blocks of 8";
         }

         if (this.stride == VoxyHorizon.STRIDE) {
            return "blocks of 16";
         }

         int step = this.stride / 16;
         return "1 column / " + step + "x" + step + " chunks";
      }
   }

   private static volatile VoxyProgress current;

   /** The progress last published, or null. */
   public static VoxyProgress current() {
      return current;
   }

   public static void publish(VoxyProgress progress) {
      current = progress;
   }

   public long done() {
      long done = 0;
      for (Ring ring : this.rings) {
         done += ring.done;
      }

      return done;
   }

   public long total() {
      long total = 0;
      for (Ring ring : this.rings) {
         total += ring.total;
      }

      return total;
   }

   /** The rings and then the horizon, as the panel lists them. */
   public List<Ring> lines() {
      if (this.horizon.isEmpty()) {
         return this.rings;
      }

      List<Ring> lines = new java.util.ArrayList<>(this.rings);
      lines.addAll(this.horizon);
      return lines;
   }

   /** Whether only the horizon's land is being made: no ring's chunks to count. */
   public boolean horizonOnly() {
      boolean far = false;
      for (Ring ring : this.lines()) {
         if (ring.active && !ring.horizon()) {
            return false;
         }

         far |= ring.active;
      }

      return far;
   }

   /**
    * Seconds left: each ring's chunks left at its own rate (full detail is about 10x slower than one column per 4 x 4
    * chunks, so one rate for all was far off), the current rate where a ring has none; no less than the horizon's being made
    * beside them; -1 when unknown.
    */
   public long etaSeconds() {
      double seconds = 0.0;
      for (Ring ring : this.rings) {
         long left = ring.total - ring.done;
         if (left <= 0) {
            continue;
         }

         double rate = ring.rate > 1.0 ? ring.rate : this.chunksPerSecond;
         if (rate < 1.0) {
            return -1;
         }

         seconds += left / rate;
      }

      for (Ring land : this.horizon) {
         if (land.active) {
            seconds = Math.max(seconds, land.secondsLeft());
         }
      }

      return (long)Math.ceil(seconds);
   }

   /** "1:02:03", "12:34", "45 s", "--". */
   public static String duration(long seconds) {
      if (seconds < 0) {
         return "--";
      }

      if (seconds < 60) {
         return seconds + " s";
      }

      long h = seconds / 3600;
      long m = seconds / 60 % 60;
      long s = seconds % 60;
      return h > 0 ? String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) : String.format(Locale.ROOT, "%d:%02d", m, s);
   }

   /** The progress as one log line. */
   public String line() {
      StringBuilder text = new StringBuilder(String.format(Locale.ROOT, "WGA Voxy LOD generator (%s): %s%s, %,.0f chunks/s, %d threads", this.source,
         this.state.name().toLowerCase(Locale.ROOT), this.why.isEmpty() ? "" : " (" + this.why + ")", this.chunksPerSecond, this.threads));
      for (Ring ring : this.rings) {
         text.append(String.format(Locale.ROOT, "; ring %d chunks, %s: %,d of %,d (%.0f%%)", ring.radius, ring.detail(), ring.done, ring.total,
            100.0 * ring.fraction()));
         if (ring.active && ring.now >= 1.0) {
            text.append(String.format(Locale.ROOT, " at %,.0f chunks/s", ring.now));
         }
      }

      for (Ring land : this.horizon) {
         if (!land.finished()) {
            text.append(String.format(Locale.ROOT, "; horizon to %,d chunks, %s: %.0f%%", land.radius, land.detail(), 100.0 * land.fraction()));
         }
      }

      text.append("; time left ").append(duration(this.etaSeconds()));
      return this.extra.isEmpty() ? text.toString() : text.append("; ").append(this.extra).toString();
   }
}
