package com.wgaccel.client;

import com.wgaccel.Config;
import com.wgaccel.gen.VoxyProgress;
import java.util.Arrays;
import java.util.List;

/**
 * The Voxy LOD panel's isometric ring radar (config voxyOverlayCircles / voxyOverlayRingScale): a flat 0.5-tilt elliptical
 * disc centered on the player, with rings sized by their real chunk limits and filling radially from the inside out in
 * each ring's colour. Drawn again only when something changes; the player's look-direction FOV cone is projected in the
 * same tilted plane over it.
 */
final class RingDial {
   private static final double TURN = 2.0 * Math.PI;
   /** Fixed flat isometric ellipse ratio (no 3D slab extrusion). */
   static final double TILT = 0.5;
   private static final int TRACK_ACTIVE = 0x18FFFFFF;
   private static final int TRACK_WAITING = 0x0AFFFFFF;
   private static final int LIMIT_LINE = 0x30FFFFFF;
   private static final int OUTER_LIMIT_LINE = 0x8CEAB951;
   private static final int CROSSHAIR = 0x1EFFFFFF;
   private static final int PLAYER = WgaTheme.TEXT;

   private final Pixels cone = new Pixels(1, 1);
   private int coneYawStep = Integer.MIN_VALUE;
   private int coneFovStep = Integer.MIN_VALUE;

   private Pixels pixels;
   /** Each pixel's un-tilted disc radius and angle clockwise from north (0 = up). */
   private float[] distance;
   private float[] angle;
   private float[] dx;
   private float[] dy;
   private int[] drawn;

   /** Height in panel pixels for an isometric disc of the given width. */
   static int heightFor(int width) {
      return Math.max(24, (int)Math.round(width * TILT) + 8);
   }

   /** At x, y of the panel, width x height in its pixels; scale: screen pixels per panel pixel. */
   void draw(Canvas canvas, int x, int y, int width, int height, int scale, List<VoxyProgress.Ring> rings, boolean paused) {
      int w = Math.max(16, width * scale);
      int h = Math.max(12, height * scale);
      Config.VoxyOverlayRingScale scaleMode = Config.VOXY_OVERLAY_RING_SCALE.get();

      int[] state = new int[3 + 3 * rings.size()];
      state[0] = w;
      state[1] = h;
      state[2] = scaleMode.ordinal();
      for (int i = 0; i < rings.size(); i++) {
         VoxyProgress.Ring ring = rings.get(i);
         state[3 + 3 * i] = ring.radius();
         state[4 + 3 * i] = (int)Math.round(Math.max(0.0, Math.min(1.0, ring.fraction())) * 4.0 * w);
         state[5 + 3 * i] = VoxyOverlay.barColor(ring, paused) + (ring.active() ? 1 : 0) + (ring.horizon() ? 2 : 0);
      }

      if (this.pixels == null || this.pixels.width() != w || this.pixels.height() != h) {
         this.pixels = this.resized(w, h);
      }

      if (!Arrays.equals(state, this.drawn)) {
         this.drawn = state;
         this.paint(w, h, rings, paused, scaleMode);
      }

      float[] look = look();
      if (look != null) {
         int yawStep = Math.round((float)Math.toDegrees(look[0]) / 2.0F);
         int fovStep = Math.round(look[1] / 5.0F) * 5;
         this.paintCone(w, h, yawStep, fovStep);
      }

      canvas.pushScale(1.0F / scale);
      try {
         canvas.pixels(this.pixels, x * scale, y * scale);
         if (look != null) {
            canvas.pixels(this.cone, x * scale, y * scale);
         }

         this.drawPin(canvas, x * scale, y * scale, w, h, scale);
      } finally {
         canvas.popScale();
      }
   }

   /** Where the player looks (radians clockwise from north, up) and horizontal FOV (degrees), or null. */
   private static float[] look() {
      net.minecraft.client.Minecraft minecraft = net.minecraft.client.Minecraft.getInstance();
      if (minecraft.player == null) {
         return null;
      }

      double high = Math.toRadians(minecraft.options.fov().get());
      double wide = 2.0 * Math.atan(Math.tan(high / 2.0) * minecraft.getWindow().getWidth() / Math.max(1, minecraft.getWindow().getHeight()));
      return new float[] {(float)Math.toRadians(minecraft.player.getYRot() + 180.0), (float)Math.toDegrees(wide)};
   }

