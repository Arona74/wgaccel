package com.wgaccel.client;

import com.wgaccel.Config;
import com.wgaccel.gen.VoxyProgress;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.gui.Font;

/**
 * The Voxy LOD generator's progress in the game (config voxyProgress): a panel in a corner of the screen and lines in
 * the F3 screen. It reads what the generator last published ({@link VoxyProgress}; the integrated server runs in the
 * same game, so nothing shows when playing on a dedicated server).
 *
 * <p>The panel: a dark card with a stripe in the state's colour, the title and the rate, the game's CPU use, the GPU's
 * use and the GPU API the mod runs on, then one bar per ring (gold while being made, several at once; blue when done, grey
 * until its turn) with its radius, detail, own rate and percentage, the horizon's the same in jade with its time left, and a
 * last line with the rings' time left, or why the generator waits. While it is paused the lines being made are orange, as
 * is the reason. With AFAICS in Voxy's place, its far land instead ({@link AfaicsProgress}). voxyOverlayCompact: only the circles, the rate, the time left and the CPU and GPU use.
 */
public final class VoxyOverlay {
   /** The panel's narrowest and widest (it is as wide as its longest line). */
   private static final int MIN_WIDTH = 200;
   private static final int MAX_WIDTH = 360;
   /** The isometric ring radar's width ({@link RingDial}), its height from {@link RingDial#heightFor}, and the gap after it. */
   private static final int DIAL_MIN = 68;
   private static final int DIAL_MAX = 96;
   private static final int DIAL_GAP = 8;
   private static final RingDial DIAL = new RingDial();
   private static final GackleMascot GACKLE = new GackleMascot();
   private static int lastFinishedRings = -1;
   private static String lastGackleSource = "";
   /** Screen pixels per panel pixel, as last drawn (the render thread's). */
   private static int panelScaleNow = 1;
   private static final int MARGIN = 6;
   private static final int PAD = 6;
   private static final int LINE = 10;
   private static final int BAR = 4;
   private static final int TITLE = WgaTheme.GOLD_BRIGHT;
   private static final int TEXT = WgaTheme.TEXT;
   private static final int DIM = WgaTheme.MUTED;
   private static final int ACTIVE = WgaTheme.GOLD_BRIGHT;
   private static final int DONE = WgaTheme.OK;
   /** The horizon's bars while being made. */
   private static final int HORIZON = WgaTheme.JADE;
   private static final int PAUSED = WgaTheme.WARN;
   private static final int WAITING = WgaTheme.MUTED;
   /** A use's small gauge and the gap before it. */
   private static final int GAUGE = 20;
   private static final int GAUGE_GAP = 4;
   /** The pause sign's width and the gap after it. */
   private static final int PAUSE_MARK = 10;
   /** How long the panel stays after the rings are done (config voxyOverlayHideWhenDone). */
   private static final long DONE_SHOWN_NANOS = 10_000_000_000L;
   private static final String TITLE_TEXT = "WGA Voxy LODs Generator";
   private static final String AFAICS_TITLE = "AFAICS Far Land";
   /** The fade at the end of that. */
   private static final long FADE_NANOS = 800_000_000L;
   /** How long a narrower panel must do before the panel gets narrower. */
   private static final long NARROWER_NANOS = 4_000_000_000L;
   private static volatile long doneSince;
   /** The panel as last drawn (in its own scale's pixels: x, y, width, height) and when (the LOD view's legend keeps clear of it). */
   private static volatile int[] lastPanel;
   private static volatile long lastPanelAt;

   private VoxyOverlay() {
   }

   private static boolean overlayOn() {
      Config.VoxyProgressDisplay display = Config.VOXY_PROGRESS.get();
      return display == Config.VoxyProgressDisplay.OVERLAY || display == Config.VoxyProgressDisplay.BOTH;
   }

   private static boolean f3On() {
      Config.VoxyProgressDisplay display = Config.VOXY_PROGRESS.get();
      return display == Config.VoxyProgressDisplay.F3 || display == Config.VoxyProgressDisplay.BOTH;
   }

   /** What was last published, else AFAICS's far land. */
   private static VoxyProgress current() {
      VoxyProgress progress = VoxyProgress.current();
      return progress != null ? progress : AfaicsProgress.current();
   }

   private static String title(VoxyProgress progress) {
      return progress.source().equals(VoxyProgress.AFAICS) ? AFAICS_TITLE : TITLE_TEXT;
   }

   /** The progress to show, or null (none, or done long enough ago). */
   private static VoxyProgress shown() {
      VoxyProgress progress = current();
      if (progress == null) {
         doneSince = 0;
         return null;
      }

      if (progress.state() != VoxyProgress.State.DONE) {
         doneSince = 0;
         return progress;
      }

      long now = System.nanoTime();
      if (doneSince == 0) {
         doneSince = now;
      }

      return Config.VOXY_OVERLAY_HIDE_WHEN_DONE.get() && now - doneSince > DONE_SHOWN_NANOS ? null : progress;
   }

