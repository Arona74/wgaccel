package com.wgaccel.gen;

import com.wgaccel.Config;
import com.wgaccel.LevelLogger;
import com.wgaccel.WorldgenAccelerator;
import com.wgaccel.platform.LodNet;
import com.wgaccel.platform.Mc;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.core.Holder;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * PROTOTYPE: Voxy LODs sent by a dedicated server to its players' games over wgaccel's own channel ({@link LodNet},
 * {@link LodWire}), for a server without Voxy Server Side (config voxyServerLods). The client asks for tiles ring by ring
 * ({@link com.wgaccel.client.RemoteLodClient}); each is made here as the singleplayer generator makes it ({@link
 * VoxyWriter} from the GPU columns, into a target that records the sections) and sent in deflated parts. Overworld only.
 */
public final class RemoteLods {
   private static volatile RemoteLods instance;

   /** A client's tile request. */
   private record Job(UUID player, int id, int stride, int tx, int tz, int cx, int cz, int inner, int radius, int skip, long[] wanted) {
   }

   /** Where this thread's sections go while it makes a job's tile. */
   private static final class Sink {
      Job job;
      final List<LodWire.Section> sections = new ArrayList<>();
      int chunks;
      /** voxyPregen: the sections being written now are a saved chunk's (sent as REAL_PART), and those waiting in sections. */
      boolean real;
      boolean partReal;
   }

   private final MinecraftServer server;
   private final ServerLevel level;
   private final Recorder target;
   private final VoxyWriter writer;
   /** The requests, one queue per player taken in turn (one player's new area does not hold the others up). */
   private final Turns queue = new Turns();
   /** The rings at the start (sent in the welcome; every request is checked against them). */
   private final List<int[]> rings;
   private final String ringsText;
   /** voxyServerPlayerKBps and voxyServerTotalKBps: what was sent, against each cap. */
   private final Map<UUID, Bucket> sentTo = new ConcurrentHashMap<>();
   private final Bucket sentAll = new Bucket();
   /** Requests refused (not one of the rings, away from the player, or over the player's queue). */
   private final LongAdder refused = new LongAdder();
   private final Map<UUID, Boolean> refusalLogged = new ConcurrentHashMap<>();
   /** Why the threads wait now ("" none): the server busy. */
   private volatile String held = "";
   /** A request's ring centre may be this many chunks from the player (the game plans again 32 chunks out, then moves on). */
   private static final int CENTRE_SLACK = 64;
   /** The game's own chunks around the player (its render distance) are at most this many chunks out. */
   private static final int MAX_SKIP = 64;
   private final List<Thread> workers = new CopyOnWriteArrayList<>();
   /**
    * voxyPregen: the overworld's region files and how many chunks each holds, read at the start and by {@code /wgaccel
    * serverlods index} (sent in the welcome: the games ask again for their GPU-only chunks where a count changed).
    */
   private volatile it.unimi.dsi.fastutil.longs.Long2IntMap regions = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
   private final java.nio.file.Path regionDir;
   /** Chunks sent as they are saved (voxyPregen). */
   private final LongAdder realChunks = new LongAdder();
   private final AtomicInteger ready = new AtomicInteger();
   private volatile boolean stopped;
   /** Threads meant to work (OP command /wgaccel serverlods threads); the ones past it wait. */
   private volatile int wanted;
   /** Paused by an OP (/wgaccel serverlods pause): requests wait in the queue. */
   private volatile boolean paused;
   private final long startedAt = System.nanoTime();
   private final java.util.concurrent.atomic.AtomicLong lastChunks = new java.util.concurrent.atomic.AtomicLong();
   private volatile long lastAt = System.nanoTime();
   private volatile double recentRate;
   private final LongAdder tiles = new LongAdder();
   private final LongAdder chunks = new LongAdder();
   private final LongAdder bytes = new LongAdder();
   private final LongAdder failed = new LongAdder();
   private final Map<UUID, Boolean> players = new ConcurrentHashMap<>();
   /** Chunks sent by stride. */
   private final Map<Integer, LongAdder> byStride = new java.util.concurrent.ConcurrentSkipListMap<>();
   /** Far tiles sent as their samples only (no features on them): the game makes their chunks. */
   private final LongAdder sampleTiles = new LongAdder();
   /** The outermost ring's radius (its tiles are the last ring's: the features at FAR leave them out). */
   private final int lastRadius;

