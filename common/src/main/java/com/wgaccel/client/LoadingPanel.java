package com.wgaccel.client;

import com.wgaccel.Config;
import com.wgaccel.gpu.GpuBackend;
import com.wgaccel.gpu.GpuDevice;
import com.wgaccel.gpu.GpuPrepare;
import com.wgaccel.gpu.GpuSelfTest;
import com.wgaccel.gpu.HipSelfTest;
import com.wgaccel.platform.Platform;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;

/**
 * The world-loading screen's Worldgen Accelerator panels, for the whole screen (0.17.2): at the top the GPU programs'
 * bar, on the left the hardware and the mods that set the speed, on the right the GPU programs as a checklist (compiled,
 * from the disk cache, still being made with its seconds, or disabled, each in its colour). Until 0.17.1 one centred line joined every program and ran off narrow
 * screens, and only while a program was still being made (from the disk cache: a flash of 0.4 s). Vanilla's chunk map
 * and percentage keep the middle.
 */
public final class LoadingPanel {
   private static final int WHITE = WgaTheme.TEXT;
   private static final int GREY = WgaTheme.MUTED;
   private static final int HEADER = WgaTheme.GOLD;
   private static final int DONE = WgaTheme.OK;
   private static final int CACHED = WgaTheme.JADE;
   private static final int RUNNING = WgaTheme.GOLD_BRIGHT;
   private static final int FAILED = WgaTheme.ERR;
   private static final int MARGIN = 6;
   private static final int PAD = 7;
   /** A program's icon and the gap after it. */
   private static final int ICON = 11;
   private static final int LINE = 11;
   private static final int ROW_GAP = 3;
   /** Half the middle kept clear for vanilla's chunk map and percentage. */
   private static final int MIDDLE = 64;
   /** The CPU's name, read once in the background (OSHI can take a moment); null until then. */
   private static volatile String cpu;
   private static volatile boolean cpuAsked;

   /** Top Horizon mountain range layout. */
   private static final int TOP_BASE_Y = 42;
   private static final int TOP_PEAK_MAX = 26;
   private static final int TOP_WASH_H = 50;
   private static final int RAIL_H = 4;
   private static final int SIDE_TOP_Y = 56;
   /** Cached full-width mountain silhouette + header wash texture. */
   private static Pixels horizonPixels;
   private static int[] horizonState;
   private static float[] horizonAmp;
   private static double shownFraction;
   private static long shownRunId;
   private static long lastFrameNanos;
   private static final GackleMascot GACKLE = new GackleMascot();
   private static long gackleRunId = Long.MIN_VALUE;
   private static int lastRightCardX;
   private static int lastRightCardW;
   private static int lastLeftCardX;
   private static int lastLeftCardW;

   private LoadingPanel() {
   }

   public static void render(Canvas canvas, Font font, int width, int height) {
      top(canvas, font, width);
      left(canvas, font, width, SIDE_TOP_Y);
      right(canvas, font, width, height, SIDE_TOP_Y);
      long runId = GpuPrepare.startedNanos();
      if (runId != gackleRunId) {
         gackleRunId = runId;
         GACKLE.roll(true, false);
      } else {
         GACKLE.ensureRolled(true, false);
      }

      boolean onLeft = GACKLE.spot() == 0 && lastLeftCardW > 36;
      int gx = onLeft ? lastLeftCardX + 8 : lastRightCardX + Math.max(4, lastRightCardW - 38);
      GACKLE.drawAt(canvas, font, gx, SIDE_TOP_Y + 2, onLeft, width, height);
   }

   /** Handles clicks on Gackle during world loading. */
   public static boolean click(double x, double y) {
      return GACKLE.click(x, y);
   }

