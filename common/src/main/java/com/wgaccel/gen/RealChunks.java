package com.wgaccel.gen;

import com.wgaccel.Config;
import com.wgaccel.WorldgenAccelerator;
import com.wgaccel.platform.Mc;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;

/**
 * voxyPregen: the chunks a world has saved finished (a pregenerated map) read for their LODs ({@link RealChunk}),
 * through the game's own chunk storage (its IO thread: pending saves are seen, nothing is loaded into the level).
 */
public final class RealChunks {
   /** Chunks read and written as real LODs; reads that failed (their chunk written from the GPU columns instead). */
   public static final LongAdder READ = new LongAdder();
   public static final LongAdder FAILED = new LongAdder();
   private static volatile boolean failureLogged;

   private RealChunks() {
   }

   /** What a saved chunk turned out to be. */
   public record Saved(boolean full, RealChunk chunk) {
      /** Not saved, or saved at an earlier step. */
      static final Saved NONE = new Saved(false, null);
      /** Could not be read: counted as finished (never written over), no LOD from it. */
      static final Saved UNREADABLE = new Saved(true, null);
   }

   /** Whether real chunks are written (voxyPregen not OFF). */
   public static boolean on() {
      return Config.VOXY_PREGEN.get() != Config.VoxyPregen.OFF;
   }

   /** voxyPregen SURFACE: the sections near the surface only; ALL: every section up to over the top. */
   public static boolean surfaceOnly() {
      return Config.VOXY_PREGEN.get() != Config.VoxyPregen.ALL;
   }

   /** Chunk (x, z) as saved (any thread; the read on the storage thread, the parse on the caller's when joined). */
   public static CompletableFuture<Saved> read(ServerLevel level, int x, int z) {
      try {
         return level.getChunkSource().chunkMap.read(new ChunkPos(x, z)).handle((tag, failure) -> {
            if (failure != null) {
               return failed(x, z, failure);
            }

            if (tag.isEmpty()) {
               return Saved.NONE;
            }

            try {
               RealChunk chunk = Mc.realChunk(level, x, z, tag.get());
               return chunk == null ? Saved.NONE : new Saved(true, chunk);
            } catch (RuntimeException bad) {
               return failed(x, z, bad);
            }
         });
      } catch (RuntimeException failure) {
         return CompletableFuture.completedFuture(failed(x, z, failure));
      }
   }

   private static Saved failed(int x, int z, Throwable failure) {
      FAILED.increment();
      if (!failureLogged) {
         failureLogged = true;
         WorldgenAccelerator.LOG.warn("WGA LODs: saved chunk [{}, {}] could not be read for its LOD (logged once)", x, z, failure);
      }

      return Saved.UNREADABLE;
   }
}