   private RemoteLods(MinecraftServer server) {
      this.server = server;
      this.level = server.overworld();
      this.target = new Recorder();
      this.writer = new VoxyWriter(this.level, this.target, "server LODs");
      this.regionDir = RegionHeaders.folder(this.level);
      this.ringsText = String.join(",", Config.VOXY_SERVER_RINGS.get());
      this.rings = VoxyAuto.rings(this.ringsText);
      int last = 0;
      for (int[] ring : this.rings) {
         last = Math.max(last, ring[0]);
      }

      this.lastRadius = last;
   }

   /**
    * One queue of requests per player, taken in turn: each take is the next player's oldest request. A player's queue holds
    * at most a cap of them (more are refused).
    */
   private static final class Turns {
      private final Map<UUID, java.util.ArrayDeque<Job>> byPlayer = new java.util.HashMap<>();
      private final java.util.ArrayDeque<UUID> order = new java.util.ArrayDeque<>();
      private int size;

      synchronized boolean add(Job job, int cap) {
         java.util.ArrayDeque<Job> own = this.byPlayer.get(job.player);
         if (own == null) {
            own = new java.util.ArrayDeque<>();
            this.byPlayer.put(job.player, own);
            this.order.add(job.player);
         }

         if (own.size() >= cap) {
            return false;
         }

         own.add(job);
         this.size++;
         this.notify();
         return true;
      }

      synchronized Job poll(long millis) throws InterruptedException {
         long end = System.nanoTime() + millis * 1_000_000L;
         while (this.size == 0) {
            long left = (end - System.nanoTime()) / 1_000_000L;
            if (left <= 0) {
               return null;
            }

            this.wait(left);
         }

         UUID player = this.order.poll();
         java.util.ArrayDeque<Job> own = this.byPlayer.get(player);
         Job job = own.poll();
         this.size--;
         if (own.isEmpty()) {
            this.byPlayer.remove(player);
         } else {
            this.order.add(player);
         }

         return job;
      }

      synchronized void forget(UUID player) {
         java.util.ArrayDeque<Job> own = this.byPlayer.remove(player);
         if (own != null) {
            this.size -= own.size();
            this.order.remove(player);
         }
      }

      synchronized int size() {
         return this.size;
      }

      synchronized int of(UUID player) {
         java.util.ArrayDeque<Job> own = this.byPlayer.get(player);
         return own == null ? 0 : own.size();
      }
   }

   /**
    * What was sent against a cap (KB a second): a byte budget filled at the cap's rate (up to a second of it) and taken by
    * each message; in debt, the sender waits until it is paid back.
    */
   private static final class Bucket {
      private double budget;
      private long last = System.nanoTime();

      /** A message of n bytes taken at the cap (0: none); how long to wait first (ns). */
      synchronized long take(int n, int kbps) {
         long now = System.nanoTime();
         if (kbps <= 0) {
            this.budget = 0;
            this.last = now;
            return 0;
         }

         double rate = kbps * 1024.0;
         this.budget = Math.min(rate, this.budget + (now - this.last) / 1.0e9 * rate);
         this.last = now;
         this.budget -= n;
         return this.budget >= 0 ? 0 : (long)(-this.budget / rate * 1.0e9);
      }
   }

   /** A player's queue cap: four times what the game asks for at once (twice the threads, at least 16). */
   private int queueCap() {
      return 4 * Math.max(16, 2 * this.wanted);
   }

   /**
    * Why a request is refused, or null: its ring must be one of ours (stride, radius and inner radius as the welcome sent
    * them), its centre near the player, its skip radius a render distance, its tile on the ring.
    */
   private String check(ServerPlayer player, int stride, int tx, int tz, int cx, int cz, int inner, int radius, int skip) {
      int ring = -1;
      for (int r = 0; r < this.rings.size(); r++) {
         if (this.rings.get(r)[0] == radius && this.rings.get(r)[1] == stride && inner == (r == 0 ? 0 : this.rings.get(r - 1)[0])) {
            ring = r;
            break;
         }
      }

      if (ring < 0) {
         return "a ring this server does not send (" + radius + ":" + stride + ", inner " + inner + ")";
      }

      int px = player.getBlockX() >> 4;
      int pz = player.getBlockZ() >> 4;
      if (Math.abs(cx - px) > CENTRE_SLACK || Math.abs(cz - pz) > CENTRE_SLACK) {
         return "a ring around " + cx + ", " + cz + ", away from the player (" + px + ", " + pz + ")";
      }

      if (skip < 0 || skip > MAX_SKIP) {
         return "a skip radius of " + skip;
      }

      int unit = VoxyWriter.unit(stride);
      long x0 = (long)tx * unit;
      long z0 = (long)tz * unit;
      if (x0 + unit - 1 < cx - radius || x0 > cx + radius || z0 + unit - 1 < cz - radius || z0 > cz + radius) {
         return "a tile off its ring (" + tx + ", " + tz + ")";
      }

      return null;
   }