   /** Full-width Horizon mountain range header, progress fill across the silhouette, and protruding dual chevron rail. */
   private static void top(Canvas canvas, Font font, int width) {
      List<GpuPrepare.Line> lines = GpuPrepare.lines();
      int done = 0;
      int compiled = 0;
      int cached = 0;
      int off = 0;
      boolean compiling = false;
      for (GpuPrepare.Line line : lines) {
         done += line.ended() ? 1 : 0;
         compiled += line.state() == GpuPrepare.State.COMPILED ? 1 : 0;
         cached += line.state() == GpuPrepare.State.CACHED || line.state() == GpuPrepare.State.KEPT ? 1 : 0;
         off += line.state() == GpuPrepare.State.OFF ? 1 : 0;
         compiling |= line.state() == GpuPrepare.State.COMPILING;
      }

      boolean gpu = gpuOn();
      double total = GpuPrepare.totalSeconds();
      boolean active = gpu && GpuPrepare.active();
      boolean ready = gpu && total >= 0.0 && !active;
      long now = System.nanoTime();
      long runId = GpuPrepare.startedNanos();
      double targetFraction = !gpu ? 0.0 : ready ? 1.0 : lines.isEmpty() ? 0.0 : Math.min(0.999, (double)done / lines.size());
      if (runId != shownRunId || lastFrameNanos == 0L) {
         shownRunId = runId;
         shownFraction = targetFraction;
      } else {
         double dt = Math.max(0.0, Math.min(0.1, (now - lastFrameNanos) / 1.0e9));
         double blend = 1.0 - Math.exp(-dt * 10.0);
         shownFraction += (targetFraction - shownFraction) * blend;
         if (Math.abs(targetFraction - shownFraction) < 0.001) {
            shownFraction = targetFraction;
         }
      }

      lastFrameNanos = now;

      int barX = MARGIN;
      int barW = Math.max(80, width - 2 * MARGIN);
      int scale = Math.min(canvas.guiScale(), 2);
      int texW = width * scale;
      int texH = TOP_WASH_H * scale;
      int fillTexX = (int)Math.round(barW * scale * (gpu ? shownFraction : 0.0));
      int[] state = new int[] {texW, texH, barX * scale, barW * scale, fillTexX, ready ? 1 : 0, off > 0 ? 1 : 0, gpu ? 1 : 0};
      if (horizonPixels == null || horizonPixels.width() != texW || horizonPixels.height() != texH) {
         horizonPixels = new Pixels(texW, texH);
         horizonAmp = null;
         horizonState = null;
      }

      if (!java.util.Arrays.equals(state, horizonState)) {
         horizonState = state;
         paintHorizon(horizonPixels, scale, barX * scale, barW * scale, fillTexX, ready, off > 0, gpu);
      }

      canvas.pushScale(1.0F / scale);
      try {
         canvas.pixels(horizonPixels, 0, 0);
      } finally {
         canvas.popScale();
      }

      // Header title (left) and status/breakdown (right) flanking the central peak.
      String titleText = "Worldgen Accelerator";
      String statusText = !gpu ? "CPU improvements only"
         : lines.isEmpty() ? "waiting for the world"
         : total >= 0.0 ? String.format(Locale.ROOT, "GPU ready in %.1f s", total)
         : String.format(Locale.ROOT, "%s  %d / %d", compiling ? "compiling GPU programs" : "loading GPU programs", done, lines.size());
      net.minecraft.network.chat.MutableComponent shown = Component.literal(statusText);
      if (gpu && total >= 0.0) {
         String separator = "  (";
         for (Object[] part : new Object[][] {{compiled, " compiled", DONE}, {cached, " cached", CACHED}, {off, " disabled", FAILED}}) {
            if ((Integer)part[0] > 0) {
               shown.append(separator).append(Component.literal(part[0] + (String)part[1]).withStyle(style -> style.withColor((Integer)part[2] & 0xFFFFFF)));
               separator = ", ";
            }
         }

         if (!separator.equals("  (")) {
            shown.append(")");
         }
      }

      int statusW = font.width(shown);
      if (font.width(titleText) + 10 + statusW > barW - 4) {
         titleText = "WGAccel";
      }

      int textY = 5;
      canvas.text(font, titleText, barX + 2, textY, WgaTheme.GOLD_BRIGHT);
      canvas.text(font, shown, barX + barW - 2 - statusW, textY, ready ? DONE : WHITE);

      if (!gpu) {
         canvas.fill(barX, TOP_BASE_Y, barX + barW, TOP_BASE_Y + 1, WgaTheme.BORDER);
         return;
      }

      // Base Horizon trail rail + protruding dual chevron.
      canvas.fill(barX, TOP_BASE_Y, barX + barW, TOP_BASE_Y + RAIL_H, WgaTheme.BG);
      if (ready) {
         int endCol = off > 0 ? WgaTheme.WARN : DONE;
         canvas.fillGradient(barX, TOP_BASE_Y + 1, barX + barW, TOP_BASE_Y + RAIL_H - 1, WgaTheme.JADE, endCol);
      } else {
         int filled = (int)Math.round(barW * shownFraction);
         if (filled > 0) {
            int mid = barX + (int)Math.round(filled * 0.55);
            if (mid > barX) {
               canvas.fillGradient(barX, TOP_BASE_Y + 1, mid, TOP_BASE_Y + RAIL_H - 1, WgaTheme.JADE_SOFT, WgaTheme.JADE);
            }

            if (barX + filled > mid) {
               canvas.fillGradient(mid, TOP_BASE_Y + 1, barX + filled, TOP_BASE_Y + RAIL_H - 1, WgaTheme.JADE, WgaTheme.GOLD_BRIGHT);
            }
         }

         // Faint jade light running ahead of the chevron while shaders compile.
         int from = barX + filled + 6;
         if (active && from < barX + barW) {
            int span = barX + barW - from + 28;
            int sweep = from + (int)((now - runId) / 15_000_000L % span) - 28;
            int start = Math.max(from, sweep);
            int end = Math.min(barX + barW, sweep + 28);
            if (end > start) {
               canvas.fillGradient(start, TOP_BASE_Y + 1, end, TOP_BASE_Y + RAIL_H - 1, WgaTheme.faded(WgaTheme.JADE, 0.0), WgaTheme.faded(WgaTheme.JADE, 0.38));
            }
         }

         int tip = barX + Math.max(12, Math.min(barW, filled + 2));
         canvas.dualChevron(tip, TOP_BASE_Y * 2 + RAIL_H, RAIL_H, WgaTheme.GOLD_BRIGHT, WgaTheme.JADE, active);
      }
   }

