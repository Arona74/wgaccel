package com.wgaccel;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import com.wgaccel.stats.Reporter;
import java.util.List;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;

/**
 * {@code /wgaccel}: the run's summary in the chat and the log. {@code /wgaccel reset}: logs that summary and starts a
 * new run (do this just before {@code /chunky start} for a benchmark). {@code /wgaccel profile [seconds]}: where the
 * generation threads' time goes ({@link com.wgaccel.stats.WorkerProfile}).
 */
public final class WgaCommands {
   private WgaCommands() {
   }

   /**
    * {@code /wgaccel serverlods [status|pause|resume|threads n|index]} (operators): the Voxy LODs this server sends its
    * players. index: the region files counted again (after a pregeneration while the server runs: the players' games then
    * ask again for their GPU-only chunks there, sent as saved).
    */
   private static int serverLods(CommandContext<CommandSourceStack> context, String action, int count) {
      com.wgaccel.gen.RemoteLods lods = com.wgaccel.gen.RemoteLods.get();
      if (lods == null) {
         context.getSource().sendFailure(Component.literal("Server LODs are off (voxyServerLods, a dedicated server without Voxy Server Side)"));
         return 0;
      }

      if ("pause".equals(action)) {
         lods.paused(true);
      } else if ("resume".equals(action)) {
         lods.paused(false);
      } else if ("threads".equals(action)) {
         lods.threads(count);
      } else if ("index".equals(action)) {
         String indexed = "Server LODs: " + lods.index();
         context.getSource().sendSuccess(() -> Component.literal(indexed), false);
         return 1;
      }

      String line = "Server LODs: " + lods.status();
      WorldgenAccelerator.LOG.info(LevelLogger.ALWAYS, "WGA " + line);
      context.getSource().sendSuccess(() -> Component.literal(line), false);
      return 1;
   }

