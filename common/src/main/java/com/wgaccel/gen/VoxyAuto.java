package com.wgaccel.gen;

import com.wgaccel.Config;
import com.wgaccel.LevelLogger;
import com.wgaccel.WorldgenAccelerator;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.storage.LevelResource;

/**
 * The automatic Voxy LOD generator (config voxyGenerator, section [voxy]): Voxy's distant terrain made by a {@link
 * VoxyWriter} in rings around the overworld's players (voxyRings: "radius:stride", nearest first), each ring's tiles
 * nearest the players first, on voxyThreads threads.
 *
 * <ul>
 *   <li>A scheduler thread plans the tiles from the players' chunks (again when one moves by a tile, or the rings change),
 *   publishes the progress ({@link VoxyProgress}) twice a second and logs it every minute.
 *   <li>The workers wait while the server's average tick is over voxyPauseAboveMspt, while Voxy has no world yet (the
 *   game still joining) and while the GPU fill is not ready.
 *   <li>Chunks already generated (saved finished in the world's region files, or loaded) are never written: Voxy has them
 *   from the real chunks. Nor are the chunks Voxy took without a player seeing them (Chunky's), in any ring. Chunks saved at an earlier step (the neighbours started around finished chunks) are written. A far ring's tile leaves out the chunks of near tiles already done (full detail is not written over).
 *   <li>The tiles done are kept in the world's data/wgaccel_voxy_lod.dat, so a restart does not make them again
 *   ({@code /wgaccel lod voxy reset} forgets them, after Voxy's own LODs were deleted).
 *   <li>voxyPerformance sets the threads, their priority and how many write into Voxy at once (changes apply at once).
 *   The workers also wait while the last 20 ticks were slow.
 *   <li>A watchdog: a write into Voxy that has not come back after 30 s stops the generator for the session (Voxy 0.2.16's
 *   section race leaves its threads waiting for ever; see {@link VoxyWriter}).
 *   <li>voxyWithVwg, with Voxy World Gen V2 on ({@link VwgControl}): AFTER holds it until our rings within its
 *   generationRadius are done, then lets it run at voxyVwgTasks tasks; AVOID leaves its circle (dx^2 + dz^2 <= r^2 in
 *   chunks, as its DistanceGraph counts) to it.
 *   <li>voxyRealChunks: once the rings around a player are done, a Chunky task generates the real chunks near them, and
 *   each one is handed to Voxy's ingest as it is saved (Voxy only takes the chunks the client is shown).
 * </ul>
 */
public final class VoxyAuto {
   private static final String FILE = "wgaccel_voxy_lod.dat";
   private static final int MAGIC = 0x57474156;
   /** The LOD view's part of the file, after the sent chunks. */
   private static final int VIEW_MARK = 0x56494557;
   /** The part after the LOD view's: the chunks Voxy took itself ({@link #ingested}, {@link #redo}). */
   private static final int INGEST_MARK = 0x494E4753;
   /** Saved chunks read whole at once by a thread ({@link #writeAgain}): a far tile holds up to 12,544. */
   private static final int REDO_BATCH = 64;
   /** Strides on the 8 x 8-chunk grid (every chunk). */
   private static final int[] NEAR_STRIDES = {1, 2, 4, 8, 16};
   private static final long WATCHDOG_NANOS = 30_000_000_000L;
   private static volatile VoxyAuto instance;

   private final MinecraftServer server;
   private final ServerLevel level;
   private final Path regionDir;
   private final Path doneFile;
   private final Set<Long> done = ConcurrentHashMap.newKeySet();
   /** The tiles being written now: a coarser one beside them leaves their chunks to them. */
   private final Set<Long> running = ConcurrentHashMap.newKeySet();
   /**
    * The overworld chunks sent to a player (or handed to Voxy's ingest by us): Voxy has those from the real chunks.
    * Guarded by itself.
    */
   private final it.unimi.dsi.fastutil.longs.LongOpenHashSet received = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
   /**
    * The overworld chunks Voxy's ingest took without their being sent to a player (Chunky's, Voxy World Gen V2's): no ring
    * writes over them. Guarded by {@link #received}.
    */
   private final it.unimi.dsi.fastutil.longs.LongOpenHashSet ingested = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
   /**
    * Those of {@link #ingested} at the last reset: Voxy's LODs may have been deleted, so they are written again from the
    * saved chunks, in any ring. Guarded by {@link #received}.
    */
   private final it.unimi.dsi.fastutil.longs.LongOpenHashSet redo = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
   /**
    * A world played before the sent chunks were kept (its data file has none, or none existed and the world is not new):
    * its loaded and saved finished chunks count as Voxy's, as before (else we would write over the real LODs of the
    * places explored). The ring of chunks finished past the view distance, never sent, stays a hole there.
    */
   private volatile boolean legacy;
   /** The send hook ran this game (if it never does, the old rule: loaded or saved finished counts as Voxy's). */
   private static volatile boolean sendsSeen;
   private final LongAdder covered = new LongAdder();
   /**
    * The LOD view ({@link LodView}): the tiles made on the CPU, and the saved chunks written as they are (voxyPregen),
    * kept in the world's file (after the sent chunks, behind {@link #VIEW_MARK}: older versions stop before it). savedReal
    * is guarded by itself.
    */
   private final Set<Long> cpuTiles = ConcurrentHashMap.newKeySet();
   private final it.unimi.dsi.fastutil.longs.LongOpenHashSet savedReal = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
   /**
    * A file from before the view's part (no saved chunks kept): the view works them out from the saved chunks' statuses in the
    * near tiles done (finished, not sent: what voxyPregen writes). Each chunk checked once (guarded by savedReal).
    */
   private volatile boolean savedUnknown;
   private final it.unimi.dsi.fastutil.longs.LongOpenHashSet savedChecked = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
   private final List<Thread> workers = new ArrayList<>();
   private volatile boolean stopped;
   private volatile Plan plan;
   private static final java.util.concurrent.atomic.AtomicReferenceFieldUpdater<VoxyAuto, Plan> PLAN =
      java.util.concurrent.atomic.AtomicReferenceFieldUpdater.newUpdater(VoxyAuto.class, Plan.class, "plan");
   /** Where each of the plan's players looked when its tiles were put in order (the scheduler's; {@link ViewOrder}). */
   private List<double[]> looks = List.of();
   private volatile VoxyWriter writer;
   private volatile VoxyProgress.State state = VoxyProgress.State.WAITING;
   private volatile String why = "starting";
   private volatile int threads;
   private volatile boolean dirty;
   /** Stopped for this session: a write into Voxy never came back. */
   private volatile boolean broken;
   private volatile boolean linkageLogged;
   /** The mean of the last 20 ticks (ms), worked out by the scheduler. */
   private volatile double recentMspt;
   private Config.VoxyPerformance lastPerformance;
   private int lastThreads = -1;
   /** voxyRealChunks: our Chunky task runs; the places done this session (by 8-chunk tile); the progress line. */
   private volatile boolean realActive;
   private boolean realOurs;
   private final Set<Long> realCentres = new java.util.HashSet<>();
   private volatile String realLine = "";
   private boolean chunkyMissingLogged;
   private final LongAdder realIngested = new LongAdder();
   /** voxyWithVwg AVOID: Voxy World Gen V2's radius in chunks left to it (0: none). */
   private volatile int vwgRadius;
   private int vwgLogged = -1;
   private final VwgControl vwg = new VwgControl();
   private volatile String vwgLine = "";
   private Boolean vwgHeld;
   private int vwgTasks = -1;
   /** Each detail's rate (chunks/s, by stride; an average over about 5 s of the time its ring was being made). */
   private final Map<Integer, Rate> strideRates = new ConcurrentHashMap<>();

   /** An average over about 20 s that starts right: a ring's first steps (no tile finished yet) do not hold it down. */
   private record Rate(double sum, double weight) {
      Rate add(double instant, double w) {
         return new Rate(this.sum + (instant - this.sum) * w, this.weight + (1.0 - this.weight) * w);
      }

      double value() {
         return this.sum / this.weight;
      }

      /** Measured for about 5 s: a ring's first tile or two say little. */
      boolean settled() {
         return this.weight > 0.2;
      }
   }
   /**
    * Each ring's chunks made this session, by its stride's power of two (the rates the panel shows per ring): written one by
    * one as {@link VoxyWriter#written}, the horizon's two qualities by the tile.
    */
   private final LongAdder[] made = java.util.stream.Stream.generate(LongAdder::new).limit(12).toArray(LongAdder[]::new);
   /** The chunks/s of each of {@link #made} over the last 10 s (the scheduler's). */
   private final double[] madeRates = new double[12];

   private static int madeOf(int stride) {
      return Integer.numberOfTrailingZeros(stride);
   }

   /** The plan and its rings' counts at the last scheduler step (for the rates). */
   private Plan ratePlan;
   private long[] rateDone;
   private long rateTime;

   /** Rings together ({@link #waves}): how much of a ring is done when the next one starts. */
   private static final double NEXT_RING_AT = 0.66;

   /** Chunks around the player whose full detail is made beside the horizon, on three threads of four ({@link #nearSlot}). */
   private static final int NEAR = 32;

   /** The tiles to make, in order (the first {@code near} of them within {@link #NEAR}), and the rings' counts; with waves, the turn ({@link Job}) each ring starts at. */
   private record Plan(List<Job> jobs, AtomicInteger next, int[] radii, int[] strides, long[] totals, LongAdder[] done, List<int[]> centres, String rings,
      Far far, boolean waves, double[] starts, int near) {
      /** The outermost ring, -1: none. */
      int last() {
         return this.radii.length - 1;
      }
   }

   /**
    * voxyHorizon's tiles, the nearest in view first ({@link VoxyHorizon}): the first {@code inner} of them, where the rings go, before
    * the rings (but the nearest tiles, on most threads: {@link Plan}); the others beside them, on half the threads. Those within
    * {@code fineRadius} (voxyHorizonFine; 0: none) are made in blocks of 8 and all come first, those in blocks of 16 only past it.
    */
   private record Far(int radius, int fineRadius, List<Job> jobs, int inner, AtomicInteger next, int fineTotal, int roughTotal, LongAdder fineDone, LongAdder roughDone) {
      int total() {
         return this.fineTotal + this.roughTotal;
      }

      long done() {
         return this.fineDone.sum() + this.roughDone.sum();
      }

      boolean fineFinished() {
         return this.fineDone.sum() >= this.fineTotal;
      }

      boolean finished() {
         return this.fineFinished() && this.roughDone.sum() >= this.roughTotal;
      }
   }

   /** The horizon's tiles among the done ones: as strides no ring has. */
   private static final int HORIZON = VoxyHorizon.STRIDE;

   /** Chunks per side of a tile at a stride, the horizon's too. */
   private static int unit(int stride) {
      return stride > 256 ? VoxyHorizon.UNIT : VoxyWriter.unit(stride);
   }

   private volatile VoxyHorizon horizon;
   private boolean horizonAsked;
   /** Its columns would come from the CPU: not made this session. */
   private volatile boolean horizonOff;
   private long horizonSince;
   /** Once a session: later ones are the strips a moving player uncovers. */
   private boolean horizonLogged;

   /**
    * One tile of a ring: its chunks in the ring counted for the progress. turn, with waves: where its ring starts plus the
    * share of the ring made before it in this plan.
    */
   private record Job(int ring, int stride, int tx, int tz, long distance, int chunks, double turn) {
   }