   private Pixels resized(int w, int h) {
      this.drawn = null;
      this.coneYawStep = Integer.MIN_VALUE;
      this.distance = new float[w * h];
      this.angle = new float[w * h];
      this.dx = new float[w * h];
      this.dy = new float[w * h];
      double cx = w / 2.0;
      double cy = h / 2.0 + 1.0;
      for (int py = 0; py < h; py++) {
         for (int px = 0; px < w; px++) {
            int idx = py * w + px;
            double x = px + 0.5 - cx;
            double y = (py + 0.5 - cy) / TILT;
            double a = Math.atan2(x, -y);
            this.dx[idx] = (float)x;
            this.dy[idx] = (float)y;
            this.distance[idx] = (float)Math.sqrt(x * x + y * y);
            this.angle[idx] = (float)(a < 0.0 ? a + TURN : a);
         }
      }

      if (this.pixels == null) {
         return new Pixels(w, h);
      }

      this.pixels.resize(w, h);
      return this.pixels;
   }

   private static double mapRadius(double r, double maxR, Config.VoxyOverlayRingScale mode) {
      if (r <= 0.0 || maxR <= 0.0) {
         return 0.0;
      }

      return switch (mode) {
         case LINEAR -> r / maxR;
         case LOG -> {
            double k = 42.0;
            yield Math.log(1.0 + r / k) / Math.log(1.0 + maxR / k);
         }
         case VIEW -> perspective(r, maxR);
         case AREA -> Math.sqrt(r / maxR);
      };
   }

   /** Camera perspective curve matching an elevated overview (~64 chunks reference distance). */
   private static double perspective(double r, double maxR) {
      double hRef = 64.0;
      return maxR <= 0.0 ? 0.0 : Math.atan(Math.max(0.0, r) / hRef) / Math.atan(maxR / hRef);
   }

   private static int darkerFill(VoxyProgress.Ring ring, boolean paused) {
      if (ring.finished()) {
         return 0xFF1B4E62;
      }

      if (paused && ring.active()) {
         return 0xFF6E4810;
      }

      return ring.horizon() ? WgaTheme.JADE_SOFT : WgaTheme.GOLD_DEEP;
   }