   /** The panel, from the game's HUD (not while F1 hides the HUD; not in the corner F3 uses while it is open). */
   public static void render(Canvas canvas, Font font, int screenWidth, int screenHeight, boolean debugShown) {
      try {
         if (!overlayOn()) {
            return;
         }

         Config.VoxyOverlayCorner corner = Config.VOXY_OVERLAY_CORNER.get();
         boolean left = corner == Config.VoxyOverlayCorner.TOP_LEFT || corner == Config.VoxyOverlayCorner.BOTTOM_LEFT;
         boolean top = corner == Config.VoxyOverlayCorner.TOP_LEFT || corner == Config.VoxyOverlayCorner.TOP_RIGHT;
         if (debugShown && top) {
            // F3's text covers the top corners; its lines carry the progress then.
            return;
         }

         // The panel's own GUI scale (config voxyOverlayScale): its sizes below are in its pixels, the screen's size too.
         int guiScale = canvas.guiScale();
         int wanted = Config.VOXY_OVERLAY_SCALE.get();
         int panelScale = Math.min(guiScale, wanted <= 0 ? (guiScale + 1) / 2 : wanted);
         float scale = (float)panelScale / guiScale;
         panelScaleNow = panelScale;
         screenWidth = (int)(screenWidth / scale);
         screenHeight = (int)(screenHeight / scale);
         canvas.pushScale(scale);
         canvas.alpha(fade());
         try {
            panel(canvas, font, screenWidth, screenHeight, Math.round(40 / scale), left, top);
         } finally {
            canvas.alpha(1.0F);
            canvas.popScale();
         }
      } catch (RuntimeException failure) {
         // Never break the HUD.
      }
   }

   /** The panel's opacity: it fades out at the end of the time it stays once all is done. */
   private static float fade() {
      long since = current() != null ? doneSince : vssDoneSince;
      if (since == 0 || !Config.VOXY_OVERLAY_HIDE_WHEN_DONE.get()) {
         return 1.0F;
      }

      return Math.max(0.0F, Math.min(1.0F, (float)(DONE_SHOWN_NANOS - (System.nanoTime() - since)) / FADE_NANOS));
   }

   private static int steadyWidth;
   private static long steadyAt;
   private static String steadyFor = "";

   /** The width as wide as the panel lately was: it grows at once and narrows only after a while, so it does not jitter with its numbers. */
   private static int steady(String kind, int width) {
      long now = System.nanoTime();
      if (!kind.equals(steadyFor) || width >= steadyWidth || now - steadyAt > NARROWER_NANOS) {
         steadyFor = kind;
         steadyWidth = width;
         steadyAt = now;
      } else if (width > steadyWidth - 3) {
         steadyAt = now;
      }

      return steadyWidth;
   }

   /** The panel in its own scale's pixels (hotbar: the room kept under a bottom corner's panel). */
   private static void panel(Canvas canvas, Font font, int screenWidth, int screenHeight, int hotbar, boolean left, boolean top) {
      VoxyProgress progress = shown();
      if (progress == null) {
         // On a server our generator does not run: the LODs come from the server's Voxy Server Side, if it has it.
         VssStatus.View vss = vssShown();
         if (vss != null) {
            List<Row> rows = vssRows(vss);
            int width = steady("vss", vssWidth(font, rows));
            int height = PAD + vssHeight(rows) + PAD - 2;
            int x = left ? MARGIN : screenWidth - width - MARGIN;
            int y = top ? MARGIN : screenHeight - height - MARGIN - hotbar;
            drawVss(canvas, font, vss, rows, x, y, width, height);
            drawn(x, y, width, height);
            gackleOverlay(canvas, font, null, x, y, width, height, top, screenWidth, screenHeight);
         }

         return;
      }

      if (Config.VOXY_OVERLAY_COMPACT.get()) {
         compact(canvas, font, progress, screenWidth, screenHeight, hotbar, left, top);
         return;
      }

      int rings = progress.lines().size();
      int height = PAD + LINE + 2 + LINE + 2 + ringsHeight(rings) + LINE + PAD - 2 + (progress.extra().isEmpty() ? 0 : LINE);
      int width = steady("full", width(font, progress));
      int x = left ? MARGIN : screenWidth - width - MARGIN;
      int y = top ? MARGIN : screenHeight - height - MARGIN - hotbar;
      draw(canvas, font, progress, x, y, width, height);
      drawn(x, y, width, height);
      gackleOverlay(canvas, font, progress, x, y, width, height, top, screenWidth, screenHeight);
   }

