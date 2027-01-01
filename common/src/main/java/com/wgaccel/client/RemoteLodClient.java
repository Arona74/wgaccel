package com.wgaccel.client;

import com.wgaccel.Config;
import com.wgaccel.WorldgenAccelerator;
import com.wgaccel.gen.LodWire;
import com.wgaccel.gen.VoxyAccess;
import com.wgaccel.gen.VoxyAuto;
import com.wgaccel.gen.VoxyProgress;
import com.wgaccel.gen.VoxyWriter;
import com.wgaccel.platform.LodNet;
import com.wgaccel.platform.Mc;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * PROTOTYPE: the game's side of the server's Voxy LODs ({@link com.wgaccel.gen.RemoteLods}). On joining a server (not
 * singleplayer: the generator there makes them), with Voxy installed and voxyFromServer on, says hello; when the server
 * welcomes it, asks for the tiles of the server's rings around the player, nearest ring first, a few at a time, and
 * writes the sections that come back into Voxy's world for the level. The progress goes to the Voxy LOD panel ({@link
 * VoxyProgress}, source "server"). Which chunks are done (and at what detail) is kept in Voxy's own folder for the
 * server's world ({@link #STORE}): the next session asks only for the rest, and deleting Voxy's world deletes it too.
 */
public final class RemoteLodClient {
   /** Tiles asked for at once: twice the server's threads (sent in its welcome), so none of them waits for the next ask. */
   private static volatile int inFlight = 6;
   /** Parts not yet written into Voxy above which no more tiles are asked for (memory). */
   private static final int MAX_BACKLOG = 256;
   /** Threads writing into Voxy (as the singleplayer generator's two). */
   private static final int WRITERS = 4;
   private static final java.util.concurrent.atomic.AtomicInteger backlog = new java.util.concurrent.atomic.AtomicInteger();
   /** Each asked tile's stride, for its parts (they can be written after the tile is answered). */
   private static final Map<Integer, Integer> strideOf = new ConcurrentHashMap<>();
   /** Each asked tile's ring test (stride, centre x, z, inner, radius, skip), for its samples (written after the answer too). */
   private static final Map<Integer, int[]> testOf = new ConcurrentHashMap<>();
   /** Each far tile's overlays (its OVERLAYS, ids already ours), until its SAMPLES (the same writer thread, after them). */
   private static final Map<Integer, List<VoxyWriter.Overlay>> overlaysOf = new ConcurrentHashMap<>();
   /** The server's level height (its welcome), for the chunks made from samples. */
   private static int minY = -64;
   private static int height = 384;
   /** Makes the far tiles sent as samples into Voxy (the singleplayer generator's own code), made with the target. */
   private static volatile VoxyWriter farWriter;
   /** The plan is made again around the player once they are this many chunks from its centre. */
   private static final int REPLAN = 32;

   /** One tile of a ring. */
   private record Job(int ring, int stride, int tx, int tz, int inner, int radius, long distance, int chunks) {
   }

   private static volatile boolean welcomed;
   private static volatile String refused = "";
   private static List<int[]> rings = List.of();
   private static List<Job> jobs = List.of();
   private static int next;
   private static int centreX;
   private static int centreZ;
   private static int skip;
   private static long[] totals = new long[0];
   private static LongAdder[] done = new LongAdder[0];
   private static final Map<Integer, Job> asked = new ConcurrentHashMap<>();
   private static final AtomicLong ids = new AtomicLong();
   private static final LongAdder chunksDone = new LongAdder();
   private static final LongAdder sections = new LongAdder();
   private static final LongAdder bytes = new LongAdder();
   /** One thread per writer: a tile's parts all go to the same one (id % WRITERS), which keeps their sections held. */
   private static volatile ExecutorService[] writers;
   /** Each writer's held Voxy world sections (its thread only), the last used kept: see Pins. */
   private static volatile Pins[] pins;
   /** Voxy world sections held per writer (a level-0 one is 256 KB: 128 of them at most 32 MB a writer). */
   private static final int HELD = 128;

   /**
    * A writer's Voxy world sections held while it writes (as VoxyWriter.pin: no acquire and release per section, and none of
    * Voxy 0.2.16's free-while-dirty race), the HELD last used kept across parts (the coarse levels are shared by many
    * chunks), the oldest let go first; all let go when the writer stops.
    */
   private static final class Pins {
      final VoxyAccess.Target into;
      final java.util.LinkedHashMap<Long, Object> held = new java.util.LinkedHashMap<>(1024, 0.75f, true);

      Pins(VoxyAccess.Target into) {
         this.into = into;
      }

      void pin(int lvl, int x, int y, int z) {
         long key = (long)lvl << 60 | ((long)x & 0xFFFFFL) << 40 | ((long)y & 0xFFFL) << 28 | (long)z & 0xFFFFFL;
         if (this.held.get(key) != null) {
            return;
         }

         Object section = this.into.pin(lvl, x, y, z);
         if (section != null) {
            this.held.put(key, section);
            if (this.held.size() > HELD) {
               java.util.Iterator<Object> eldest = this.held.values().iterator();
               this.into.unpin(eldest.next());
               eldest.remove();
            }
         }
      }