   /** Paints the soft dark header wash, faceted multi-peak FTF mountain silhouette, progress fill, and metallic ridge. */
   private static void paintHorizon(Pixels px, int scale, int barX, int barW, int fillW, boolean ready, boolean hasOff, boolean gpu) {
      int w = px.width();
      int h = px.height();
      int baseY = TOP_BASE_Y * scale;
      double peakMax = TOP_PEAK_MAX * scale;
      if (horizonAmp == null || horizonAmp.length != barW) {
         horizonAmp = new float[barW];
         for (int i = 0; i < barW; i++) {
            double u = barW > 1 ? (double)i / (barW - 1) : 0.5;
            double c1 = Math.max(0.0, 1.0 - Math.abs(u - 0.50) / 0.085) * 1.00;
            double c2 = Math.max(0.0, 1.0 - Math.abs(u - 0.42) / 0.055) * 0.62;
            double c3 = Math.max(0.0, 1.0 - Math.abs(u - 0.58) / 0.055) * 0.62;
            double l1 = Math.max(0.0, 1.0 - Math.abs(u - 0.18) / 0.070) * 0.78;
            double l2 = Math.max(0.0, 1.0 - Math.abs(u - 0.28) / 0.060) * 0.48;
            double r1 = Math.max(0.0, 1.0 - Math.abs(u - 0.82) / 0.070) * 0.78;
            double r2 = Math.max(0.0, 1.0 - Math.abs(u - 0.72) / 0.060) * 0.48;
            double edge = Math.max(0.0, Math.sin(u * Math.PI * 11.0) * 0.14 + 0.14);
            horizonAmp[i] = (float)Math.max(Math.max(Math.max(c1, c2), Math.max(c3, l1)), Math.max(Math.max(l2, r1), Math.max(r2, edge)));
         }
      }

      int ridgeColor = !gpu ? WgaTheme.faded(WgaTheme.GOLD_DEEP, 0.55)
         : hasOff && ready ? WgaTheme.faded(WgaTheme.WARN, 0.90)
         : ready ? DONE
         : WgaTheme.faded(WgaTheme.GOLD, 0.78);
      double ridgeThick = Math.max(1.0, 1.25 * scale);
      int denom = Math.max(1, fillW);
      int[] argb = px.argb;

      for (int y = 0; y < h; y++) {
         double washT = (double)y / Math.max(1, h - 1);
         int wash = WgaTheme.faded(WgaTheme.BG, 0.90 * (1.0 - washT * washT));
         int rowOff = y * w;
         for (int x = 0; x < w; x++) {
            int out = wash;
            int local = x - barX;
            if (local >= 0 && local < barW && y <= baseY) {
               double amp = horizonAmp[local];
               double ridgeY = baseY - amp * peakMax;
               double inside = y - ridgeY;
               if (inside > -0.75) {
                  // Subtle FTF-inspired vertical slope shading (left-lit, right-shaded).
                  double slope = local > 0 ? horizonAmp[local] - horizonAmp[local - 1] : 0.0;
                  double facet = slope > 0.0005 ? 1.08 : slope < -0.0005 ? 0.86 : 1.0;
                  double depth = Math.max(0.0, Math.min(1.0, (baseY - y) / Math.max(1.0, peakMax)));
                  int silhouette = WgaTheme.faded(WgaTheme.PANEL, 0.78);
                  out = over(out, WgaTheme.faded(silhouette, inside + 0.75));

                  if (gpu && local < fillW) {
                     double u = Math.max(0.0, Math.min(1.0, (double)local / denom));
                     int fillBase;
                     if (ready) {
                        fillBase = u < 0.5 ? WgaTheme.mix(CACHED, DONE, u / 0.5)
                           : WgaTheme.mix(DONE, hasOff ? WgaTheme.WARN : HEADER, (u - 0.5) / 0.5);
                        fillBase = WgaTheme.faded(fillBase, 0.62 + 0.24 * depth);
                     } else {
                        fillBase = u < 0.65 ? WgaTheme.mix(WgaTheme.JADE_SOFT, CACHED, u / 0.65)
                           : WgaTheme.mix(CACHED, RUNNING, (u - 0.65) / 0.35);
                        fillBase = WgaTheme.faded(fillBase, 0.76 + 0.20 * depth);
                     }

                     if (facet > 1.0) {
                        fillBase = WgaTheme.mix(fillBase, WgaTheme.GOLD_BRIGHT, 0.14) & 0x00FFFFFF | (fillBase & 0xFF000000);
                     } else if (facet < 1.0) {
                        fillBase = WgaTheme.mix(fillBase, WgaTheme.BG, 0.22) & 0x00FFFFFF | (fillBase & 0xFF000000);
                     }

                     double edgeRight = Math.min(1.0, fillW - local);
                     out = over(out, WgaTheme.faded(fillBase, Math.min(inside + 0.75, edgeRight)));
                  }

                  // Crisp metallic ridge outline along the mountain crest.
                  double dist = Math.abs(y - ridgeY);
                  double lineAlpha = ridgeThick - dist;
                  if (lineAlpha > 0.0) {
                     out = over(out, WgaTheme.faded(ridgeColor, lineAlpha));
                  }
               }
            }

            argb[rowOff + x] = out;
         }
      }

      px.version++;
   }