   /** The small panel (config voxyOverlayCompact): the circles, and beside them the rate and, smaller, the time left (or the state and why) and the CPU and GPU use. */
   private static void compact(Canvas canvas, Font font, VoxyProgress progress, int screenWidth, int screenHeight, int hotbar, boolean left, boolean top) {
      boolean running = progress.state() == VoxyProgress.State.RUNNING;
      boolean paused = progress.state() == VoxyProgress.State.PAUSED;
      List<VoxyProgress.Ring> rings = progress.lines();
      int dialW = rings.isEmpty() || !Config.VOXY_OVERLAY_CIRCLES.get() ? 0 : 68;
      int dialH = dialW == 0 ? 0 : RingDial.heightFor(dialW);
      int shift = dialW == 0 ? 0 : dialW + DIAL_GAP;
      int mark = paused ? PAUSE_MARK : 0;
      // No "total" here: no ring's own rate is shown beside it.
      String first = running && !progress.horizonOnly() ? String.format(Locale.ROOT, "%,.0f chunks/s", progress.chunksPerSecond()) : rate(progress);
      String second = running ? "ETA " + VoxyProgress.duration(progress.etaSeconds()) : footer(progress);
      // Keep full panelScale integer pixels so Minecraft's bitmap font stays crisp instead of fractional jagged strokes.
      int text = Math.max(font.width("99,999 chunks/s"), Math.max(mark + font.width(first), Math.max(usageWidth(font), font.width(second))));
      int textHigh = LINE + 2 + LINE + 2 + LINE - 2;
      int width = steady("compact", Math.min(MAX_WIDTH, PAD + 2 + shift + text + PAD));
      int height = PAD + Math.max(dialH, textHigh) + PAD;
      int x = left ? MARGIN : screenWidth - width - MARGIN;
      int y = top ? MARGIN : screenHeight - height - MARGIN - hotbar;
      int accent = accent(progress.state());
      card(canvas, x, y, width, height, accent);
      int at = x + PAD + 2;
      if (dialW > 0) {
         DIAL.draw(canvas, at, y + (height - dialH) / 2, dialW, dialH, panelScaleNow, rings, paused);
         at += shift;
      }

      int line = y + (height - textHigh) / 2;
      if (paused) {
         pauseMark(canvas, at, line);
      }

      canvas.text(font, first, at + mark, line, running ? TEXT : accent);
      line += LINE + 2;
      canvas.text(font, trim(font, second, x + width - PAD - at), at, line, paused ? PAUSED : TEXT);
      drawUsage(canvas, font, at, line + LINE + 2);

      drawn(x, y, width, height);
      gackleOverlay(canvas, font, progress, x, y, width, height, top, screenWidth, screenHeight);
   }

   private static void gackleOverlay(Canvas canvas, Font font, VoxyProgress progress, int x, int y, int width, int height, boolean topCorner, int screenW, int screenH) {
      GACKLE.ensureRolled(false, true);
      if (progress != null) {
         int finished = 0;
         for (VoxyProgress.Ring ring : progress.lines()) {
            if (ring.finished()) {
               finished++;
            }
         }

         String src = progress.source();
         if (!src.equals(lastGackleSource) || lastFinishedRings < 0 || finished < lastFinishedRings) {
            if (!lastGackleSource.isEmpty()) {
               GACKLE.reset();
               GACKLE.ensureRolled(false, true);
            }

            lastGackleSource = src;
            lastFinishedRings = finished;
         } else if (finished > lastFinishedRings) {
            lastFinishedRings = finished;
            GACKLE.onRingCompleted();
         }
      }

      GACKLE.drawOverlayPeek(canvas, font, x, y, width, height, topCorner, screenW, screenH);
   }

   /** The CPU's and the GPU's use, each with a small gauge, in its colour; each takes the same room whatever its value. */
   private static void drawUsage(Canvas canvas, Font font, int at, int line) {
      at = drawUse(canvas, font, "CPU", cpuPercent(), at, line);
      drawUse(canvas, font, "GPU", GpuUsage.percent(), at + 8, line);
   }

   private static int drawUse(Canvas canvas, Font font, String name, double percent, int at, int line) {
      canvas.text(font, name, at, line, DIM);
      at += font.width(name) + GAUGE_GAP;
      int color = WgaTheme.usage(percent);
      canvas.fill(at, line + 2, at + GAUGE, line + 6, WgaTheme.RAIL_HUD);
      if (percent > 0) {
         canvas.fill(at, line + 2, at + Math.max(1, (int)Math.round(GAUGE * Math.min(100.0, percent) / 100.0)), line + 6, color);
      }

      at += GAUGE + GAUGE_GAP;
      canvas.text(font, usage(percent), at, line, color);
      return at + font.width("100%");
   }

