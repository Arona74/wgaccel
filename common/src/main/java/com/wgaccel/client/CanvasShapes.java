package com.wgaccel.client;

import net.minecraft.client.gui.Font;

/**
 * The shapes the mod's screens share, drawn with what each Minecraft version's {@link Canvas} offers: cards, badges, small
 * pixel icons and the progress bar with its arrowhead. No letters are used as icons: fonts differ.
 */
public abstract class CanvasShapes {
   /** The opacity of all that is drawn (a panel fading out). */
   protected float alpha = 1.0F;

   public abstract void fill(int x0, int y0, int x1, int y1, int color);

   /** From the top colour to the bottom one. */
   public abstract void fillGradientDown(int x0, int y0, int x1, int y1, int top, int bottom);

   /** From the left colour to the right one. */
   public abstract void fillGradient(int x0, int y0, int x1, int y1, int left, int right);

   public abstract void text(Font font, String text, int x, int y, int color);

   public void alpha(float alpha) {
      this.alpha = Math.max(0.0F, Math.min(1.0F, alpha));
   }

   protected int tint(int color) {
      return this.alpha >= 1.0F ? color : WgaTheme.faded(color, this.alpha);
   }

   /** A text's colour: opaque when it has (almost) no alpha, as 1.21.1's Font has it, then faded; 0 when it would not show. */
   protected int textTint(int color) {
      int opaque = (color & 0xFC000000) == 0 ? color | 0xFF000000 : color;
      int faded = this.tint(opaque);
      return (faded & 0xFC000000) == 0 ? 0 : faded;
   }

   public void hLine(int x0, int x1, int y, int color) {
      this.fill(x0, y, x1, y + 1, color);
   }

   public void vLine(int x, int y0, int y1, int color) {
      this.fill(x, y0, x + 1, y1, color);
   }

   /** A frame, its corners left out. */
   public void frame(int x, int y, int width, int height, int color) {
      this.hLine(x + 1, x + width - 1, y, color);
      this.hLine(x + 1, x + width - 1, y + height - 1, color);
      this.vLine(x, y + 1, y + height - 1, color);
      this.vLine(x + width - 1, y + 1, y + height - 1, color);
   }

   /** A card with its border and a stripe on its left (0: none). */
   public void card(int x, int y, int width, int height, int accent) {
      this.card(x, y, width, height, accent, WgaTheme.PANEL);
   }

   public void card(int x, int y, int width, int height, int accent, int background) {
      this.fill(x + 1, y + 1, x + width - 1, y + height - 1, background);
      this.frame(x, y, width, height, WgaTheme.BORDER);
      if (accent != 0) {
         this.fill(x, y, x + 2, y + height, accent);
      }
   }

   /** A word on a small plate; returns its width. */
   public int badge(Font font, String text, int x, int y, int color, int background) {
      int width = font.width(text) + 7;
      this.fill(x + 1, y - 2, x + width - 1, y + 10, background);
      this.fill(x, y - 1, x + width, y + 9, background);
      this.text(font, text, x + 4, y, color);
      return width;
   }

   // The pixel icons, 7 x 7.

   public void check(int x, int y, int color) {
      for (int i = 0; i < 3; i++) {
         this.fill(x + i, y + 3 + i, x + i + 1, y + 5 + i, color);
      }

      for (int i = 0; i < 4; i++) {
         this.fill(x + 3 + i, y + 4 - i, x + 4 + i, y + 6 - i, color);
      }
   }

   public void cross(int x, int y, int color) {
      for (int i = 0; i < 7; i++) {
         this.fill(x + i, y + i, x + i + 1, y + i + 1, color);
         this.fill(x + 6 - i, y + i, x + 7 - i, y + i + 1, color);
      }
   }

   public void dot(int x, int y, int color) {
      this.fill(x + 2, y + 1, x + 5, y + 6, color);
      this.fill(x + 1, y + 2, x + 6, y + 5, color);
   }

   public void dash(int x, int y, int color) {
      this.fill(x + 1, y + 3, x + 6, y + 4, color);
   }

   /** Two bars, 6 x 7. */
   public void pause(int x, int y, int color) {
      this.fill(x, y, x + 2, y + 7, color);
      this.fill(x + 4, y, x + 6, y + 7, color);
   }

   /** One arrowhead, its tip at the right of x + height / 2 + 1, two pixels thick; outline 0: none. */
   private void chevron(int x, int y, int height, int color, int outline) {
      for (int i = 0; i < height; i++) {
         int at = x + Math.min(i, height - 1 - i);
         if (outline != 0) {
            this.fill(at - 1, y + i, at + 3, y + i + 1, outline);
         }

         this.fill(at, y + i, at + 2, y + i + 1, color);
      }
   }

   /**
    * The arrowhead at a bar's end: a bold one in the head's colour on a dark edge, and a smaller one behind it that
    * breathes while the bar moves. tip: where the bold one's tip is; middle: twice the bar's middle line (y + y + height).
    */
   public void dualChevron(int tip, int middle, int height, int head, int trail, boolean moving) {
      int big = height + 6;
      int small = Math.max(5, height);
      double wave = moving ? 0.5 + 0.5 * Math.sin(System.nanoTime() / 1.0e9 * 5.0) : 0.5;
      int shift = moving ? (int)Math.round(wave * 2.0) - 1 : 0;
      int x = tip - (big - 1) / 2 - 2;
      this.chevron(x - 6 + shift, (middle - small) / 2, small, WgaTheme.faded(trail, moving ? 0.35 + 0.57 * wave : 0.6), 0);
      this.chevron(x, (middle - big) / 2, big, head, WgaTheme.OUTLINE);
   }

   public void progressBar(int x, int y, int width, int height, double fraction, int start, int end, int trail, boolean active, boolean paused) {
      this.progressBar(x, y, width, height, fraction, start, end, trail, active, paused, WgaTheme.BG);
   }

   /**
    * A bar: its rail, the share done from the start colour to the end one, and while it is being made the arrowhead, which
    * stands out over and under the rail. Done: whole in the done colour.
    */
   public void progressBar(int x, int y, int width, int height, double fraction, int start, int end, int trail, boolean active, boolean paused, int rail) {
      this.fill(x, y, x + width, y + height, rail);
      if (fraction >= 1.0) {
         this.fill(x, y, x + width, y + height, WgaTheme.OK);
         return;
      }

      int filled = (int)Math.round(width * Math.max(0.0, fraction));
      if (filled > 0) {
         this.fillGradient(x, y, x + filled, y + height, start, end);
      }

      if (active) {
         // The whole arrowhead stays on the bar.
         int tip = x + Math.max((height + 3) / 2 + 2, Math.min(width, filled + 2));
         this.dualChevron(tip, y + y + height, height, end, trail, !paused);
      }
   }
}