   /** Alpha-over compositing in straight ARGB. */
   private static int over(int under, int over) {
      int oa = over >>> 24;
      if (oa == 0) {
         return under;
      }

      if (oa == 255) {
         return over;
      }

      int ua = under >>> 24;
      int inv = 255 - oa;
      int a = oa + ua * inv / 255;
      if (a == 0) {
         return 0;
      }

      int r = ((over >> 16 & 255) * oa + (under >> 16 & 255) * ua * inv / 255) / a;
      int g = ((over >> 8 & 255) * oa + (under >> 8 & 255) * ua * inv / 255) / a;
      int b = ((over & 255) * oa + (under & 255) * ua * inv / 255) / a;
      return a << 24 | r << 16 | g << 8 | b;
   }

   /**
    * The hardware and the mods that set the speed, from the left edge. A value wider than the room left of the middle
    * (vanilla's chunk map and percentage) goes on under itself (the CPU's name at GUI scale 3 on a small screen, 0.17.2).
    */
   private static void left(Canvas canvas, Font font, int width, int y) {
      // The values right of the widest label ("Loader").
      int room = Math.max(60, width / 2 - MIDDLE - MARGIN - 2 * PAD - 2 - 40);
      List<String[]> rows = hardware();
      List<List<net.minecraft.util.FormattedCharSequence>> values = new ArrayList<>();
      int widest = 0;
      int height = LINE + 2;
      for (String[] row : rows) {
         List<net.minecraft.util.FormattedCharSequence> parts = font.split(Component.literal(row[1]), room);
         values.add(parts);
         height += parts.size() * LINE + (row[0].isEmpty() || parts == values.get(0) ? 0 : ROW_GAP);
         for (net.minecraft.util.FormattedCharSequence part : parts) {
            widest = Math.max(widest, font.width(part));
         }
      }

      int cardW = 2 * PAD + 2 + 40 + widest;
      lastLeftCardX = MARGIN;
      lastLeftCardW = cardW;
      canvas.card(MARGIN, y, cardW, height + 2 * PAD - 3, WgaTheme.JADE);
      int left = MARGIN + PAD + 2;
      y += PAD;
      canvas.text(font, "Hardware", left, y, HEADER);
      y += LINE + 2;
      for (int i = 0; i < rows.size(); i++) {
         // A small gap before each labelled group (CPU, GPU, Java...), none inside one: its rows without a label (the
         // CPU's threads, the GPU's backend) and a wrapped row's lines stay together.
         if (!rows.get(i)[0].isEmpty() && i > 0) {
            y += ROW_GAP;
         }

         canvas.text(font, rows.get(i)[0], left, y, GREY);
         for (net.minecraft.util.FormattedCharSequence part : values.get(i)) {
            canvas.text(font, part, left + 40, y, WHITE);
            y += LINE;
         }
      }
   }

