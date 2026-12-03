package com.wgaccel.gen;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

/**
 * The "wgaccel:lod" channel's messages (PROTOTYPE, {@link RemoteLods} and {@link com.wgaccel.client.RemoteLodClient}).
 * Every message starts with its kind (a byte).
 *
 * <p>Client to server: HELLO (version); TILE (id, stride, tile x, z, ring centre x, z, inner radius: chunks at or within
 * it are left out, skip: the player's view distance, the chunks the server sends for real ({@link #real}) left out too; then the
 * chunks wanted: a count of longs and their bits, bit (cx - tx * unit) * unit + (cz - tz * unit) for each chunk the game
 * has not at that detail yet, {@link #wanted}).
 *
 * <p>Server to client: WELCOME (version, the rings, min y, height, threads); REFUSED (why); PART (id, a deflated batch of
 * sections); SAMPLES (id, a far tile's 8 x 8 sample columns deflated, then what its features put on each chunk, {@link
 * VoxyWriter.Overlay}, sent before it in OVERLAYS: the client makes its chunks from them as the server would, {@link
 * VoxyWriter#farFromSamples});
 * DONE (id, chunks written, ok); REAL_PART (as a PART: chunks the server has saved finished, voxyPregen, written as they
 * are and kept above any GPU LOD); REGIONS (the server's region files and how many chunks each holds, as at the end of
 * the WELCOME: where they changed, the game asks again for the chunks it has from the GPU columns only).
 *
 * <p>A PART's sections as {@link VoxyWriter} made them: Voxy's id layout ({@link VoxyAccess#id}: light, biome, block) with
 * Minecraft's own block state ids (the same on both sides: the same mods) and the sender's biome ids, named in the PART
 * (their registry ids), so the client makes its Voxy ids from its own Voxy mapper. A palette of the batch's ids, then each
 * section's 4,096 as palette indices (a byte each up to 256 ids, two up to 65,536, else four).
 */
public final class LodWire {
   public static final int VERSION = 6;
   /** Raw bytes (before deflate) of the overlays written so far: their tree blocks, their changed columns; for reports. */
   public static final java.util.concurrent.atomic.LongAdder OVERLAY_TREE_BYTES = new java.util.concurrent.atomic.LongAdder();
   public static final java.util.concurrent.atomic.LongAdder OVERLAY_COLUMN_BYTES = new java.util.concurrent.atomic.LongAdder();
   public static final java.util.concurrent.atomic.LongAdder OVERLAY_SENT_BYTES = new java.util.concurrent.atomic.LongAdder();
   public static final java.util.concurrent.atomic.LongAdder OVERLAY_CHUNKS = new java.util.concurrent.atomic.LongAdder();
   public static final byte HELLO = 0;
   public static final byte TILE = 1;
   public static final byte WELCOME = 10;
   public static final byte REFUSED = 11;
   public static final byte PART = 12;
   public static final byte DONE = 13;
   public static final byte SAMPLES = 14;
   public static final byte OVERLAYS = 15;
   public static final byte REAL_PART = 16;
   public static final byte REGIONS = 17;
   /** Sections per PART (raw 32 KB each before deflate; a payload stays well under Minecraft's 1 MB). */
   public static final int SECTIONS_PER_PART = 48;

   private LodWire() {
   }

   /** One section as sent: its position, non-air count and 4,096 ids (Voxy's layout, the sender's block and biome ids). */
   public record Section(int x, int y, int z, int nonAir, long[] ids) {
   }

   /**
    * Whether the chunk (dx, dz) from the player's chunk is one the server sends for real at this view distance: vanilla's
    * ChunkTrackingView.isWithinDistance with the outer border (a circle, not a square: the square's corners never come
    * as real chunks and need LODs). View distance 10: 453 chunks, as the game loads.
    */
   public static boolean real(int dx, int dz, int viewDistance) {
      long i = Math.max(0, Math.abs(dx) - 1);
      long j = Math.max(0, Math.abs(dz) - 1);
      long far = Math.max(0, Math.max(i, j) - 1);
      long near = Math.min(i, j);
      return far * far + near * near < (long)viewDistance * viewDistance;
   }

