package com.wgaccel.gen;

import com.wgaccel.Config;
import com.wgaccel.WorldgenAccelerator;
import com.wgaccel.platform.Mc;
import com.wgaccel.platform.Platform;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.storage.LevelResource;

/**
 * {@link VoxyHorizon}'s looks kept on disk from one world to the next (wgaccel-gpu-cache/horizon-*.txt): what a kind of
 * place looks like depends on the mods, their settings and the world's packs, hardly on its seed, and working them out is
 * most of the horizon's time. The file's name is a digest of all of those: another mod version or preset has its own file.
 */
final class HorizonLooks {
   private static final String VERSION = "2";
   private static final int KEPT = 12;
   private static final long MOST_BYTES = 64L << 20;
   private static final Pattern CONFIGS = Pattern.compile(".*(terraforged|lifeforged|still_?life|lithos|arborea).*", Pattern.CASE_INSENSITIVE);

   private HorizonLooks() {
   }

   /** This world's file, or null when it cannot be told (the GPU surface's program not known). */
   static Path file(ServerLevel level) {
      String surface = GpuSurface.sourceDigest();
      if (surface == null) {
         return null;
      }

      try {
         MessageDigest digest = MessageDigest.getInstance("SHA-256");
         add(digest, VERSION, surface, Mc.version(), String.valueOf(Mc.id(level.dimension())), Config.VOXY_STEP_SIDES.get().toString(),
            String.valueOf(forests()), Config.VOXY_SNOW_DEPTH.get().name());
         Path game = Platform.get().gameDir();
         // The mods by file name and size: their own versions and the packs in them.
         long[] left = {MOST_BYTES};
         for (Path mod : files(game.resolve("mods"), 1)) {
            if (mod.getFileName().toString().endsWith(".jar")) {
               add(digest, mod.getFileName().toString(), String.valueOf(Files.size(mod)));
            }
         }

         Path configs = Platform.get().configDir();
         for (Path config : files(configs, 4)) {
            String name = configs.relativize(config).toString().replace('\\', '/');
            if (CONFIGS.matcher(name).matches()) {
               contents(digest, name, config, left);
            }
         }

         for (String pack : level.getServer().getPackRepository().getSelectedIds()) {
            add(digest, pack);
         }

         Path packs = level.getServer().getWorldPath(LevelResource.DATAPACK_DIR);
         for (Path pack : files(packs, 24)) {
            contents(digest, packs.relativize(pack).toString().replace('\\', '/'), pack, left);
         }

         return game.resolve("wgaccel-gpu-cache").resolve("horizon-" + HexFormat.of().formatHex(digest.digest()).substring(0, 32) + ".txt");
      } catch (IOException | NoSuchAlgorithmException | RuntimeException failure) {
         WorldgenAccelerator.LOG.info("WGA Voxy LOD generator: the horizon's looks are not kept on disk: {}", failure.toString());
         return null;
      }
   }

   /** Whether far land shows learnt forests (voxyTrees past the near rings). */
   static boolean forests() {
      Config.VoxyFeature trees = Config.VOXY_TREES.get();
      return trees == Config.VoxyFeature.FAR || trees == Config.VoxyFeature.ALL;
   }

   private static List<Path> files(Path folder, int depth) throws IOException {
      if (!Files.isDirectory(folder)) {
         return List.of();
      }

      try (Stream<Path> walk = Files.walk(folder, depth)) {
         return walk.filter(Files::isRegularFile).sorted(Comparator.comparing(Path::toString)).toList();
      }
   }

   private static void add(MessageDigest digest, String... parts) {
      for (String part : parts) {
         digest.update(part.getBytes(StandardCharsets.UTF_8));
         digest.update((byte)0);
      }
   }

   /** What a file says: a zip's entries (not when it was made: each world has its own copy), a text's lines but comments (dates). */
   private static void contents(MessageDigest digest, String name, Path file, long[] left) throws IOException {
      long size = Files.size(file);
      if (name.endsWith(".zip")) {
         try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(file.toFile())) {
            List<String> entries = new ArrayList<>();
            zip.stream().forEach(entry -> entries.add(entry.getName() + ' ' + entry.getSize() + ' ' + entry.getCrc()));
            entries.sort(null);
            add(digest, name);
            add(digest, entries.toArray(new String[0]));
            return;
         } catch (java.util.zip.ZipException odd) {
            // As any other file.
         }
      }

      add(digest, name, name.endsWith(".properties") ? "" : String.valueOf(size));
      left[0] -= size;
      if (left[0] < 0) {
         return;
      }

      if (name.endsWith(".properties")) {
         for (String line : Files.readString(file, StandardCharsets.ISO_8859_1).split("\\R")) {
            if (!line.startsWith("#")) {
               add(digest, line);
            }
         }
      } else {
         digest.update(Files.readAllBytes(file));
      }
   }

   /** AFAICS's kinds of ground ({@link AfaicsLand}) beside the horizon's looks; more: what else they depend on. Null as {@link #file}. */
   static Path afaics(ServerLevel level, String more) {
      Path file = file(level);
      return file == null ? null : file.resolveSibling(file.getFileName().toString().replace("horizon-", "afaics-").replace(".txt", "")
         + Integer.toHexString(more.hashCode()) + ".txt");
   }

   static List<String> read(Path file) {
      try {
         return Files.isRegularFile(file) ? Files.readAllLines(file, StandardCharsets.UTF_8) : List.of();
      } catch (IOException | RuntimeException unreadable) {
         WorldgenAccelerator.LOG.info("WGA Voxy LOD generator: the horizon's looks on disk could not be read, made again: {}", unreadable.toString());
         return List.of();
      }
   }

   static void write(Path file, Collection<String> lines) {
      try {
         Files.createDirectories(file.getParent());
         Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
         Files.write(temporary, lines, StandardCharsets.UTF_8);
         Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
         List<Path> kept = new ArrayList<>();
         try (java.nio.file.DirectoryStream<Path> all = Files.newDirectoryStream(file.getParent(), file.getFileName().toString().replaceAll("-.*", "-*.txt"))) {
            all.forEach(kept::add);
         }

         kept.sort(Comparator.comparingLong(path -> -path.toFile().lastModified()));
         for (int i = KEPT; i < kept.size(); i++) {
            Files.deleteIfExists(kept.get(i));
         }
      } catch (IOException | RuntimeException failure) {
         WorldgenAccelerator.LOG.info("WGA Voxy LOD generator: the horizon's looks could not be kept on disk: {}", failure.toString());
      }
   }

   static void delete(Path file) {
      try {
         Files.deleteIfExists(file);
      } catch (IOException ignored) {
      }
   }
}
