package com.wgaccel.gen;

import com.wgaccel.Config;
import com.wgaccel.WorldgenAccelerator;
import com.wgaccel.platform.Mc;
import com.wgaccel.platform.Platform;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;
import java.util.stream.Stream;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;

/**
 * Structure files saved by an older game version, converted once. A mod's structure made in 1.20 is taken through the
 * game's data fixer each time a world is opened and the structure first tried: tens of milliseconds for a big one, on
 * the thread making the chunk (Conquest on 26.1.2: 18 s of thread time per session, 29 Dec 2026). What the fixer made
 * of a file is kept in wgaccel-gpu-cache/structures-..., by the file's whole content and version; the folder is named
 * after the game version and the mods (one may add fixers of its own), and one of another set of mods is deleted. One
 * kept answer in 32 is converted again and compared; a difference turns this off and deletes the folder.
 */
public final class FixedTemplates {
   private static final String FOLDER = "structures-";
   private static volatile boolean off;
   private static Path folder;
   private static boolean looked;
   private static final LongAdder KEPT = new LongAdder();
   private static final LongAdder MADE = new LongAdder();
   private static final LongAdder CHECKED = new LongAdder();
   private static final LongAdder KEPT_NANOS = new LongAdder();
   private static final LongAdder MADE_NANOS = new LongAdder();

   private FixedTemplates() {
   }

   /** The structure converted: kept from another time, or by the game's fixer now. */
   public static CompoundTag fix(CompoundTag structure, int version, Supplier<CompoundTag> fixer) {
      if (off || !Config.KEEP_FIXED_STRUCTURES.get()) {
         return fixer.get();
      }

      long start = System.nanoTime();
      Path file = file(structure, version);
      if (file == null) {
         return fixer.get();
      }

      CompoundTag kept = read(file);
      if (kept != null) {
         KEPT.increment();
         KEPT_NANOS.add(System.nanoTime() - start);
         if (ThreadLocalRandom.current().nextInt(32) != 0) {
            return kept;
         }

         CompoundTag real = fixer.get();
         CHECKED.increment();
         if (!real.equals(kept)) {
            off = true;
            WorldgenAccelerator.LOG.warn("WGA converted structures: one kept on disk differs from the game's own conversion; off, the kept ones are deleted");
            delete(file.getParent());
         }

         return real;
      }

      CompoundTag real = fixer.get();
      MADE.increment();
      MADE_NANOS.add(System.nanoTime() - start);
      write(file, real);
      return real;
   }

   /** Logged when the server stops, and nothing when no structure needed converting. */
   public static void report() {
      long kept = KEPT.sumThenReset();
      long made = MADE.sumThenReset();
      double keptMs = KEPT_NANOS.sumThenReset() / 1e6;
      double madeMs = MADE_NANOS.sumThenReset() / 1e6;
      if (kept + made > 0) {
         WorldgenAccelerator.LOG.info("WGA converted structures: {} read back in {} ms, {} from older game versions converted in {} ms and kept; checked {}: {}", kept,
            Math.round(keptMs), made, Math.round(madeMs), CHECKED.sum(), off ? "DIFFER (off)" : "IDENTICAL");
      }
   }

   private static Path file(CompoundTag structure, int version) {
      Path in = folder();
      if (in == null) {
         return null;
      }

      try {
         MessageDigest digest = MessageDigest.getInstance("SHA-256");
         try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), digest), 1 << 14))) {
            out.writeInt(version);
            NbtIo.write(structure, out);
         }

         return in.resolve(HexFormat.of().formatHex(digest.digest()).substring(0, 40) + ".nbt");
      } catch (IOException | NoSuchAlgorithmException failure) {
         return null;
      }
   }

   /** This game version's and these mods' folder; others are deleted. */
   private static synchronized Path folder() {
      if (!looked) {
         looked = true;
         try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(Mc.version().getBytes(StandardCharsets.UTF_8));
            Path game = Platform.get().gameDir();
            for (Path mod : list(game.resolve("mods"))) {
               if (mod.getFileName().toString().endsWith(".jar") && !mod.getFileName().toString().startsWith("wgaccel")) {
                  digest.update((mod.getFileName() + "/" + Files.size(mod) + "\n").getBytes(StandardCharsets.UTF_8));
               }
            }

            Path cache = game.resolve("wgaccel-gpu-cache");
            Path mine = cache.resolve(FOLDER + HexFormat.of().formatHex(digest.digest()).substring(0, 16));
            Files.createDirectories(mine);
            for (Path other : list(cache)) {
               if (!other.equals(mine) && other.getFileName().toString().startsWith(FOLDER)) {
                  delete(other);
               }
            }

            folder = mine;
         } catch (IOException | NoSuchAlgorithmException | RuntimeException failure) {
            WorldgenAccelerator.LOG.info("WGA converted structures: not kept on disk: {}", failure.toString());
         }
      }

      return folder;
   }

   private static List<Path> list(Path in) throws IOException {
      if (!Files.isDirectory(in)) {
         return List.of();
      }

      try (Stream<Path> files = Files.list(in)) {
         return files.sorted(Comparator.comparing(Path::toString)).toList();
      }
   }

   private static CompoundTag read(Path file) {
      if (!Files.isRegularFile(file)) {
         return null;
      }

      try (DataInputStream in = new DataInputStream(new BufferedInputStream(new InflaterInputStream(Files.newInputStream(file)), 1 << 14))) {
         return NbtIo.read(in, NbtAccounter.unlimitedHeap());
      } catch (IOException | RuntimeException broken) {
         // Cut short or damaged: converted and written anew.
         return null;
      }
   }

   private static void write(Path file, CompoundTag structure) {
      try {
         Path part = Files.createTempFile(file.getParent(), "part", ".tmp");
         Deflater fast = new Deflater(Deflater.BEST_SPEED);
         try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new DeflaterOutputStream(Files.newOutputStream(part), fast), 1 << 14))) {
            NbtIo.write(structure, out);
         } finally {
            fast.end();
         }

         Files.move(part, file, StandardCopyOption.REPLACE_EXISTING);
      } catch (IOException | RuntimeException failure) {
         WorldgenAccelerator.LOG.debug("WGA converted structures: {} not kept: {}", file.getFileName(), failure.toString());
      }
   }

   private static void delete(Path folder) {
      try {
         for (Path file : list(folder)) {
            Files.deleteIfExists(file);
         }

         Files.deleteIfExists(folder);
      } catch (IOException | RuntimeException left) {
         // Tried again at the next start.
      }
   }
}