   /** Chunk (cx, cz) of tile (tx, tz) wanted by the TILE's bits (unit: the tile's chunks per side). */
   public static boolean wanted(long[] bits, int unit, int tx, int tz, int cx, int cz) {
      int i = (cx - tx * unit) * unit + (cz - tz * unit);
      return i >= 0 && i < unit * unit && (i >> 6) < bits.length && (bits[i >> 6] >>> (i & 63) & 1L) != 0;
   }

   /** A message's writer. */
   public static DataOutputStream writer(ByteArrayOutputStream bytes, byte kind) throws IOException {
      DataOutputStream out = new DataOutputStream(bytes);
      out.writeByte(kind);
      return out;
   }

   public static DataInputStream reader(byte[] data) {
      return new DataInputStream(new ByteArrayInputStream(data));
   }

   /** The regions (key rx << 32 | rz) and their chunk counts, as the WELCOME ends and a REGIONS is. */
   public static void writeRegions(DataOutputStream out, it.unimi.dsi.fastutil.longs.Long2IntMap regions) throws IOException {
      out.writeInt(regions.size());
      for (it.unimi.dsi.fastutil.longs.Long2IntMap.Entry entry : regions.long2IntEntrySet()) {
         out.writeLong(entry.getLongKey());
         out.writeShort(entry.getIntValue());
      }
   }

   public static it.unimi.dsi.fastutil.longs.Long2IntMap readRegions(DataInputStream in) throws IOException {
      int count = in.readInt();
      it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap regions = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap(Math.max(0, count));
      for (int i = 0; i < count; i++) {
         regions.put(in.readLong(), in.readShort());
      }

      return regions;
   }

   /** The region key of chunk (x, z) (as {@link #writeRegions}). */
   public static long region(int chunkX, int chunkZ) {
      return (long)(chunkX >> 5) << 32 | (chunkZ >> 5) & 0xFFFFFFFFL;
   }

   /** A PART: the request's id, then the sections deflated with the names of the biome ids they use. */
   public static byte[] part(int id, List<Section> sections, Map<Integer, String> biomeNames) throws IOException {
      return part(PART, id, sections, biomeNames);
   }

