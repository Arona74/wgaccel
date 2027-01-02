package com.wgaccel.client;

import com.wgaccel.Config;
import com.wgaccel.gen.LodView;
import com.wgaccel.gen.VoxyProgress;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.Font;

/**
 * The LOD view's legend ({@link LodView}) on the HUD while the view is on: a card halfway down the side of config
 * voxyViewLegendSide (moved clear of the progress panel when that is on the same side), the colours as {@link LodViewRender}'s shader draws them (its strides only those of the
 * current rings), then the patterns and lines.
 */
public final class LodViewLegend {
   private static final int MARGIN = 6;
   private static final int PAD = 6;
   private static final int LINE = 10;
   private static final int SWATCH = 9;
   /** The line over a heading and its gaps. */
   private static final int DIVIDER = 5;
   private static final int TITLE = WgaTheme.GOLD_BRIGHT;
   private static final int TEXT = WgaTheme.TEXT;
   private static final int DIM = WgaTheme.GOLD;
   /** The stride colours, stride 1 to 256 (the shader's, codes 5-13). */
   private static final int[] STRIDES = {0x1AD933, 0xA6FF1A, 0xFFEB1A, 0xFF8C0D, 0xF21F1A, 0xF233CC, 0x9933F2, 0x3359FF, 0x4D4D59};

   /** A legend row: a swatch's kind and colour, and its text. */
   private record Row(Kind kind, int colour, String text) {
   }

   private enum Kind {
      FILL,
      STRIPES,
      LINE,
      HEADING
   }

   private LodViewLegend() {
   }

   public static void render(Canvas canvas, Font font, int screenWidth, int screenHeight, boolean debugShown) {
      try {
         if (!LodView.on() || debugShown) {
            return;
         }

         int guiScale = canvas.guiScale();
         int wanted = Config.VOXY_OVERLAY_SCALE.get();
         int ownScale = Math.min(guiScale, wanted <= 0 ? (guiScale + 1) / 2 : wanted);
         float scale = (float)ownScale / guiScale;
         canvas.pushScale(scale);
         try {
            draw(canvas, font, (int)(screenWidth / scale), (int)(screenHeight / scale), Config.VOXY_VIEW_LEGEND_SIDE.get() == Config.LodViewLegendSide.LEFT);
         } finally {
            canvas.popScale();
         }
      } catch (RuntimeException failure) {
         // Never break the HUD.
      }
   }

   /** AFAICS's far land, in the words of its lines in the panel ({@link AfaicsView}). */
   private static List<Row> afaicsRows() {
      List<Row> rows = new ArrayList<>();
      rows.add(new Row(Kind.HEADING, 0, "Full detail"));
      rows.add(new Row(Kind.FILL, 0xC8C8C8, "Real chunk"));
      rows.add(new Row(Kind.FILL, STRIDES[0], "Our LODs"));
      rows.add(new Row(Kind.HEADING, 0, "Smooth detail"));
      rows.add(new Row(Kind.FILL, STRIDES[2], "Made in full"));
      rows.add(new Row(Kind.FILL, STRIDES[1], "Its 2x blocks (nearer, or zoomed)"));
      rows.add(new Row(Kind.STRIPES, STRIDES[2], "Still the quick version"));
      int levels = AfaicsView.levels();
      if (levels != 1) {
         rows.add(new Row(Kind.HEADING, 0, "Horizon"));
      }

      for (int level = 1; level < (levels == 0 ? STRIDES.length - 2 : levels); level++) {
         rows.add(new Row(Kind.FILL, STRIDES[level + 2], "A point every " + (4 << level) + " blocks"));
      }

      rows.add(new Row(Kind.HEADING, 0, "Lines"));
      rows.add(new Row(Kind.LINE, 0x404040, "Tile edges"));
      return rows;
   }

