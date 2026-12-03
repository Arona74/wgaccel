package com.wgaccel.gen;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.storage.LevelResource;

/**
 * Which chunks the world's region files hold (their 4 KiB headers: a chunk's offset is 0 when it was never saved),
 * read once per region per instance. A header that cannot be read counts as every chunk there (never written over).
 */
public final class RegionHeaders {
   private final Path dir;
   private final Map<Long, int[]> headers = new HashMap<>();

   public RegionHeaders(Path dir) {
      this.dir = dir;
   }

   /**
    * The level's region folder: the game's own rule (1.21.1: the overworld in the world folder, the others under DIM...;
    * 26.1.2: every dimension under dimensions/namespace/path).
    */
   public static Path folder(ServerLevel level) {
      return DimensionType.getStorageFolder(level.dimension(), level.getServer().getWorldPath(LevelResource.ROOT)).resolve("region");
   }

   public boolean exists(int chunkX, int chunkZ) {
      int rx = chunkX >> 5;
      int rz = chunkZ >> 5;
      int[] offsets = this.headers.computeIfAbsent((long)rx << 32 | rz & 0xFFFFFFFFL, k -> read(this.dir.resolve("r." + rx + "." + rz + ".mca")));
      return offsets == null || offsets[(chunkX & 31) + (chunkZ & 31) * 32] != 0;
   }

   /** How many chunks the region file holds (-1: it cannot be read). */
   public static int count(Path file) {
      int[] offsets = read(file);
      if (offsets == null) {
         return -1;
      }

      int count = 0;
      for (int offset : offsets) {
         count += offset != 0 ? 1 : 0;
      }

      return count;
   }

   /** The region's 1,024 chunk offsets (all 0 when the file is not there), or null when it cannot be read. */
   static int[] read(Path file) {
      int[] offsets = new int[1024];
      if (!Files.exists(file)) {
         return offsets;
      }

      try (RandomAccessFile in = new RandomAccessFile(file.toFile(), "r")) {
         if (in.length() < 4096) {
            return offsets;
         }

         byte[] header = new byte[4096];
         in.readFully(header);
         java.nio.ByteBuffer buffer = java.nio.ByteBuffer.wrap(header);
         for (int i = 0; i < 1024; i++) {
            offsets[i] = buffer.getInt();
         }

         return offsets;
      } catch (IOException failure) {
         return null;
      }
   }
}
