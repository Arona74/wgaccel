package com.wgaccel.gen;

import com.wgaccel.Config;
import com.wgaccel.WorldgenAccelerator;
import com.wgaccel.platform.Mc;
import com.wgaccel.stats.Stats;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;

/**
 * Strongholds placed when they are asked for. The game places all 128 when a world opens: each starts at a point on a
 * ring (from the seed alone) and looks at every fourth block within 112 blocks of it for a biome it likes, some 416,000
 * biome lookups, and every new chunk waits for the last one because it asks whether it holds a stronghold. With Conquest
 * ReTerraForged that was 73 s of CPU and 9.6 s in which no chunk was generated (29 Dec 2026).
 * <p>
 * A chunk further than that search reaches from every starting point holds none, whatever the searches find: it is
 * answered at once. A chunk near one waits for that one only. Whoever wants the whole list (/locate, an eye of ender)
 * gets it as before; the searches nobody asked for are done one after the other once no chunk has been generated for a
 * while, so that such a question is not kept waiting later. Each search has its own random made from the seed
 * beforehand, so their order does not matter: the same strongholds.
 */
public final class StrongholdRings {
   /** Chunks a search can move a stronghold from its starting point: (8 + 112) / 16 = 7, and one to spare. */
   private static final int REACH = 8;
   private static final long IDLE_NANOS = 20_000_000_000L;
   private static final ThreadLocal<StrongholdRings> MAKING = new ThreadLocal<>();
   /** Raised when a server stops: searches left over from it are dropped. */
   private static volatile int session;

   private final List<Search> searches = new ArrayList<>();
   private int[] guessX;
   private int[] guessZ;
   /** A search went further than it can: only the whole list is right. */
   private volatile boolean wrong;

   private StrongholdRings() {
   }

   /** The game's structure state, holding each placement's searches (ChunkGeneratorStructureStateMixin). */
   public interface State {
      /** Whether the chunk is one of the placement's positions, or null when the game must look in its whole list. */
      Boolean wgaccel$holds(ConcentricRingsStructurePlacement placement, int x, int z);
   }

   private static final class Search {
      private final Supplier<Object> work;
      private final Executor executor;
      private final AtomicBoolean started = new AtomicBoolean();
      private final CompletableFuture<Object> result = new CompletableFuture<>();

      private Search(Supplier<Object> work, Executor executor) {
         this.work = work;
         this.executor = executor;
      }

      private CompletableFuture<Object> start() {
         if (this.started.compareAndSet(false, true)) {
            this.queue();
         }

         return this.result;
      }

      /**
       * ModernFix (cache_strongholds) gives these searches a pool of its own and shuts it down once the game has queued
       * them, before any of ours is asked for. A search that is refused must still be done: everyone asking waits for it.
       */
      private void queue() {
         try {
            this.result.completeAsync(this.work, this.executor);
         } catch (RejectedExecutionException closed) {
            try {
               this.result.completeAsync(this.work, Mc.backgroundExecutor());
            } catch (RejectedExecutionException closing) {
               this.result.completeAsync(this.work, Runnable::run);
            }
         }
      }
   }

   /** The game is about to queue the searches of a placement; null when this is off. */
   public static StrongholdRings begin() {
      if (!Config.FAST_STRONGHOLDS.get()) {
         return null;
      }

      StrongholdRings rings = new StrongholdRings();
      MAKING.set(rings);
      return rings;
   }

   /** One search the game queues: kept until asked for, or null when nothing is being kept (the game then queues it). */
   @SuppressWarnings("unchecked")
   public static <T> CompletableFuture<T> keep(Supplier<T> work, Executor executor) {
      StrongholdRings rings = MAKING.get();
      if (rings == null) {
         return null;
      }

      Search search = new Search((Supplier<Object>)work, executor);
      rings.searches.add(search);
      return (CompletableFuture<T>)(CompletableFuture<?>)search.result;
   }