   private static List<Row> rows() {
      if (AfaicsView.active()) {
         return afaicsRows();
      }

      List<Row> rows = new ArrayList<>();
      rows.add(new Row(Kind.HEADING, 0, "Not made by us"));
      rows.add(new Row(Kind.FILL, 0xC8C8C8, "Real chunk (Voxy's own)"));
      rows.add(new Row(Kind.FILL, 0x8CCCFF, "Voxy World Gen V2 area"));
      rows.add(new Row(Kind.FILL, 0x26F2F2, "Saved chunk (voxyPregen)"));
      rows.add(new Row(Kind.HEADING, 0, "Our LODs"));
      boolean[] used = new boolean[STRIDES.length];
      VoxyProgress progress = VoxyProgress.current();
      boolean any = false;
      if (progress != null) {
         for (VoxyProgress.Ring ring : progress.rings()) {
            int index = Integer.numberOfTrailingZeros(ring.stride());
            if (index < used.length) {
               used[index] = true;
               any = true;
            }
         }
      }

      for (int i = 0; i < STRIDES.length; i++) {
         if (used[i] || !any) {
            int stride = 1 << i;
            rows.add(new Row(Kind.FILL, STRIDES[i], stride == 1 ? "Stride 1 (full detail)" : "Stride " + stride + " (" + stride + "x" + stride + ")"));
         }
      }

      rows.add(new Row(Kind.STRIPES, 0x9A9A9A, "Columns made on the CPU"));
      rows.add(new Row(Kind.HEADING, 0, "Lines"));
      rows.add(new Row(Kind.LINE, 0xFFFFFF, "Source changes (our rings)"));
      rows.add(new Row(Kind.LINE, 0x404040, "Tile edges"));
      rows.add(new Row(Kind.LINE, 0xFF0000, "Voxy detail level changes"));
      return rows;
   }

   private static void draw(Canvas canvas, Font font, int screenWidth, int screenHeight, boolean left) {
      List<Row> rows = rows();
      String title = "WGA LOD view";
      int width = font.width(title);
      for (Row row : rows) {
         width = Math.max(width, row.kind == Kind.HEADING ? font.width(row.text) : SWATCH + 4 + font.width(row.text));
      }

      width += 2 * PAD + 2;
      int headings = (int)rows.stream().filter(row -> row.kind == Kind.HEADING).count();
      int height = PAD + LINE + rows.size() * LINE + headings * DIVIDER + PAD - 2;
      int x = left ? MARGIN : screenWidth - width - MARGIN;
      int y = Math.max(MARGIN, (screenHeight - height) / 2);
      // Clear of the progress panel (same scale) when it is on this side: under it from a top corner, over it from a bottom one.
      int[] panel = VoxyOverlay.panelBounds();
      if (panel != null && x < panel[0] + panel[2] && panel[0] < x + width && y < panel[1] + panel[3] && panel[1] < y + height) {
         boolean panelTop = panel[1] + panel[3] / 2 < screenHeight / 2;
         y = panelTop ? panel[1] + panel[3] + MARGIN : Math.max(MARGIN, panel[1] - MARGIN - height);
      }
      canvas.card(x, y, width, height, WgaTheme.GOLD, WgaTheme.PANEL_HUD);
      x += 2;
      canvas.text(font, title, x + PAD, y + PAD, TITLE);
      int rowY = y + PAD + LINE;
      for (Row row : rows) {
         if (row.kind == Kind.HEADING) {
            canvas.hLine(x + PAD, x + width - PAD - 2, rowY + 1, WgaTheme.BORDER);
            rowY += DIVIDER;
            canvas.text(font, row.text, x + PAD, rowY, DIM);
            rowY += LINE;
            continue;
         }

         int sx = x + PAD;
         int sy = rowY - 1;
         switch (row.kind) {
            case FILL -> swatch(canvas, sx, sy, 0xFF000000 | row.colour);
            case STRIPES -> {
               swatch(canvas, sx, sy, 0xFF000000 | row.colour);
               // Diagonal, where x + y is in the first half of its period, and as dark: as the shaders draw them.
               for (int py = 1; py < SWATCH - 1; py++) {
                  for (int px = 1; px < SWATCH - 1; px++) {
                     if ((px + py) % 4 < 2) {
                        canvas.fill(sx + px, sy + py, sx + px + 1, sy + py + 1, WgaTheme.mix(0xFF000000, 0xFF000000 | row.colour, 0.55));
                     }
                  }
               }
            }
            case LINE -> canvas.fill(sx, sy + SWATCH / 2 - 1, sx + SWATCH, sy + SWATCH / 2 + 1, 0xFF000000 | row.colour);
            default -> {
            }
         }

         canvas.text(font, row.text, sx + SWATCH + 4, rowY, TEXT);
         rowY += LINE;
      }
   }

   private static void swatch(Canvas canvas, int x, int y, int colour) {
      canvas.fill(x, y, x + SWATCH, y + SWATCH, WgaTheme.OUTLINE);
      canvas.fill(x + 1, y + 1, x + SWATCH - 1, y + SWATCH - 1, colour);
   }
}
