package com.wgaccel.client;

import com.wgaccel.gen.VoxyProgress;
import java.util.Arrays;
import java.util.List;

/**
 * The Voxy LOD panel's circles (config voxyOverlayCircles): the player in the middle and one circle per ring around it, the
 * nearest ring innermost, each filling clockwise from the top as its ring is made, in its bar's colour. All of the same
 * width, not to scale. Drawn again only when something in it moved.
 */
final class RingDial {
   private static final double TURN = 2.0 * Math.PI;
   private static final int TRACK = 0x30FFFFFF;
   private static final int PLAYER = 0xFFFFFFFF;
   private Pixels pixels;
   /** Each pixel's distance from the middle and its angle from the top, clockwise, for the size drawn. */
   private float[] distance;
   private float[] angle;
   private int[] drawn;

   /** At x, y of the panel, size a side in its pixels; scale: screen pixels per panel pixel (drawn in those, so its edges stay fine). */
   void draw(Canvas canvas, int x, int y, int size, int scale, List<VoxyProgress.Ring> rings, boolean paused) {
      int side = size * scale;
      int[] state = new int[2 + 2 * rings.size()];
      state[0] = side;
      for (int i = 0; i < rings.size(); i++) {
         // Steps no finer than a pixel of the outer edge.
         state[2 + 2 * i] = (int)(rings.get(i).fraction() * 4.0 * side);
         state[3 + 2 * i] = VoxyOverlay.barColor(rings.get(i), paused);
      }

      if (this.pixels == null || this.pixels.width() != side) {
         this.pixels = this.resized(side);
      }

      if (!Arrays.equals(state, this.drawn)) {
         this.drawn = state;
         this.paint(side, rings, paused);
      }

      canvas.pushScale(1.0F / scale);
      try {
         canvas.pixels(this.pixels, x * scale, y * scale);
      } finally {
         canvas.popScale();
      }
   }

   private Pixels resized(int side) {
      this.drawn = null;
      this.distance = new float[side * side];
      this.angle = new float[side * side];
      for (int py = 0; py < side; py++) {
         for (int px = 0; px < side; px++) {
            double dx = px + 0.5 - side / 2.0;
            double dy = py + 0.5 - side / 2.0;
            double a = Math.atan2(dx, -dy);
            this.distance[py * side + px] = (float)Math.sqrt(dx * dx + dy * dy);
            this.angle[py * side + px] = (float)(a < 0.0 ? a + TURN : a);
         }
      }

      if (this.pixels == null) {
         return new Pixels(side, side);
      }

      this.pixels.resize(side, side);
      return this.pixels;
   }

   private void paint(int side, List<VoxyProgress.Ring> rings, boolean paused) {
      double outer = side / 2.0;
      double middle = Math.max(2.0, outer * 0.14);
      double band = (outer - middle) / rings.size();
      double gap = Math.max(1.0, Math.min(band * 0.22, outer * 0.05));
      int[] argb = this.pixels.argb;
      for (int i = 0; i < argb.length; i++) {
         double r = this.distance[i];
         int ring = (int)Math.floor((r - middle) / band);
         int color = 0;
         if (r < middle) {
            color = faded(PLAYER, middle - gap / 2.0 - r);
         } else if (ring < rings.size()) {
            double from = middle + ring * band + gap / 2.0;
            double to = middle + (ring + 1) * band - gap / 2.0;
            double edge = Math.min(r - from, to - r);
            double done = rings.get(ring).fraction();
            double filled = done >= 1.0 ? 1.0 : done <= 0.0 ? 0.0 : Math.max(0.0, Math.min(1.0, (done * TURN - this.angle[i]) * r + 0.5));
            color = faded(mixed(TRACK, VoxyOverlay.barColor(rings.get(ring), paused), filled), edge);
         }

         argb[i] = color;
      }

      this.pixels.version++;
   }

   /** The colour at a pixel whose middle is this far inside its shape's edge. */
   private static int faded(int color, double inside) {
      double part = Math.max(0.0, Math.min(1.0, inside + 0.5));
      return (int)Math.round((color >>> 24) * part) << 24 | color & 0xFFFFFF;
   }

   private static int mixed(int a, int b, double part) {
      int out = 0;
      for (int shift = 0; shift < 32; shift += 8) {
         int from = a >>> shift & 255;
         int to = b >>> shift & 255;
         out |= (int)Math.round(from + (to - from) * part) << shift;
      }

      return out;
   }
}