   private static int usageWidth(Font font) {
      return font.width("CPU") + font.width("GPU") + 2 * (GAUGE + 2 * GAUGE_GAP + font.width("100%")) + 8;
   }

   private static int accent(VoxyProgress.State state) {
      return switch (state) {
         case RUNNING -> ACTIVE;
         case PAUSED, STOPPED -> PAUSED;
         case WAITING -> WAITING;
         case DONE -> DONE;
      };
   }

   private static void card(Canvas canvas, int x, int y, int width, int height, int accent) {
      canvas.card(x, y, width, height, accent, WgaTheme.PANEL_HUD);
   }

   private static void pauseMark(Canvas canvas, int x, int y) {
      canvas.pause(x, y, PAUSED);
   }

   /** A line's bar, with the arrowhead while it is being made. */
   private static void bar(Canvas canvas, int x, int y, int width, double fraction, int color, boolean active, boolean paused) {
      boolean jade = color == HORIZON;
      int trail = paused ? PAUSED : jade ? WgaTheme.GOLD : WgaTheme.JADE;
      canvas.progressBar(x, y, width, BAR, fraction, color == ACTIVE ? WgaTheme.GOLD_DEEP : jade ? WgaTheme.JADE_SOFT : WgaTheme.mix(WgaTheme.BG, color, 0.5), color,
         trail, active, paused, WgaTheme.RAIL_HUD);
   }

   /** The isometric radar's width beside this many lines, 0 when it is off. */
   private static int dial(int lines) {
      return lines == 0 || !Config.VOXY_OVERLAY_CIRCLES.get() ? 0 : Math.max(DIAL_MIN, Math.min(DIAL_MAX, lines * 14 + 28));
   }

   private static int ringsHeight(int lines) {
      int dialW = dial(lines);
      int dialH = dialW == 0 ? 0 : RingDial.heightFor(dialW);
      return Math.max(lines * (LINE + BAR + 4), dialH == 0 ? 0 : dialH + 4);
   }

   private static void drawn(int x, int y, int width, int height) {
      lastPanel = new int[]{x, y, width, height};
      lastPanelAt = System.nanoTime();
   }

   /** The panel drawn in the last half second (x, y, width, height in its own scale's pixels), else null. */
   static int[] panelBounds() {
      return System.nanoTime() - lastPanelAt < 500_000_000L ? lastPanel : null;
   }

   private static String rate(VoxyProgress progress) {
      return switch (progress.state()) {
         case RUNNING -> running(progress);
         case PAUSED -> "paused";
         case WAITING -> "waiting";
         case DONE -> "done";
         case STOPPED -> "stopped";
      };
   }

   /** The rings' rate together, said so: each ring's own is on its line. */
   private static String running(VoxyProgress progress) {
      if (progress.why().equals(VoxyProgress.LEARNING) && (progress.horizonOnly() || progress.chunksPerSecond() < 1.0)) {
         return VoxyProgress.LEARNING;
      }

      return progress.horizonOnly() ? "horizon" : String.format(Locale.ROOT, "%,.0f chunks/s%s", progress.chunksPerSecond(), progress.rings().size() > 1 ? " total" : "");
   }

   private static volatile long cpuSampledAt;
   private static volatile double cpuSample = -1.0;

   /**
    * The game's CPU use: the process's share of all the CPU's threads, 0-100, or -1 when not known. Asked of the system
    * once a second (a slow call on Windows; the panel and F3 read it every frame).
    */
   private static double cpuPercent() {
      long now = System.nanoTime();
      if (cpuSampledAt == 0L || now - cpuSampledAt >= 1_000_000_000L) {
         cpuSampledAt = now;
         cpuSample = sampleCpu();
      }

      return cpuSample;
   }

   private static double sampleCpu() {
      try {
         if (java.lang.management.ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os) {
            double load = os.getProcessCpuLoad();
            return load < 0 ? -1.0 : 100.0 * load;
         }
      } catch (RuntimeException | LinkageError unknown) {
         // Not known.
      }

      return -1.0;
   }

   private static String usage(double percent) {
      return percent < 0 ? "n/a" : String.format(Locale.ROOT, "%.0f%%", percent);
   }

   /** Minecraft's colour codes for F3: green, gold, red; grey when not known. */
   private static String usageCode(double percent) {
      return percent < 0 ? "§7" : percent >= 95 ? "§c" : percent >= 80 ? "§6" : "§a";
   }

