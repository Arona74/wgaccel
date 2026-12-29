package com.wgaccel.gen;

import com.wgaccel.Config;
import com.wgaccel.platform.Mc;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;

/**
 * What the features make of the ground's top block (Conquest of Arborea's beaches, Lithos's ground cover...), learnt from
 * the full detail chunks and shown in the far rings, where those features do not run: without it the sand turned white and
 * the grass another green in a straight line at the near ring's edge. By biome, block and height over the sea; kept on disk
 * beside the horizon's looks ({@link HorizonLooks}).
 */
final class LearntGround {
   private static final int SLOTS = 64;
   /** Columns seen before a kind of ground is trusted; finals rarer than this share are spots (a boulder), not ground. */
   private static final int ENOUGH = 48;
   private static final double RARE = 0.03;
   private static final long KEPT_TOTAL = 4096;
   private static final int ANY = 15;

   private record Key(Holder<Biome> biome, int block, int height) {
   }

   private static final class Finals {
      final Map<Integer, LongAdder> counts = new ConcurrentHashMap<>();
      final LongAdder total = new LongAdder();
      /** The finals in SLOTS equal shares, made from this many columns. */
      volatile int[] slots;
      volatile long made;

      void add(int block, long n) {
         this.counts.computeIfAbsent(block, key -> new LongAdder()).add(n);
         this.total.add(n);
      }

      /** Null: too few seen. */
      int[] slots() {
         int[] slots = this.slots;
         long total = this.total.sum();
         if (total < ENOUGH || slots != null && total < this.made * 2) {
            return slots;
         }

         List<Map.Entry<Integer, Long>> all = new ArrayList<>();
         long kept = 0;
         for (Map.Entry<Integer, LongAdder> entry : this.counts.entrySet()) {
            long n = entry.getValue().sum();
            if (n >= total * RARE) {
               all.add(Map.entry(entry.getKey(), n));
               kept += n;
            }
         }

         if (all.isEmpty()) {
            return slots;
         }

         all.sort(Map.Entry.<Integer, Long>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()));
         slots = new int[SLOTS];
         int i = 0;
         long before = 0;
         for (Map.Entry<Integer, Long> entry : all) {
            before += entry.getValue();
            for (; i < SLOTS && i * kept < before * SLOTS; i++) {
               slots[i] = entry.getKey();
            }
         }