   /** The searches are queued: the starting points as the game works them out from the seed. */
   public void end(ConcentricRingsStructurePlacement placement, long seed) {
      MAKING.remove();
      int count = placement.count();
      if (this.searches.size() != count) {
         // Another mod made its own positions: nothing kept.
         this.startAll();
         return;
      }

      int distance = placement.distance();
      int spread = placement.spread();
      int[] xs = new int[count];
      int[] zs = new int[count];
      RandomSource random = RandomSource.create();
      random.setSeed(seed);
      double angle = random.nextDouble() * Math.PI * 2.0;
      int inCircle = 0;
      int circle = 0;
      for (int i = 0; i < count; i++) {
         double far = 4 * distance + distance * circle * 6 + (random.nextDouble() - 0.5) * (distance * 2.5);
         xs[i] = (int)Math.round(Math.cos(angle) * far);
         zs[i] = (int)Math.round(Math.sin(angle) * far);
         random.fork();
         angle += (Math.PI * 2) / spread;
         if (++inCircle == spread) {
            circle++;
            inCircle = 0;
            spread += 2 * spread / (circle + 1);
            spread = Math.min(spread, count - i);
            angle += random.nextDouble() * Math.PI * 2.0;
         }
      }

      this.guessX = xs;
      this.guessZ = zs;
      for (int i = 0; i < count; i++) {
         int index = i;
         this.searches.get(i).result.thenAccept(found -> this.check(index, found));
      }

      this.finishWhenIdle();
   }

   /** The making failed: nothing is kept for this thread any more. */
   public static void abandon() {
      MAKING.remove();
   }

   private void check(int index, Object found) {
      if (!this.wrong && found instanceof ChunkPos pos && Math.max(Math.abs(Mc.x(pos) - this.guessX[index]), Math.abs(Mc.z(pos) - this.guessZ[index])) > REACH) {
         WorldgenAccelerator.LOG.warn("WGA strongholds: one was placed at {}, further from its starting point {}, {} than the game's search reaches; the game's list is used",
            pos, this.guessX[index], this.guessZ[index]);
         this.wrong = true;
         this.startAll();
      }
   }

   /** Whether the chunk is one of the positions; null when the game must look in its whole list. */
   public Boolean holds(int x, int z) {
      if (this.wrong || this.guessX == null) {
         return null;
      }

      for (int i = 0; i < this.guessX.length; i++) {
         if (Math.abs(this.guessX[i] - x) <= REACH && Math.abs(this.guessZ[i] - z) <= REACH
               && this.searches.get(i).start().join() instanceof ChunkPos pos && Mc.x(pos) == x && Mc.z(pos) == z) {
            return true;
         }
      }

      return this.wrong ? null : false;
   }

   /** The whole list is wanted. */
   public void startAll() {
      for (Search search : this.searches) {
         search.start();
      }
   }

   private void finishWhenIdle() {
      int mine = session;
      long made = System.nanoTime();
      Thread thread = new Thread(() -> {
         try {
            for (Search search : this.searches) {
               while (!search.started.get()) {
                  if (session != mine) {
                     return;
                  }

                  if (Math.min(Stats.sinceLastChunk(), System.nanoTime() - made) < IDLE_NANOS) {
                     Thread.sleep(2000);
                  } else {
                     search.start().join();
                  }
               }
            }
         } catch (InterruptedException | RuntimeException stopped) {
            // The next one asking runs what is left, and sees the failure as it would have from the game's own list.
         }
      }, "WGA strongholds");
      thread.setDaemon(true);
      thread.setPriority(Thread.MIN_PRIORITY);
      thread.start();
   }

   public static void stop() {
      session++;
   }

   /** The whole list, once it is there (the same hash with fastStrongholds on and off). */
   public static void report(Collection<?> positions) {
      if (positions == null) {
         return;
      }

      WorldgenAccelerator.LOG.info("WGA strongholds: {} placed (list {})", positions.size(), Integer.toHexString(positions.hashCode()));
   }
}