   private static List<String[]> hardware() {
      List<String[]> rows = new ArrayList<>();
      Runtime runtime = Runtime.getRuntime();
      String cpuName = cpu();
      rows.add(new String[] {"CPU", cpuName == null ? "..." : cpuName});
      rows.add(new String[] {"", runtime.availableProcessors() + " threads"});
      String gpuName = GpuDevice.chosenName;
      if (gpuName == null && !"unknown".equals(HipSelfTest.deviceName)) {
         gpuName = HipSelfTest.deviceName;
      }

      if (gpuName == null && !"unknown".equals(GpuSelfTest.deviceName)) {
         gpuName = GpuSelfTest.deviceName;
      }

      if (!gpuOn()) {
         rows.add(new String[] {"GPU", "GPU parts off"});
      } else if (gpuName == null) {
         rows.add(new String[] {"GPU", "..."});
      } else {
         // The backend is chosen before the device, so it is known (and touching it starts nothing) once a name is.
         rows.add(new String[] {"GPU", gpuName});
         String detail = GpuBackend.name();
         if (GpuBackend.HIP && HipSelfTest.architecture != null) {
            detail += ", " + HipSelfTest.architecture;
         } else if (!GpuBackend.HIP && GpuSelfTest.deviceCapability != 0) {
            detail += String.format(Locale.ROOT, ", compute %d.%d", GpuSelfTest.deviceCapability / 10, GpuSelfTest.deviceCapability % 10);
         }

         rows.add(new String[] {"", detail});
      }

      rows.add(new String[] {"Java", System.getProperty("java.version") + String.format(Locale.ROOT, ", heap %.1f GB", runtime.maxMemory() / 1.073741824e9)});
      rows.add(new String[] {"Loader", Platform.get().describeLoader()});
      String c2me = version("c2me");
      if (c2me != null) {
         String workers = com.wgaccel.stats.Environment.c2meParallelism();
         String shown = workers == null ? "" : workers.replace("\"", "");
         rows.add(new String[] {"C2ME", c2me + (shown.isEmpty() ? "" : shown.equalsIgnoreCase("default") ? ", default workers" : ", " + shown + " workers")});
      }

      String ftf = version("freeterraforged");
      if (ftf != null) {
         rows.add(new String[] {"FTF", ftf});
      }

      String own = version(com.wgaccel.WorldgenAccelerator.MOD_ID);
      if (own != null) {
         rows.add(new String[] {"WGA", own});
      }

      return rows;
   }