   /** A PART or REAL_PART (kind). */
   public static byte[] part(byte kind, int id, List<Section> sections, Map<Integer, String> biomeNames) throws IOException {
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      DataOutputStream head = writer(bytes, kind);
      head.writeInt(id);
      head.flush();
      Deflater deflater = new Deflater(Deflater.BEST_SPEED);
      try (DataOutputStream out = new DataOutputStream(new java.io.BufferedOutputStream(new DeflaterOutputStream(bytes, deflater, 1 << 16), 1 << 16))) {
         // Buffered above: DeflaterOutputStream runs a whole deflate call for each byte written to it alone.
         it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap index = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
         index.defaultReturnValue(-1);
         it.unimi.dsi.fastutil.longs.LongArrayList palette = new it.unimi.dsi.fastutil.longs.LongArrayList();
         Map<Integer, String> biomes = new HashMap<>();
         // Each section's ids as palette indices, looked up once (runs of one id, most of a section, not looked up).
         int[][] indices = new int[sections.size()][];
         for (int s = 0; s < sections.size(); s++) {
            long[] ids = sections.get(s).ids();
            int[] at = new int[ids.length];
            long last = 0;
            int lastIndex = -1;
            for (int v = 0; v < ids.length; v++) {
               long value = ids[v];
               if (lastIndex < 0 || value != last) {
                  lastIndex = index.putIfAbsent(value, palette.size());
                  if (lastIndex == -1) {
                     lastIndex = palette.size();
                     palette.add(value);
                     int block = (int)(value >>> 27 & 0xFFFFF);
                     if (block != 0) {
                        int biome = (int)(value >>> 47 & 0x1FF);
                        biomes.putIfAbsent(biome, biomeNames.getOrDefault(biome, "minecraft:plains"));
                     }
                  }

                  last = value;
               }

               at[v] = lastIndex;
            }

            indices[s] = at;
         }

         out.writeInt(biomes.size());
         for (Map.Entry<Integer, String> biome : biomes.entrySet()) {
            out.writeShort(biome.getKey());
            out.writeUTF(biome.getValue());
         }

         out.writeInt(palette.size());
         for (int p = 0; p < palette.size(); p++) {
            out.writeLong(palette.getLong(p));
         }

         int width = palette.size() <= 256 ? 1 : palette.size() <= 65536 ? 2 : 4;
         out.writeInt(sections.size());
         byte[] row = new byte[0];
         for (int s = 0; s < sections.size(); s++) {
            Section section = sections.get(s);
            out.writeInt(section.x());
            out.writeInt(section.y());
            out.writeInt(section.z());
            out.writeInt(section.nonAir());
            // The indices big-endian (as DataOutputStream's writeShort and writeInt), written in one go.
            int[] at = indices[s];
            if (row.length != at.length * width) {
               row = new byte[at.length * width];
            }

            for (int v = 0, b = 0; v < at.length; v++) {
               int i = at[v];
               if (width == 1) {
                  row[b++] = (byte)i;
               } else if (width == 2) {
                  row[b++] = (byte)(i >>> 8);
                  row[b++] = (byte)i;
               } else {
                  row[b++] = (byte)(i >>> 24);
                  row[b++] = (byte)(i >>> 16);
                  row[b++] = (byte)(i >>> 8);
                  row[b++] = (byte)i;
               }
            }

            out.write(row);
         }
      } finally {
         deflater.end();
      }

      return bytes.toByteArray();
   }

   /** Raw bytes per OVERLAYS at most (before deflate: a payload stays under Minecraft's 1 MB whatever it deflates to). */
   private static final int OVERLAY_BYTES = 768 * 1024;

   /**
    * A far tile's messages: its overlays in OVERLAYS (as many as their size needs), then its SAMPLES. A SAMPLES: the
    * request's id, then deflated: the tile (x, z, stride), the sender's voxyHeightDither (ordinal) and voxyStepSides, the
    * names of the biome ids the samples use, and the samples (Minecraft's block state ids). An OVERLAYS: the request's id,
    * then deflated: the names of the biome ids its columns use, and the overlays ({@link VoxyWriter.Overlay}).
    */
   public static List<byte[]> samples(int id, int tx, int tz, int stride, int dither, boolean stepSides, VoxyWriter.Samples samples,
      Map<Integer, String> biomeNames) throws IOException {
      List<byte[]> messages = new ArrayList<>();
      List<VoxyWriter.Overlay> batch = new ArrayList<>();
      int size = 0;
      for (VoxyWriter.Overlay overlay : samples.overlays) {
         int bytes = rawSize(overlay);
         if (!batch.isEmpty() && size + bytes > OVERLAY_BYTES) {
            messages.add(overlays(id, batch, biomeNames));
            batch.clear();
            size = 0;
         }

         batch.add(overlay);
         size += bytes;
      }

      if (!batch.isEmpty()) {
         messages.add(overlays(id, batch, biomeNames));
      }

      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      DataOutputStream head = writer(bytes, SAMPLES);
      head.writeInt(id);
      head.flush();
      Deflater deflater = new Deflater(Deflater.BEST_SPEED);
      try (DataOutputStream out = new DataOutputStream(new java.io.BufferedOutputStream(new DeflaterOutputStream(bytes, deflater, 1 << 14), 1 << 14))) {
         out.writeInt(tx);
         out.writeInt(tz);
         out.writeInt(stride);
         out.writeByte(dither);
         out.writeBoolean(stepSides);
         Map<Integer, String> biomes = new HashMap<>();
         for (int biome : samples.biome) {
            biomes.putIfAbsent(biome, biomeNames.getOrDefault(biome, "minecraft:plains"));
         }

         writeBiomes(out, biomes);
         out.writeInt(VoxyWriter.Samples.COUNT);
         for (int i = 0; i < VoxyWriter.Samples.COUNT; i++) {
            out.writeInt(samples.ground[i]);
            out.writeInt(samples.surface[i]);
            out.writeInt(samples.fluid[i]);
            out.writeShort(samples.biome[i]);
            out.writeInt(samples.below[i]);
            out.writeInt(samples.highest[i]);
            // Snow 2 (any), its depth in the top 4 bits (1-8; a reader before voxySnowDepth sees one layer).
            out.writeByte((samples.soil[i] ? 1 : 0) | (samples.snow[i] > 0 ? 2 : 0) | (samples.ice[i] ? 4 : 0) | (samples.rough[i] ? 8 : 0)
               | Math.min(8, samples.snow[i]) << 4);
            for (int k = 0; k < LodBuilder.GROUND_DEPTH; k++) {
               out.writeInt(samples.layers[i * LodBuilder.GROUND_DEPTH + k]);
            }
         }
      } finally {
         deflater.end();
      }

      messages.add(bytes.toByteArray());
      return messages;
   }