   private VoxyAuto(MinecraftServer server) {
      this.server = server;
      this.level = server.overworld();
      Path root = server.getWorldPath(LevelResource.ROOT);
      this.regionDir = RegionHeaders.folder(this.level);
      this.doneFile = root.resolve("data").resolve(FILE);
   }

   private final long[] lastTimes = new long[6];
   /** voxyPregen: the saved chunks written, their sections and thread time at the last log line. */
   private final long[] lastReal = new long[3];

   /** The last minute's time per chunk written (ms, all threads): columns, trees, the rest of the fill, Voxy's insert; sections per chunk. */
   private String times() {
      VoxyWriter writer = this.writer;
      if (writer == null) {
         return "";
      }

      long[] now = {writer.chunks.sum(), writer.sections.sum(), writer.columnNanos.sum(), writer.treeNanos.sum(), writer.writeNanos.sum(), writer.insertNanos.sum()};
      long chunks = now[0] - this.lastTimes[0];
      double[] d = new double[6];
      for (int i = 0; i < 6; i++) {
         d[i] = now[i] - this.lastTimes[i];
      }

      System.arraycopy(now, 0, this.lastTimes, 0, 6);
      long[] real = {writer.realChunks.sum(), writer.realSections.sum(), writer.realNanos.sum()};
      long realChunks = real[0] - this.lastReal[0];
      String saved = realChunks <= 0 ? "" : String.format(Locale.ROOT,
         " | voxyPregen: %,d saved chunks written as they are (%,d in all; %.3f ms of thread time and %.1f sections a chunk)", realChunks, real[0],
         (real[2] - this.lastReal[2]) / 1e6 / realChunks, (double)(real[1] - this.lastReal[1]) / realChunks);
      System.arraycopy(real, 0, this.lastReal, 0, 3);
      if (chunks <= 0) {
         return saved;
      }

      return String.format(Locale.ROOT, " | per chunk (ms of thread time): columns %.3f, trees %.3f, fill %.3f, Voxy insert %.3f; %.1f sections",
         d[2] / chunks / 1e6, d[3] / chunks / 1e6, (d[4] - d[3]) / chunks / 1e6, d[5] / chunks / 1e6, d[1] / chunks) + saved;
   }

   /** The running generator's writer (null when none yet): {@code /wgaccel lod trees} works out trees with it. */
   public static VoxyWriter writer() {
      VoxyAuto auto = instance;
      return auto == null ? null : auto.writer;
   }

   /** Whether Farland is installed: it draws Voxy's distant land itself, so nothing here writes LODs. */
   public static boolean farland() {
      return com.wgaccel.platform.Platform.get().isModLoaded("farland");
   }

   /** Whether the automatic generator runs: voxyGenerator, and no Farland. */
   public static boolean on() {
      return Config.VOXY_GENERATOR.get() && !farland();
   }

   /** From the server's start: the generator's scheduler (it does nothing while voxyGenerator is off). */
   public static void start(MinecraftServer server) {
      if (!com.wgaccel.platform.Platform.get().isModLoaded("voxy")) {
         return;
      }

      VoxyAuto auto = new VoxyAuto(server);
      auto.load();
      instance = auto;
      if (farland()) {
         WorldgenAccelerator.LOG.info(LevelLogger.ALWAYS, "WGA Voxy LOD generator: off (Farland is installed and draws Voxy's distant land)");
      }

      Thread scheduler = new Thread(auto::schedule, "WGA Voxy auto");
      scheduler.setDaemon(true);
      scheduler.start();
   }

   /** From the server's stop: the workers stopped (waited for), the tiles done saved, Voxy's world given back. */
   public static void stop() {
      VoxyAuto auto = instance;
      instance = null;
      if (auto == null) {
         return;
      }

      auto.stopped = true;
      auto.vwg.restore();
      VoxyWriter writer = auto.writer;
      if (writer != null) {
         // Workers waiting for their turn to write leave at once.
         writer.close();
      }

      // At most 10 s for all of them: a worker inside a Voxy write that never returns (its 0.2.16 race: "Section freed
      // while marked as dirty" leaves a lock of its section tracker held) is a daemon and is left behind.
      long until = System.nanoTime() + 10_000_000_000L;
      for (Thread worker : auto.workers) {
         long left = (until - System.nanoTime()) / 1_000_000L;
         if (left <= 0) {
            break;
         }

         try {
            worker.join(left);
         } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            break;
         }
      }

      auto.save();
      VoxyHorizon looks = auto.horizon;
      if (looks != null) {
         looks.save();
      }

      if (writer != null && writer.learnt != null) {
         writer.learnt.save();
      }

      if (writer != null) {
         if (writer.longestWriteNanos() > 0) {
            // Giving Voxy's world back would wait on the same held lock: the game could not close.
            WorldgenAccelerator.LOG.warn("WGA Voxy LOD generator: a write into Voxy never returned (Voxy's own error earlier in the log); its world is left to Voxy");
         } else {
            writer.release();
         }
      }