   /** The GPU API the mod's GPU parts run on (OpenCL, CUDA, HIP), or "GPU off" (GpuBackend probes when loaded: only once running). */
   private static String api() {
      return com.wgaccel.gpu.GpuDevice.running && (com.wgaccel.gpu.GpuBackend.missing == null || com.wgaccel.gpu.GpuBackend.OPENCL) ? com.wgaccel.gpu.GpuBackend.name() : "GPU off";
   }

   private static String label(int inner, VoxyProgress.Ring ring) {
      return !ring.name().isEmpty() ? ring.name() : ring.horizon() ? String.format(Locale.ROOT, "Horizon to %,d chunks  %s", ring.radius(), ring.detail())
         : String.format(Locale.ROOT, "%d-%d chunks  %s", inner, ring.radius(), ring.detail());
   }

   /** Beside the percentage while a ring is being made: its own chunks/s; the horizon's time left ({@link VoxyProgress.Ring#horizon}). */
   private static String pace(VoxyProgress progress, VoxyProgress.Ring ring) {
      if (ring.horizon() && !ring.finished() && progress.why().equals(VoxyProgress.LEARNING)) {
         return VoxyProgress.LEARNING;
      }

      if (!ring.active() || progress.state() != VoxyProgress.State.RUNNING) {
         return "";
      }

      if (ring.horizon()) {
         return ring.secondsLeft() < 0 ? "" : VoxyProgress.duration(ring.secondsLeft()) + " left";
      }

      return String.format(Locale.ROOT, "%,.0f/s", ring.now());
   }

   /** A line's colour: blue when done, grey until its turn, gold for a ring being made, jade for the horizon, both orange while paused. */
   static int barColor(VoxyProgress.Ring ring, boolean paused) {
      return ring.finished() ? DONE : !ring.active() ? WAITING : paused ? PAUSED : ring.horizon() ? HORIZON : ACTIVE;
   }

   private static String percent(VoxyProgress.Ring ring) {
      return String.format(Locale.ROOT, "%.0f%%", 100.0 * ring.fraction());
   }

   private static String footer(VoxyProgress progress) {
      return switch (progress.state()) {
         case RUNNING -> String.format(Locale.ROOT, "%,d / %,d chunks   ETA %s", progress.done(), progress.total(), VoxyProgress.duration(progress.etaSeconds()));
         case PAUSED, WAITING, STOPPED -> progress.why();
         case DONE -> String.format(Locale.ROOT, "%,d chunks", progress.total());
      };
   }

   /** As wide as the longest line (a gap of 12 between a line's left and right parts), within MIN_WIDTH-MAX_WIDTH. */
   private static VoxyProgress widthFor;
   private static long widthCpuAt;
   private static int widthCached;

   private static int width(Font font, VoxyProgress progress) {
      // Worked out again only for a new snapshot or CPU sample (its text changes the width), not every frame.
      if (progress == widthFor && cpuSampledAt == widthCpuAt) {
         return widthCached;
      }

      widthCached = measure(font, progress);
      widthFor = progress;
      widthCpuAt = cpuSampledAt;
      return widthCached;
   }

   private static int measure(Font font, VoxyProgress progress) {
      int widest = font.width(title(progress)) + 12 + font.width(rate(progress)) + (progress.state() == VoxyProgress.State.PAUSED ? PAUSE_MARK : 0);
      widest = Math.max(widest, usageWidth(font) + 12 + font.width(api()) + 7);
      int inner = 0;
      int dial = dial(progress.lines().size());
      int shift = dial == 0 ? 0 : dial + DIAL_GAP;
      for (VoxyProgress.Ring ring : progress.lines()) {
         String pace = pace(progress, ring);
         widest = Math.max(widest, shift + font.width(label(inner, ring)) + 12 + (pace.isEmpty() ? 0 : font.width(pace) + 6) + font.width("100%"));
         inner = ring.radius();
      }

      widest = Math.max(widest, font.width(footer(progress)));
      if (!progress.extra().isEmpty()) {
         widest = Math.max(widest, font.width(progress.extra()));
      }

      return Math.max(MIN_WIDTH, Math.min(MAX_WIDTH + shift, widest + 2 * PAD + 2));
   }