   /** An overlay's raw size as {@link #overlays} writes it. */
   private static int rawSize(VoxyWriter.Overlay overlay) {
      // At most (the old layout's size): every field, a 4-byte id per block.
      int size = 16 + 2 + overlay.columns.length * (1 + 1 + 4 + 4 * 4 + 2 + 1 + 4 * LodBuilder.GROUND_DEPTH) + 2;
      for (long[] entries : overlay.sections.values()) {
         size += 6 + entries.length * 9;
      }

      return size;
   }

   private static byte[] overlays(int id, List<VoxyWriter.Overlay> overlays, Map<Integer, String> biomeNames) throws IOException {
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      DataOutputStream head = writer(bytes, OVERLAYS);
      head.writeInt(id);
      head.flush();
      Deflater deflater = new Deflater(Deflater.BEST_SPEED);
      try (DataOutputStream out = new DataOutputStream(new java.io.BufferedOutputStream(new DeflaterOutputStream(bytes, deflater, 1 << 16), 1 << 16))) {
         Map<Integer, String> biomes = new HashMap<>();
         for (VoxyWriter.Overlay overlay : overlays) {
            for (int i = 0; i < overlay.columns.length; i++) {
               int biome = overlay.values[i * VoxyWriter.Overlay.FIELDS + 3];
               biomes.putIfAbsent(biome, biomeNames.getOrDefault(biome, "minecraft:plains"));
            }
         }

         writeBiomes(out, biomes);
         out.writeInt(overlays.size());
         for (VoxyWriter.Overlay overlay : overlays) {
            out.writeInt(overlay.cx);
            out.writeInt(overlay.cz);
            out.writeInt(overlay.treeTop);
            out.writeInt(overlay.highest);
            int start = out.size();
            out.writeShort(overlay.columns.length);
            for (int i = 0; i < overlay.columns.length; i++) {
               // Only what changed: its fields (a byte, bit 6: some layers too, then which), then their values.
               int at = i * VoxyWriter.Overlay.FIELDS;
               long mask = overlay.masks[i];
               int layers = (int)(mask >>> 6);
               out.writeByte(overlay.columns[i]);
               out.writeByte((int)(mask & 0x3F) | (layers != 0 ? 0x40 : 0));
               if (layers != 0) {
                  out.writeInt(layers);
               }

               if ((mask & 1L) != 0) {
                  out.writeInt(overlay.values[at]);
               }

               if ((mask & 2L) != 0) {
                  out.writeInt(overlay.values[at + 1]);
               }

               if ((mask & 4L) != 0) {
                  out.writeInt(overlay.values[at + 2]);
               }

               if ((mask & 8L) != 0) {
                  out.writeShort(overlay.values[at + 3]);
               }

               if ((mask & 16L) != 0) {
                  out.writeInt(overlay.values[at + 4]);
               }

               if ((mask & 32L) != 0) {
                  out.writeByte(overlay.values[at + 5]);
               }

               for (int k = 0; k < LodBuilder.GROUND_DEPTH; k++) {
                  if ((layers >>> k & 1) != 0) {
                     out.writeInt(overlay.values[at + 6 + k]);
                  }
               }
            }

            int trees = out.size();
            OVERLAY_COLUMN_BYTES.add(trees - start);
            out.writeShort(overlay.sections.size());
            for (Map.Entry<Integer, long[]> section : overlay.sections.entrySet()) {
               // Its blocks' ids once (a palette), then each block: how far past the last one (a varint), its palette index.
               long[] entries = section.getValue();
               it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap index = new it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap();
               index.defaultReturnValue(-1);
               it.unimi.dsi.fastutil.ints.IntArrayList palette = new it.unimi.dsi.fastutil.ints.IntArrayList();
               for (long entry : entries) {
                  int block = (int)(entry >>> 12);
                  if (index.putIfAbsent(block, palette.size()) == -1) {
                     palette.add(block);
                  }
               }

               out.writeShort(section.getKey());
               out.writeShort(palette.size());
               for (int p = 0; p < palette.size(); p++) {
                  out.writeInt(palette.getInt(p));
               }

               out.writeShort(entries.length);
               int last = -1;
               boolean wide = palette.size() > 256;
               for (long entry : entries) {
                  int at = (int)(entry & 0xFFF);
                  writeVarInt(out, at - last - 1);
                  last = at;
                  int p = index.get((int)(entry >>> 12));
                  if (wide) {
                     out.writeShort(p);
                  } else {
                     out.writeByte(p);
                  }
               }
            }

            OVERLAY_TREE_BYTES.add(out.size() - trees);
            OVERLAY_CHUNKS.increment();
         }
      } finally {
         deflater.end();
      }

      OVERLAY_SENT_BYTES.add(bytes.size());
      return bytes.toByteArray();
   }