   /** Blue compiled, jade from the cache, red disabled, grey not needed (FreeTerraForged does it itself), gold still being made. */
   private static int colour(GpuPrepare.State state) {
      return switch (state) {
         case COMPILED -> DONE;
         case CACHED, KEPT, LOADING -> CACHED;
         case OFF -> FAILED;
         case NOT_NEEDED -> GREY;
         case PREPARING, COMPILING -> RUNNING;
      };
   }

   /** One line of the right card: an icon's state (null: none), what it is on the left, its value on the right. */
   private record Row(GpuPrepare.State state, String name, Component value, int colour) {
   }

   /** The GPU programs as a checklist and the settings that set the speed, in two columns, never over vanilla's chunk map. */
   private static void right(Canvas canvas, Font font, int width, int height, int y) {
      int most = Math.max(90, width / 2 - MIDDLE - MARGIN - 2 * PAD - 2);
      List<Row> programs = new ArrayList<>();
      if (!gpuOn()) {
         programs.add(new Row(null, "GPU parts off", Component.empty(), GREY));
      } else if (GpuPrepare.lines().isEmpty()) {
         programs.add(new Row(null, "waiting for the world", Component.empty(), GREY));
      } else {
         programs = programs(true);
         if (widest(font, programs) > most) {
            // The icon and its colour say the state: the times alone.
            programs = programs(false);
         }
      }

      List<Row> settings = settings();
      int inner = Math.min(most, Math.max(font.width("GPU programs"), Math.max(widest(font, programs), widest(font, settings))));
      int x = width - MARGIN - PAD - inner;
      int programsHigh = LINE + 2 + programs.size() * LINE;
      // The settings only as far as the screen goes.
      int room = (height - MARGIN - y - 2 * PAD - programsHigh - 7 - LINE - 2) / LINE;
      int shown = Math.min(settings.size(), Math.max(0, room));
      int high = programsHigh + (shown == 0 ? 0 : 7 + LINE + 2 + shown * LINE);
      int cardX = x - PAD - 2;
      int cardW = inner + 2 * PAD + 2;
      lastRightCardX = cardX;
      lastRightCardW = cardW;
      canvas.card(cardX, y, cardW, high + 2 * PAD - 3, HEADER);
      y += PAD;
      canvas.text(font, "GPU programs", x, y, HEADER);
      y += LINE + 2;
      for (Row row : programs) {
         row(canvas, font, row, x, y, inner);
         y += LINE;
      }

      if (shown > 0) {
         canvas.hLine(x, x + inner, y + 1, WgaTheme.BORDER);
         y += 7;
         canvas.text(font, "Settings", x, y, HEADER);
         y += LINE + 2;
         for (Row row : settings.subList(0, shown)) {
            row(canvas, font, row, x, y, inner);
            y += LINE;
         }
      }
   }