   private static void draw(Canvas canvas, Font font, VoxyProgress progress, int x, int y, int width, int height) {
      int accent = accent(progress.state());
      boolean paused = progress.state() == VoxyProgress.State.PAUSED;
      card(canvas, x, y, width, height, accent);
      int left = x + PAD + 2;
      int right = x + width - PAD;
      int line = y + PAD;
      canvas.text(font, title(progress), left, line, TITLE);
      String rate = rate(progress);
      // White while running: in a ring's gold the rings' total read as that ring's own.
      canvas.text(font, rate, right - font.width(rate), line, progress.state() == VoxyProgress.State.RUNNING ? TEXT : accent);
      if (paused) {
         pauseMark(canvas, right - font.width(rate) - PAUSE_MARK, line);
      }

      line += LINE + 2;
      // CPU and GPU use, each value in its colour; the GPU API on the right.
      drawUsage(canvas, font, left, line);
      String api = api();
      boolean gpu = !api.equals("GPU off");
      canvas.badge(font, api, right - font.width(api) - 7, line, gpu ? WgaTheme.JADE : DIM, gpu ? WgaTheme.JADE_SOFT : WgaTheme.SURFACE);
      line += LINE + 2;
      int inner = 0;
      int percentRoom = font.width("100%");
      List<VoxyProgress.Ring> rings = progress.lines();
      int ringsEnd = line + ringsHeight(rings.size());
      int dialW = dial(rings.size());
      int panelLeft = left;
      if (dialW > 0) {
         int dialH = RingDial.heightFor(dialW);
         int linesHigh = rings.size() * (LINE + BAR + 4) - 4;
         int high = Math.max(dialH, linesHigh);
         int spare = linesHigh - dialH - 4;
         if (Config.VOXY_OVERLAY_VIEW_STRIP.get() && spare >= 14) {
            int stripH = Math.min(36, spare);
            int groupH = dialH + 4 + stripH;
            int topY = line + (high - groupH) / 2;
            DIAL.draw(canvas, left, topY, dialW, dialH, panelScaleNow, rings, paused);
            RingDial.drawVerticalStrip(canvas, left, topY + dialH + 4, dialW, stripH, rings, paused);
         } else {
            DIAL.draw(canvas, left, line + (high - dialH) / 2, dialW, dialH, panelScaleNow, rings, paused);
         }

         left += dialW + DIAL_GAP;
         line += (high - linesHigh) / 2;
      }

      for (VoxyProgress.Ring ring : rings) {
         int color = barColor(ring, paused);
         int text = ring.active() ? TEXT : DIM;
         String percent = percent(ring);
         String pace = pace(progress, ring);
         int paceAt = right - percentRoom - 6 - font.width(pace);
         canvas.text(font, trim(font, label(inner, ring), (pace.isEmpty() ? right - percentRoom : paceAt) - 6 - left), left, line, text);
         canvas.text(font, percent, right - font.width(percent), line, text);
         if (!pace.isEmpty()) {
            canvas.text(font, pace, paceAt, line, color);
         }

         line += LINE;
         bar(canvas, left, line, right - left, ring.finished() ? 1.0 : Math.min(0.999, ring.fraction()), color, ring.active() && !ring.finished(), paused);

         line += BAR + 4;
         inner = ring.radius();
      }

      line = ringsEnd;
      left = panelLeft;
      canvas.text(font, trim(font, footer(progress), right - left), left, line,
         paused ? PAUSED : progress.state() == VoxyProgress.State.STOPPED ? TEXT : DIM);
      if (!progress.extra().isEmpty()) {
         line += LINE;
         canvas.text(font, trim(font, progress.extra(), right - left), left, line, DIM);
      }
   }

   // ---- Voxy Server Side: the LODs a server sends (VssStatus) ----

   private static final String VSS_TITLE = "WGA Voxy LODs from the server";
   private static final int ERR = WgaTheme.ERR;
   private static volatile long vssDoneSince;

   /** One line of the VSS card: text left and right (each in its colour); a bar under it when fraction is 0-1. */
   private record Row(String left, int leftColor, String right, int rightColor, double fraction, int barColor) {
      static Row text(String left, int color) {
         return new Row(left, color, "", DIM, -1, 0);
      }
   }

   /** The VSS state to show, or none (no VSS, a server without it, up to date long enough with voxyOverlayHideWhenDone). */
   private static VssStatus.View vssShown() {
      VssStatus.View view = VssStatus.current();
      if (view == null || VssStatus.NO_VSS.equals(view.why())) {
         vssDoneSince = 0;
         return null;
      }

      if (view.state() != VssStatus.State.UP_TO_DATE) {
         vssDoneSince = 0;
         return view;
      }

      long now = System.nanoTime();
      if (vssDoneSince == 0) {
         vssDoneSince = now;
      }

      return Config.VOXY_OVERLAY_HIDE_WHEN_DONE.get() && now - vssDoneSince > DONE_SHOWN_NANOS ? null : view;
   }

   private static int vssAccent(VssStatus.State state) {
      return switch (state) {
         case RECEIVING -> ACTIVE;
         case IDLE -> PAUSED;
         case UP_TO_DATE -> DONE;
         case WAITING -> WAITING;
         case NO_LODS -> ERR;
      };
   }