   private static void writeVarInt(DataOutputStream out, int value) throws IOException {
      while ((value & ~0x7F) != 0) {
         out.writeByte(value & 0x7F | 0x80);
         value >>>= 7;
      }

      out.writeByte(value);
   }

   private static int readVarInt(DataInputStream in) throws IOException {
      int value = 0;
      for (int shift = 0; shift < 32; shift += 7) {
         int b = in.readByte();
         value |= (b & 0x7F) << shift;
         if ((b & 0x80) == 0) {
            return value;
         }
      }

      throw new IOException("a varint too long");
   }

   private static void writeBiomes(DataOutputStream out, Map<Integer, String> biomes) throws IOException {
      out.writeInt(biomes.size());
      for (Map.Entry<Integer, String> biome : biomes.entrySet()) {
         out.writeShort(biome.getKey());
         out.writeUTF(biome.getValue());
      }
   }

   private static Map<Integer, String> readBiomes(DataInputStream data) throws IOException {
      Map<Integer, String> biomes = new HashMap<>();
      int count = data.readInt();
      for (int i = 0; i < count; i++) {
         int biome = data.readShort() & 0xFFFF;
         biomes.put(biome, data.readUTF());
      }

      return biomes;
   }

   /** A SAMPLES as read (after its kind and id): the sender's ids, the biomes by their sender's id. */
   public record SampleTile(int tx, int tz, int stride, int dither, boolean stepSides, VoxyWriter.Samples samples, Map<Integer, String> biomes) {
   }