   private void paint(int w, int h, List<VoxyProgress.Ring> rings, boolean paused, Config.VoxyOverlayRingScale scaleMode) {
      int[] argb = this.pixels.argb;
      Arrays.fill(argb, 0);
      if (rings.isEmpty()) {
         this.pixels.version++;
         return;
      }

      double outer = Math.max(8.0, Math.min(w / 2.0 - 2.0, (h / 2.0 - 3.0) / TILT));
      double middle = Math.max(2.5, outer * 0.09);
      double gap = Math.max(0.8, Math.min(2.0, outer * 0.03));

      // Compute ring boundaries: when both detail and horizon rings exist, keep horizon inside an adaptive
      // 12–28% outer band separated by a slightly wider scale-break gap so detail rings stay readable.
      int n = rings.size();
      int detailCount = 0;
      double maxDetail = 0.0;
      double maxHorizon = 0.0;
      for (VoxyProgress.Ring ring : rings) {
         if (ring.horizon()) {
            maxHorizon = Math.max(maxHorizon, ring.radius());
         } else {
            detailCount++;
            maxDetail = Math.max(maxDetail, ring.radius());
         }
      }

      boolean split = scaleMode != Config.VoxyOverlayRingScale.VIEW && detailCount > 0 && detailCount < n && maxDetail > 0.0 && maxHorizon > 0.0;
      double[] rIn = new double[n];
      double[] rOut = new double[n];
      int[] col = new int[n];
      int[] colDark = new int[n];

      if (!split) {
         double maxLimit = Math.max(maxDetail, maxHorizon);
         double[] bounds = new double[n];
         double prev = middle;
         for (int i = 0; i < n; i++) {
            double frac = maxLimit > 0.0 ? mapRadius(rings.get(i).radius(), maxLimit, scaleMode) : (double)(i + 1) / n;
            double candidate = middle + frac * (outer - middle);
            bounds[i] = Math.max(prev + gap + 1.0, Math.min(outer, candidate));
            prev = bounds[i];
         }

         bounds[n - 1] = outer;
         for (int i = 0; i < n; i++) {
            rIn[i] = (i == 0 ? middle : bounds[i - 1]) + gap * 0.5;
            rOut[i] = Math.max(rIn[i] + 0.5, bounds[i] - gap * 0.5);
            col[i] = VoxyOverlay.barColor(rings.get(i), paused);
            colDark[i] = darkerFill(rings.get(i), paused);
         }
      } else {
         double ratio = Math.max(1.0, maxHorizon / maxDetail);
         double logRatio = Math.max(0.0, Math.min(1.0, Math.log(ratio) / Math.log(16.0)));
         double horizonShare = 0.12 + 0.16 * logRatio;
         double usable = Math.max(4.0, outer - middle);
         double detailOuter = middle + usable * (1.0 - horizonShare);

         // Map detail rings within [middle, detailOuter] using the selected scale mode.
         double prev = middle;
         for (int i = 0; i < detailCount; i++) {
            double frac = mapRadius(rings.get(i).radius(), maxDetail, scaleMode);
            double candidate = middle + frac * (detailOuter - middle);
            double hi = i == detailCount - 1 ? detailOuter : Math.max(prev + gap + 1.0, Math.min(detailOuter, candidate));
            rIn[i] = prev + gap * 0.5;
            rOut[i] = Math.max(rIn[i] + 0.5, hi - gap * 0.5);
            prev = hi;
            col[i] = VoxyOverlay.barColor(rings.get(i), paused);
            colDark[i] = darkerFill(rings.get(i), paused);
         }

         // Map horizon ring(s) within [detailOuter, outer] with the exact same gap and border as detail rings.
         int hCount = n - detailCount;
         double hSpan = Math.max(1.0, maxHorizon - maxDetail);
         prev = detailOuter;
         for (int j = 0; j < hCount; j++) {
            int i = detailCount + j;
            double frac = hCount == 1 ? 1.0 : mapRadius(Math.max(0.0, rings.get(i).radius() - maxDetail), hSpan, scaleMode);
            double candidate = detailOuter + frac * (outer - detailOuter);
            double hi = j == hCount - 1 ? outer : Math.max(prev + gap + 1.0, Math.min(outer, candidate));
            rIn[i] = prev + gap * 0.5;
            rOut[i] = Math.max(rIn[i] + 0.5, hi - gap * 0.5);
            prev = hi;
            col[i] = VoxyOverlay.barColor(rings.get(i), paused);
            colDark[i] = darkerFill(rings.get(i), paused);
         }
      }

      for (int i = 0; i < argb.length; i++) {
         double r = this.distance[i];
         if (r > outer + 1.0) {
            continue;
         }

         int out = 0;
         // Flat dark disc base inside outer rim.
         if (r <= outer + 0.5) {
            out = over(out, faded(WgaTheme.BG, outer - r));
         }

         // Ring annuli filled radially from inside (rIn) to outside (rOut).
         for (int k = 0; k < n; k++) {
            double edge = Math.min(r - rIn[k], rOut[k] - r);
            if (edge > -0.5) {
               VoxyProgress.Ring ring = rings.get(k);
               double done = Math.max(0.0, Math.min(1.0, ring.fraction()));
               int track = ring.active() || ring.finished() ? TRACK_ACTIVE : TRACK_WAITING;
               out = over(out, faded(track, edge));
               if (done > 0.0) {
                  double rFill = rIn[k] + (rOut[k] - rIn[k]) * done;
                  double fillInside = Math.min(r - rIn[k], rFill - r);
                  if (fillInside > -0.5) {
                     double t = rOut[k] > rIn[k] ? Math.max(0.0, Math.min(1.0, (r - rIn[k]) / (rOut[k] - rIn[k]))) : 1.0;
                     int fillCol = ring.finished() ? WgaTheme.faded(WgaTheme.OK, 0.45 + 0.30 * t)
                        : WgaTheme.faded(WgaTheme.mix(colDark[k], col[k], 0.35 + 0.65 * t), 0.78 + 0.22 * t);
                     out = over(out, faded(fillCol, fillInside));
                  }

                  // Bright expanding frontier ring while actively generating.
                  if (!ring.finished() && done < 1.0) {
                     double front = 1.15 - Math.abs(r - rFill);
                     if (front > 0.0) {
                        out = over(out, faded(col[k], front - 0.5));
                     }
                  }
               }
            }

            // Crisp ring limit boundary hairline.
            double line = 0.75 - Math.abs(r - rOut[k]);
            if (line > 0.0) {
               out = over(out, faded(k == n - 1 ? OUTER_LIMIT_LINE : LIMIT_LINE, line - 0.25));
            }
         }

         // Subtle N/S and E/W crosshairs on the tilted plane.
         if (r <= outer && (Math.abs(this.dx[i]) < 0.65 || Math.abs(this.dy[i]) < 0.65 / TILT)) {
            out = over(out, CROSSHAIR);
         }

         argb[i] = out;
      }

      // Crisp north tick mark above the outer ellipse.
      int cx = w / 2;
      int northY = (int)Math.round(h / 2.0 + 1.0 - outer * TILT);
      int tickW = Math.max(1, w / 48);
      int tickH = Math.max(2, h / 18);
      for (int py = Math.max(0, northY - tickH); py < Math.min(h, northY + 1); py++) {
         for (int px = Math.max(0, cx - tickW); px <= Math.min(w - 1, cx + tickW); px++) {
            argb[py * w + px] = WgaTheme.GOLD_BRIGHT;
         }
      }

      this.pixels.version++;
   }