   private static String vssRate(VssStatus.View view) {
      return switch (view.state()) {
         case RECEIVING -> String.format(Locale.ROOT, "%,.0f columns/s", Math.max(0, view.receiveRate()));
         case IDLE -> "idle";
         case UP_TO_DATE -> "up to date";
         case WAITING -> "joining";
         case NO_LODS -> "no LODs";
      };
   }

   private static String vssHeadline(VssStatus.State state) {
      return switch (state) {
         case RECEIVING -> "Getting Voxy LODs from the server";
         case IDLE -> "VSS connected, no requests";
         case UP_TO_DATE -> "VSS connected, LODs up to date";
         case WAITING -> "Joining the server's Voxy Server Side";
         case NO_LODS -> "No LODs from this server";
      };
   }

   /** The card's lines under the title, in order. */
   private static List<Row> vssRows(VssStatus.View view) {
      List<Row> rows = new ArrayList<>();
      rows.add(Row.text(vssHeadline(view.state()), TEXT));
      if (view.distance() > 0 && view.ring() >= 0) {
         int ring = Math.min(view.ring(), view.distance());
         int color = view.state() == VssStatus.State.UP_TO_DATE ? DONE : view.state() == VssStatus.State.RECEIVING ? ACTIVE : WAITING;
         rows.add(new Row(String.format(Locale.ROOT, "ring %,d of %,d chunks", ring, view.distance()), TEXT,
            String.format(Locale.ROOT, "%.0f%%", 100.0 * view.fraction()), TEXT, view.fraction(), color));
      }

      if (view.held() >= 0) {
         // Waiting: asked, not answered yet (goes up and down as answers come); asks/s: how fast VSS asks (answers
         // "already up to date" included, so above the columns/s).
         String left = view.pending() >= 0 ? String.format(Locale.ROOT, "%,d waiting", view.pending()) : "";
         if (view.requestRate() >= 0) {
            left += String.format(Locale.ROOT, "%s%,.0f asks/s", left.isEmpty() ? "" : ", ", view.requestRate());
         }

         if (view.answerMs() >= 0) {
            left += String.format(Locale.ROOT, "%sanswer %.0f ms", left.isEmpty() ? "" : ", ", view.answerMs());
         }

         String right = view.pingMs() >= 0 ? String.format(Locale.ROOT, "ping %.0f ms", view.pingMs()) : "";
         rows.add(new Row(left, DIM, right, view.pingMs() >= 150 ? WgaTheme.WARN : DIM, -1, 0));
         rows.add(Row.text(String.format(Locale.ROOT, "%,d columns held, %,d this session", view.held(), Math.max(0, view.session())), DIM));
      }

      if (!view.why().isEmpty()) {
         rows.add(Row.text(view.why(), view.state() == VssStatus.State.NO_LODS ? TEXT : DIM));
      }

      // VSS's cache only says which columns the client has; when Voxy lost them (another storage, deleted), they are
      // never asked again and the LODs stay missing where the player already was.
      if (view.heldAtJoin() > 0 && (view.state() == VssStatus.State.IDLE || view.state() == VssStatus.State.UP_TO_DATE)) {
         rows.add(Row.text("No LODs showing? " + view.command() + " clearcache gets them again", DIM));
      }

      if (!view.warning().isEmpty()) {
         rows.add(Row.text(view.warning(), ERR));
      }

      return rows;
   }

   private static int vssHeight(List<Row> rows) {
      int height = LINE + 2;
      for (Row row : rows) {
         height += row.fraction() >= 0 ? LINE + BAR + 4 : LINE;
      }

      return height;
   }

   private static int vssWidth(Font font, List<Row> rows) {
      int widest = font.width(VSS_TITLE) + 12 + font.width("99,999 columns/s");
      for (Row row : rows) {
         widest = Math.max(widest, font.width(row.left()) + (row.right().isEmpty() ? 0 : 12 + font.width(row.right())));
      }

      return Math.max(MIN_WIDTH, Math.min(MAX_WIDTH, widest + 2 * PAD + 2));
   }

   private static void drawVss(Canvas canvas, Font font, VssStatus.View view, List<Row> rows, int x, int y, int width, int height) {
      int accent = vssAccent(view.state());
      card(canvas, x, y, width, height, accent);
      int left = x + PAD + 2;
      int right = x + width - PAD;
      int line = y + PAD;
      canvas.text(font, VSS_TITLE, left, line, TITLE);
      String rate = vssRate(view);
      canvas.text(font, rate, right - font.width(rate), line, accent);
      line += LINE + 2;
      for (Row row : rows) {
         int room = right - left - (row.right().isEmpty() ? 0 : font.width(row.right()) + 12);
         canvas.text(font, trim(font, row.left(), room), left, line, row.leftColor());
         if (!row.right().isEmpty()) {
            canvas.text(font, row.right(), right - font.width(row.right()), line, row.rightColor());
         }

         line += LINE;
         if (row.fraction() >= 0) {
            bar(canvas, left, line, right - left, row.fraction(), row.barColor(), row.barColor() == ACTIVE, false);

            line += BAR + 4;
         }
      }
   }