         this.made = total;
         this.slots = slots;
         return slots;
      }
   }

   private final VoxyWriter writer;
   private final int sea;
   private final Map<Key, Finals> known = new ConcurrentHashMap<>();
   private final Map<Integer, BlockState> states = new ConcurrentHashMap<>();
   private static final BlockState NOT_FULL = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
   private final Map<BlockState, BlockState> full = new ConcurrentHashMap<>();
   private volatile boolean read;
   private Path file;

   LearntGround(VoxyWriter writer) {
      this.writer = writer;
      this.sea = writer.level.getChunkSource().getGenerator().getSeaLevel() - 1;
   }

   private int height(int ground) {
      int over = ground - this.sea;
      return over < -8 ? 0 : over < 0 ? 1 : over < 8 ? 2 + over : over < 16 ? 10 : over < 32 ? 11 : 12;
   }

   /** A full detail column's top block before its features (and its state) and after them. */
   void learn(Holder<Biome> biome, int ground, int before, BlockState state, int after, BlockState afterState) {
      if (state == null || afterState == null || biome == null) {
         return;
      }

      if (after != before) {
         BlockState full = this.full.computeIfAbsent(afterState, LearntGround::full);
         after = full == NOT_FULL ? before : this.writer.target.block(full);
         afterState = full == NOT_FULL ? state : full;
      }

      this.states.putIfAbsent(before, state);
      this.states.putIfAbsent(after, afterState);
      this.finals(new Key(biome, before, this.height(ground))).add(after, 1);
      this.finals(new Key(biome, before, ANY)).add(after, 1);
      this.finals(new Key(null, before, this.height(ground))).add(after, 1);
   }

   /**
    * The block as a whole cube: a far voxel is 2 blocks or more, one of a layer or a slab would be a dent in the ground with
    * its sides open. Its most layers, a double slab; NOT_FULL when it has no such state.
    */
   private static BlockState full(BlockState state) {
      if (whole(state)) {
         return state;
      }

      for (net.minecraft.world.level.block.state.properties.Property<?> property : state.getProperties()) {
         if (property.getName().equals("layers") || property.getName().equals("type")) {
            for (BlockState other : state.getBlock().getStateDefinition().getPossibleStates()) {
               if (whole(other) && same(state, other, property)) {
                  return other;
               }
            }
         }
      }

      return NOT_FULL;
   }

   private static boolean same(BlockState a, BlockState b, net.minecraft.world.level.block.state.properties.Property<?> but) {
      for (net.minecraft.world.level.block.state.properties.Property<?> property : a.getProperties()) {
         if (property != but && !a.getValue(property).equals(b.getValue(property))) {
            return false;
         }
      }

      return true;
   }

   private static boolean whole(BlockState state) {
      return state.getFluidState().isEmpty() && net.minecraft.world.level.block.Block.isShapeFullBlock(
         state.getShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, net.minecraft.core.BlockPos.ZERO));
   }

   BlockState state(int block) {
      return this.states.get(block);
   }

   private Finals finals(Key key) {
      return this.known.computeIfAbsent(key, k -> new Finals());
   }

   /** What the features would leave of this top block, by this random number (0 to 1); itself when nothing is known. */
   int shown(Holder<Biome> biome, int ground, int block, double random) {
      this.read();
      int[] slots = this.slots(new Key(biome, block, this.height(ground)));
      if (slots == null) {
         slots = this.slots(new Key(null, block, this.height(ground)));
      }

      if (slots == null) {
         slots = this.slots(new Key(biome, block, ANY));
      }

      return slots == null ? block : slots[(int)(random * SLOTS)];
   }

   private int[] slots(Key key) {
      Finals finals = this.known.get(key);
      return finals == null ? null : finals.slots();
   }

   /** The settings that decide what the near ring's features do: another file's first line, another ground. */
   private static String settings() {
      return "#" + List.of(Config.VOXY_LITHOS.get(), Config.VOXY_LITHOS_STRATA.get(), Config.VOXY_LITHOS_LAYERED_STONE.get(), Config.VOXY_LITHOS_CLIFF_STONE.get(),
         Config.VOXY_LITHOS_GROUND_COVER.get(), Config.VOXY_LITHOS_VEGETATION_FILL.get(), Config.VOXY_PLANTS.get(), Config.VOXY_ARONA_LAYERS.get(),
         Config.VOXY_TERRAIN_FEATURES.get());
   }

   private void read() {
      if (this.read) {
         return;
      }

      synchronized (this) {
         if (this.read) {
            return;
         }

         try {
            Path looks = HorizonLooks.file(this.writer.level);
            if (looks == null) {
               return;
            }

            this.file = looks.resolveSibling(looks.getFileName().toString().replace("horizon-", "ground-"));
            List<String> lines = HorizonLooks.read(this.file);
            if (!lines.isEmpty() && lines.get(0).equals(settings())) {
               Map<String, Holder<Biome>> biomes = new HashMap<>();
               for (Holder<Biome> biome : this.writer.level.getChunkSource().getGenerator().getBiomeSource().possibleBiomes()) {
                  biomes.put(biome.getRegisteredName(), biome);
               }

               for (String line : lines.subList(1, lines.size())) {
                  this.line(line.split("\\|", -1), biomes);
               }
            }
         } finally {
            this.read = this.file != null || GpuSurface.sourceDigest() != null;
         }
      }
   }

   private void line(String[] part, Map<String, Holder<Biome>> biomes) {
      try {
         Holder<Biome> biome = part[0].isEmpty() ? null : biomes.get(part[0]);
         if (biome == null && !part[0].isEmpty()) {
            return;
         }

         Finals finals = this.finals(new Key(biome, this.block(part[2]), Integer.parseInt(part[1])));
         for (int i = 3; i + 1 < part.length; i += 2) {
            finals.add(this.block(part[i]), Long.parseLong(part[i + 1]));
         }
      } catch (com.mojang.brigadier.exceptions.CommandSyntaxException | RuntimeException odd) {
         // A block no longer there: learnt again.
      }
   }

   private int block(String text) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
      BlockState state = BlockStateParser.parseForBlock(Mc.blocks(), text, false).blockState();
      int id = this.writer.target.block(state);
      this.states.putIfAbsent(id, state);
      return id;
   }

   void save() {
      this.read();
      if (this.file == null || this.known.isEmpty()) {
         return;
      }

      List<String> lines = new ArrayList<>();
      this.known.forEach((key, finals) -> {
         long total = finals.total.sum();
         if (total < ENOUGH) {
            return;
         }

         // No more than so many columns' weight: another world's ground still counts.
         double share = Math.min(1.0, KEPT_TOTAL / (double)total);
         StringBuilder line = new StringBuilder(key.biome == null ? "" : key.biome.getRegisteredName()).append('|').append(key.height).append('|')
            .append(BlockStateParser.serialize(this.states.get(key.block)));
         finals.counts.forEach((block, n) -> {
            long kept = Math.round(n.sum() * share);
            if (kept > 0) {
               line.append('|').append(BlockStateParser.serialize(this.states.get(block))).append('|').append(kept);
            }
         });
         lines.add(line.toString());
      });
      lines.sort(null);
      lines.add(0, settings());
      HorizonLooks.write(this.file, lines);
   }

   synchronized void forget() {
      this.known.clear();
      if (this.file != null) {
         HorizonLooks.delete(this.file);
      }
   }
}