   public static SampleTile readSamples(DataInputStream in) throws IOException {
      byte[] rest = in.readAllBytes();
      try (DataInputStream data = new DataInputStream(new java.io.BufferedInputStream(new InflaterInputStream(new ByteArrayInputStream(rest)), 1 << 14))) {
         int tx = data.readInt();
         int tz = data.readInt();
         int stride = data.readInt();
         int dither = data.readByte();
         boolean stepSides = data.readBoolean();
         Map<Integer, String> biomes = readBiomes(data);
         int count = data.readInt();
         if (count != VoxyWriter.Samples.COUNT) {
            throw new IOException("a tile of " + count + " samples");
         }

         VoxyWriter.Samples samples = new VoxyWriter.Samples();
         for (int i = 0; i < count; i++) {
            samples.ground[i] = data.readInt();
            samples.surface[i] = data.readInt();
            samples.fluid[i] = data.readInt();
            samples.biome[i] = data.readShort() & 0xFFFF;
            samples.below[i] = data.readInt();
            samples.highest[i] = data.readInt();
            int flags = data.readByte();
            samples.soil[i] = (flags & 1) != 0;
            // A sender before voxySnowDepth: snow without its depth, one layer.
            samples.snow[i] = (byte)((flags & 2) == 0 ? 0 : Math.max(1, Math.min(8, flags >> 4 & 15)));
            samples.ice[i] = (flags & 4) != 0;
            samples.rough[i] = (flags & 8) != 0;
            for (int k = 0; k < LodBuilder.GROUND_DEPTH; k++) {
               samples.layers[i * LodBuilder.GROUND_DEPTH + k] = data.readInt();
            }
         }

         return new SampleTile(tx, tz, stride, dither, stepSides, samples, biomes);
      }
   }

   /** An OVERLAYS as read (after its kind and id): the sender's ids, the biomes by their sender's id. */
   public record OverlayBatch(List<VoxyWriter.Overlay> overlays, Map<Integer, String> biomes) {
   }

   public static OverlayBatch readOverlays(DataInputStream in) throws IOException {
      byte[] rest = in.readAllBytes();
      try (DataInputStream data = new DataInputStream(new java.io.BufferedInputStream(new InflaterInputStream(new ByteArrayInputStream(rest)), 1 << 16))) {
         Map<Integer, String> biomes = readBiomes(data);
         int count = data.readInt();
         if (count < 0 || count > 1 << 16) {
            throw new IOException("a batch of " + count + " overlays");
         }

         List<VoxyWriter.Overlay> overlays = new ArrayList<>(count);
         for (int o = 0; o < count; o++) {
            VoxyWriter.Overlay overlay = new VoxyWriter.Overlay();
            overlay.cx = data.readInt();
            overlay.cz = data.readInt();
            overlay.treeTop = data.readInt();
            overlay.highest = data.readInt();
            int columns = data.readShort() & 0xFFFF;
            if (columns > 256) {
               throw new IOException("an overlay of " + columns + " columns");
            }

            overlay.columns = new int[columns];
            overlay.masks = new long[columns];
            overlay.values = new int[columns * VoxyWriter.Overlay.FIELDS];
            for (int i = 0; i < columns; i++) {
               int at = i * VoxyWriter.Overlay.FIELDS;
               overlay.columns[i] = data.readByte() & 0xFF;
               int fields = data.readByte() & 0xFF;
               int layers = (fields & 0x40) != 0 ? data.readInt() : 0;
               long mask = fields & 0x3F | (layers & 0xFFFFFFFFL) << 6;
               overlay.masks[i] = mask;
               if ((mask & 1L) != 0) {
                  overlay.values[at] = data.readInt();
               }

               if ((mask & 2L) != 0) {
                  overlay.values[at + 1] = data.readInt();
               }

               if ((mask & 4L) != 0) {
                  overlay.values[at + 2] = data.readInt();
               }

               if ((mask & 8L) != 0) {
                  overlay.values[at + 3] = data.readShort() & 0xFFFF;
               }

               if ((mask & 16L) != 0) {
                  overlay.values[at + 4] = data.readInt();
               }

               if ((mask & 32L) != 0) {
                  overlay.values[at + 5] = data.readByte();
               }

               for (int k = 0; k < LodBuilder.GROUND_DEPTH; k++) {
                  if ((layers >>> k & 1) != 0) {
                     overlay.values[at + 6 + k] = data.readInt();
                  }
               }
            }

            int sections = data.readShort() & 0xFFFF;
            for (int n = 0; n < sections; n++) {
               int y = data.readShort();
               int[] palette = new int[data.readShort() & 0xFFFF];
               for (int p = 0; p < palette.length; p++) {
                  palette[p] = data.readInt();
               }

               int entryCount = data.readShort() & 0xFFFF;
               long[] entries = new long[entryCount];
               boolean wide = palette.length > 256;
               int last = -1;
               for (int i = 0; i < entryCount; i++) {
                  int at = last + 1 + readVarInt(data);
                  if (at > 0xFFF) {
                     throw new IOException("a block past its section");
                  }

                  last = at;
                  int p = wide ? data.readShort() & 0xFFFF : data.readByte() & 0xFF;
                  entries[i] = (palette[p] & 0xFFFFFFFFL) << 12 | at;
               }

               overlay.sections.put(y, entries);
            }

            overlays.add(overlay);
         }

         return new OverlayBatch(overlays, biomes);
      }
   }