   private static List<Row> programs(boolean words) {
      List<Row> rows = new ArrayList<>();
      for (GpuPrepare.Line line : GpuPrepare.lines()) {
         String seconds = String.format(Locale.ROOT, "%.1f s", line.seconds());
         String value = switch (line.state()) {
            case PREPARING -> words ? "preparing " + seconds : seconds;
            case COMPILING -> words ? "compiling " + seconds : seconds;
            case LOADING -> words ? "from cache " + seconds : seconds;
            case COMPILED -> words ? "compiled " + seconds : seconds;
            case CACHED -> words ? "cached " + seconds : seconds;
            case KEPT -> words ? "already loaded" : "loaded";
            case OFF -> "disabled";
            case NOT_NEEDED -> words ? "not needed (FTF)" : "not needed";
         };
         rows.add(new Row(line.state(), line.name(), Component.literal(value), colour(line.state())));
      }

      return rows;
   }

   private static int widest(Font font, List<Row> rows) {
      int widest = 0;
      for (Row row : rows) {
         int value = font.width(row.value());
         widest = Math.max(widest, (row.state() == null ? 0 : ICON) + font.width(row.name()) + (value == 0 ? 0 : 10 + value));
      }

      return widest;
   }

   private static void row(Canvas canvas, Font font, Row row, int x, int y, int inner) {
      int left = x;
      if (row.state() != null) {
         switch (row.state()) {
            case PREPARING, COMPILING, LOADING -> canvas.dot(x, y, WgaTheme.faded(row.colour(), 0.65 + 0.35 * Math.sin(System.nanoTime() / 2.0e8)));
            case COMPILED, CACHED, KEPT -> canvas.check(x, y, row.colour());
            case OFF -> canvas.cross(x, y, row.colour());
            case NOT_NEEDED -> canvas.dash(x, y, row.colour());
         }

         left += ICON;
      }

      int value = font.width(row.value());
      int room = x + inner - left - (value == 0 ? 0 : value + 6);
      String name = font.width(row.name()) <= room ? row.name() : font.plainSubstrByWidth(row.name(), Math.max(0, room - font.width("..."))) + "...";
      canvas.text(font, name, left, y, row.state() == null ? GREY : row.state() == GpuPrepare.State.NOT_NEEDED ? GREY : WHITE);
      if (value > 0) {
         canvas.text(font, row.value(), x + inner - value, y, row.colour());
      }
   }

   /** At most this many settings away from the preset are listed; the rest as "+N more". */
   private static final int SETTINGS_SHOWN = 6;
   private static volatile List<Row> settingsLines = List.of();
   private static volatile long settingsRead;