      void releaseAll() {
         for (Object section : this.held.values()) {
            this.into.unpin(section);
         }

         this.held.clear();
      }
   }
   private static VoxyAccess.Target target;
   private static final Map<String, Integer> biomeIds = new ConcurrentHashMap<>();
   /** A chunk the game has for real (within the render distance when a plan was made): never written over. */
   private static final int REAL = 0;
   /**
    * A chunk the server sent as it has it saved (voxyPregen, REAL_PART): finer than any GPU stride (never written over by
    * one, never asked for again), under the game's own (REAL: a saved chunk is not written over the live one).
    */
   private static final int PREGEN = -1;
   /**
    * Each chunk's finest stride this session (REAL for the game's own): what is done is kept per chunk, not per tile (a
    * tile on a ring's edge has only its chunks in the ring at that detail; after the player moves, a new plan asks again
    * for the chunks that are still coarser than their new ring), and a coarser tile's sections are not written over a
    * finer chunk. Absent: nothing yet.
    */
   private static final it.unimi.dsi.fastutil.longs.Long2IntMap finest = it.unimi.dsi.fastutil.longs.Long2IntMaps.synchronize(
      new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap());
   static {
      finest.defaultReturnValue(Integer.MAX_VALUE);
   }

   /** Each chunk's finest stride kept between sessions, in Voxy's folder for the world (VoxyAccess.folder). */
   private static final String STORE = "wgaccel-server-lods.bin";
   private static final int STORE_MAGIC = 0x57474C44;
   private static final int STORE_FORMAT = 2;
   /**
    * The server's region files and their chunk counts as last seen (kept in the store, format 2): where the server's
    * count differs, the chunks had from the GPU columns there are asked for again (the server sends the saved ones as
    * they are). Guarded by finest.
    */
   private static final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap regionsSeen = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
   /** The server's counts (WELCOME, REGIONS) not yet compared with regionsSeen (once the store is read), or null. */
   private static volatile it.unimi.dsi.fastutil.longs.Long2IntMap serverRegions;
   /** The plan is made again at the next tick (chunks dropped from finest). */
   private static volatile boolean replan;
   private static final long SAVE_NANOS = 60_000_000_000L;
   /** This session's file (null: none, or not looked for yet: storeTried). */
   private static volatile java.nio.file.Path store;
   private static boolean storeTried;
   /** A chunk's finest changed since the last save. */
   private static volatile boolean dirty;
   private static long lastSave;
   private static final java.util.concurrent.atomic.AtomicBoolean saving = new java.util.concurrent.atomic.AtomicBoolean();
   /**
    * The saves, one after the other (the last taken is the last written); its thread not a daemon (a save on leaving is
    * finished when the game closes), gone after 5 s with nothing to do.
    */
   private static final ExecutorService SAVER = new java.util.concurrent.ThreadPoolExecutor(0, 1, 5, java.util.concurrent.TimeUnit.SECONDS,
      new java.util.concurrent.LinkedBlockingQueue<>(), runnable -> new Thread(runnable, "WGA LODs from the server: save"));

   private static long lastLog;
   private static long lastPublish;
   private static long lastChunks;
   private static double rate;
   /** Each ring's own rate, and its chunks when last looked at (a new plan starts them again). */
   private static double[] ringRates = new double[0];
   private static long[] ringLast = new long[0];
   private static LongAdder[] ringFrom;

   private RemoteLodClient() {
   }

   /** A real chunk Voxy took from the game (VoxyClientIngest): kept as REAL, never asked for as a LOD again. */
   public static void real(int x, int z) {
      if (finest.put(Mc.key(x, z), REAL) != REAL) {
         dirty = true;
      }
   }

   /** Joined a world: on a server, hello. */
   public static synchronized void onJoin() {
      reset();
      Minecraft minecraft = Minecraft.getInstance();
      if (!Config.VOXY_FROM_SERVER.get() || minecraft.getSingleplayerServer() != null || VoxyAccess.get() == null) {
         return;
      }

      try {
         ByteArrayOutputStream out = new ByteArrayOutputStream();
         DataOutputStream data = LodWire.writer(out, LodWire.HELLO);
         data.writeInt(LodWire.VERSION);
         data.flush();
         LodNet.sendToServer(out.toByteArray());
      } catch (IOException impossible) {
         // In memory.
      }
   }

   /** Left the world. */
   public static synchronized void onLeave() {
      VoxyClientIngest.onLeave();
      reset();
   }