   /** F3's VSS lines (on a server, when our generator does not run). */
   private static void vssDebugLines(List<String> lines) {
      VssStatus.View view = VssStatus.current();
      if (view == null) {
         return;
      }

      String color = switch (view.state()) {
         case RECEIVING -> "§e";
         case IDLE -> "§6";
         case UP_TO_DATE -> "§b";
         case WAITING -> "§7";
         case NO_LODS -> "§c";
      };
      lines.add("§6WGA Voxy LODs from the server§r " + color + vssRate(view));
      lines.add("§f" + vssHeadline(view.state()));
      if (view.distance() > 0 && view.ring() >= 0) {
         lines.add(String.format(Locale.ROOT, "§fring %,d of %,d chunks: %s%.0f%%", Math.min(view.ring(), view.distance()), view.distance(), color,
            100.0 * view.fraction()));
      }

      if (view.held() >= 0) {
         lines.add(String.format(Locale.ROOT, "§f%,d waiting, %,.0f asks/s, answer %.0f ms, ping %.0f ms", Math.max(0, view.pending()),
            Math.max(0, view.requestRate()), Math.max(0, view.answerMs()), Math.max(0, view.pingMs())));
         lines.add(String.format(Locale.ROOT, "§f%,d columns held, %,d this session", view.held(), Math.max(0, view.session())));
      }

      if (!view.why().isEmpty()) {
         lines.add("§7" + view.why());
      }

      if (!view.warning().isEmpty()) {
         lines.add("§c" + view.warning());
      }
   }

   private static String trim(Font font, String text, int width) {
      if (font.width(text) <= width) {
         return text;
      }

      String cut = text;
      while (!cut.isEmpty() && font.width(cut + "...") > width) {
         cut = cut.substring(0, cut.length() - 1);
      }

      return cut + "...";
   }

   /**
    * The F3 lines (config voxyProgress F3 or BOTH; the right column, with Minecraft's colour codes), or none: the title
    * and state, then a line per ring with its percentage.
    */
   public static List<String> debugLines() {
      List<String> lines = new ArrayList<>();
      try {
         if (!f3On()) {
            return lines;
         }

         VoxyProgress progress = current();
         if (progress == null) {
            vssDebugLines(lines);
            return lines;
         }

         // White text; the rate white, a paused state gold, waiting grey, done aqua; a ring's percentage and rate yellow while
         // being made (the horizon's green, both gold while paused), aqua when done, grey until its turn.
         String state = switch (progress.state()) {
            case RUNNING -> "\u00a7f" + running(progress);
            case PAUSED -> "\u00a76paused" + (progress.why().isEmpty() ? "" : " \u00a7f(" + progress.why() + ")");
            case WAITING -> "\u00a77waiting" + (progress.why().isEmpty() ? "" : " (" + progress.why() + ")");
            case DONE -> "\u00a7bdone";
            case STOPPED -> "\u00a76stopped" + (progress.why().isEmpty() ? "" : " \u00a7f(" + progress.why() + ")");
         };
         lines.add("\u00a76" + title(progress) + "\u00a7r " + state);
         double cpu = cpuPercent();
         double gpu = GpuUsage.percent();
         lines.add("\u00a7fCPU " + usageCode(cpu) + usage(cpu) + "\u00a7f, GPU " + usageCode(gpu) + usage(gpu) + "\u00a7f, " + api());
         int inner = 0;
         for (VoxyProgress.Ring ring : progress.lines()) {
            String color = ring.finished() ? "\u00a7b" : !ring.active() ? "\u00a77" : progress.state() == VoxyProgress.State.PAUSED ? "\u00a76" : ring.horizon() ? "\u00a7a" : "\u00a7e";
            String pace = pace(progress, ring);
            lines.add("\u00a7f" + label(inner, ring).replace("  ", ", ") + ": " + color + percent(ring) + (pace.isEmpty() ? "" : ", " + pace));
            inner = ring.radius();
         }

         if (progress.state() == VoxyProgress.State.RUNNING) {
            lines.add(String.format(Locale.ROOT, "\u00a7f%,d / %,d chunks, ETA %s%s", progress.done(), progress.total(),
               VoxyProgress.duration(progress.etaSeconds()), progress.threads() == 0 ? "" : "\u00a7f, " + progress.threads() + " threads"));
         }

         if (!progress.extra().isEmpty()) {
            lines.add("\u00a7f" + progress.extra());
         }
      } catch (RuntimeException failure) {
         // Never break F3.
      }

      return lines;
   }
}