   /** From the server's start: on a dedicated server with voxyServerLods, the channel registered and no VSS. */
   public static void start(MinecraftServer server) {
      if (!Config.VOXY_SERVER_LODS.get() || !server.isDedicatedServer() || !LodNet.serverSide()) {
         return;
      }

      if (com.wgaccel.platform.Platform.get().isModLoaded("lss")) {
         WorldgenAccelerator.LOG.info("WGA server LODs (prototype): off, Voxy Server Side is installed (voxyForVss serves its LODs)");
         return;
      }

      RemoteLods lods = new RemoteLods(server);
      instance = lods;
      Config.VoxyPerformance chosen = Config.VOXY_PERFORMANCE.get();
      Config.VoxyPerformance performance = chosen == Config.VoxyPerformance.DYNAMIC ? Config.VoxyPerformance.HIGH : chosen;
      int configured = Config.VOXY_THREADS.get();
      int threads = configured > 0 ? configured : performance.threads(Runtime.getRuntime().availableProcessors());
      lods.threads(threads);

      Thread indexing = new Thread(() -> lods.index(), "WGA server LODs index");
      indexing.setDaemon(true);
      indexing.start();
      Thread report = new Thread(lods::report, "WGA server LODs report");
      report.setDaemon(true);
      report.start();
      WorldgenAccelerator.LOG.info(LevelLogger.ALWAYS, "WGA server LODs (prototype): on, rings {}, {} threads; players with wgaccel and Voxy get"
         + " Voxy LODs from this server", String.join(", ", Config.VOXY_SERVER_RINGS.get()), threads);
   }