   private static void reset() {
      welcomed = false;
      refused = "";
      jobs = List.of();
      rings = List.of();
      next = 0;
      asked.clear();
      strideOf.clear();
      testOf.clear();
      overlaysOf.clear();
      farWriter = null;
      backlog.set(0);
      biomeIds.clear();
      save(true);
      store = null;
      storeTried = false;
      dirty = false;
      lastSave = 0;
      finest.clear();
      synchronized (finest) {
         regionsSeen.clear();
      }

      serverRegions = null;
      replan = false;
      lastLog = 0;
      chunksDone.reset();
      sections.reset();
      bytes.reset();
      rate = 0;
      lastChunks = 0;
      totals = new long[0];
      done = new LongAdder[0];
      centreX = 0;
      centreZ = 0;
      ExecutorService[] old = writers;
      Pins[] oldPins = pins;
      writers = null;
      pins = null;
      VoxyAccess.Target oldTarget = target;
      target = null;
      if (old != null) {
         // Parts still queued are dropped; the held sections and Voxy's world given back once the writers have stopped.
         for (ExecutorService writer : old) {
            writer.shutdownNow();
         }

         Thread release = new Thread(() -> {
            try {
               for (ExecutorService writer : old) {
                  writer.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS);
               }
            } catch (InterruptedException ignored) {
               // Released anyway.
            }

            if (oldPins != null) {
               for (Pins held : oldPins) {
                  if (held != null) {
                     held.releaseAll();
                  }
               }
            }

            if (oldTarget != null) {
               oldTarget.release();
            }
         }, "WGA LODs from the server: release");
         release.setDaemon(true);
         release.start();
      } else if (oldTarget != null) {
         oldTarget.release();
      }