   /** What a PART's receiver makes of each id: the sender's id (block state id, biome name, light) to its own. */
   public interface Remap {
      long id(int light, int blockStateId, String biome);
   }

   /** Where a PART's sections go, their ids remapped. */
   public interface SectionSink {
      void section(int x, int y, int z, int nonAir, long[] ids);
   }

   /** A PART's sections (after its kind and id, read by the caller), each palette entry remapped once. */
   public static int readPart(DataInputStream in, Remap remap, SectionSink sink) throws IOException {
      byte[] rest = in.readAllBytes();
      try (DataInputStream data = new DataInputStream(new java.io.BufferedInputStream(new InflaterInputStream(new ByteArrayInputStream(rest)), 1 << 16))) {
         Map<Integer, String> biomes = new HashMap<>();
         int biomeCount = data.readInt();
         for (int i = 0; i < biomeCount; i++) {
            int biome = data.readShort() & 0xFFFF;
            biomes.put(biome, data.readUTF());
         }

         int size = data.readInt();
         long[] palette = new long[size];
         for (int i = 0; i < size; i++) {
            long value = data.readLong();
            int light = (int)(value >>> 56 & 0xFF);
            int block = (int)(value >>> 27 & 0xFFFFF);
            int biome = (int)(value >>> 47 & 0x1FF);
            palette[i] = remap.id(light, block, block == 0 ? null : biomes.getOrDefault(biome, "minecraft:plains"));
         }

         int width = size <= 256 ? 1 : size <= 65536 ? 2 : 4;
         int sections = data.readInt();
         long[] ids = new long[4096];
         byte[] row = new byte[4096 * width];
         for (int s = 0; s < sections; s++) {
            int x = data.readInt();
            int y = data.readInt();
            int z = data.readInt();
            int nonAir = data.readInt();
            data.readFully(row);
            for (int i = 0, b = 0; i < 4096; i++) {
               int at;
               if (width == 1) {
                  at = row[b++] & 0xFF;
               } else if (width == 2) {
                  at = (row[b++] & 0xFF) << 8 | row[b++] & 0xFF;
               } else {
                  at = (row[b++] & 0xFF) << 24 | (row[b++] & 0xFF) << 16 | (row[b++] & 0xFF) << 8 | row[b++] & 0xFF;
               }

               ids[i] = palette[at];
            }

            sink.section(x, y, z, nonAir, ids);
         }

         return sections;
      }
   }
}
