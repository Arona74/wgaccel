package com.wgaccel.client;

import com.wgaccel.WorldgenAccelerator;
import com.wgaccel.gen.VoxyAccess;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.chunk.LevelChunk;

/**
 * Voxy's holes: every chunk the client loads is handed to Voxy's own ingest again 5 s and 20 s after it arrived. Voxy
 * ingests a chunk when the client shows it and gives up when its light is not ready yet, never trying again: holes at
 * spawn, after a teleport, on rejoining. {@code /voxy import} has no save to read on a server's client; here the client's
 * own loaded chunks (real, lit) go to {@code VoxelIngestService.tryAutoIngestChunk}, a few per tick. Works in
 * singleplayer too (the client's chunks are the server's).
 */
public final class VoxyClientIngest {
   private static final long[] DELAYS = {5_000_000_000L, 20_000_000_000L};
   /** Chunks handed to Voxy per tick at most (a teleport brings a few hundred). */
   private static final int PER_TICK = 64;
   private static final long LOG_NANOS = 60_000_000_000L;

   /** A loaded chunk followed: the chunk object (a reload is another one), the next pass and when it is due. */
   private static final class Seen {
      final LevelChunk chunk;
      long due;
      int pass;

      Seen(LevelChunk chunk, long due) {
         this.chunk = chunk;
         this.due = due;
      }
   }

   private static final Long2ObjectMap<Seen> seen = new Long2ObjectOpenHashMap<>();
   private static ClientLevel level;
   private static Boolean usable;
   private static int taken;
   private static int notTaken;
   private static long lastLog;

   private VoxyClientIngest() {
   }

   public static void onLeave() {
      seen.clear();
      level = null;
      usable = null;
      logCounts();
   }

   public static void tick() {
      Minecraft minecraft = Minecraft.getInstance();
      ClientLevel now = minecraft.level;
      if (now == null || minecraft.player == null) {
         return;
      }

      if (usable == null) {
         usable = com.wgaccel.platform.Platform.get().isModLoaded("voxy") && VoxyAccess.get() != null;
      }

      VoxyAccess access = VoxyAccess.get();
      if (!usable || access == null) {
         return;
      }

      if (now != level) {
         // Joined, or another dimension: its chunks are all new.
         level = now;
         seen.clear();
      }

      long time = System.nanoTime();
      int radius = minecraft.options.getEffectiveRenderDistance() + 1;
      int cx = minecraft.player.getBlockX() >> 4;
      int cz = minecraft.player.getBlockZ() >> 4;
      // New chunks (or chunks loaded again) noted; chunks gone forgotten.
      for (int x = cx - radius; x <= cx + radius; x++) {
         for (int z = cz - radius; z <= cz + radius; z++) {
            LevelChunk chunk = now.getChunkSource().getChunk(x, z, false);
            long key = (long)x << 32 | z & 0xFFFFFFFFL;
            if (chunk == null || chunk.isEmpty()) {
               seen.remove(key);
               continue;
            }

            Seen entry = seen.get(key);
            if (entry == null || entry.chunk != chunk) {
               seen.put(key, new Seen(chunk, time + DELAYS[0]));
            }
         }
      }

      int budget = PER_TICK;
      for (ObjectIterator<Long2ObjectMap.Entry<Seen>> it = seen.long2ObjectEntrySet().iterator(); it.hasNext() && budget > 0; ) {
         Long2ObjectMap.Entry<Seen> entry = it.next();
         Seen s = entry.getValue();
         long key = entry.getLongKey();
         int x = (int)(key >> 32);
         int z = (int)key;
         if (Math.max(Math.abs(x - cx), Math.abs(z - cz)) > radius || now.getChunkSource().getChunk(x, z, false) != s.chunk) {
            // Left behind (unloaded, or followed again if it comes back).
            it.remove();
            continue;
         }

         if (s.pass >= DELAYS.length || time < s.due) {
            continue;
         }

         budget--;
         if (access.ingest(s.chunk)) {
            taken++;
            RemoteLodClient.real(x, z);
         } else {
            notTaken++;
         }

         s.pass++;
         if (s.pass < DELAYS.length) {
            s.due = time + DELAYS[s.pass] - DELAYS[s.pass - 1];
         }
      }

      if (time - lastLog >= LOG_NANOS) {
         lastLog = time;
         logCounts();
      }
   }

   private static void logCounts() {
      if (taken + notTaken > 0) {
         WorldgenAccelerator.LOG.info(com.wgaccel.LevelLogger.ALWAYS,
            "WGA Voxy: {} loaded chunks of the client handed to Voxy's ingest again ({} not taken: no light yet, or Voxy's ingest off)",
            taken, notTaken);
         taken = 0;
         notTaken = 0;
      }
   }
}