      if (VoxyProgress.current() != null && "server".equals(VoxyProgress.current().source())) {
         VoxyProgress.publish(null);
      }
   }

   /** A message from the server (the loader's receiver, the game's thread). */
   public static void receive(byte[] data) {
      bytes.add(data.length);
      try {
         DataInputStream in = LodWire.reader(data);
         byte kind = in.readByte();
         switch (kind) {
            case LodWire.WELCOME -> welcome(in);
            case LodWire.REFUSED -> {
               refused = in.readUTF();
               WorldgenAccelerator.LOG.info("WGA LODs from the server: not sent ({})", refused);
            }
            case LodWire.PART, LodWire.REAL_PART -> {
               int id = in.readInt();
               boolean saved = kind == LodWire.REAL_PART;
               ExecutorService[] all = writers;
               if (all != null) {
                  int slot = Math.floorMod(id, all.length);
                  backlog.incrementAndGet();
                  all[slot].execute(() -> {
                     try {
                        write(id, slot, in, saved);
                     } finally {
                        backlog.decrementAndGet();
                     }
                  });
               }
            }
            case LodWire.OVERLAYS -> {
               int id = in.readInt();
               ExecutorService[] all = writers;
               if (all != null && testOf.containsKey(id)) {
                  backlog.incrementAndGet();
                  // The same writer as the tile's SAMPLES (id % WRITERS), which runs after it.
                  all[Math.floorMod(id, all.length)].execute(() -> {
                     try {
                        readOverlays(id, in);
                     } finally {
                        backlog.decrementAndGet();
                     }
                  });
               }
            }
            case LodWire.SAMPLES -> {
               int id = in.readInt();
               // Taken here: the tile's DONE comes after its SAMPLES and lets go of what is left.
               int[] test = testOf.remove(id);
               ExecutorService[] all = writers;
               if (all == null || test == null) {
                  overlaysOf.remove(id);
               } else {
                  backlog.incrementAndGet();
                  all[Math.floorMod(id, all.length)].execute(() -> {
                     try {
                        writeSamples(id, test, in);
                     } finally {
                        backlog.decrementAndGet();
                     }
                  });
               }
            }
            case LodWire.REGIONS -> serverRegions = LodWire.readRegions(in);
            case LodWire.DONE -> {
               int id = in.readInt();
               int chunks = in.readInt();
               boolean ok = in.readBoolean();
               // Answered: the next tile can be asked for while its parts are still being written.
               tileDone(id, chunks, ok);
            }
            default -> {
            }
         }
      } catch (IOException | RuntimeException bad) {
         WorldgenAccelerator.LOG.warn("WGA LODs from the server: a bad message", bad);
      }
   }

   private static synchronized void welcome(DataInputStream in) throws IOException {
      int version = in.readInt();
      String text = in.readUTF();
      if (version != LodWire.VERSION) {
         return;
      }

      rings = VoxyAuto.rings(text);
      minY = in.readInt();
      height = in.readInt();
      int serverThreads = in.available() >= 4 ? in.readInt() : 3;
      inFlight = Math.max(16, 2 * serverThreads);
      if (in.available() >= 4) {
         serverRegions = LodWire.readRegions(in);
      }
      ExecutorService[] made = new ExecutorService[WRITERS];
      for (int i = 0; i < WRITERS; i++) {
         String name = "WGA LODs from the server " + i;
         made[i] = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, name);
            thread.setDaemon(true);
            return thread;
         });
      }

      pins = new Pins[WRITERS];
      writers = made;
      welcomed = true;
      WorldgenAccelerator.LOG.info("WGA LODs from the server: on, rings {}; {} tiles asked at once (the server's {} threads)", text, inFlight, serverThreads);
   }

   /** The game's tick: the plan kept around the player, tiles asked for, the progress published. */
   public static synchronized void tick() {
      Minecraft minecraft = Minecraft.getInstance();
      VoxyClientIngest.tick();
      ZoomWatch.tick(minecraft);
      if (!welcomed || minecraft.player == null || minecraft.level == null || !minecraft.level.dimension().equals(net.minecraft.world.level.Level.OVERWORLD)) {
         return;
      }

      if (!storeTried) {
         storeTried = true;
         load(minecraft);
      }

      if (serverRegions != null) {
         regionsChanged(serverRegions);
         serverRegions = null;
      }

      int px = minecraft.player.getBlockX() >> 4;
      int pz = minecraft.player.getBlockZ() >> 4;
      if (replan || jobs.isEmpty() && totals.length == 0 || Math.max(Math.abs(px - centreX), Math.abs(pz - centreZ)) > REPLAN) {
         replan = false;
         plan(px, pz, minecraft.options.getEffectiveRenderDistance());
      }

      while (asked.size() < inFlight && backlog.get() < MAX_BACKLOG && next < jobs.size()) {
         Job job = jobs.get(next++);
         // The tile's chunks wanted now (others done since the plan are left out); none: done already.
         long[] wanted = wanted(job);
         if (wanted == null) {
            if (job.ring < done.length) {
               done[job.ring].add(job.chunks);
            }

            continue;
         }

         int id = (int)ids.incrementAndGet();
         try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            DataOutputStream data = LodWire.writer(out, LodWire.TILE);
            data.writeInt(id);
            data.writeInt(job.stride);
            data.writeInt(job.tx);
            data.writeInt(job.tz);
            data.writeInt(centreX);
            data.writeInt(centreZ);
            data.writeInt(job.inner);
            data.writeInt(job.radius);
            data.writeInt(skip);
            data.writeInt(wanted.length);
            for (long word : wanted) {
               data.writeLong(word);
            }

            data.flush();
            if (!LodNet.sendToServer(out.toByteArray())) {
               next--;
               break;
            }

            asked.put(id, job);
            strideOf.put(id, job.stride);
            testOf.put(id, new int[] {job.stride, centreX, centreZ, job.inner, job.radius, skip});
         } catch (IOException impossible) {
            // In memory.
         }
      }

      long now = System.nanoTime();
      if (now - lastPublish >= 1_000_000_000L) {
         double seconds = lastPublish == 0 ? 1.0 : (now - lastPublish) / 1.0e9;
         long chunksNow = chunksDone.sum();
         rate = rate * 0.6 + 0.4 * (chunksNow - lastChunks) / seconds;
         lastChunks = chunksNow;
         lastPublish = now;
         if (ringRates.length != done.length) {
            ringRates = new double[done.length];
            ringLast = new long[done.length];
         }

         for (int r = 0; r < done.length; r++) {
            long ringNow = done[r] == null ? 0L : done[r].sum();
            if (ringFrom == done) {
               ringRates[r] = ringRates[r] * 0.6 + 0.4 * (ringNow - ringLast[r]) / seconds;
            }

            ringLast[r] = ringNow;
         }

         ringFrom = done;
         publish();
      }

      if (dirty && now - lastSave >= SAVE_NANOS) {
         lastSave = now;
         save(false);
      }

      if (now - lastLog >= 60_000_000_000L) {
         lastLog = now;
         StringBuilder line = new StringBuilder();
         for (int r = 0; r < rings.size() && r < totals.length; r++) {
            line.append(r == 0 ? "" : ", ").append(rings.get(r)[0]).append(':').append(rings.get(r)[1]).append(' ')
               .append(String.format(java.util.Locale.ROOT, "%,d / %,d chunks", Math.min(done[r].sum(), totals[r]), totals[r]));
         }

         WorldgenAccelerator.LOG.info(com.wgaccel.LevelLogger.ALWAYS, String.format(java.util.Locale.ROOT,
            "WGA LODs from the server: %s; %,d sections written, %.1f MB received, %.0f chunks/s; %d tiles asked, %d parts waiting to be"
               + " written; plan centre %d, %d", line, sectionsWritten(), bytes.sum() / 1048576.0, rate, asked.size(), backlog.get(), centreX, centreZ));
      }
   }

   /**
    * The server's region counts against the ones seen last: where one differs (a pregeneration, new places saved), the
    * near chunks had from the GPU columns there are forgotten, so the plan asks for them again (the server sends the saved
    * ones as they are, the rest from the GPU again).
    */
   private static void regionsChanged(it.unimi.dsi.fastutil.longs.Long2IntMap server) {
      int forgotten = 0;
      int changedRegions = 0;
      synchronized (finest) {
         it.unimi.dsi.fastutil.longs.LongOpenHashSet changed = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
         for (it.unimi.dsi.fastutil.longs.Long2IntMap.Entry entry : server.long2IntEntrySet()) {
            if (regionsSeen.get(entry.getLongKey()) != entry.getIntValue()) {
               changed.add(entry.getLongKey());
            }
         }

         if (changed.isEmpty()) {
            return;
         }

         changedRegions = changed.size();
         it.unimi.dsi.fastutil.objects.ObjectIterator<it.unimi.dsi.fastutil.longs.Long2IntMap.Entry> entries = finest.long2IntEntrySet().iterator();
         while (entries.hasNext()) {
            it.unimi.dsi.fastutil.longs.Long2IntMap.Entry entry = entries.next();
            long chunk = entry.getLongKey();
            // Near detail only (stride 16 and under): far rings stay GPU samples on the server, saved chunks or not.
            if (entry.getIntValue() > REAL && entry.getIntValue() <= 16
               && changed.contains(LodWire.region(net.minecraft.world.level.ChunkPos.getX(chunk), net.minecraft.world.level.ChunkPos.getZ(chunk)))) {
               entries.remove();
               forgotten++;
            }
         }

         for (long region : changed) {
            regionsSeen.put(region, server.get(region));
         }

         dirty = true;
      }

      replan = true;
      WorldgenAccelerator.LOG.info(com.wgaccel.LevelLogger.ALWAYS, String.format(java.util.Locale.ROOT,
         "WGA LODs from the server: %,d of the server's region files are new or changed; %,d chunks had from the GPU there asked for again",
         changedRegions, forgotten));
   }

   /** A tile's chunks in its ring and coarser here than its stride, as TILE bits (LodWire.wanted); null: none. */
   private static long[] wanted(Job job) {
      int unit = VoxyWriter.unit(job.stride);
      long[] bits = new long[(unit * unit + 63) / 64];
      boolean any = false;
      synchronized (finest) {
         for (int cx = job.tx * unit; cx < (job.tx + 1) * unit; cx++) {
            for (int cz = job.tz * unit; cz < (job.tz + 1) * unit; cz++) {
               int d = Math.max(Math.abs(cx - centreX), Math.abs(cz - centreZ));
               if (d <= job.radius && d > job.inner && !LodWire.real(cx - centreX, cz - centreZ, skip) && finest.get(Mc.key(cx, cz)) > job.stride) {
                  int i = (cx - job.tx * unit) * unit + (cz - job.tz * unit);
                  bits[i >> 6] |= 1L << (i & 63);
                  any = true;
               }
            }
         }
      }

      return any ? bits : null;
   }

   /**
    * The rings' tiles around (x, z), nearest ring first, nearest tile first; the chunks the server sends for real at this
    * view distance ({@link LodWire#real}) left to the game's own (marked REAL once Voxy took them, {@link #real}).
    */
   private static void plan(int x, int z, int viewDistance) {
      centreX = x;
      centreZ = z;
      skip = viewDistance;
      List<Job> made = new ArrayList<>();

      totals = new long[rings.size()];
      done = new LongAdder[rings.size()];
      int inner = 0;
      for (int r = 0; r < rings.size(); r++) {
         int radius = rings.get(r)[0];
         int stride = rings.get(r)[1];
         done[r] = new LongAdder();
         int unit = VoxyWriter.unit(stride);
         for (int tx = Math.floorDiv(x - radius, unit); tx <= Math.floorDiv(x + radius, unit); tx++) {
            for (int tz = Math.floorDiv(z - radius, unit); tz <= Math.floorDiv(z + radius, unit); tz++) {
               int chunks = 0;
               int needed = 0;
               for (int cx = tx * unit; cx < (tx + 1) * unit; cx++) {
                  for (int cz = tz * unit; cz < (tz + 1) * unit; cz++) {
                     int d = Math.max(Math.abs(cx - x), Math.abs(cz - z));
                     if (d <= radius && d > inner && !LodWire.real(cx - x, cz - z, viewDistance)) {
                        chunks++;
                        if (finest.get(Mc.key(cx, cz)) > stride) {
                           needed++;
                        }
                     }
                  }
               }

               if (chunks == 0) {
                  continue;
               }

               totals[r] += chunks;
               done[r].add(chunks - needed);
               if (needed == 0) {
                  // Every chunk of it in this ring as fine already.
                  continue;
               }

               long dx = tx * unit + unit / 2 - x;
               long dz = tz * unit + unit / 2 - z;
               made.add(new Job(r, stride, tx, tz, inner, radius, dx * dx + dz * dz, needed));
            }
         }

         inner = radius;
      }

      made.sort((a, b) -> a.ring != b.ring ? Integer.compare(a.ring, b.ring) : Long.compare(a.distance, b.distance));
      jobs = made;
      next = 0;
   }

   /** A tile's part written into Voxy (the writer thread). */
   private static void write(int id, int slot, DataInputStream in, boolean saved) {
      if (writers == null || Thread.currentThread().isInterrupted()) {
         // Left the server: dropped.
         return;
      }

      try {
         Minecraft minecraft = Minecraft.getInstance();
         VoxyAccess.Target into = voxy();
         if (into == null) {
            return;
         }

         int stride = saved ? PREGEN : strideOf.getOrDefault(id, 1);
         Registry<Biome> biomes = Mc.registry(minecraft.level.registryAccess(), Registries.BIOME);
         Object section = into.section(0, 0, 0);
         Pins[] allPins = pins;
         if (allPins == null) {
            return;
         }

         if (allPins[slot] == null && into.pins()) {
            allPins[slot] = new Pins(into);
         }

         Pins held = allPins[slot];
         int written = LodWire.readPart(in, (light, blockStateId, biome) -> {
            if (blockStateId == 0) {
               return VoxyAccess.air(light);
            }

            BlockState state = Block.BLOCK_STATE_REGISTRY.byId(blockStateId);
            if (state == null || state.isAir()) {
               return VoxyAccess.air(light);
            }

            return VoxyAccess.id(light, into.block(state), biomeId(into, biomes, biome));
         }, (x, y, z, nonAir, ids) -> {
            long chunk = Mc.key(x, z);
            synchronized (finest) {
               int had = finest.get(chunk);
               if (saved ? had == REAL : had < stride) {
                  // Finer detail there already (or the game's own chunk; a saved chunk only under the game's own).
                  return;
               }

               finest.put(chunk, stride);
               dirty = true;
            }

            if (held != null) {
               for (int lvl = 0; lvl <= 4; lvl++) {
                  held.pin(lvl, x >> (lvl + 1), y >> (lvl + 1), z >> (lvl + 1));
               }
            }

            System.arraycopy(ids, 0, into.data(section), 0, 4096);
            into.insert(section, x, y, z, nonAir);
         });
         sections.add(written);
      } catch (IOException | RuntimeException failure) {
         if (writers == null || Thread.currentThread().isInterrupted()) {
            return;
         }

         WorldgenAccelerator.LOG.warn("WGA LODs from the server: a part not written into Voxy", failure);
      }
   }

   /** The chunks done in earlier sessions (this server's world, Voxy's folder for it) read into finest. */
   private static void load(Minecraft minecraft) {
      VoxyAccess access = VoxyAccess.get();
      java.nio.file.Path folder = access == null || minecraft.level == null ? null : access.folder(minecraft.level);
      if (folder == null) {
         WorldgenAccelerator.LOG.info("WGA LODs from the server: Voxy's folder for this world not found; what is done is kept for this session only");
         return;
      }

      java.nio.file.Path file = folder.resolve(STORE);
      store = file;
      try {
         // The last session's save (rejoined quickly) written first.
         SAVER.submit(() -> {
         }).get(10, java.util.concurrent.TimeUnit.SECONDS);
      } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException ignored) {
         // Read as it is.
      } catch (InterruptedException interrupted) {
         Thread.currentThread().interrupt();
      }

      if (!java.nio.file.Files.isRegularFile(file)) {
         WorldgenAccelerator.LOG.info("WGA LODs from the server: nothing done yet for this world ({})", folder.getFileName());
         return;
      }

      int count = 0;
      long start = System.nanoTime();
      try (DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(new java.util.zip.InflaterInputStream(
         java.nio.file.Files.newInputStream(file)), 1 << 16))) {
         int format = in.readInt() == STORE_MAGIC ? in.readInt() : -1;
         if (format != 1 && format != STORE_FORMAT) {
            WorldgenAccelerator.LOG.info("WGA LODs from the server: {} is another format; asked for again", file);
            return;
         }

         int size = in.readInt();
         long[] chunks = new long[size];
         int[] strides = new int[size];
         for (int i = 0; i < size; i++) {
            chunks[i] = in.readLong();
            strides[i] = in.readShort();
         }

         // Put in by position, not in the file's order: that is the saved map's own slot order, and put back in that order
         // into a map still growing, open addressing piles them up (a minute and more on the game's thread for a million).
         it.unimi.dsi.fastutil.Arrays.quickSort(0, size, (a, b) -> Long.compare(chunks[a], chunks[b]), (a, b) -> {
            long chunk = chunks[a];
            chunks[a] = chunks[b];
            chunks[b] = chunk;
            int stride = strides[a];
            strides[a] = strides[b];
            strides[b] = stride;
         });
         it.unimi.dsi.fastutil.longs.Long2IntMap seen = format >= 2 ? LodWire.readRegions(in) : new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
         synchronized (finest) {
            for (; count < size; count++) {
               if (finest.get(chunks[count]) > strides[count]) {
                  finest.put(chunks[count], strides[count]);
               }
            }

            regionsSeen.putAll(seen);
         }
      } catch (IOException | RuntimeException failure) {
         WorldgenAccelerator.LOG.warn("WGA LODs from the server: {} could not be read ({} chunks taken); the rest asked for again", file, count, failure);
         return;
      }

      WorldgenAccelerator.LOG.info(com.wgaccel.LevelLogger.ALWAYS, "WGA LODs from the server: {} chunks done in earlier sessions (Voxy's world {}, read in {} ms); only the rest asked for",
         String.format(java.util.Locale.ROOT, "%,d", count), folder.getFileName(), (System.nanoTime() - start) / 1_000_000L);
   }

   /**
    * finest written to this session's file (a copy taken now, written by the saver, through a temporary file); leaving:
    * taken even when a save is waiting or running (that one is older and written first).
    */
   private static void save(boolean leaving) {
      java.nio.file.Path file = store;
      if (file == null || !dirty || !leaving && !saving.compareAndSet(false, true)) {
         return;
      }

      dirty = false;
      long[] chunks;
      int[] strides;
      it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap regions;
      synchronized (finest) {
         regions = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap(regionsSeen);
         chunks = new long[finest.size()];
         strides = new int[chunks.length];
         int i = 0;
         for (it.unimi.dsi.fastutil.longs.Long2IntMap.Entry entry : finest.long2IntEntrySet()) {
            chunks[i] = entry.getLongKey();
            strides[i++] = entry.getIntValue();
         }
      }

      SAVER.execute(() -> {
         try {
            java.nio.file.Files.createDirectories(file.getParent());
            java.nio.file.Path temporary = file.resolveSibling(STORE + ".tmp");
            try (DataOutputStream out = new DataOutputStream(new java.io.BufferedOutputStream(new java.util.zip.DeflaterOutputStream(
               java.nio.file.Files.newOutputStream(temporary)), 1 << 16))) {
               out.writeInt(STORE_MAGIC);
               out.writeInt(STORE_FORMAT);
               out.writeInt(chunks.length);
               for (int i = 0; i < chunks.length; i++) {
                  out.writeLong(chunks[i]);
                  out.writeShort(strides[i]);
               }

               LodWire.writeRegions(out, regions);
            }

            java.nio.file.Files.move(temporary, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
         } catch (IOException | RuntimeException failure) {
            WorldgenAccelerator.LOG.warn("WGA LODs from the server: what is done could not be saved to {}", file, failure);
         } finally {
            if (!leaving) {
               saving.set(false);
            }
         }
      });
   }

   /** Voxy's world for the level (made on first use; writer threads), or null. */
   private static synchronized VoxyAccess.Target voxy() {
      if (target == null) {
         VoxyAccess access = VoxyAccess.get();
         Minecraft minecraft = Minecraft.getInstance();
         if (access != null && minecraft.level != null) {
            target = access.target(minecraft.level);
         }
      }

      return target;
   }

   /** A far tile's samples made into its chunks in Voxy (the writer thread), as the server would have made them. */
   /** A far tile's OVERLAYS read and its ids made ours (the writer thread), kept for its SAMPLES. */
   private static void readOverlays(int id, DataInputStream in) {
      if (writers == null || Thread.currentThread().isInterrupted()) {
         return;
      }

      try {
         Minecraft minecraft = Minecraft.getInstance();
         VoxyAccess.Target into = voxy();
         if (into == null || minecraft.level == null) {
            return;
         }

         LodWire.OverlayBatch batch = LodWire.readOverlays(in);
         Registry<Biome> biomes = Mc.registry(minecraft.level.registryAccess(), Registries.BIOME);
         for (VoxyWriter.Overlay overlay : batch.overlays()) {
            for (int i = 0; i < overlay.columns.length; i++) {
               int at = i * VoxyWriter.Overlay.FIELDS;
               overlay.values[at + 2] = blockId(into, overlay.values[at + 2]);
               overlay.values[at + 3] = biomeId(into, biomes, batch.biomes().getOrDefault(overlay.values[at + 3], "minecraft:plains"));
               overlay.values[at + 4] = blockId(into, overlay.values[at + 4]);
               for (int k = 0; k < com.wgaccel.gen.LodBuilder.GROUND_DEPTH; k++) {
                  overlay.values[at + 6 + k] = blockId(into, overlay.values[at + 6 + k]);
               }
            }

            for (long[] entries : overlay.sections.values()) {
               for (int i = 0; i < entries.length; i++) {
                  int block = blockId(into, (int)(entries[i] >>> 12));
                  entries[i] = (long)block << 12 | entries[i] & 0xFFF;
               }
            }
         }

         overlaysOf.computeIfAbsent(id, key -> new ArrayList<>()).addAll(batch.overlays());
      } catch (IOException | RuntimeException failure) {
         if (writers == null || Thread.currentThread().isInterrupted()) {
            return;
         }

         WorldgenAccelerator.LOG.warn("WGA LODs from the server: a far tile's trees not read", failure);
      }
   }

   private static void writeSamples(int id, int[] test, DataInputStream in) {
      List<VoxyWriter.Overlay> overlays = overlaysOf.remove(id);
      if (writers == null || Thread.currentThread().isInterrupted()) {
         return;
      }

      try {
         Minecraft minecraft = Minecraft.getInstance();
         VoxyAccess.Target into = voxy();
         if (into == null || minecraft.level == null) {
            return;
         }

         VoxyWriter writer = farWriter;
         if (writer == null) {
            synchronized (RemoteLodClient.class) {
               writer = farWriter;
               if (writer == null) {
                  writer = new VoxyWriter(into, minY, height);
                  farWriter = writer;
               }
            }
         }

         LodWire.SampleTile tile = LodWire.readSamples(in);
         VoxyWriter.Samples samples = tile.samples();
         Registry<Biome> biomes = Mc.registry(minecraft.level.registryAccess(), Registries.BIOME);
         // The server's ids made ours: Minecraft's block state ids (the same mods) and its biomes by name.
         for (int i = 0; i < VoxyWriter.Samples.COUNT; i++) {
            samples.fluid[i] = blockId(into, samples.fluid[i]);
            samples.below[i] = blockId(into, samples.below[i]);
            samples.biome[i] = biomeId(into, biomes, tile.biomes().getOrDefault(samples.biome[i], "minecraft:plains"));
         }

         for (int i = 0; i < samples.layers.length; i++) {
            samples.layers[i] = blockId(into, samples.layers[i]);
         }

         if (overlays != null) {
            samples.overlays.addAll(overlays);
         }

         int stride = test[0];
         Config.VoxyDither[] dithers = Config.VoxyDither.values();
         Config.VoxyDither dither = dithers[Math.clamp(tile.dither(), 0, dithers.length - 1)];
         writer.farFromSamples(samples, tile.tx(), tile.tz(), tile.stride(), dither, tile.stepSides(), (x, z) -> {
            int d = Math.max(Math.abs(x - test[1]), Math.abs(z - test[2]));
            if (d <= test[3] || d > test[4] || LodWire.real(x - test[1], z - test[2], test[5])) {
               return false;
            }

            long chunk = Mc.key(x, z);
            synchronized (finest) {
               if (finest.get(chunk) < stride) {
                  // Finer detail there already (or the game's own chunk).
                  return false;
               }

               finest.put(chunk, stride);
               dirty = true;
            }

            return true;
         });
      } catch (IOException | RuntimeException failure) {
         if (writers == null || Thread.currentThread().isInterrupted()) {
            return;
         }

         WorldgenAccelerator.LOG.warn("WGA LODs from the server: a far tile's samples not written into Voxy", failure);
      }
   }

   private static int blockId(VoxyAccess.Target into, int blockStateId) {
      if (blockStateId == 0) {
         return 0;
      }

      BlockState state = Block.BLOCK_STATE_REGISTRY.byId(blockStateId);
      return state == null || state.isAir() ? 0 : into.block(state);
   }

   private static int biomeId(VoxyAccess.Target into, Registry<Biome> biomes, String name) {
      Integer id = biomeIds.get(name);
      if (id != null) {
         return id;
      }

      int value;
      try {
         int colon = name.indexOf(':');
         Holder<Biome> holder = Mc.holder(biomes, Mc.key(Registries.BIOME, name.substring(0, colon), name.substring(colon + 1)));
         value = into.biome(holder);
      } catch (RuntimeException unknown) {
         value = 0;
      }

      biomeIds.put(name, value);
      return value;
   }

   private static void tileDone(int id, int chunks, boolean ok) {
      testOf.remove(id);
      if (!ok) {
         overlaysOf.remove(id);
      }

      Job job = asked.remove(id);
      if (job == null) {
         return;
      }

      synchronized (RemoteLodClient.class) {
         if (ok) {
            if (job.ring < done.length) {
               done[job.ring].add(job.chunks);
            }

            chunksDone.add(job.chunks);
         }
      }
   }

   private static void publish() {
      List<VoxyProgress.Ring> list = new ArrayList<>();
      int current = -1;
      java.util.Set<Integer> going = new java.util.HashSet<>();
      for (Job job : asked.values()) {
         going.add(job.ring);
      }

      for (int r = 0; r < rings.size() && r < totals.length; r++) {
         long d = Math.min(done[r].sum(), totals[r]);
         double now = r < ringRates.length ? ringRates[r] : 0.0;
         list.add(new VoxyProgress.Ring(rings.get(r)[0], rings.get(r)[1], d, totals[r], 0, now, d < totals[r] && (going.contains(r) || now >= 1.0)));
         if (current < 0 && d < totals[r]) {
            current = r;
         }
      }

      boolean all = current < 0 && !list.isEmpty();
      VoxyProgress.State state = all ? VoxyProgress.State.DONE : asked.isEmpty() && rate < 1 ? VoxyProgress.State.WAITING : VoxyProgress.State.RUNNING;
      String why = state == VoxyProgress.State.WAITING ? "waiting for the server's tiles" : "";
      VoxyProgress.publish(new VoxyProgress("server", state, why, list, List.of(), rate, asked.size(), System.nanoTime(),
         String.format(java.util.Locale.ROOT, "From the server: %,d sections, %.1f MB received", sectionsWritten(), bytes.sum() / 1048576.0)));
   }

   /** The sections written: the parts' and those made from samples. */
   private static long sectionsWritten() {
      VoxyWriter writer = farWriter;
      return sections.sum() + (writer == null ? 0 : writer.sections.sum());
   }
}