   /** From the server's stop. */
   public static void stop() {
      RemoteLods lods = instance;
      instance = null;
      if (lods == null) {
         return;
      }

      lods.stopped = true;
      lods.writer.close();
      for (Thread worker : lods.workers) {
         try {
            worker.join(5_000L);
         } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return;
         }
      }
   }

   /** A message from a player's game (the loader's receiver; any thread). */
   public static void receive(ServerPlayer player, byte[] data) {
      RemoteLods lods = instance;
      try {
         DataInputStream in = LodWire.reader(data);
         byte kind = in.readByte();
         if (kind == LodWire.HELLO) {
            int version = in.readInt();
            String why = lods == null ? "voxyServerLods is off on this server (or VSS serves the LODs)"
               : version != LodWire.VERSION ? "another version of the LOD channel (" + version + ", the server's " + LodWire.VERSION + ")"
               : lods.ready.get() == 0 ? "the server's GPU is not ready" : null;
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = LodWire.writer(bytes, why == null ? LodWire.WELCOME : LodWire.REFUSED);
            if (why == null) {
               out.writeInt(LodWire.VERSION);
               out.writeUTF(lods.ringsText);
               out.writeInt(Mc.minY(lods.level));
               out.writeInt(lods.level.getHeight());
               out.writeInt(lods.wanted);
               LodWire.writeRegions(out, lods.regions);
               lods.players.put(player.getUUID(), Boolean.TRUE);
            } else {
               out.writeUTF(why);
            }

            out.flush();
            LodNet.send(player, bytes.toByteArray());
         } else if (kind == LodWire.TILE && lods != null && lods.players.containsKey(player.getUUID())) {
            int id = in.readInt();
            int stride = in.readInt();
            int tx = in.readInt();
            int tz = in.readInt();
            int cx = in.readInt();
            int cz = in.readInt();
            int inner = in.readInt();
            int radius = in.readInt();
            int skip = in.readInt();
            int words = in.readInt();
            int unit = VoxyWriter.unit(stride);
            if (stride < 1 || stride > 256 || Integer.bitCount(stride) != 1 || words < 0 || words > (unit * unit + 63) / 64) {
               return;
            }

            long[] wanted = new long[words];
            for (int i = 0; i < words; i++) {
               wanted[i] = in.readLong();
            }

            String why = lods.check(player, stride, tx, tz, cx, cz, inner, radius, skip);
            Job job = new Job(player.getUUID(), id, stride, tx, tz, cx, cz, inner, radius, skip, wanted);
            if (why == null && !lods.queue.add(job, lods.queueCap())) {
               why = "over its queue (" + lods.queueCap() + " tiles waiting)";
            }

            if (why != null) {
               lods.refuse(player, id, why);
            }
         }
      } catch (IOException | RuntimeException bad) {
         WorldgenAccelerator.LOG.debug("WGA server LODs: a bad message from {}", player.getName().getString(), bad);
      }
   }

   /** A request refused: answered as not done (the game asks for it again later, or never); logged once a player. */
   private void refuse(ServerPlayer player, int id, String why) {
      this.refused.increment();
      if (this.refusalLogged.putIfAbsent(player.getUUID(), Boolean.TRUE) == null) {
         WorldgenAccelerator.LOG.warn("WGA server LODs: a request from {} refused: {} (said once a player)", player.getName().getString(), why);
      }

      try {
         ByteArrayOutputStream bytes = new ByteArrayOutputStream();
         DataOutputStream out = LodWire.writer(bytes, LodWire.DONE);
         out.writeInt(id);
         out.writeInt(0);
         out.writeBoolean(false);
         out.flush();
         LodNet.send(player, bytes.toByteArray());
      } catch (IOException impossible) {
         // In memory.
      }
   }

   /** The threads working set to n (1-64): more started when needed; the ones past n wait. */
   public synchronized void threads(int n) {
      this.wanted = Math.max(1, Math.min(64, n));
      Config.VoxyPerformance chosen = Config.VOXY_PERFORMANCE.get();
      Config.VoxyPerformance performance = chosen == Config.VoxyPerformance.DYNAMIC ? Config.VoxyPerformance.HIGH : chosen;
      while (this.workers.size() < this.wanted) {
         int index = this.workers.size();
         Thread worker = new Thread(() -> this.work(index), "WGA server LODs " + index);
         worker.setDaemon(true);
         worker.setPriority(performance.priority);
         worker.start();
         this.workers.add(worker);
      }
   }

   /**
    * voxyPregen: the region files counted again (their headers only); when any count changed, the players are sent the
    * new counts (REGIONS). Returns a line for the log and the OP command.
    */
   public String index() {
      long start = System.nanoTime();
      it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap counted = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
      long chunks = 0;
      java.util.regex.Pattern name = java.util.regex.Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mca");
      if (java.nio.file.Files.isDirectory(this.regionDir)) {
         try (java.util.stream.Stream<java.nio.file.Path> files = java.nio.file.Files.list(this.regionDir)) {
            for (java.nio.file.Path file : (Iterable<java.nio.file.Path>)files::iterator) {
               java.util.regex.Matcher match = name.matcher(file.getFileName().toString());
               if (!match.matches()) {
                  continue;
               }

               int count = RegionHeaders.count(file);
               if (count > 0) {
                  counted.put((long)Integer.parseInt(match.group(1)) << 32 | Integer.parseInt(match.group(2)) & 0xFFFFFFFFL, count);
                  chunks += count;
               }
            }
         } catch (IOException | RuntimeException failure) {
            WorldgenAccelerator.LOG.warn("WGA server LODs: the region files in {} could not be listed", this.regionDir, failure);
         }
      }

      boolean changed = !counted.equals(this.regions);
      this.regions = counted;
      String line = String.format(Locale.ROOT, "%,d region files hold %,d saved chunks (read in %d ms)%s", counted.size(), chunks,
         (System.nanoTime() - start) / 1_000_000L, !RealChunks.on() ? "; voxyPregen is OFF: they are sent from the GPU columns"
            : changed && !this.players.isEmpty() ? "; changed: the players' games ask again for the chunks they have from the GPU there" : "");
      WorldgenAccelerator.LOG.info(LevelLogger.ALWAYS, "WGA server LODs: " + line);
      if (changed) {
         try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = LodWire.writer(bytes, LodWire.REGIONS);
            LodWire.writeRegions(out, counted);
            out.flush();
            byte[] message = bytes.toByteArray();
            this.server.execute(() -> {
               for (UUID player : this.players.keySet()) {
                  ServerPlayer target = this.server.getPlayerList().getPlayer(player);
                  if (target != null) {
                     LodNet.send(target, message);
                  }
               }
            });
         } catch (IOException impossible) {
            // In memory.
         }
      }

      return line;
   }

   /** The running instance, or null (not on, or not a dedicated server). */
   public static RemoteLods get() {
      return instance;
   }

   public void paused(boolean value) {
      this.paused = value;
   }

   public boolean paused() {
      return this.paused;
   }

   public int threads() {
      return this.wanted;
   }

   /** One line for the OP command: what is sent and how fast. */
   public String status() {
      long now = System.nanoTime();
      long chunksNow = this.chunks.sum();
      double seconds = (now - this.lastAt) / 1.0e9;
      if (seconds >= 1.0) {
         this.recentRate = (chunksNow - this.lastChunks.getAndSet(chunksNow)) / seconds;
         this.lastAt = now;
      }

      int playerCap = Config.VOXY_SERVER_PLAYER_KBPS.get();
      int totalCap = Config.VOXY_SERVER_TOTAL_KBPS.get();
      return String.format(Locale.ROOT, "%s, %d threads; %,d tiles, %,d chunks sent (%,d as saved; %.1f MB, %.1f KB a chunk), %.0f chunks/s lately; %d waiting;"
         + " %d players; caps %s a player, %s in all; %,d requests refused; up %s", this.paused ? "PAUSED" : this.held.isEmpty() ? "running" : this.held,
         this.wanted, this.tiles.sum(), chunksNow, this.realChunks.sum(), this.bytes.sum() / 1048576.0, chunksNow == 0 ? 0.0 : this.bytes.sum() / 1024.0 / chunksNow,
         this.recentRate, this.queue.size(), this.players.size(), playerCap > 0 ? playerCap + " KB/s" : "none", totalCap > 0 ? totalCap + " KB/s" : "none",
         this.refused.sum(), VoxyProgress.duration((now - this.startedAt) / 1_000_000_000L));
   }

   private boolean stopping() {
      return this.stopped || !this.server.isRunning();
   }

   private void work(int index) {
      LodBuilder.Worker worker = null;
      Sink sink = new Sink();
      this.target.sink.set(sink);
      while (!this.stopping()) {
         try {
            if (worker == null) {
               worker = this.writer.worker(this::stopping);
               if (worker == null) {
                  Thread.sleep(5_000L);
                  continue;
               }

               this.ready.incrementAndGet();
            }

            if (this.paused || index >= this.wanted) {
               Thread.sleep(250L);
               continue;
            }

            // voxyPauseAboveMspt: the game first (the average over 100 ticks, or the last 20 when they are worse).
            int limit = Config.VOXY_PAUSE_ABOVE_MSPT.get();
            double mspt = Math.max(this.server.getAverageTickTimeNanos() / 1.0e6, VoxyAuto.recentMspt(this.server));
            if (limit > 0 && mspt > limit) {
               this.held = String.format(Locale.ROOT, "server busy: %.0f ms a tick (voxyPauseAboveMspt %d)", mspt, limit);
               Thread.sleep(250L);
               continue;
            }

            this.held = "";

            Job job = this.queue.poll(500L);
            if (job == null) {
               continue;
            }

            if (this.server.getPlayerList().getPlayer(job.player) == null) {
               this.forget(job.player);
               continue;
            }

            sink.job = job;
            sink.sections.clear();
            sink.chunks = 0;
            boolean ok = true;
            boolean lastRing = job.radius >= this.lastRadius;
            int unit = VoxyWriter.unit(job.stride);
            // In the ring, and one the game has not at this detail yet (its bits).
            VoxyWriter.ChunkTest test = (x, z) -> {
               int d = Math.max(Math.abs(x - job.cx), Math.abs(z - job.cz));
               return d > job.inner && d <= job.radius && !LodWire.real(x - job.cx, z - job.cz, job.skip) && LodWire.wanted(job.wanted, unit, job.tx, job.tz, x, z);
            };
            try {
               if (job.stride > 16) {
                  // Its 64 samples sent and what the features put on each chunk (trees...): the game makes the chunks from them
                  // (a few KB a tile, not ~2 KB a chunk).
                  VoxyWriter.Samples samples = this.writer.farSamples(worker, job.tx, job.tz, job.stride, lastRing, test);
                  if (samples != null) {
                     sink.chunks = samples.chunks;
                     for (byte[] message : LodWire.samples(job.id, job.tx, job.tz, job.stride, Config.VOXY_HEIGHT_DITHER.get().ordinal(),
                        Config.VOXY_STEP_SIDES.get(), samples, this.target.names)) {
                        this.send(job.player, message);
                     }
                     this.sampleTiles.increment();
                  }
               } else {
                  // voxyPregen: the chunks the server has saved finished sent as they are; the rest from the GPU columns.
                  it.unimi.dsi.fastutil.longs.LongSet real = this.realChunks(job, unit, test, sink);
                  this.writer.tile(worker, job.tx, job.tz, job.stride, lastRing, real.isEmpty() ? test
                     : (x, z) -> !real.contains(Mc.key(x, z)) && test.write(x, z));
                  this.flush(sink);
               }
            } catch (IOException failure) {
               ok = false;
               this.failed.increment();
               WorldgenAccelerator.LOG.warn("WGA server LODs: a tile's samples could not be packed", failure);
            } catch (RuntimeException failure) {
               ok = false;
               this.failed.increment();
               WorldgenAccelerator.LOG.warn("WGA server LODs: a tile failed", failure);
            }

            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = LodWire.writer(bytes, LodWire.DONE);
            out.writeInt(job.id);
            out.writeInt(sink.chunks);
            out.writeBoolean(ok);
            out.flush();
            this.send(job.player, bytes.toByteArray());
            this.tiles.increment();
            this.chunks.add(sink.chunks);
            this.byStride.computeIfAbsent(job.stride, key -> new LongAdder()).add(sink.chunks);
         } catch (InterruptedException interrupted) {
            return;
         } catch (java.util.concurrent.CancellationException closing) {
            return;
         } catch (IOException | RuntimeException failure) {
            WorldgenAccelerator.LOG.warn("WGA server LODs: a tile could not be sent", failure);
         }
      }
   }

   /**
    * voxyPregen: the tile's wanted chunks that the server has saved finished, read and written as they are (REAL_PARTs).
    * Returns them (the GPU columns leave them out).
    */
   private it.unimi.dsi.fastutil.longs.LongSet realChunks(Job job, int unit, VoxyWriter.ChunkTest test, Sink sink) {
      it.unimi.dsi.fastutil.longs.LongOpenHashSet real = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
      if (!RealChunks.on()) {
         return real;
      }

      RegionHeaders headers = new RegionHeaders(this.regionDir);
      List<java.util.concurrent.CompletableFuture<RealChunks.Saved>> reads = new ArrayList<>();
      for (int x = job.tx * unit; x < (job.tx + 1) * unit; x++) {
         for (int z = job.tz * unit; z < (job.tz + 1) * unit; z++) {
            if (headers.exists(x, z) && test.write(x, z)) {
               reads.add(RealChunks.read(this.level, x, z));
            }
         }
      }

      List<RealChunk> chunks = new ArrayList<>();
      for (java.util.concurrent.CompletableFuture<RealChunks.Saved> read : reads) {
         RealChunk chunk = read.join().chunk();
         if (chunk != null) {
            chunks.add(chunk);
            real.add(Mc.key(chunk.x, chunk.z));
         }
      }

      if (!chunks.isEmpty()) {
         sink.real = true;
         try {
            this.writer.realChunks(chunks, RealChunks.surfaceOnly());
            this.flush(sink);
         } finally {
            sink.real = false;
         }

         this.realChunks.add(chunks.size());
      }

      return real;
   }

   /** A player gone: their requests and caps dropped. */
   private void forget(UUID player) {
      this.players.remove(player);
      this.queue.forget(player);
      this.sentTo.remove(player);
      this.refusalLogged.remove(player);
   }

   /** The sink's sections sent as one PART (none when empty). */
   private void flush(Sink sink) {
      if (sink.sections.isEmpty()) {
         return;
      }

      try {
         byte[] part = LodWire.part(sink.partReal ? LodWire.REAL_PART : LodWire.PART, sink.job.id, sink.sections, this.target.names);
         sink.sections.clear();
         this.send(sink.job.player, part);
      } catch (IOException failure) {
         sink.sections.clear();
         throw new IllegalStateException("a LOD part", failure);
      }
   }

   private void send(UUID player, byte[] data) {
      // The caps: this thread waits until the player's (and everyone's) budget has room, so a capped player costs no more work.
      long wait = Math.max(this.sentTo.computeIfAbsent(player, key -> new Bucket()).take(data.length, Config.VOXY_SERVER_PLAYER_KBPS.get()),
         this.sentAll.take(data.length, Config.VOXY_SERVER_TOTAL_KBPS.get()));
      if (wait > 0) {
         try {
            Thread.sleep(wait / 1_000_000L, (int)(wait % 1_000_000L));
         } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new java.util.concurrent.CancellationException("stopping");
         }
      }

      this.bytes.add(data.length);
      this.server.execute(() -> {
         ServerPlayer target = this.server.getPlayerList().getPlayer(player);
         if (target != null) {
            LodNet.send(target, data);
         }
      });
   }

   private void report() {
      long lastTiles = 0;
      while (!this.stopping()) {
         try {
            Thread.sleep(60_000L);
         } catch (InterruptedException interrupted) {
            return;
         }

         long tilesNow = this.tiles.sum();
         if (tilesNow != lastTiles) {
            lastTiles = tilesNow;
            WorldgenAccelerator.LOG.info(LevelLogger.ALWAYS, String.format(Locale.ROOT, "WGA server LODs: %,d tiles (%,d as samples), %,d chunks sent (%,d as saved), %,.1f MB, %,.2f KB a chunk; %,d failed;"
               + " %d waiting; %d players; %,d requests refused; chunks by stride %s; trees and features on %,d chunks: %,.1f MB sent"
               + " (raw %,.1f MB of tree blocks, %,.1f MB of changed columns)%s", tilesNow, this.sampleTiles.sum(), this.chunks.sum(),
               this.realChunks.sum(), this.bytes.sum() / 1048576.0, this.chunks.sum() == 0 ? 0.0 : this.bytes.sum() / 1024.0 / this.chunks.sum(), this.failed.sum(),
               this.queue.size(), this.players.size(), this.refused.sum(), this.byStride, LodWire.OVERLAY_CHUNKS.sum(),
               LodWire.OVERLAY_SENT_BYTES.sum() / 1048576.0, LodWire.OVERLAY_TREE_BYTES.sum() / 1048576.0,
               LodWire.OVERLAY_COLUMN_BYTES.sum() / 1048576.0, this.held.isEmpty() ? "" : "; " + this.held));
         }
      }
   }

   /**
    * The target the writer writes into: each section recorded (Minecraft's block state ids, our own biome ids named once
    * each) into the thread's sink, sent in parts of {@link LodWire#SECTIONS_PER_PART}.
    */
   private final class Recorder implements LodTarget {
      /** Voxy's biome bits (VoxyAccess.id). */
      private static final int MAX_BIOMES = 512;
      final ThreadLocal<Sink> sink = new ThreadLocal<>();
      final Map<Holder<Biome>, Integer> biomeIds = new ConcurrentHashMap<>();
      final Map<Integer, String> names = new ConcurrentHashMap<>();

      @Override
      public int block(BlockState state) {
         return state.isAir() ? 0 : Block.BLOCK_STATE_REGISTRY.getId(state);
      }

      @Override
      public int biome(Holder<Biome> biome) {
         Integer id = this.biomeIds.get(biome);
         if (id != null) {
            return id;
         }

         synchronized (this) {
            id = this.biomeIds.get(biome);
            if (id == null) {
               id = this.names.size() < MAX_BIOMES ? this.names.size() : 0;
               if (id == this.names.size()) {
                  this.names.put(id, biome.unwrapKey().map(Mc::id).orElse("minecraft:plains"));
               }

               this.biomeIds.put(biome, id);
            }

            return id;
         }
      }

      @Override
      public Object section(int x, int y, int z) {
         return new long[4096];
      }

      @Override
      public long[] data(Object section) {
         return (long[])section;
      }

      @Override
      public void insert(Object section, int x, int y, int z, int nonAir) {
         Sink sink = this.sink.get();
         if (sink == null || sink.job == null) {
            return;
         }

         if (!sink.sections.isEmpty() && sink.partReal != sink.real) {
            // A part is one kind only.
            RemoteLods.this.flush(sink);
         }

         sink.partReal = sink.real;
         sink.sections.add(new LodWire.Section(x, y, z, nonAir, ((long[])section).clone()));
         if (sink.sections.size() >= LodWire.SECTIONS_PER_PART) {
            RemoteLods.this.flush(sink);
         }
      }

      @Override
      public void chunkDone(int x, int z, boolean rough) {
         Sink sink = this.sink.get();
         if (sink != null) {
            sink.chunks++;
         }
      }
   }
}