      VoxyProgress.publish(null);
   }

   /** {@code /wgaccel lod voxy reset}: the tiles done forgotten (made again). Returns how many there were, or -1 when not running. */
   public static int reset() {
      VoxyAuto auto = instance;
      if (auto == null) {
         return -1;
      }

      int count = auto.done.size();
      auto.done.clear();
      auto.cpuTiles.clear();
      synchronized (auto.savedReal) {
         auto.savedReal.clear();
         auto.savedChecked.clear();
      }

      synchronized (auto.received) {
         auto.redo.addAll(auto.ingested);
         auto.ingested.clear();
      }

      auto.savedUnknown = false;
      // Made again from now on: only the chunks sent to a player count as Voxy's (the holes of an older world filled).
      auto.legacy = false;
      auto.dirty = true;
      auto.plan = null;
      VoxyHorizon looks = auto.horizon;
      if (looks != null) {
         looks.forget();
      }

      if (auto.writer != null && auto.writer.learnt != null) {
         auto.writer.learnt.forget();
      }

      auto.save();
      return count;
   }

   private boolean stopping() {
      return this.stopped || !this.server.isRunning();
   }

   // ---- the scheduler ----

   private void schedule() {
      long nextLog = System.nanoTime() + 60_000_000_000L;
      long nextSave = System.nanoTime() + 30_000_000_000L;
      long[] times = new long[21];
      long[] counts = new long[21];
      long[][] ringCounts = new long[21][this.made.length];
      int sample = 0;
      boolean wasOn = false;
      while (!this.stopping()) {
         try {
            // The spyglass looked after more often: what it shows is waited for.
            for (int i = 0; i < 5 && !this.stopping(); i++) {
               Thread.sleep(100L);
               this.spyglass();
            }
         } catch (InterruptedException interrupted) {
            return;
         } catch (RuntimeException failure) {
            this.spied = NO_TILES;
            WorldgenAccelerator.LOG.warn("WGA Voxy LOD generator: the spyglass's land could not be worked out", failure);
         }

         boolean on = on();
         if (on != wasOn) {
            WorldgenAccelerator.LOG.info(LevelLogger.ALWAYS, "WGA Voxy LOD generator: {}", on ? "on (config voxyGenerator)" : "off");
            wasOn = on;
         }

         if (!on) {
            this.plan = null;
            this.vwg.restore();
            this.vwgLine = "";
            VoxyProgress.publish(null);
            // Chunky's chunks are noted while the generator is off too.
            if (System.nanoTime() > nextSave) {
               nextSave = System.nanoTime() + 30_000_000_000L;
               this.save();
            }

            continue;
         }

         try {
            this.tick();
         } catch (RuntimeException failure) {
            WorldgenAccelerator.LOG.warn("WGA Voxy LOD generator: planning failed", failure);
         }

         // The rate over the last 10 s (21 samples, 0.5 s apart), from the chunks written one by one.
         long now = System.nanoTime();
         VoxyWriter counting = this.writer;
         times[sample % times.length] = now;
         counts[sample % counts.length] = counting != null ? counting.written.sum() : 0L;
         for (int i = 0; i < this.made.length; i++) {
            ringCounts[sample % times.length][i] = this.made[i].sum();
         }

         int oldest = sample >= times.length - 1 ? (sample + 1) % times.length : 0;
         sample++;
         double seconds = (now - times[oldest]) / 1.0e9;
         double rate = seconds > 0.4 ? Math.max(0L, counts[(sample - 1) % counts.length] - counts[oldest]) / seconds : 0.0;
         for (int i = 0; i < this.made.length; i++) {
            this.madeRates[i] = seconds > 0.4 ? (ringCounts[(sample - 1) % times.length][i] - ringCounts[oldest][i]) / seconds : 0.0;
         }

         this.measureRings(now);
         this.logHorizon(this.plan);
         VoxyProgress progress = this.progress(this.state == VoxyProgress.State.RUNNING ? rate : 0.0);
         if (progress != null && !VoxyLodGenerator.running()) {
            VoxyProgress.publish(progress);
         }

         if (progress != null && now > nextLog) {
            nextLog = now + 60_000_000_000L;
            if (progress.state() != VoxyProgress.State.DONE || this.dirty) {
               WorldgenAccelerator.LOG.info(LevelLogger.ALWAYS, progress.line() + this.times());
            }
         }

         if (now > nextSave) {
            nextSave = now + 30_000_000_000L;
            this.save();
         }
      }
   }

   /** One scheduler step: Voxy's world, the workers, the plan. */
   private void tick() {
      // Voxy World Gen V2 held from the first step (no plan yet: not ready), not only once our generator has one.
      this.controlVwg();
      VoxyAccess access = VoxyAccess.get();
      if (access == null) {
         this.waitFor("Voxy's insert not found");
         return;
      }

      if (this.writer == null) {
         VoxyAccess.Target target = access.target(this.level);
         if (target == null) {
            this.waitFor("Voxy not ready");
            return;
         }

         this.writer = new VoxyWriter(this.level, target, "Voxy LOD generator");
      }

      if (this.broken) {
         this.state = VoxyProgress.State.STOPPED;
         this.why = "Voxy stopped answering; restart the game";
         this.vwg.restore();
         this.vwgLine = "";
         return;
      }

      if (this.writer.longestWriteNanos() > WATCHDOG_NANOS) {
         this.broken = true;
         this.state = VoxyProgress.State.STOPPED;
         this.why = "Voxy stopped answering; restart the game";
         WorldgenAccelerator.LOG.warn(LevelLogger.ALWAYS,
            "WGA Voxy LOD generator: a write into Voxy has not come back for 30 s; stopped for this session. Voxy can lose track of a section"
               + " when many threads write while it draws and unloads the same sections (Voxy 0.2.16: \"Section freed while marked as dirty\");"
               + " its threads then wait for that section for ever. If the game hangs, restart it and set voxyPerformance lower (or voxyGenerator off).");
         return;
      }

      this.recentMspt = recentMspt(this.server);
      Config.VoxyPerformance chosen = Config.VOXY_PERFORMANCE.get();
      Config.VoxyPerformance performance = chosen == Config.VoxyPerformance.DYNAMIC ? dynamic(this.plan) : chosen;
      int configured = Config.VOXY_THREADS.get();
      int wanted = configured > 0 ? configured : performance.threads(Runtime.getRuntime().availableProcessors());
      this.threads = wanted;
      this.writer.maxWriters(performance.writers);
      while (this.workers.size() < wanted) {
         int index = this.workers.size();
         Thread worker = new Thread(() -> this.work(index), "WGA Voxy auto " + index);
         worker.setDaemon(true);
         worker.start();
         this.workers.add(worker);
      }

      for (Thread worker : this.workers) {
         worker.setPriority(performance.priority);
      }

      if (performance != this.lastPerformance || wanted != this.lastThreads) {
         WorldgenAccelerator.LOG.info(LevelLogger.ALWAYS,
            "WGA Voxy LOD generator: {} threads, {} writing into Voxy at once ({} performance), rings {}, {} tiles already done", wanted,
            performance.writers, chosen == Config.VoxyPerformance.DYNAMIC ? "DYNAMIC: " + performance : performance,
            String.join(", ", Config.VOXY_RINGS.get()), this.done.size());
         this.lastPerformance = performance;
         this.lastThreads = wanted;
      }

      List<int[]> centres = new ArrayList<>();
      List<double[]> looks = new ArrayList<>();
      for (ServerPlayer player : this.server.getPlayerList().getPlayers()) {
         if (player.level() == this.level) {
            centres.add(new int[]{Mth.floor(player.getX()) >> 4, Mth.floor(player.getZ()) >> 4});
            looks.add(ViewOrder.look(player.getYRot()));
         }
      }

      if (centres.isEmpty()) {
         this.plan = null;
         this.waitFor("no player in the overworld");
         return;
      }

      this.readVwg();
      String rings = String.join(",", Config.VOXY_RINGS.get()) + "|vwg " + this.vwgRadius + "|" + this.waves() + "|" + Config.VOXY_HORIZON_FINE.get() + "|"
         + this.horizonRadius();
      Plan plan = this.plan;
      if (plan == null || !plan.rings.equals(rings) || moved(plan.centres, centres)) {
         this.looks = looks;
         this.plan = this.plan(centres, rings);
      } else if (ViewOrder.turned(this.looks, looks)) {
         this.looks = looks;
         this.turn(plan);
      }

      this.realChunks(centres);
      this.controlVwg();
   }

   /**
    * voxyWithVwg AFTER: Voxy World Gen V2 held while our rings within its radius are not done, then let run at
    * voxyVwgTasks tasks (its runtime settings only); otherwise the player's own settings back.
    */
   private void controlVwg() {
      VwgControl.Own own = this.vwg.own();
      if (own == null || !own.enabled() || Config.VOXY_WITH_VWG.get() != Config.VoxyWithVwg.AFTER) {
         this.vwg.restore();
         this.vwgLine = "";
         this.vwgHeld = null;
         this.vwgTasks = -1;
         return;
      }

      Plan plan = this.plan;
      int after = Config.VOXY_VWG_AFTER_RADIUS.get() > 0 ? Config.VOXY_VWG_AFTER_RADIUS.get() : own.radius();
      boolean ready = plan != null && doneWithin(plan, after);
      int configured = Config.VOXY_VWG_TASKS.get();
      int tasks = configured > 0 ? configured : own.tasks();
      if (Config.VOXY_PERFORMANCE.get() == Config.VoxyPerformance.DYNAMIC) {
         // The other way round from ours: half during our first ring, all during the second, twice after, its own once ours
         // are done.
         int ring = ringBeingMade(plan);
         tasks = ring < 0 ? Math.max(own.tasks(), tasks) : ring == 0 ? Math.max(1, tasks / 2) : ring == 1 ? tasks : Math.min(128, tasks * 2);
      }

      if (!this.vwg.apply(ready, tasks)) {
         this.vwgLine = "";
         return;
      }

      if (this.vwgHeld == null || this.vwgHeld == ready || ready && tasks != this.vwgTasks) {
         this.vwgHeld = !ready;
         this.vwgTasks = tasks;
         WorldgenAccelerator.LOG.info(LevelLogger.ALWAYS, ready
            ? "WGA Voxy LOD generator: our LODs within {} chunks are done; Voxy World Gen V2 runs ({} tasks)"
            : "WGA Voxy LOD generator: Voxy World Gen V2 held until our LODs within {} chunks are done", after, tasks);
      }

      this.vwgLine = ready ? String.format(Locale.ROOT, "Voxy World Gen V2: running, %d tasks", tasks)
         : String.format(Locale.ROOT, "Voxy World Gen V2: waiting for the LODs within %d chunks", after);
   }

   /** The first ring not done, -1 when all are (or there is no plan: 0). */
   private static int ringBeingMade(Plan plan) {
      if (plan == null) {
         return 0;
      }

      for (int r = 0; r < plan.totals.length; r++) {
         if (plan.done[r].sum() < plan.totals[r]) {
            return r;
         }
      }

      return -1;
   }

   /** DYNAMIC: HIGH for the first ring, MEDIUM for the second, LOW after (and once all are done). */
   private static Config.VoxyPerformance dynamic(Plan plan) {
      int ring = ringBeingMade(plan);
      return ring == 0 ? Config.VoxyPerformance.HIGH : ring == 1 ? Config.VoxyPerformance.MEDIUM : Config.VoxyPerformance.LOW;
   }

   /** Whether every ring that reaches inside the radius (its inner edge under it) is done. */
   private static boolean doneWithin(Plan plan, int radius) {
      int inner = 0;
      for (int r = 0; r < plan.totals.length; r++) {
         if (inner < radius && plan.done[r].sum() < plan.totals[r]) {
            return false;
         }

         inner = plan.radii[r];
      }

      return true;
   }

   /**
    * Voxy World Gen V2's generationRadius when it is installed, on ("enabled") and voxyAvoidVwg is on, else 0. Its JSON
    * config is only read (a missing or unreadable file: 0).
    */
   private void readVwg() {
      VwgControl.Own own = this.vwg.own();
      int radius = own != null && own.enabled() && Config.VOXY_WITH_VWG.get() == Config.VoxyWithVwg.AVOID ? own.radius() : 0;
      this.vwgRadius = radius;
      if (radius != this.vwgLogged) {
         this.vwgLogged = radius;
         if (radius > 0) {
            WorldgenAccelerator.LOG.info(LevelLogger.ALWAYS,
               "WGA Voxy LOD generator: Voxy World Gen V2 makes real chunks within {} chunks of each player (its config); that circle is left to it", radius);
         }
      }
   }

   /** Inside Voxy World Gen V2's circle around a player (its own test: dx^2 + dz^2 <= r^2 in chunks). */
   private static boolean inVwg(List<int[]> centres, int radius, int x, int z) {
      if (radius <= 0) {
         return false;
      }

      long r2 = (long)radius * radius;
      for (int[] c : centres) {
         long dx = x - c[0];
         long dz = z - c[1];
         if (dx * dx + dz * dz <= r2) {
            return true;
         }
      }

      return false;
   }

   /** The mean of the server's last 20 tick times (ms): the average over 100 ticks hides a server that just fell behind. */
   static double recentMspt(MinecraftServer server) {
      long[] times = server.getTickTimesNanos();
      int count = server.getTickCount();
      int n = Math.min(20, Math.min(times.length, count));
      if (n <= 0) {
         return 0.0;
      }

      double sum = 0.0;
      for (int i = 1; i <= n; i++) {
         sum += times[Math.floorMod(count - i, times.length)];
      }

      return sum / n / 1.0e6;
   }

   private static boolean allDone(Plan plan) {
      for (int r = 0; r < plan.totals.length; r++) {
         if (plan.done[r].sum() < plan.totals[r]) {
            return false;
         }
      }

      return true;
   }

   /**
    * voxyRealChunks: when every ring is done, a Chunky task for the real chunks within voxyRealChunksRadius (0: the first
    * ring's) of a player whose place was not done yet this session; none while any Chunky task runs in the overworld.
    */
   private void realChunks(List<int[]> centres) {
      if (!Config.VOXY_REAL_CHUNKS.get()) {
         this.realActive = false;
         this.realLine = "";
         return;
      }

      String world = com.wgaccel.platform.Mc.id(this.level.dimension());
      boolean running = ChunkyTasks.running(world);
      if (this.realOurs && !running) {
         this.realOurs = false;
         WorldgenAccelerator.LOG.info(LevelLogger.ALWAYS, "WGA Voxy LOD generator: real chunks done (Chunky); {} chunks handed to Voxy so far",
            this.realIngested.sum());
      }

      this.realActive = this.realOurs && running;
      if (running) {
         if (!this.realOurs) {
            this.realLine = "";
         }

         return;
      }

      this.realLine = "";
      Plan plan = this.plan;
      if (plan == null || plan.radii.length == 0 || !allDone(plan)) {
         return;
      }

      if (!ChunkyTasks.installed()) {
         if (!this.chunkyMissingLogged) {
            this.chunkyMissingLogged = true;
            WorldgenAccelerator.LOG.info(LevelLogger.ALWAYS, "WGA Voxy LOD generator: voxyRealChunks needs Chunky; it is not installed");
         }

         return;
      }

      int configured = Config.VOXY_REAL_CHUNKS_RADIUS.get();
      int radius = configured > 0 ? configured : plan.radii[0];
      for (int[] c : centres) {
         long place = (long)Math.floorDiv(c[0], VoxyWriter.TILE) << 32 | Math.floorDiv(c[1], VoxyWriter.TILE) & 0xFFFFFFFFL;
         if (this.realCentres.contains(place)) {
            continue;
         }

         if (ChunkyTasks.start(world, c[0] * 16 + 8, c[1] * 16 + 8, radius * 16)) {
            this.realCentres.add(place);
            this.realOurs = true;
            this.realActive = true;
            this.realLine = String.format(Locale.ROOT, "Real chunks: Chunky, %d chunks around %d, %d", radius, c[0] * 16 + 8, c[1] * 16 + 8);
            WorldgenAccelerator.LOG.info(LevelLogger.ALWAYS, "WGA Voxy LOD generator: LODs done; real chunks within {} chunks of {}, {} started with Chunky",
               radius, c[0] * 16 + 8, c[1] * 16 + 8);
         }

         return;
      }
   }

   /** A chunk sent to a player in level (PlayerChunkSender.sendChunk), or handed to Voxy's ingest by us: Voxy has it. */
   public static void sent(ServerLevel level, net.minecraft.world.level.ChunkPos pos) {
      sendsSeen = true;
      VoxyAuto auto = instance;
      if (auto == null || level != auto.level) {
         return;
      }

      boolean added;
      synchronized (auto.received) {
         added = auto.received.add(com.wgaccel.platform.Mc.key(com.wgaccel.platform.Mc.x(pos), com.wgaccel.platform.Mc.z(pos)));
      }

      if (added) {
         auto.dirty = true;
      }
   }

   /** Voxy's own ingest took this chunk (VoxelIngestService.tryAutoIngestChunk; any thread, the client's chunks too). */
   public static void ingested(net.minecraft.world.level.chunk.LevelChunk chunk) {
      VoxyAuto auto = instance;
      if (auto == null || chunk.getLevel() != auto.level) {
         return;
      }

      long key = com.wgaccel.platform.Mc.key(chunk.getPos());
      synchronized (auto.received) {
         auto.redo.remove(key);
         if (!auto.received.contains(key) && auto.ingested.add(key)) {
            auto.dirty = true;
         }
      }
   }

   /** Whether Voxy has chunk (x, z) of the level from the real chunk (sent to a player, or taken by Voxy itself). */
   public static boolean hasReal(ServerLevel level, int x, int z) {
      VoxyAuto auto = instance;
      return auto != null && level == auto.level && auto.received(com.wgaccel.platform.Mc.key(x, z));
   }

   private boolean received(long key) {
      synchronized (this.received) {
         return this.received.contains(key) || this.ingested.contains(key);
      }
   }

   /** A chunk being saved (ChunkSerializer.write / SerializableChunkData.copyOf): handed to Voxy while our Chunky task runs. */
   public static void saved(ServerLevel level, net.minecraft.world.level.chunk.ChunkAccess chunk) {
      VoxyAuto auto = instance;
      if (auto == null || !auto.realActive || level != auto.level || !(chunk instanceof net.minecraft.world.level.chunk.LevelChunk full)) {
         return;
      }

      try {
         VoxyAccess access = VoxyAccess.get();
         if (access != null && access.ingest(full)) {
            auto.realIngested.increment();
            sent(level, full.getPos());
         }
      } catch (RuntimeException failure) {
         // Never break saving.
      }
   }

   private void waitFor(String reason) {
      this.state = VoxyProgress.State.WAITING;
      this.why = reason;
   }

   /** Whether the players moved by a near tile (8 chunks) or more, or their number changed. */
   private static boolean moved(List<int[]> before, List<int[]> now) {
      if (before.size() != now.size()) {
         return true;
      }

      for (int i = 0; i < now.size(); i++) {
         if (Math.max(Math.abs(before.get(i)[0] - now.get(i)[0]), Math.abs(before.get(i)[1] - now.get(i)[1])) >= VoxyWriter.TILE) {
            return true;
         }
      }

      return false;
   }

   /** "radius:stride" entries, checked: radii increasing, strides powers of two 1-256. Bad entries are left out (logged). */
   public static List<int[]> rings(String text) {
      List<int[]> rings = new ArrayList<>();
      int last = -1;
      for (String entry : text.split(",")) {
         String[] parts = entry.trim().split(":");
         try {
            int radius = Integer.parseInt(parts[0].trim());
            int stride = parts.length > 1 ? Integer.parseInt(parts[1].trim()) : 1;
            if (radius > last && radius <= 4096 && stride >= 1 && stride <= 256 && Integer.bitCount(stride) == 1) {
               rings.add(new int[]{radius, stride});
               last = radius;
               continue;
            }
         } catch (RuntimeException bad) {
            // Logged below.
         }

         if (!entry.isBlank()) {
            WorldgenAccelerator.LOG.warn("WGA Voxy LOD generator: ring \"{}\" left out (\"radius:stride\", radii increasing, stride 1-256, a power of two)", entry.trim());
         }
      }

      return rings;
   }

   /** voxyHorizon's radius now, in chunks: 0 when off or not possible here, at most what Voxy draws. */
   private int horizonRadius() {
      int radius = Config.VOXY_COARSE_FAR.get() && !this.horizonOff ? Config.VOXY_HORIZON.get() : 0;
      if (radius <= 0) {
         return 0;
      }

      if (!this.horizonAsked) {
         this.horizonAsked = true;
         boolean coarse = this.writer.target.coarse() != null;
         this.horizon = coarse && CoarseSections.use() ? VoxyHorizon.of(this.writer) : null;
         if (!coarse) {
            WorldgenAccelerator.LOG.info(LevelLogger.ALWAYS, "WGA Voxy LOD generator: no horizon (voxyHorizon) and no voxyCoarseFar: this Voxy version's world sections are not the ones known");
         } else if (this.horizon == null) {
            WorldgenAccelerator.LOG.info(LevelLogger.ALWAYS, "WGA Voxy LOD generator: no horizon (voxyHorizon): it needs a FreeTerraForged or Conquest ReTerraForged world");
         }
      }

      return this.horizon == null ? 0 : Math.min(Math.min(radius, this.horizon.reach()), VoxyHorizon.drawn());
   }

   /**
    * voxyCoarseFar: a ring starts once the one inside it is at {@link #NEXT_RING_AT}, then both go on together. Not where something counts on the near ones being done first:
    * DYNAMIC's speeds, Voxy World Gen V2 held until then.
    */
   private boolean waves() {
      if (!Config.VOXY_COARSE_FAR.get() || Config.VOXY_PERFORMANCE.get() == Config.VoxyPerformance.DYNAMIC || this.writer.target.coarse() == null) {
         return false;
      }

      VwgControl.Own own = this.vwg.own();
      return own == null || !own.enabled() || Config.VOXY_WITH_VWG.get() != Config.VoxyWithVwg.AFTER;
   }

   private Far far(List<int[]> centres, int radius, int fineRadius, int rings) {
      int unit = VoxyHorizon.UNIT;
      List<Job> jobs = new ArrayList<>();
      it.unimi.dsi.fastutil.longs.LongOpenHashSet seen = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
      long reach = (long)(radius + unit) * (radius + unit);
      long fineReach = fineRadius <= 0 ? -1L : (long)(fineRadius + unit) * (fineRadius + unit);
      int fineTotal = 0;
      int roughTotal = 0;
      LongAdder fineDone = new LongAdder();
      LongAdder roughDone = new LongAdder();
      for (int[] centre : radius > 0 ? centres : List.<int[]>of()) {
         for (int tx = Math.floorDiv(centre[0] - radius, unit); tx <= Math.floorDiv(centre[0] + radius, unit); tx++) {
            for (int tz = Math.floorDiv(centre[1] - radius, unit); tz <= Math.floorDiv(centre[1] + radius, unit); tz++) {
               long nearest = Long.MAX_VALUE;
               for (int[] c : centres) {
                  long dx = tx * unit + unit / 2 - c[0];
                  long dz = tz * unit + unit / 2 - c[1];
                  nearest = Math.min(nearest, dx * dx + dz * dz);
               }

               // Voxy draws a circle.
               if (nearest > reach || !seen.add(key(HORIZON, tx, tz))) {
                  continue;
               }

               boolean fine = nearest <= fineReach;
               if (fine) {
                  fineTotal++;
               } else {
                  roughTotal++;
               }

               // Past the finer part, what was made in blocks of 8 before the player moved stays.
               if (this.done.contains(key(VoxyHorizon.FINE_STRIDE, tx, tz)) || !fine && this.done.contains(key(HORIZON, tx, tz))) {
                  (fine ? fineDone : roughDone).increment();
               } else {
                  jobs.add(new Job(-1, fine ? VoxyHorizon.FINE_STRIDE : HORIZON, tx, tz, nearest, unit * unit, 0.0));
               }
            }
         }
      }

      jobs.sort((a, b) -> Long.compare(a.distance, b.distance));
      // The rings are squares: to their corners.
      long corner = 2L * (rings + unit) * (rings + unit);
      int inner = 0;
      while (inner < jobs.size() && jobs.get(inner).distance <= corner) {
         inner++;
      }

      if (radius > 0) {
         jobs.subList(0, inner).sort(this.horizonOrder(centres));
         jobs.subList(inner, jobs.size()).sort(this.horizonOrder(centres));
      }

      return new Far(radius, fineRadius, jobs, inner, new AtomicInteger(), fineTotal, roughTotal, fineDone, roughDone);
   }

   /** The horizon's tiles, those in blocks of 8 first, in its land's order ({@link VoxyHorizon#order}), from the player nearest to each. */
   private java.util.Comparator<Job> horizonOrder(List<int[]> centres) {
      return java.util.Comparator.<Job>comparingInt(Job::stride).thenComparingDouble(job -> {
         long x = 0L;
         long z = 0L;
         long best = Long.MAX_VALUE;
         double seen = Double.MAX_VALUE;
         for (int i = 0; i < centres.size(); i++) {
            long dx = job.tx * VoxyHorizon.UNIT + VoxyHorizon.UNIT / 2 - centres.get(i)[0];
            long dz = job.tz * VoxyHorizon.UNIT + VoxyHorizon.UNIT / 2 - centres.get(i)[1];
            seen = Math.min(seen, ViewOrder.distance(dx, dz, this.looks.get(i)));
            if (dx * dx + dz * dz < best) {
               best = dx * dx + dz * dz;
               x = dx;
               z = dz;
            }
         }

         return this.horizon.order(x, z, seen);
      });
   }

   /** A ring's tiles: the nearest in view first ({@link ViewOrder}), but of the first ring all within {@link #NEAR} before the others. */
   private java.util.Comparator<Job> ringOrder(List<int[]> centres) {
      return java.util.Comparator.<Job>comparingInt(job -> near(job) ? 0 : 1).thenComparingDouble(job -> {
         int unit = unit(job.stride);
         double seen = Double.MAX_VALUE;
         for (int i = 0; i < centres.size(); i++) {
            seen = Math.min(seen, ViewOrder.distance(job.tx * unit + unit / 2 - centres.get(i)[0], job.tz * unit + unit / 2 - centres.get(i)[1],
               this.looks.get(i)));
         }

         return seen;
      });
   }

   private static boolean near(Job job) {
      return job.ring == 0 && job.distance <= (long)NEAR * NEAR;
   }

   /** How many of the first tiles are near ones. */
   private static int near(List<Job> jobs) {
      int near = 0;
      while (near < jobs.size() && near(jobs.get(near))) {
         near++;
      }

      return near;
   }

   /**
    * A player turned: the tiles nobody took yet in the new view's order, the counts and the rings' turns as they are. Not a
    * new plan: that would make the tiles being made a second time.
    */
   private void turn(Plan old) {
      java.util.Comparator<Job> ringOrder = this.ringOrder(old.centres);
      java.util.Comparator<Job> horizonOrder = old.far.jobs.isEmpty() ? ringOrder : this.horizonOrder(old.centres);
      int size = old.jobs.size();
      int farSize = old.far.jobs.size();
      int seen = Math.min(old.next.get(), size);
      int farSeen = Math.min(old.far.next.get(), farSize);
      if (seen >= size && farSeen >= farSize) {
         return;
      }

      // Sorted first (the threads go on meanwhile), then the old plan closed and what they took since left out.
      List<List<Job>> rings = ViewOrder.sorted(old.jobs.subList(seen, size), old.radii.length, Job::ring, ringOrder);
      List<Job> inner = new ArrayList<>(old.far.jobs.subList(Math.min(farSeen, old.far.inner), old.far.inner));
      List<Job> outer = new ArrayList<>(old.far.jobs.subList(Math.max(farSeen, old.far.inner), farSize));
      inner.sort(horizonOrder);
      outer.sort(horizonOrder);
      int farFrom = Math.min(old.far.next.getAndSet(farSize), farSize);
      int from = Math.min(old.next.getAndSet(size), size);
      List<Job> places = old.jobs.subList(from, size);
      List<Job> filled = ViewOrder.refill(places, rings, old.jobs.subList(seen, from), Job::ring);
      List<Job> jobs = new ArrayList<>(filled.size());
      for (int i = 0; i < filled.size(); i++) {
         Job job = filled.get(i);
         jobs.add(new Job(job.ring, job.stride, job.tx, job.tz, job.distance, job.chunks, places.get(i).turn));
      }

      java.util.Set<Job> taken = new java.util.HashSet<>(old.far.jobs.subList(farSeen, farFrom));
      inner.removeIf(taken::contains);
      outer.removeIf(taken::contains);
      int within = inner.size();
      inner.addAll(outer);
      Far far = new Far(old.far.radius, old.far.fineRadius, inner, within, new AtomicInteger(), old.far.fineTotal, old.far.roughTotal, old.far.fineDone,
         old.far.roughDone);
      Plan turned = new Plan(jobs, new AtomicInteger(), old.radii, old.strides, old.totals, old.done, old.centres, old.rings, far, old.waves, old.starts,
         near(jobs));
      // Not over a plan forgotten meanwhile (reset, no horizon): the next step makes a new one.
      PLAN.compareAndSet(this, old, turned);
   }

   /** Whether a thread makes the nearest full detail before the horizon: three of four, half of 2 or 3, not a lone one. */
   private static boolean nearSlot(int slot, int threads) {
      return threads >= 4 ? (slot & 3) != 3 : threads > 1 && (slot & 1) == 0;
   }

   /** The horizon tile this thread makes next, or null: a ring's. */
   private Job farJob(Plan plan, int slot) {
      Far far = plan.far;
      int next = far.next.get();
      int rings = plan.next.get();
      boolean half = (slot & 1) == 0;
      if (next >= far.jobs.size() || half && next >= far.inner && rings < plan.jobs.size() || rings < plan.near && nearSlot(slot, this.threads)) {
         return null;
      }

      next = far.next.getAndIncrement();
      if (next >= far.jobs.size()) {
         return null;
      }

      Job ahead = far.jobs.get(Math.min(next + VoxyHorizon.AHEAD, far.jobs.size() - 1));
      this.horizon.scout(ahead.tx, ahead.tz);
      return far.jobs.get(next);
   }

   private void farTile(LodBuilder.Worker worker, Plan plan, Job job) {
      this.makeFarTile(worker, job);
      (job.stride == VoxyHorizon.FINE_STRIDE ? plan.far.fineDone : plan.far.roughDone).increment();
      this.made[madeOf(job.stride)].add(job.chunks);
   }

   private void makeFarTile(LodBuilder.Worker worker, Job job) {
      if (job.stride == VoxyHorizon.FINE_STRIDE) {
         long fine = key(job.stride, job.tx, job.tz);
         if (!this.done.contains(fine) && this.running.add(fine)) {
            try {
               this.fineTile(worker, job);
               this.done.add(fine);
            } finally {
               this.running.remove(fine);
            }

            this.dirty = true;
         }

         return;
      }

      long key = key(HORIZON, job.tx, job.tz);
      // In blocks of 8 already: nothing rougher over it.
      if (!this.done.contains(key) && !this.done.contains(key(VoxyHorizon.FINE_STRIDE, job.tx, job.tz)) && this.running.add(key)) {
         try {
            this.horizon.tile(worker, job.tx, job.tz,
               (x, z) -> !this.received(com.wgaccel.platform.Mc.key(x, z)) && !this.finerDone(HORIZON, x, z));
            this.done.add(key);
         } finally {
            this.running.remove(key);
         }

         this.dirty = true;
      }
   }

   private void fineTile(LodBuilder.Worker worker, Job job) {
      this.horizon.fineTile(worker, job.tx, job.tz,
         (x, z) -> !this.received(com.wgaccel.platform.Mc.key(x, z)) && !this.finerDone(VoxyHorizon.FINE_STRIDE, x, z));
   }

   /** The horizon's log line, once it is done. */
   private void logHorizon(Plan plan) {
      Far far = plan == null ? null : plan.far;
      if (far == null || far.total() == 0 || this.horizonLogged) {
         return;
      }

      if (far.finished()) {
         if (this.horizonSince != 0L) {
            WorldgenAccelerator.LOG.info(LevelLogger.ALWAYS, "WGA Voxy LOD generator: horizon to {} chunks done in {} s ({})", far.radius,
               String.format(Locale.ROOT, "%.1f", (System.nanoTime() - this.horizonSince) / 1.0e9), this.horizon.report());
         }

         this.horizonLogged = true;
         this.horizon.save();
      } else if (this.horizonSince == 0L && far.done() > 0) {
         this.horizonSince = System.nanoTime();
      }
   }

   private Plan plan(List<int[]> centres, String text) {
      List<int[]> rings = rings(text.substring(0, text.indexOf("|vwg")));
      String[] settings = text.split("\\|");
      int horizonTo = Integer.parseInt(settings[settings.length - 1]);
      int fineTo = Math.min(horizonTo, Integer.parseInt(settings[settings.length - 2]));
      boolean waves = Boolean.parseBoolean(settings[settings.length - 3]);
      int ringsTo = rings.isEmpty() ? 0 : rings.get(rings.size() - 1)[0];
      if (this.horizon != null && this.horizon.stride() == VoxyHorizon.FINE_STRIDE) {
         fineTo = horizonTo;
      } else if (fineTo <= ringsTo) {
         // The rings replace all of it.
         fineTo = 0;
      }

      int vwg = this.vwgRadius;
      int[] radii = new int[rings.size()];
      int[] strides = new int[rings.size()];
      long[] totals = new long[rings.size()];
      LongAdder[] doneByRing = new LongAdder[rings.size()];
      List<Job> jobs = new ArrayList<>();
      double[] starts = new double[rings.size()];
      double start = 0.0;
      int inner = 0;
      for (int r = 0; r < rings.size(); r++) {
         List<Job> ring = new ArrayList<>();
         int radius = rings.get(r)[0];
         int stride = rings.get(r)[1];
         radii[r] = radius;
         strides[r] = stride;
         doneByRing[r] = new LongAdder();
         int unit = unit(stride);
         Map<Long, Boolean> seen = new HashMap<>();
         for (int[] centre : centres) {
            for (int tx = Math.floorDiv(centre[0] - radius, unit); tx <= Math.floorDiv(centre[0] + radius, unit); tx++) {
               for (int tz = Math.floorDiv(centre[1] - radius, unit); tz <= Math.floorDiv(centre[1] + radius, unit); tz++) {
                  if (seen.putIfAbsent(key(stride, tx, tz), Boolean.TRUE) != null) {
                     continue;
                  }

                  // The tile's chunks in this ring (between the inner ring and this one, from the nearest player).
                  int chunks = 0;
                  long nearest = Long.MAX_VALUE;
                  boolean one = centres.size() == 1 && vwg <= 0;
                  if (one) {
                     chunks = within(centre, radius, tx, tz, unit) - (r == 0 ? 0 : within(centre, inner, tx, tz, unit));
                  }

                  for (int x = one ? (tx + 1) * unit : tx * unit; x < (tx + 1) * unit; x++) {
                     for (int z = tz * unit; z < (tz + 1) * unit; z++) {
                        int d = distance(centres, x, z);
                        if (d <= radius && (r == 0 || d > inner) && !inVwg(centres, vwg, x, z)) {
                           chunks++;
                        }
                     }
                  }

                  if (chunks == 0) {
                     continue;
                  }

                  int midX = tx * unit + unit / 2;
                  int midZ = tz * unit + unit / 2;
                  for (int[] c : centres) {
                     long dx = midX - c[0];
                     long dz = midZ - c[1];
                     nearest = Math.min(nearest, dx * dx + dz * dz);
                  }

                  totals[r] += chunks;
                  if (this.isDone(stride, tx, tz)) {
                     doneByRing[r].add(chunks);
                  } else {
                     ring.add(new Job(r, stride, tx, tz, nearest, chunks, 0.0));
                  }
               }
            }
         }

         inner = radius;
         ring.sort(this.ringOrder(centres));
         starts[r] = start;
         long before = 0L;
         for (Job job : ring) {
            jobs.add(new Job(r, stride, job.tx, job.tz, job.distance, job.chunks, start + (double)before / totals[r]));
            before += job.chunks;
         }

         // What an earlier plan made counts: a moving player's new strip goes first, beside the rings already started.
         if (totals[r] > 0L) {
            start += Math.max(0.0, NEXT_RING_AT - doneByRing[r].sum() / (double)totals[r]);
         }
      }

      // Without waves ring after ring, as they are.
      if (waves) {
         jobs.sort((a, b) -> Double.compare(a.turn, b.turn));
      }

      return new Plan(jobs, new AtomicInteger(), radii, strides, totals, doneByRing, centres, text, this.far(centres, horizonTo, fineTo, ringsTo), waves, starts, near(jobs));
   }

   /** How many of a tile's chunks are in the square of a radius around a player. */
   private static int within(int[] centre, int radius, int tx, int tz, int unit) {
      int x = Math.min((tx + 1) * unit - 1, centre[0] + radius) - Math.max(tx * unit, centre[0] - radius) + 1;
      int z = Math.min((tz + 1) * unit - 1, centre[1] + radius) - Math.max(tz * unit, centre[1] - radius) + 1;
      return Math.max(0, x) * Math.max(0, z);
   }

   /** The chunk's distance (in x or z, the larger) from the nearest player. */
   private static int distance(List<int[]> centres, int x, int z) {
      int best = Integer.MAX_VALUE;
      for (int[] c : centres) {
         best = Math.min(best, Math.max(Math.abs(x - c[0]), Math.abs(z - c[1])));
      }

      return best;
   }

   /**
    * The rate of the ring being made (the innermost not done), at its stride: the chunks written since the last step,
    * every step counted (a step with no tile finished too: skipping those, as before, read far rings' rate up to twice
    * too high), averaged over about 20 s.
    */
   private void measureRings(long now) {
      Plan plan = this.plan;
      VoxyWriter counting = this.writer;
      // Nor while a spyglass has the threads: the rings stand still, and a ring just begun would seem to take days.
      if (plan == null || counting == null || this.state != VoxyProgress.State.RUNNING || this.spiedFrom != null) {
         this.ratePlan = null;
         return;
      }

      if (plan.waves) {
         this.measureWaves(plan, now);
         return;
      }

      long written = counting.written.sum();
      int ring = -1;
      for (int r = 0; r < plan.done.length; r++) {
         if (plan.done[r].sum() < plan.totals[r]) {
            ring = r;
            break;
         }
      }

      if (this.ratePlan != null && plan.done == this.ratePlan.done && this.rateDone != null && now > this.rateTime && ring >= 0 && ring == (int)this.rateDone[1]) {
         double seconds = (now - this.rateTime) / 1.0e9;
         double instant = Math.max(0L, written - this.rateDone[0]) / seconds;
         double weight = 1.0 - Math.exp(-seconds / 20.0);
         this.addRate(plan.strides[ring], instant, weight);
      }

      this.ratePlan = plan;
      this.rateDone = new long[]{written, ring};
      this.rateTime = now;
   }

   /**
    * The rings made at once: each one's chunks since the last step, times the rings sharing the threads (the time left adds
    * the rings' up). A ring not started yet has no rate of its own.
    */
   private void measureWaves(Plan plan, long now) {
      long[] done = new long[plan.done.length];
      boolean[] going = going(plan);
      int busy = 0;
      for (int r = 0; r < done.length; r++) {
         done[r] = plan.done[r].sum();
         busy += going[r] ? 1 : 0;
      }

      if (this.ratePlan != null && plan.done == this.ratePlan.done && this.rateDone != null && this.rateDone.length == done.length && now > this.rateTime) {
         double seconds = (now - this.rateTime) / 1.0e9;
         double weight = 1.0 - Math.exp(-seconds / 20.0);
         for (int r = 0; r < done.length; r++) {
            if (going[r]) {
               double instant = (done[r] - this.rateDone[r]) / seconds * busy;
               this.addRate(plan.strides[r], instant, weight);
            }
         }
      }

      this.ratePlan = plan;
      this.rateDone = done;
      this.rateTime = now;
   }

   /** The plan's rings being made now: with waves those whose turn has come, else the first not done. */
   private static boolean[] going(Plan plan) {
      boolean[] going = new boolean[plan.done.length];
      int next = plan.next.get();
      double turn = next < plan.jobs.size() ? plan.jobs.get(next).turn : Double.MAX_VALUE;
      boolean first = true;
      for (int r = 0; r < going.length; r++) {
         boolean left = plan.done[r].sum() < plan.totals[r];
         going[r] = left && (plan.waves ? plan.starts[r] <= turn : first);
         first &= !left;
      }

      return going;
   }

   private void addRate(int stride, double instant, double weight) {
      this.strideRates.put(stride, this.strideRates.getOrDefault(stride, new Rate(0.0, 0.0)).add(instant, weight));
   }

   /**
    * A ring's rate: measured at its stride (for about 5 s at least), else estimated from the nearest measured one (the cost is per chunk worked out: one
    * column per s x s chunks makes s^2 times fewer of them; measured 9,300 against 890 at 4 x 4), 0 when none is.
    */
   private double ringRate(int stride) {
      Rate measured = this.strideRates.get(stride);
      if (measured != null && measured.settled()) {
         return measured.value();
      }

      int nearest = 0;
      for (Map.Entry<Integer, Rate> known : this.strideRates.entrySet()) {
         if (known.getValue().settled() && (nearest == 0
            || Math.abs(Integer.numberOfTrailingZeros(known.getKey()) - Integer.numberOfTrailingZeros(stride))
               < Math.abs(Integer.numberOfTrailingZeros(nearest) - Integer.numberOfTrailingZeros(stride)))) {
            nearest = known.getKey();
         }
      }

      if (nearest == 0) {
         return measured != null ? measured.value() : 0.0;
      }

      double from = Math.max(1, nearest / 16);
      double to = Math.max(1, stride / 16);
      return this.strideRates.get(nearest).value() * (to * to) / (from * from);
   }

   private VoxyProgress progress(double rate) {
      Plan plan = this.plan;
      if (plan == null || this.broken) {
         return this.state == VoxyProgress.State.WAITING || this.broken
            ? new VoxyProgress("auto", this.broken ? VoxyProgress.State.STOPPED : this.state, this.why, List.of(), 0.0, this.threads, System.nanoTime())
            : null;
      }

      List<VoxyProgress.Ring> rings = new ArrayList<>();
      boolean all = true;
      boolean[] going = going(plan);
      boolean running = this.state == VoxyProgress.State.RUNNING;
      // Waiting for the GPU or Voxy, nothing is being made.
      boolean working = this.state != VoxyProgress.State.WAITING;
      boolean paused = this.state == VoxyProgress.State.PAUSED;
      for (int r = 0; r < plan.radii.length; r++) {
         long ringDone = Math.min(plan.totals[r], plan.done[r].sum());
         double now = running ? this.madeRates[madeOf(plan.strides[r])] : 0.0;
         // A ring some threads are already in without its turn (the one before it ending) too; not one whose turn it is while
         // every thread is still on the horizon. Paused, no ring has a rate: the begun ones whose turn it is.
         boolean active = working && ringDone < plan.totals[r] && (now >= 1.0 || going[r] && (plan.far.finished() || paused && ringDone > 0));
         rings.add(new VoxyProgress.Ring(plan.radii[r], plan.strides[r], ringDone, plan.totals[r], this.ringRate(plan.strides[r]), now, active));
         all &= ringDone >= plan.totals[r];
      }

      Far far = plan.far;
      all &= far.finished();
      List<VoxyProgress.Ring> horizon = new ArrayList<>();
      long tile = (long)VoxyHorizon.UNIT * VoxyHorizon.UNIT;
      if (far.fineTotal > 0) {
         horizon.add(new VoxyProgress.Ring(far.fineRadius, VoxyHorizon.FINE_STRIDE, Math.min(far.fineTotal, far.fineDone.sum()) * tile, far.fineTotal * tile, 0.0,
            running ? this.madeRates[madeOf(VoxyHorizon.FINE_STRIDE)] : 0.0, working && !far.fineFinished()));
      }

      if (far.roughTotal > 0) {
         double now = running ? this.madeRates[madeOf(HORIZON)] : 0.0;
         horizon.add(new VoxyProgress.Ring(far.radius, HORIZON, Math.min(far.roughTotal, far.roughDone.sum()) * tile, far.roughTotal * tile, 0.0, now,
            working && far.roughDone.sum() < far.roughTotal && (now >= 1.0 || far.fineFinished())));
      }

      VoxyProgress.State state = all ? VoxyProgress.State.DONE : this.state;
      if (state == VoxyProgress.State.DONE) {
         rate = 0.0;
      }

      String real = this.realLine;
      if (!real.isEmpty()) {
         real = real + String.format(Locale.ROOT, " (%,d to Voxy)", this.realIngested.sum());
      }

      String vwgLine = this.vwgLine;
      if (!vwgLine.isEmpty()) {
         real = real.isEmpty() ? vwgLine : real + "; " + vwgLine;
      }

      return new VoxyProgress("auto", state, state == VoxyProgress.State.DONE || state == VoxyProgress.State.RUNNING ? "" : this.why, rings, horizon, rate,
         this.threads, System.nanoTime(), real);
   }

   // ---- the workers ----

   private void work(int slot) {
      LodBuilder.Worker worker = null;
      while (!this.stopping()) {
         try {
            if (!on() || this.writer == null || this.plan == null || this.broken || slot >= this.threads) {
               Thread.sleep(500L);
               continue;
            }

            int limit = Config.VOXY_PAUSE_ABOVE_MSPT.get();
            double mspt = Math.max(this.server.getAverageTickTimeNanos() / 1.0e6, this.recentMspt);
            if (limit > 0 && mspt > limit) {
               this.state = VoxyProgress.State.PAUSED;
               this.why = String.format(Locale.ROOT, "server busy: %.0f ms a tick, limit %d", mspt, limit);
               Thread.sleep(250L);
               continue;
            }

            if (worker == null) {
               worker = this.writer.worker(this::stopping);
               if (worker == null) {
                  this.waitFor(GpuNoiseFill.StandIns.unavailable());
                  Thread.sleep(2_000L);
                  continue;
               }
            }

            if (this.spiedTile(worker)) {
               continue;
            }

            Plan plan = this.plan;
            if (plan == null) {
               continue;
            }

            if (plan.far.next.get() < plan.far.jobs.size()) {
               if (!VoxyHorizon.possible(worker)) {
                  this.horizonOff = true;
                  WorldgenAccelerator.LOG.info(LevelLogger.ALWAYS, "WGA Voxy LOD generator: no horizon (voxyHorizon): it needs the GPU surface");
                  this.plan = null;
                  continue;
               } else if (VoxyHorizon.early()) {
                  this.waitFor("the GPU surface is on its way");
                  Thread.sleep(100L);
                  continue;
               }

               Job far = this.farJob(plan, slot);
               if (far != null) {
                  this.state = VoxyProgress.State.RUNNING;
                  this.why = "";
                  try {
                     this.farTile(worker, plan, far);
                  } catch (LinkageError broken) {
                     // The rings go on without it.
                     this.horizonOff = true;
                     this.plan = null;
                     throw broken;
                  }

                  continue;
               }
            }

            int index = plan.next.getAndIncrement();
            if (index >= plan.jobs.size()) {
               // Not the whole while when the plan is only being put in another order (turn).
               for (int i = 0; i < 10 && this.plan == plan && !this.spied.waiting(); i++) {
                  Thread.sleep(50L);
               }

               continue;
            }

            this.state = VoxyProgress.State.RUNNING;
            this.why = "";
            Job job = plan.jobs.get(index);
            long key = key(job.stride, job.tx, job.tz);
            // Nor one being made now, for the spyglass or by a thread still on the plan before.
            boolean finer = job.stride > 1 && job.stride <= 16 && this.finerDone(job.stride, job.tx * VoxyWriter.TILE, job.tz * VoxyWriter.TILE);
            if (!finer && !this.isDone(job.stride, job.tx, job.tz) && this.running.add(key)) {
               VoxyWriter writer = this.writer;
               try {
                  writer.writtenOf.set(this.made[madeOf(job.stride)]);
                  this.run(worker, job);
                  this.done.add(key);
               } finally {
                  this.running.remove(key);
                  if (writer != null) {
                     writer.writtenOf.remove();
                  }
               }

               this.dirty = true;
            }

            plan.done[job.ring].add(job.chunks);
            this.covered.add(job.chunks);
         } catch (InterruptedException interrupted) {
            return;
         } catch (java.util.concurrent.CancellationException closing) {
            return;
         } catch (RuntimeException | LinkageError failure) {
            // A LinkageError (a mod's class missing or changed) too: uncaught it ended the thread, one after the other all of them.
            if (failure instanceof RuntimeException || !this.linkageLogged) {
               this.linkageLogged |= failure instanceof LinkageError;
               WorldgenAccelerator.LOG.warn("WGA Voxy LOD generator: a tile failed", failure);
            }

            try {
               Thread.sleep(1_000L);
            } catch (InterruptedException interrupted) {
               return;
            }
         }
      }
   }

   // ---- the spyglass ----

   /** The tiles in the spyglass's view not made yet, its middle first. */
   private record Spied(List<Job> jobs, AtomicInteger next) {
      boolean waiting() {
         return this.next.get() < this.jobs.size();
      }
   }

   private static final Spied NO_TILES = new Spied(List.of(), new AtomicInteger());
   /** Blocks out to which the spyglass's land is made in full detail: further a block is smaller than a pixel even in it. */
   private static final double SPIED_FULL = 12_000.0;
   /** The stride of what is further: voxels of 2 blocks (voxyCoarseFar). */
   private static final int SPIED_FAR = 32;
   /** At most this many tiles at a time: the view is looked over again every second. */
   private static final int SPIED_MOST = 400;
   /** Looked over again when turned by more than a third of a degree (its cosine). */
   private static final double SPIED_TURN = Math.cos(Math.toRadians(0.33));
   /** No ring's. */
   private static final int SPIED_RING = -2;
   private volatile Spied spied = NO_TILES;
   /** The eye and direction last looked from, null when no spyglass is up (the scheduler's, as the next three). */
   private double[] spiedFrom;
   private long spiedAt;
   private long spiedSince;
   private double spiedDistance;
   private final LongAdder spiedMade = new LongAdder();
   private volatile long spiedFirst;

   /** The player of this game while zoomed in without a spyglass (a zoom mod), else null: set by the client. */
   public static volatile java.util.UUID zooming;

   /** voxySpyglass: what the player with a spyglass up (or zoomed in) sees put before everything else. */
   private void spyglass() {
      VoxyWriter writer = this.writer;
      ServerPlayer player = null;
      if (on() && Config.VOXY_SPYGLASS.get() && writer != null && this.plan != null && !this.broken) {
         for (ServerPlayer one : this.server.getPlayerList().getPlayers()) {
            if (one.level() == this.level && (one.isScoping() || one.getUUID().equals(zooming))) {
               player = one;
               break;
            }
         }
      }

      CoarseSections.Engine engine = player == null ? null : writer.target.coarse();
      if (engine == null) {
         this.spyglassDown();
         return;
      }

      net.minecraft.world.phys.Vec3 look = player.getLookAngle();
      double[] from = {player.getX(), player.getEyeY(), player.getZ(), look.x, look.y, look.z};
      long now = System.nanoTime();
      double[] before = this.spiedFrom;
      if (before == null) {
         this.spiedSince = now;
         this.spiedFirst = 0L;
         this.spiedMade.reset();
         this.spiedDistance = 0.0;
      } else {
         double dx = from[0] - before[0];
         double dy = from[1] - before[1];
         double dz = from[2] - before[2];
         boolean same = dx * dx + dy * dy + dz * dz < 256.0 && from[3] * before[3] + from[4] * before[4] + from[5] * before[5] > SPIED_TURN;
         if (same && now - this.spiedAt < 1_000_000_000L) {
            return;
         }
      }

      this.spiedFrom = from;
      List<Spyglass.Hit> hits = Spyglass.look(engine, from[0], from[1], from[2], from[3], from[4], from[5], writer.minY, writer.minY + writer.height,
         VoxyHorizon.sections() * 512.0);
      this.spiedAt = System.nanoTime();
      List<Job> jobs = new ArrayList<>();
      Set<Long> seen = new java.util.HashSet<>();
      for (Spyglass.Hit hit : hits) {
         int stride = hit.distance() <= SPIED_FULL ? 1 : SPIED_FAR;
         int unit = unit(stride);
         int tx = Math.floorDiv(hit.x() >> 4, unit);
         int tz = Math.floorDiv(hit.z() >> 4, unit);
         if (jobs.size() < SPIED_MOST && seen.add(key(stride, tx, tz)) && !this.isDone(stride, tx, tz)) {
            jobs.add(new Job(SPIED_RING, stride, tx, tz, 0L, unit * unit, 0.0));
         }
      }

      if (this.spiedDistance == 0.0 && !hits.isEmpty()) {
         this.spiedDistance = hits.get(0).distance();
      }

      this.spied = jobs.isEmpty() ? NO_TILES : new Spied(jobs, new AtomicInteger());
   }

   private void spyglassDown() {
      if (this.spiedFrom == null) {
         return;
      }

      this.spiedFrom = null;
      this.spied = NO_TILES;
      long made = this.spiedMade.sum();
      if (made > 0L) {
         WorldgenAccelerator.LOG.info(LevelLogger.ALWAYS, "WGA Voxy LOD generator: spyglass: {} tiles made in {} s, the first after {} s; looked {} blocks far at first", made,
            String.format(Locale.ROOT, "%.1f", (System.nanoTime() - this.spiedSince) / 1.0e9),
            String.format(Locale.ROOT, "%.1f", (this.spiedFirst - this.spiedSince) / 1.0e9), Math.round(this.spiedDistance));
      }
   }

   /** Makes the next tile the spyglass waits for: false when there is none. */
   private boolean spiedTile(LodBuilder.Worker worker) {
      Spied spied = this.spied;
      while (spied.waiting() && !VoxyHorizon.early()) {
         int index = spied.next.getAndIncrement();
         if (index >= spied.jobs.size()) {
            return false;
         }

         Job job = spied.jobs.get(index);
         long key = key(job.stride, job.tx, job.tz);
         if (this.isDone(job.stride, job.tx, job.tz) || !this.running.add(key)) {
            continue;
         }

         try {
            // A coarser tile being made there would write over it: at the next look, a second later.
            if (this.coarserRunning(job)) {
               continue;
            }

            this.run(worker, job);
            this.done.add(key);
            this.dirty = true;
         } finally {
            this.running.remove(key);
         }

         this.spiedMade.increment();
         if (this.spiedFirst == 0L) {
            this.spiedFirst = System.nanoTime();
         }

         return true;
      }

      return false;
   }

   /** Whether a tile of a coarser stride (the horizon's too) that has some of this one's chunks is being made. */
   private boolean coarserRunning(Job job) {
      int unit = unit(job.stride);
      for (int stride = job.stride * 2; stride <= HORIZON; stride *= 2) {
         int other = unit(stride);
         for (int tx = Math.floorDiv(job.tx * unit, other); tx <= Math.floorDiv((job.tx + 1) * unit - 1, other); tx++) {
            for (int tz = Math.floorDiv(job.tz * unit, other); tz <= Math.floorDiv((job.tz + 1) * unit - 1, other); tz++) {
               if (this.running.contains(key(stride, tx, tz))) {
                  return true;
               }
            }
         }
      }

      return false;
   }

   private void run(LodBuilder.Worker worker, Job job) {
      RegionHeaders regions = new RegionHeaders(this.regionDir);
      this.writeAgain(job, regions);
      boolean far = job.stride > 16;
      // The saved chunks' statuses, read together (each read goes through the storage thread).
      int unit = VoxyWriter.unit(job.stride);
      Map<Long, java.util.concurrent.CompletableFuture<Boolean>> saved = new HashMap<>();
      // voxyPregen, near tiles: the saved chunks read whole (their status from the same read), the finished ones written as
      // they are.
      boolean pregen = !far && RealChunks.on();
      Map<Long, java.util.concurrent.CompletableFuture<RealChunks.Saved>> reads = new HashMap<>();
      for (int x = job.tx * unit; x < (job.tx + 1) * unit; x++) {
         for (int z = job.tz * unit; z < (job.tz + 1) * unit; z++) {
            if (regions.exists(x, z) && !this.level.getChunkSource().hasChunk(x, z)) {
               long key = com.wgaccel.platform.Mc.key(x, z);
               if (pregen) {
                  java.util.concurrent.CompletableFuture<RealChunks.Saved> read = RealChunks.read(this.level, x, z);
                  reads.put(key, read);
                  saved.put(key, read.thenApply(RealChunks.Saved::full));
               } else {
                  saved.put(key, com.wgaccel.platform.Mc.savedFull(this.level, x, z));
               }
            }
         }
      }

      Plan plan = this.plan;
      int vwg = this.vwgRadius;
      Plan current = this.plan;
      boolean lastRing = current != null && job.ring == current.last();
      it.unimi.dsi.fastutil.longs.LongOpenHashSet real = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
      if (!reads.isEmpty()) {
         // Finished and never sent to a player (a pregenerated map; legacy worlds too: Voxy never saw these): written as
         // they are. Not over the chunks VWG makes, nor over finer near tiles (none: these are the near tiles).
         List<RealChunk> chunks = new ArrayList<>();
         for (Map.Entry<Long, java.util.concurrent.CompletableFuture<RealChunks.Saved>> entry : reads.entrySet()) {
            long key = entry.getKey();
            int x = net.minecraft.world.level.ChunkPos.getX(key);
            int z = net.minecraft.world.level.ChunkPos.getZ(key);
            if (plan != null && inVwg(plan.centres, vwg, x, z) || this.received(key)) {
               continue;
            }

            RealChunks.Saved read = entry.getValue().join();
            if (read.chunk() != null) {
               chunks.add(read.chunk());
               real.add(key);
            }
         }

         this.writer.realChunks(chunks, RealChunks.surfaceOnly());
         if (!real.isEmpty()) {
            synchronized (this.savedReal) {
               this.savedReal.addAll(real);
            }

            this.dirty = true;
         }
      }

      LodBuilder.clearCpuUsed();
      this.writer.tile(worker, job.tx, job.tz, job.stride, lastRing, (x, z) -> {
         if (plan != null && inVwg(plan.centres, vwg, x, z) || real.contains(com.wgaccel.platform.Mc.key(x, z))) {
            return false;
         }

         // Sent to a player: Voxy takes it from the real chunk. Loaded or saved finished but never sent (the ring the server
         // finishes past the view distance, the spawn area made before anyone joined): Voxy never gets it, written here.
         // A chunk saved at an earlier step (around finished chunks: structure starts reach 8 chunks out) never is either.
         if (this.received(com.wgaccel.platform.Mc.key(x, z))) {
            return false;
         }

         // A world from before the sent chunks were kept (or no send seen yet): loaded or saved finished counts as Voxy's.
         boolean old = this.legacy || !sendsSeen;
         if (this.level.getChunkSource().hasChunk(x, z)) {
            if (old) {
               return false;
            }
         } else if (old) {
            java.util.concurrent.CompletableFuture<Boolean> full = saved.get(com.wgaccel.platform.Mc.key(x, z));
            if (full != null && full.join()) {
               return false;
            }
         }

         // A far tile leaves the chunks of finer tiles (near ones, finer far rings') alone.
         return !far || !this.finerDone(job.stride, x, z);
      });
      if (LodBuilder.cpuUsed() && this.cpuTiles.add(key(job.stride, job.tx, job.tz))) {
         this.dirty = true;
      }
   }

   /**
    * After a reset, the tile's chunks Voxy had taken itself ({@link #redo}) written from the saved chunks, whatever the
    * ring and voxyPregen. One that is not saved finished is left to the tile.
    */
   private void writeAgain(Job job, RegionHeaders regions) {
      int unit = VoxyWriter.unit(job.stride);
      List<Long> keys = new ArrayList<>();
      synchronized (this.received) {
         if (this.redo.isEmpty()) {
            return;
         }

         for (int x = job.tx * unit; x < (job.tx + 1) * unit; x++) {
            for (int z = job.tz * unit; z < (job.tz + 1) * unit; z++) {
               long key = com.wgaccel.platform.Mc.key(x, z);
               if (this.redo.contains(key)) {
                  keys.add(key);
               }
            }
         }
      }

      for (int from = 0; from < keys.size() && !this.stopping(); from += REDO_BATCH) {
         List<Long> batch = keys.subList(from, Math.min(keys.size(), from + REDO_BATCH));
         Map<Long, java.util.concurrent.CompletableFuture<RealChunks.Saved>> reads = new HashMap<>();
         for (long key : batch) {
            int x = net.minecraft.world.level.ChunkPos.getX(key);
            int z = net.minecraft.world.level.ChunkPos.getZ(key);
            if (regions.exists(x, z)) {
               reads.put(key, RealChunks.read(this.level, x, z));
            }
         }

         List<RealChunk> chunks = new ArrayList<>();
         List<Long> kept = new ArrayList<>();
         for (Map.Entry<Long, java.util.concurrent.CompletableFuture<RealChunks.Saved>> read : reads.entrySet()) {
            RealChunks.Saved saved = read.getValue().join();
            if (saved.chunk() != null) {
               chunks.add(saved.chunk());
               kept.add(read.getKey());
            }
         }

         this.writer.realChunks(chunks, RealChunks.surfaceOnly());
         synchronized (this.received) {
            for (long key : batch) {
               this.redo.remove(key);
            }

            for (long key : kept) {
               this.ingested.add(key);
            }
         }

         this.dirty = true;
      }
   }

   // ---- the LOD view ----

   /** The LOD view's reach in chunks from a player: the outermost ring's radius (0: no plan, not running). */
   public static int viewRadius() {
      VoxyAuto auto = instance;
      Plan plan = auto == null ? null : auto.plan;
      if (plan == null || plan.last() < 0) {
         return 0;
      }

      return Math.max(plan.radii[plan.last()], auto.vwgRadius);
   }

   /**
    * The LOD view's codes ({@link LodView}) of the size x size chunks from (ox, oz), row by row (codes[(z - oz) * size + x
    * - ox]), painted in the order things reach Voxy: far tiles fine to coarse (outer rings, written later, over inner ones),
    * near tiles coarse to fine (far tiles leave them alone), then Voxy World Gen V2's area, the saved chunks written as
    * they are, and the chunks sent to a player. False when the generator is not running.
    */
   public static boolean paintView(int ox, int oz, int size, byte[] codes) {
      VoxyAuto auto = instance;
      if (auto == null) {
         return false;
      }

      if (auto.savedUnknown && RealChunks.on()) {
         auto.findSaved(ox, oz, size);
      }

      java.util.Arrays.fill(codes, 0, size * size, (byte)0);
      for (int stride = 32; stride <= 256; stride <<= 1) {
         auto.paintTiles(stride, ox, oz, size, codes);
      }

      for (int i = NEAR_STRIDES.length - 1; i >= 0; i--) {
         auto.paintTiles(NEAR_STRIDES[i], ox, oz, size, codes);
      }

      Plan plan = auto.plan;
      int vwg = auto.vwgRadius;
      if (plan != null && vwg > 0) {
         long r2 = (long)vwg * vwg;
         for (int[] c : plan.centres) {
            for (int z = Math.max(oz, c[1] - vwg); z <= Math.min(oz + size - 1, c[1] + vwg); z++) {
               for (int x = Math.max(ox, c[0] - vwg); x <= Math.min(ox + size - 1, c[0] + vwg); x++) {
                  long dx = x - c[0];
                  long dz = z - c[1];
                  if (dx * dx + dz * dz <= r2) {
                     codes[(z - oz) * size + x - ox] = (byte)LodView.VWG;
                  }
               }
            }
         }
      }

      long[] saved;
      synchronized (auto.savedReal) {
         saved = auto.savedReal.toLongArray();
      }

      paintChunks(saved, LodView.SAVED, ox, oz, size, codes);
      long[] sent;
      long[] taken;
      synchronized (auto.received) {
         sent = auto.received.toLongArray();
         taken = auto.ingested.toLongArray();
      }

      paintChunks(taken, LodView.REAL, ox, oz, size, codes);
      paintChunks(sent, LodView.REAL, ox, oz, size, codes);
      return true;
   }

   /**
    * An older file's saved chunks written as they are, worked out for the near tiles done in the view: a chunk saved
    * finished and never sent. Read through the storage thread, each chunk once.
    */
   private void findSaved(int ox, int oz, int size) {
      RegionHeaders regions = new RegionHeaders(this.regionDir);
      Map<Long, java.util.concurrent.CompletableFuture<Boolean>> reads = new HashMap<>();
      for (int stride : NEAR_STRIDES) {
         for (int tz = Math.floorDiv(oz, VoxyWriter.TILE); tz <= Math.floorDiv(oz + size - 1, VoxyWriter.TILE); tz++) {
            for (int tx = Math.floorDiv(ox, VoxyWriter.TILE); tx <= Math.floorDiv(ox + size - 1, VoxyWriter.TILE); tx++) {
               if (!this.done.contains(key(stride, tx, tz))) {
                  continue;
               }

               for (int z = tz * VoxyWriter.TILE; z < (tz + 1) * VoxyWriter.TILE; z++) {
                  for (int x = tx * VoxyWriter.TILE; x < (tx + 1) * VoxyWriter.TILE; x++) {
                     long key = com.wgaccel.platform.Mc.key(x, z);
                     synchronized (this.savedReal) {
                        if (!this.savedChecked.add(key)) {
                           continue;
                        }
                     }

                     if (!this.received(key) && regions.exists(x, z)) {
                        reads.put(key, com.wgaccel.platform.Mc.savedFull(this.level, x, z));
                     }
                  }
               }
            }
         }
      }

      int found = 0;
      for (Map.Entry<Long, java.util.concurrent.CompletableFuture<Boolean>> read : reads.entrySet()) {
         if (Boolean.TRUE.equals(read.getValue().join())) {
            synchronized (this.savedReal) {
               this.savedReal.add(read.getKey().longValue());
            }

            found++;
         }
      }

      if (found > 0) {
         this.dirty = true;
      }
   }

   private void paintTiles(int stride, int ox, int oz, int size, byte[] codes) {
      int unit = VoxyWriter.unit(stride);
      int code = LodView.strideCode(stride);
      for (int tz = Math.floorDiv(oz, unit); tz <= Math.floorDiv(oz + size - 1, unit); tz++) {
         for (int tx = Math.floorDiv(ox, unit); tx <= Math.floorDiv(ox + size - 1, unit); tx++) {
            long key = key(stride, tx, tz);
            if (!this.done.contains(key)) {
               continue;
            }

            byte value = (byte)(code | (this.cpuTiles.contains(key) ? LodView.CPU : 0));
            int x0 = Math.max(ox, tx * unit);
            int x1 = Math.min(ox + size, (tx + 1) * unit);
            for (int z = Math.max(oz, tz * unit); z < Math.min(oz + size, (tz + 1) * unit); z++) {
               java.util.Arrays.fill(codes, (z - oz) * size + x0 - ox, (z - oz) * size + x1 - ox, value);
            }
         }
      }
   }

   private static void paintChunks(long[] keys, int code, int ox, int oz, int size, byte[] codes) {
      for (long key : keys) {
         int x = net.minecraft.world.level.ChunkPos.getX(key) - ox;
         int z = net.minecraft.world.level.ChunkPos.getZ(key) - oz;
         if (x >= 0 && z >= 0 && x < size && z < size) {
            codes[z * size + x] = (byte)code;
         }
      }
   }

   /**
    * Chunk (x, z) is in a tile of a finer stride, done or being written. The finer far rings' too (until 0.74.14 only strides
    * of 16 and under: the 512 ring's tiles over the 192 ring's edge wrote its chunks again, coarser).
    */
   private boolean finerDone(int stride, int x, int z) {
      for (int finer = 1; finer < stride; finer *= 2) {
         int unit = unit(finer);
         long key = key(finer, Math.floorDiv(x, unit), Math.floorDiv(z, unit));
         if (this.running.contains(key) || this.done.contains(key)) {
            return true;
         }
      }

      return false;
   }

   /** Done at this stride, or (near tiles) at a finer one on the same grid. */
   private boolean isDone(int stride, int tx, int tz) {
      if (stride > 16) {
         return this.done.contains(key(stride, tx, tz));
      }

      for (int s : NEAR_STRIDES) {
         if (s <= stride && this.done.contains(key(s, tx, tz))) {
            return true;
         }
      }

      return false;
   }

   private static long key(int stride, int tx, int tz) {
      return (long)Integer.numberOfTrailingZeros(stride) << 56 | ((long)tx & 0xFFFFFFFL) << 28 | (long)tz & 0xFFFFFFFL;
   }

   // ---- the tiles done, in the world folder ----

   private void load() {
      // No file: a new world (a minute of game time or less) keeps the sent chunks from the start; an older one is legacy.
      this.legacy = this.level.getGameTime() > 1200L;
      if (!Files.exists(this.doneFile)) {
         this.dirty = true;
         return;
      }

      try (DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(Files.newInputStream(this.doneFile)))) {
         int magic = in.readInt();
         int version = in.readInt();
         if (magic != MAGIC || version != 1 && version != 2) {
            return;
         }

         // Version 1 (before 0.70.5) kept no sent chunks: legacy.
         this.legacy = version == 1 || in.readBoolean();
         int count = in.readInt();
         for (int i = 0; i < count; i++) {
            this.done.add(in.readLong());
         }

         if (version >= 2) {
            int sent = in.readInt();
            synchronized (this.received) {
               for (int i = 0; i < sent; i++) {
                  this.received.add(in.readLong());
               }
            }
         }

         int mark = 0;
         try {
            mark = in.readInt();
         } catch (java.io.EOFException none) {
            // Written before the LOD view's part.
         }

         if (mark == VIEW_MARK) {
            int saved = in.readInt();
            synchronized (this.savedReal) {
               for (int i = 0; i < saved; i++) {
                  this.savedReal.add(in.readLong());
               }
            }

            int cpu = in.readInt();
            for (int i = 0; i < cpu; i++) {
               this.cpuTiles.add(in.readLong());
            }

            int next = 0;
            try {
               next = in.readInt();
            } catch (java.io.EOFException none) {
               // Written before the chunks Voxy took itself were kept.
            }

            if (next == INGEST_MARK) {
               synchronized (this.received) {
                  int taken = in.readInt();
                  for (int i = 0; i < taken; i++) {
                     this.ingested.add(in.readLong());
                  }

                  int again = in.readInt();
                  for (int i = 0; i < again; i++) {
                     this.redo.add(in.readLong());
                  }
               }
            }
         } else {
            this.savedUnknown = true;
         }

         if (this.legacy) {
            WorldgenAccelerator.LOG.info("WGA Voxy LOD generator: a world from before the sent chunks were kept: its loaded and saved"
               + " chunks count as Voxy's (a chunk finished but never sent stays a hole; /wgaccel lod voxy reset fills those)");
         }
      } catch (IOException failure) {
         WorldgenAccelerator.LOG.warn("WGA Voxy LOD generator: {} could not be read; its tiles will be made again", this.doneFile, failure);
         this.done.clear();
      }
   }

   private synchronized void save() {
      if (!this.dirty) {
         return;
      }

      this.dirty = false;
      try {
         Files.createDirectories(this.doneFile.getParent());
         Path temp = this.doneFile.resolveSibling(FILE + ".tmp");
         List<Long> keys = new ArrayList<>(this.done);
         long[] sent;
         long[] taken;
         long[] again;
         synchronized (this.received) {
            sent = this.received.toLongArray();
            taken = this.ingested.toLongArray();
            again = this.redo.toLongArray();
         }

         long[] saved;
         synchronized (this.savedReal) {
            saved = this.savedReal.toLongArray();
         }

         List<Long> cpu = new ArrayList<>(this.cpuTiles);
         try (DataOutputStream out = new DataOutputStream(new java.io.BufferedOutputStream(Files.newOutputStream(temp)))) {
            out.writeInt(MAGIC);
            out.writeInt(2);
            out.writeBoolean(this.legacy);
            out.writeInt(keys.size());
            for (long key : keys) {
               out.writeLong(key);
            }

            out.writeInt(sent.length);
            for (long key : sent) {
               out.writeLong(key);
            }

            out.writeInt(VIEW_MARK);
            out.writeInt(saved.length);
            for (long key : saved) {
               out.writeLong(key);
            }

            out.writeInt(cpu.size());
            for (long key : cpu) {
               out.writeLong(key);
            }

            out.writeInt(INGEST_MARK);
            out.writeInt(taken.length);
            for (long key : taken) {
               out.writeLong(key);
            }

            out.writeInt(again.length);
            for (long key : again) {
               out.writeLong(key);
            }
         }

         Files.move(temp, this.doneFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
      } catch (IOException failure) {
         WorldgenAccelerator.LOG.warn("WGA Voxy LOD generator: {} could not be written", this.doneFile, failure);
      }
   }
}