   /** Look-direction FOV cone painted directly in the tilted isometric disc coordinates. */
   private void paintCone(int w, int h, int yawStep, int fovStep) {
      if (this.cone.width() == w && this.cone.height() == h && this.coneYawStep == yawStep && this.coneFovStep == fovStep) {
         return;
      }

      if (this.cone.width() != w || this.cone.height() != h) {
         this.cone.resize(w, h);
      } else {
         Arrays.fill(this.cone.argb, 0);
      }

      this.coneYawStep = yawStep;
      this.coneFovStep = fovStep;
      double outer = Math.max(8.0, Math.min(w / 2.0 - 2.0, (h / 2.0 - 3.0) / TILT));
      double yawRad = Math.toRadians(yawStep * 2.0);
      double half = Math.toRadians(fovStep) / 2.0;
      for (int i = 0; i < this.cone.argb.length; i++) {
         double r = this.distance[i];
         if (r > outer + 0.5 || r < 1.0) {
            continue;
         }

         double diff = Math.abs(this.angle[i] - yawRad);
         diff = Math.min(diff, TURN - diff);
         diff = Math.abs(diff);
         if (diff > TURN / 2.0) {
            diff = TURN - diff;
         }

         double edgeDist = (half - diff) * r;
         double inside = Math.min(edgeDist, outer - r);
         if (inside > -0.5) {
            double sideRay = Math.max(0.0, 1.0 - Math.abs(edgeDist - 0.5));
            double alpha = 0.08 + 0.22 * (1.0 - r / outer) + 0.36 * sideRay;
            this.cone.argb[i] = faded(WgaTheme.faded(WgaTheme.JADE, Math.min(0.85, alpha)), inside);
         }
      }

      this.cone.version++;
   }

   /** Elevated center player beacon standing cleanly on the isometric disc. */
   private void drawPin(Canvas canvas, int ox, int oy, int w, int h, int scale) {
      int cx = ox + w / 2;
      int cy = oy + h / 2 + 1;
      int stem = Math.max(2, h / 11);
      int head = Math.max(1, scale);
      // Dark base shadow dot.
      canvas.fill(cx - head - 1, cy - Math.max(1, head / 2), cx + head + 1, cy + Math.max(1, head / 2) + 1, WgaTheme.OUTLINE);
      // Vertical stem.
      canvas.fill(cx, cy - stem, cx + Math.max(1, scale / 2), cy, PLAYER);
      // Head with dark backing.
      int hy = cy - stem;
      canvas.fill(cx - head - 1, hy - head - 1, cx + head + 1, hy + head + 1, WgaTheme.OUTLINE);
      canvas.fill(cx - head, hy - head, cx + head, hy + head, PLAYER);
   }