   /**
    * Read again once a second (the config can change while the screen is up; reading every field each frame is not
    * needed). Values coloured: on / ON blue, off / OFF red, CHECK orange.
    */
   private static List<Row> settings() {
      long now = System.nanoTime();
      if (now - settingsRead < 1_000_000_000L && !settingsLines.isEmpty()) {
         return settingsLines;
      }

      List<Row> lines = new ArrayList<>();
      Config.Preset chosen = Config.PRESET.get();
      Config.Preset preset = Config.preset();
      lines.add(setting("preset", Component.literal(chosen == preset ? chosen.name() : chosen.name() + " (" + preset.name() + ")")));
      lines.add(setting("CPU, GPU", Component.empty().append(value(Config.CPU_IMPROVEMENTS.getAsBoolean())).append(", ")
         .append(value(Config.GPU_IMPROVEMENTS.getAsBoolean()))));
      // Chunky's maxWorkingCount: how many chunks it asks for at a time, as the mod set it at the world's load (from the
      // heap and the world's height, config chunkyMaxWorkingCount; Chunky's own default is 50).
      String chunky = System.getProperty("chunky.maxWorkingCount");
      if (chunky != null && Platform.get().isModLoaded("chunky")) {
         lines.add(setting("Chunky", Component.literal(chunky + " at a time")));
      }

      // Every setting the presets give a value, not at it (CUSTOM, or one switched off), its section switch on.
      List<Row> changed = new ArrayList<>();
      for (java.lang.reflect.Field field : Config.class.getDeclaredFields()) {
         if (!java.lang.reflect.Modifier.isStatic(field.getModifiers()) || field.getType() != com.wgaccel.Setting.class) {
            continue;
         }

         try {
            com.wgaccel.Setting<?> setting = (com.wgaccel.Setting<?>)field.get(null);
            Object normal = setting == null ? null : setting.normal();
            if (normal != null && !setting.sectionOff() && !normal.equals(setting.get())) {
               changed.add(setting(setting.key(), value(setting.get())));
            }
         } catch (IllegalAccessException | RuntimeException ignored) {
            // A setting not loaded yet (before the config is): left out.
         }
      }

      if (changed.isEmpty()) {
         lines.add(setting("all at the preset's values", Component.empty()));
      } else {
         lines.addAll(changed.subList(0, Math.min(SETTINGS_SHOWN, changed.size())));
         if (changed.size() > SETTINGS_SHOWN) {
            lines.add(setting("+" + (changed.size() - SETTINGS_SHOWN) + " more", Component.empty()));
         }
      }

      settingsLines = lines;
      settingsRead = now;
      return lines;
   }

   private static Row setting(String name, Component value) {
      return new Row(null, name, value, WHITE);
   }

   /** A setting's value: on / ON blue, off / OFF red, CHECK orange, anything else white (long ones cut). */
   private static Component value(Object value) {
      String text = value instanceof Boolean on ? (on ? "on" : "off") : String.valueOf(value);
      int colour = text.equalsIgnoreCase("on") ? DONE : text.equalsIgnoreCase("off") ? FAILED : text.equals("CHECK") ? WgaTheme.WARN : WHITE;
      String cut = text.length() > 24 ? text.substring(0, 21) + "..." : text;
      return Component.literal(cut).withStyle(style -> style.withColor(colour & 0xFFFFFF));
   }

   /** Whether the GPU parts are on (config) and LWJGL is there; otherwise only the CPU improvements run. */
   private static boolean gpuOn() {
      return Config.GPU_MODE.get() != Config.GpuMode.OFF && com.wgaccel.gpu.Lwjgl.PRESENT;
   }

   private static String version(String mod) {
      return Platform.get().modVersion(mod);
   }

   /**
    * "AMD Ryzen 7 7800X3D 8-Core Processor" -> "AMD Ryzen 7 7800X3D", "Intel(R) Core(TM) i7-9700K CPU @ 3.60GHz" ->
    * "Intel Core i7-9700K", "AMD Ryzen 9 6900HX with Radeon Graphics" -> "AMD Ryzen 9 6900HX".
    */
   static String tidy(String name) {
      String tidy = name.replaceAll("\\((R|r|TM|tm)\\)|®|™", "")
         .replaceAll("@\\s*[0-9.]+\\s*[GM]Hz", "")
         .replaceAll("\\b(\\d+|Six|Eight|Twelve|Sixteen)-Core\\b", "")
         .replaceAll("\\b(Processor|CPU)\\b", "")
         .replaceAll("\\s+with Radeon.*$", "")
         .replaceAll("\\s+", " ").trim();
      return tidy.isEmpty() ? name.trim() : tidy;
   }

   private static String cpu() {
      if (!cpuAsked) {
         cpuAsked = true;
         Thread thread = new Thread(() -> {
            try {
               cpu = tidy(new oshi.SystemInfo().getHardware().getProcessor().getProcessorIdentifier().getName());
            } catch (Throwable failure) {
               // No OSHI (or no answer): the thread count alone.
               cpu = System.getProperty("os.arch");
            }
         }, "WGA CPU name");
         thread.setDaemon(true);
         thread.start();
      }

      return cpu;
   }
}