   public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
      dispatcher.register(Commands.literal("wgaccel")
         .executes(context -> show(context, Reporter.summary()))
         .then(Commands.literal("reset").executes(context -> {
            List<String> before = Reporter.reset(Reporter.timeLabel());
            before.forEach(WorldgenAccelerator.LOG::info);
            context.getSource().sendSuccess(() -> Component.literal("Worldgen Accelerator: new measurement started (the last one is in the log)"), false);
            return 1;
         }))
         .then(Commands.literal("serverlods").requires(com.wgaccel.platform.Mc::isOp)
            .executes(context -> serverLods(context, null, 0))
            .then(Commands.literal("status").executes(context -> serverLods(context, null, 0)))
            .then(Commands.literal("pause").executes(context -> serverLods(context, "pause", 0)))
            .then(Commands.literal("resume").executes(context -> serverLods(context, "resume", 0)))
            .then(Commands.literal("index").executes(context -> serverLods(context, "index", 0)))
            .then(Commands.literal("threads").then(Commands.argument("count", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 64))
               .executes(context -> serverLods(context, "threads", com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context, "count"))))))
         .then(Commands.literal("profile")
            .executes(context -> profile(context, 60))
            .then(Commands.argument("seconds", com.mojang.brigadier.arguments.IntegerArgumentType.integer(5, 600))
               .executes(context -> profile(context, com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context, "seconds")))))
         .then(Commands.literal("lod").then(Commands.literal("bench")
            .executes(context -> lodBench(context, 16, 2, 1))
            .then(Commands.argument("radius", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 1024))
               .executes(context -> lodBench(context, com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context, "radius"), 2, 1))
               .then(Commands.argument("threads", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 16))
                  .executes(context -> lodBench(context, com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context, "radius"),
                     com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context, "threads"), 1))
                  .then(Commands.argument("stride", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 256))
                     .executes(context -> lodBench(context, com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context, "radius"),
                        com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context, "threads"),
                        com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context, "stride")))))))
            .then(Commands.literal("horizon").then(Commands.argument("radius", com.mojang.brigadier.arguments.IntegerArgumentType.integer(16, 4096))
               .then(Commands.argument("threads", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 16))
                  .executes(context -> lodHorizon(context, com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context, "radius"),
                     com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context, "threads"), false))
                  .then(Commands.literal("fine").executes(context -> lodHorizon(context, com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context, "radius"),
                     com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context, "threads"), true))))))
            .then(Commands.literal("dh")
               .executes(context -> lodDh(context, 4, 16, 4))
               .then(Commands.argument("detail", com.mojang.brigadier.arguments.IntegerArgumentType.integer(0, 12))
                  .executes(context -> lodDh(context, com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context, "detail"), 16, 4))
                  .then(Commands.argument("sections", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 1024))
                     .executes(context -> lodDh(context, com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context, "detail"), com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context, "sections"), 4))
                     .then(Commands.argument("threads", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 16))
                        .executes(context -> lodDh(context, com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context, "detail"), com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context, "sections"),
                           com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context, "threads")))))))
            .then(Commands.literal("trees")
               .executes(context -> lodTrees(context, 8))
               .then(Commands.argument("radius", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 32))
                  .executes(context -> lodTrees(context, com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context, "radius")))))
            .then(Commands.literal("view")
               .executes(context -> lodView(context, !com.wgaccel.gen.LodView.on()))
               .then(Commands.literal("on").executes(context -> lodView(context, true)))
               .then(Commands.literal("off").executes(context -> lodView(context, false))))
            .then(Commands.literal("voxy")
               .executes(context -> lodVoxy(context, 64, 4, 1, 0))
               .then(Commands.literal("stop").executes(context -> com.wgaccel.gen.VoxyLodGenerator.stop(reporter(context)) ? 1 : 0))
               .then(Commands.literal("reset").executes(context -> {
                  if (com.wgaccel.gen.VoxyAuto.farland()) {
                     reporter(context).accept(FARLAND_DRAWS);
                     return 0;
                  }

                  int count = com.wgaccel.gen.VoxyAuto.reset();
                  reporter(context).accept(count < 0 ? "WGA Voxy LOD generator: the automatic generator is not running (Voxy not installed)"
                     : "WGA Voxy LOD generator: " + count + " tiles done forgotten; the automatic generator makes them again");
                  return count < 0 ? 0 : 1;
               }))
               .then(Commands.argument("radius", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 4096))
                  .executes(context -> lodVoxy(context, com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context, "radius"), 4, 1, 0))
                  .then(Commands.argument("threads", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 32))
                     .executes(context -> lodVoxy(context, com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context, "radius"), com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context, "threads"), 1, 0))
                     .then(Commands.argument("stride", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 256))
                        .executes(context -> lodVoxy(context, com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context, "radius"), com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context, "threads"),
                           com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context, "stride"), 0))
                        .then(Commands.argument("from", com.mojang.brigadier.arguments.IntegerArgumentType.integer(0, 4096))
                           .executes(context -> lodVoxy(context, com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context, "radius"), com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context, "threads"),
                              com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context, "stride"), com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context, "from"))))))))));
   }

   /** {@code /wgaccel lod trees [radius]}: real trees per chunk by biome around the caller vs the Voxy LODs' ({@link com.wgaccel.gen.LodTreeStats}). */
   private static int lodTrees(CommandContext<CommandSourceStack> context, int radius) {
      CommandSourceStack source = context.getSource();
      net.minecraft.core.BlockPos at = net.minecraft.core.BlockPos.containing(source.getPosition());
      java.util.function.Consumer<String> out = reporter(context);
      com.wgaccel.gen.VoxyWriter writer = com.wgaccel.gen.VoxyAuto.writer();
      if (writer == null) {
         com.wgaccel.gen.LodTreeStats.compare(source.getLevel(), at, radius).forEach(out);
         return 1;
      }

      // The LODs' trees for the same chunks worked out first (off the server thread: the GPU columns), then compared there.
      int cx0 = at.getX() >> 4;
      int cz0 = at.getZ() >> 4;
      Thread survey = new Thread(() -> {
         try {
            com.wgaccel.gen.LodBuilder.Worker worker = writer.worker(() -> !source.getServer().isRunning());
            for (int tx = Math.floorDiv(cx0 - radius, com.wgaccel.gen.VoxyWriter.TILE); tx <= Math.floorDiv(cx0 + radius, com.wgaccel.gen.VoxyWriter.TILE); tx++) {
               for (int tz = Math.floorDiv(cz0 - radius, com.wgaccel.gen.VoxyWriter.TILE); tz <= Math.floorDiv(cz0 + radius, com.wgaccel.gen.VoxyWriter.TILE); tz++) {
                  writer.survey(worker, tx, tz, (x, z) -> Math.abs(x - cx0) <= radius && Math.abs(z - cz0) <= radius);
               }
            }
         } catch (RuntimeException failure) {
            WorldgenAccelerator.LOG.warn("WGA trees per chunk: the LODs' trees could not be worked out", failure);
         }

         source.getServer().execute(() -> com.wgaccel.gen.LodTreeStats.compare(source.getLevel(), at, radius).forEach(out));
      }, "WGA tree survey");
      survey.setDaemon(true);
      survey.start();
      return 1;
   }

   /** Report lines to the log (ALWAYS: they share their text up to the first digit) and to the caller. */
   private static java.util.function.Consumer<String> reporter(CommandContext<CommandSourceStack> context) {
      CommandSourceStack source = context.getSource();
      return line -> {
         WorldgenAccelerator.LOG.info(LevelLogger.ALWAYS, line);
         source.getServer().execute(() -> source.sendSuccess(() -> Component.literal(line), false));
      };
   }

   /**
    * {@code /wgaccel lod voxy [radius] [threads] [stride] [from]}: Voxy's LODs of the square of chunks around the caller
    * (radius in chunks; with from, a ring: chunks nearer than from left out) made from the GPU columns ({@link
    * com.wgaccel.gen.VoxyLodGenerator}), one column every stride blocks (1-16; 32, 64, 128 or 256: one column every
    * stride / 16 chunks, the heights between interpolated); {@code /wgaccel lod voxy stop} stops it. With Voxy installed.
    */
   /** {@code /wgaccel lod view [on|off]}: Voxy's or AFAICS's terrain tinted by what made each LOD ({@link com.wgaccel.gen.LodView}). */
   private static int lodView(CommandContext<CommandSourceStack> context, boolean on) {
      java.util.function.Consumer<String> out = reporter(context);
      if (!context.getSource().getServer().isSingleplayer()) {
         out.accept("WGA LOD view: singleplayer only (it reads this game's generator)");
         return 0;
      }

      com.wgaccel.gen.LodView.set(on);
      if (!on) {
         out.accept("WGA LOD view: off");
         return 1;
      }

      if (!com.wgaccel.gen.LodView.patched()) {
         out.accept("WGA LOD view: on, but the terrain shaders of Voxy or AFAICS were not patched (not this version of it, or not drawing yet; see the log)");
         return 1;
      }

      out.accept(com.wgaccel.gen.VoxyAuto.viewRadius() > 0 || com.wgaccel.platform.Platform.get().isModLoaded("afaics") ? "WGA LOD view: on" : "WGA LOD view: on (the generator has no rings yet)");
      return 1;
   }

   /** {@code /wgaccel lod horizon <radius> <threads> [fine]}: voxyHorizon's land timed, without Voxy, and drawn to a picture. */
   private static int lodHorizon(CommandContext<CommandSourceStack> context, int radius, int threads, boolean fine) {
      java.util.function.Consumer<String> report = reporter(context);
      net.minecraft.server.level.ServerLevel level = context.getSource().getLevel();
      Thread bench = new Thread(() -> com.wgaccel.gen.VoxyHorizon.bench(level, radius, threads, fine, report), "WGA horizon bench");
      bench.setDaemon(true);
      bench.start();
      return 1;
   }

   private static final String FARLAND_DRAWS = "WGA Voxy LOD generator: off, Farland is installed and draws Voxy's distant land (/farland)";

   private static int lodVoxy(CommandContext<CommandSourceStack> context, int radius, int threads, int stride, int from) {
      if (com.wgaccel.gen.VoxyAuto.farland()) {
         reporter(context).accept(FARLAND_DRAWS);
         return 0;
      }

      CommandSourceStack source = context.getSource();
      java.util.function.Consumer<String> report = reporter(context);
      if (Integer.bitCount(stride) != 1) {
         report.accept("WGA Voxy LOD generator: the stride is a power of two: 1 to 16, or 32 to 256 (one column every stride / 16 chunks)");
         return 0;
      }

      return com.wgaccel.gen.VoxyLodGenerator.start(source.getLevel(), net.minecraft.util.Mth.floor(source.getPosition().x) >> 4,
         net.minecraft.util.Mth.floor(source.getPosition().z) >> 4, radius, from, threads, stride, report) ? 1 : 0;
   }

   /**
    * {@code /wgaccel lod dh [detail] [sections] [threads]}: Distant Horizons' LOD sections around the caller made by the
    * GPU LOD generator ({@link com.wgaccel.gen.DhLodGenerator}), each column checked as DH checks it; with DH installed.
    */
   private static int lodDh(CommandContext<CommandSourceStack> context, int detail, int sections, int threads) {
      CommandSourceStack source = context.getSource();
      net.minecraft.server.level.ServerLevel level = source.getLevel();
      java.util.function.Consumer<String> report = line -> {
         WorldgenAccelerator.LOG.info(LevelLogger.ALWAYS, line);
         level.getServer().execute(() -> source.sendSuccess(() -> Component.literal(line), false));
      };
      if (!com.wgaccel.platform.Platform.get().isModLoaded("distanthorizons")) {
         report.accept("WGA Distant Horizons bench: Distant Horizons is not installed");
         return 0;
      }

      return com.wgaccel.gen.DhLodGenerator.bench(level, net.minecraft.util.Mth.floor(source.getPosition().x) >> 4,
         net.minecraft.util.Mth.floor(source.getPosition().z) >> 4, detail, sections, threads, report) ? 1 : 0;
   }

   /**
    * {@code /wgaccel lod bench [radius] [threads] [stride]}: the LOD prototype around the caller, radius in chunks, one
    * column in stride x stride ({@link com.wgaccel.gen.LodColumns}).
    */
   private static int lodBench(CommandContext<CommandSourceStack> context, int radius, int threads, int stride) {
      CommandSourceStack source = context.getSource();
      net.minecraft.server.level.ServerLevel level = source.getLevel();
      int chunkX = net.minecraft.util.Mth.floor(source.getPosition().x) >> 4;
      int chunkZ = net.minecraft.util.Mth.floor(source.getPosition().z) >> 4;
      java.util.function.Consumer<String> report = line -> {
         // ALWAYS: the bench's lines share their text up to the first digit, which the logger otherwise keeps once.
         WorldgenAccelerator.LOG.info(LevelLogger.ALWAYS, line);
         level.getServer().execute(() -> source.sendSuccess(() -> Component.literal(line), false));
      };
      return com.wgaccel.gen.LodColumns.bench(level, chunkX, chunkZ, radius, threads, stride, report) ? 1 : 0;
   }

   private static int profile(CommandContext<CommandSourceStack> context, int seconds) {
      boolean started = com.wgaccel.stats.WorkerProfile.start(seconds);
      context.getSource().sendSuccess(() -> Component.literal(started
         ? "Worldgen Accelerator: profiling the generation threads for " + seconds + " s (the result goes to the log)"
         : "Worldgen Accelerator: a profile is already running"), false);
      return started ? 1 : 0;
   }

   private static int show(CommandContext<CommandSourceStack> context, List<String> lines) {
      for (String line : lines) {
         WorldgenAccelerator.LOG.info(line);
         context.getSource().sendSuccess(() -> Component.literal(line), false);
      }

      return 1;
   }
}