   /**
    * Vertical perspective strip placed below the radar when spare height exists: player at the bottom, each detail band
    * sized by camera perspective atan(r / 64) and filling bottom to top; the horizon band(s) are masked directly into a
    * 3-peak mountain silhouette so filling the horizon literally fills the mountains against the sky.
    */
   static void drawVerticalStrip(Canvas canvas, int x, int y, int width, int height, List<VoxyProgress.Ring> rings, boolean paused) {
      if (rings.isEmpty() || width < 16 || height < 14) {
         return;
      }

      int innerX = x + 1;
      int innerY = y + 1;
      int innerW = width - 2;
      int botY = y + height - 1;
      int totalH = botY - innerY;

      // Determine how many trailing horizon rings share the mountain silhouette zone.
      int detailCount = 0;
      double maxDetail = 0.0;
      double maxLimit = 0.0;
      for (VoxyProgress.Ring ring : rings) {
         maxLimit = Math.max(maxLimit, ring.radius());
         if (!ring.horizon()) {
            detailCount++;
            maxDetail = Math.max(maxDetail, ring.radius());
         }
      }

      boolean hasHorizon = detailCount > 0 && detailCount < rings.size();
      double detailPersp = hasHorizon ? perspective(maxDetail, maxLimit) : 1.0;
      int mtnBaseY;
      if (hasHorizon) {
         // Match VIEW perspective proportion (atan(r / 64)), clamped to 15–28% so LOD bands keep most of the strip.
         double viewShare = Math.max(0.15, Math.min(0.28, 1.0 - detailPersp));
         int mtnH = Math.max(6, Math.min(totalH / 3, (int)Math.round(totalH * viewShare)));
         mtnBaseY = innerY + mtnH + 1;
      } else {
         mtnBaseY = innerY + Math.max(4, Math.min(totalH / 4, 6));
      }

      // Background: warm dark base behind ground, subtle twilight sky behind the mountain silhouette.
      canvas.fill(innerX, innerY, innerX + innerW, botY, WgaTheme.BG);
      canvas.fillGradientDown(innerX, innerY, innerX + innerW, mtnBaseY, 0xFF19283B, 0xFF2F4A65);

      // Compute symmetric 3-peak FTF-style mountain silhouette height for each column inside [innerY + 1, mtnBaseY].
      int peakSpan = Math.max(4, mtnBaseY - innerY - 1);
      int[] topY = new int[innerW];
      for (int px = 0; px < innerW; px++) {
         double u = (px + 0.5) / innerW; // 0..1
         double hCenter = Math.max(0.0, 1.0 - Math.abs(u - 0.50) / 0.23);
         double hLeft = Math.max(0.0, 1.0 - Math.abs(u - 0.26) / 0.16) * 0.68;
         double hRight = Math.max(0.0, 1.0 - Math.abs(u - 0.74) / 0.16) * 0.68;
         double hFootL = Math.max(0.0, 1.0 - Math.abs(u - 0.11) / 0.12) * 0.34;
         double hFootR = Math.max(0.0, 1.0 - Math.abs(u - 0.89) / 0.12) * 0.34;
         double h = Math.max(hCenter, Math.max(Math.max(hLeft, hRight), Math.max(hFootL, hFootR)));
         topY[px] = mtnBaseY - (int)Math.round(h * peakSpan);
      }

      // 1. Detail ground bands (below the mountain base), sized by perspective atan(r / 64), filled bottom -> top.
      if (detailCount > 0) {
         int groundH = Math.max(2, botY - mtnBaseY);
         int prevY = botY;
         for (int i = 0; i < detailCount; i++) {
            VoxyProgress.Ring ring = rings.get(i);
            double frac = maxDetail > 0.0 ? perspective(ring.radius(), maxDetail) : (double)(i + 1) / detailCount;
            int nextY = i == detailCount - 1 ? mtnBaseY : Math.min(prevY - 1, Math.max(mtnBaseY, botY - (int)Math.round(frac * groundH)));
            int bandH = Math.max(1, prevY - nextY);
            int bandY = nextY;
            prevY = nextY;

            int track = ring.active() || ring.finished() ? TRACK_ACTIVE : TRACK_WAITING;
            canvas.fill(innerX, bandY, innerX + innerW, bandY + bandH, track);

            double done = Math.max(0.0, Math.min(1.0, ring.fraction()));
            if (done > 0.0) {
               int col = VoxyOverlay.barColor(ring, paused);
               int fillH = Math.max(1, (int)Math.round(bandH * done));
               int fillTop = bandY + bandH - fillH;
               int fillCol = ring.finished() ? WgaTheme.faded(WgaTheme.OK, 0.72) : WgaTheme.faded(col, 0.85);
               canvas.fill(innerX, fillTop, innerX + innerW, bandY + bandH, fillCol);
               if (!ring.finished() && done < 1.0) {
                  canvas.fill(innerX, fillTop, innerX + innerW, fillTop + 1, col);
               }
            }

            if (bandY > mtnBaseY) {
               canvas.hLine(innerX, innerX + innerW, bandY, WgaTheme.BG);
            }
         }
      }

      // 2. Horizon mountain silhouette: unfilled dark track + per-band bottom -> top fill clipped inside the peaks!
      if (hasHorizon) {
         int hCount = rings.size() - detailCount;
         // Draw each column clipped strictly below its mountain ridge topY[px].
         for (int px = 0; px < innerW; px++) {
            int ridge = topY[px];
            if (ridge >= mtnBaseY) {
               continue;
            }

            int sx = innerX + px;
            // Base empty mountain shape against the sky so it reads clearly at 0%.
            canvas.fill(sx, ridge, sx + 1, mtnBaseY, 0xCC161311);

            // Split the mountain height bottom->top across horizon ring(s) using the same VIEW perspective curve.
            int prevHy = mtnBaseY;
            double hPerspSpan = Math.max(1e-6, 1.0 - detailPersp);
            for (int j = 0; j < hCount; j++) {
               VoxyProgress.Ring ring = rings.get(detailCount + j);
               double hFrac = j == hCount - 1 ? 1.0 : Math.max(0.0, Math.min(1.0, (perspective(ring.radius(), maxLimit) - detailPersp) / hPerspSpan));
               int nextHy = j == hCount - 1 ? innerY + 1 : mtnBaseY - (int)Math.round(hFrac * peakSpan);
               int zoneLo = Math.max(ridge, nextHy);
               int zoneHi = prevHy;
               int fullZoneH = Math.max(1, prevHy - nextHy);
               prevHy = nextHy;

               if (zoneHi <= ridge) {
                  continue;
               }

               int track = ring.active() || ring.finished() ? 0x26FFFFFF : 0x0CFFFFFF;
               canvas.fill(sx, zoneLo, sx + 1, zoneHi, track);

               double done = Math.max(0.0, Math.min(1.0, ring.fraction()));
               if (done > 0.0) {
                  int col = VoxyOverlay.barColor(ring, paused);
                  int fillH = Math.max(1, (int)Math.round(fullZoneH * done));
                  int fillTop = Math.max(ridge, (nextHy + fullZoneH) - fillH);
                  if (fillTop < zoneHi) {
                     int fillCol = ring.finished() ? WgaTheme.faded(WgaTheme.OK, 0.80) : WgaTheme.faded(col, 0.90);
                     canvas.fill(sx, fillTop, sx + 1, zoneHi, fillCol);
                     if (!ring.finished() && done < 1.0 && fillTop > ridge) {
                        canvas.fill(sx, fillTop, sx + 1, fillTop + 1, col);
                     }
                  }
               }
            }

            // Crisp metallic gold crest along the mountain ridge.
            canvas.fill(sx, ridge, sx + 1, ridge + 1, 0xAAEAB951);
         }
      } else {
         // No separate horizon ring: subtle empty gold mountain silhouette above the ground bands.
         for (int px = 0; px < innerW; px++) {
            int ridge = topY[px];
            if (ridge < mtnBaseY) {
               canvas.fill(innerX + px, ridge, innerX + px + 1, mtnBaseY, 0x33EAB951);
            }
         }
      }

      // Crisp border + tiny player dot at bottom center.
      canvas.frame(x, y, width, height, WgaTheme.BORDER);
      int cx = x + width / 2;
      canvas.fill(cx - 1, botY - 1, cx + 1, botY + 1, WgaTheme.TEXT);
   }

   /** Standard alpha-over blend of src onto dst (ARGB). */
   private static int over(int dst, int src) {
      int sa = src >>> 24;
      if (sa == 0) {
         return dst;
      }

      if (sa == 255 || (dst >>> 24) == 0) {
         return src;
      }

      double a = sa / 255.0;
      double da = (dst >>> 24) / 255.0;
      double outA = a + da * (1.0 - a);
      int r = (int)Math.round((((src >>> 16) & 255) * a + ((dst >>> 16) & 255) * da * (1.0 - a)) / outA);
      int g = (int)Math.round((((src >>> 8) & 255) * a + ((dst >>> 8) & 255) * da * (1.0 - a)) / outA);
      int b = (int)Math.round(((src & 255) * a + (dst & 255) * da * (1.0 - a)) / outA);
      return ((int)Math.round(outA * 255.0) << 24) | (r << 16) | (g << 8) | b;
   }

   /** The colour at a pixel whose middle is this far inside its shape's edge. */
   private static int faded(int color, double inside) {
      double part = Math.max(0.0, Math.min(1.0, inside + 0.5));
      return (int)Math.round((color >>> 24) * part) << 24 | color & 0xFFFFFF;
   }
}
