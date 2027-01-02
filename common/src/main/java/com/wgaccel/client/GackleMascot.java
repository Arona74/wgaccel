package com.wgaccel.client;

import com.wgaccel.Config;
import java.util.Random;
import net.minecraft.client.gui.Font;

/**
 * Gackle the Grackle — an occasional grumpy mascot visiting WGAccel screens and panels (config {@code gackleMode}:
 * {@code DEFAULT} = 10% chance per visit, {@code ALWAYS_ON}, or {@code OFF}). Clicking him plays a pitched vanilla
 * squawk, pops a {@code "gackle"} bubble, switches to his open-beak squawk pose, and hops off-screen.
 */
final class GackleMascot {
   private static final Canvas.Texture HEAD_16 = new Canvas.Texture("wgaccel", "textures/gui/gackle_head_16.png");
   private static final Canvas.Texture HEAD_24 = new Canvas.Texture("wgaccel", "textures/gui/gackle_head_24.png");
   private static final Canvas.Texture HEAD_24_SIDE = new Canvas.Texture("wgaccel", "textures/gui/gackle_head_24_side.png");
   private static final Canvas.Texture BODY_32_FRONT = new Canvas.Texture("wgaccel", "textures/gui/gackle_body_32_front.png");
   private static final Canvas.Texture BODY_32_SIDE = new Canvas.Texture("wgaccel", "textures/gui/gackle_body_32_side.png");
   private static final Canvas.Texture SQUAWK_32_SIDE = new Canvas.Texture("wgaccel", "textures/gui/gackle_squawk_32_side.png");

   private static final long SQUAWK_NANOS = 320_000_000L;
   private static final long LEAVE_NANOS = 460_000_000L;
   private static final long BUBBLE_NANOS = 1_100_000_000L;
   private static final double DEFAULT_CHANCE = 0.10;
   private static final Random RNG = new Random();

   enum Pose {
      HEAD_16(GackleMascot.HEAD_16, 64, 18, false),
      HEAD_24(GackleMascot.HEAD_24, 96, 26, false),
      HEAD_24_SIDE(GackleMascot.HEAD_24_SIDE, 96, 26, true),
      BODY_32_FRONT(GackleMascot.BODY_32_FRONT, 128, 34, false),
      BODY_32_SIDE(GackleMascot.BODY_32_SIDE, 128, 34, true);

      final Canvas.Texture texture;
      final int texSize;
      final int drawSize;
      final boolean side;

      Pose(Canvas.Texture texture, int texSize, int drawSize, boolean side) {
         this.texture = texture;
         this.texSize = texSize;
         this.drawSize = drawSize;
         this.side = side;
      }
   }

   private boolean rolled;
   private boolean present;
   private Pose pose = Pose.HEAD_24;
   private boolean flipX;
   private int spot;
   private long clickedAt;
   private long hopAt;
   private boolean gone;
   /** Last rendered hit rectangle in the caller's GUI coordinates. */
   private int lastX;
   private int lastY;
   private int lastSize;
   private boolean lastVisible;

   /** Rolls visibility/pose once per screen open or panel session. */
   void roll(boolean allowBody, boolean allowCompactHead) {
      this.rolled = true;
      this.clickedAt = 0L;
      this.gone = false;
      this.lastVisible = false;

      Config.GackleMode mode = Config.GACKLE_MODE.get();
      if (mode == Config.GackleMode.OFF) {
         this.present = false;
         return;
      }

      this.present = mode == Config.GackleMode.ALWAYS_ON || RNG.nextDouble() < DEFAULT_CHANCE;
      if (!this.present) {
         return;
      }

      this.spot = RNG.nextInt(3);
      this.flipX = RNG.nextBoolean();
      if (allowCompactHead && !allowBody) {
         this.pose = RNG.nextInt(3) == 0 ? Pose.HEAD_24_SIDE : Pose.HEAD_16;
      } else if (allowBody) {
         this.pose = switch (RNG.nextInt(5)) {
            case 0 -> Pose.HEAD_24;
            case 1 -> Pose.HEAD_24_SIDE;
            case 2 -> Pose.BODY_32_FRONT;
            case 3 -> Pose.BODY_32_SIDE;
            default -> RNG.nextBoolean() ? Pose.HEAD_24_SIDE : Pose.BODY_32_SIDE;
         };
      } else {
         this.pose = RNG.nextBoolean() ? Pose.HEAD_24 : Pose.HEAD_24_SIDE;
      }
   }

   void ensureRolled(boolean allowBody, boolean allowCompactHead) {
      if (!this.rolled) {
         this.roll(allowBody, allowCompactHead);
      } else if (Config.GACKLE_MODE.get() == Config.GackleMode.OFF) {
         this.present = false;
      } else if (Config.GACKLE_MODE.get() == Config.GackleMode.ALWAYS_ON && !this.present && !this.gone) {
         this.roll(allowBody, allowCompactHead);
      }
   }

   int spot() {
      return this.spot;
   }

   boolean visible() {
      return this.present && !this.gone && Config.GACKLE_MODE.get() != Config.GackleMode.OFF;
   }

   /** Renders Gackle on a clickable screen (WgaScreen / LoadingPanel) with bottom edge at {@code baseY}. */
   void drawAt(Canvas canvas, Font font, int x, int baseY, boolean preferFlipX, int screenWidth, int screenHeight) {
      this.lastVisible = false;
      if (!this.visible()) {
         return;
      }

      int size = this.pose.drawSize;
      int y = baseY - size;
      boolean faceRight = this.pose.side ? preferFlipX : this.flipX;
      Canvas.Texture tex = this.pose.texture;
      int texSize = this.pose.texSize;

      int drawX = x;
      int drawY = y;
      float alpha = 1.0F;
      float angle = 0.0F;
      boolean showBubble = false;

      if (this.clickedAt != 0L) {
         long elapsed = System.nanoTime() - this.clickedAt;
         showBubble = elapsed < BUBBLE_NANOS;
         tex = SQUAWK_32_SIDE;
         texSize = 128;
         size = Math.max(size, 32);
         y = baseY - size;
         drawY = y;
         if (elapsed >= SQUAWK_NANOS) {
            double p = Math.min(1.0, (double)(elapsed - SQUAWK_NANOS) / LEAVE_NANOS);
            double ease = p * p;
            int dir = faceRight ? 1 : -1;
            drawX = x + (int)Math.round(dir * ease * 64.0);
            drawY = y - (int)Math.round(Math.sin(p * Math.PI * 0.65) * 44.0);
            alpha = (float)(1.0 - ease);
            angle = (float)(dir * ease * 0.35);
            if (p >= 1.0) {
               this.gone = true;
               return;
            }
         } else {
            // Tiny startled hop!
            double hop = Math.sin((double)elapsed / SQUAWK_NANOS * Math.PI);
            drawY = y - (int)Math.round(hop * 5.0);
         }
      }

      this.lastX = x;
      this.lastY = y;
      this.lastSize = size;
      this.lastVisible = this.clickedAt == 0L;

      canvas.alpha(alpha);
      if (angle != 0.0F) {
         canvas.pushTurn(drawX + size / 2, drawY + size / 2, angle);
         try {
            canvas.texture(tex, -size / 2, -size / 2, size, size, texSize, texSize, faceRight);
         } finally {
            canvas.popScale();
         }
      } else {
         canvas.texture(tex, drawX, drawY, size, size, texSize, texSize, faceRight);
      }

      canvas.alpha(1.0F);
      if (showBubble) {
         String word = "GACKLE!!";
         int bw = font.width(word) + 8;
         int bh = 13;
         int bx = faceRight ? x + size - 4 : x - bw + 4;
         if (bx + bw > screenWidth - 4) {
            bx = x - bw + 4;
         } else if (bx < 4) {
            bx = x + size - 4;
         }

         bx = Math.max(4, Math.min(screenWidth - bw - 4, bx));
         int by = y - 10;
         if (by < 4) {
            by = y + 6;
         }

         by = Math.max(4, Math.min(screenHeight - bh - 4, by));
         canvas.card(bx, by, bw, bh, WgaTheme.GOLD, WgaTheme.PANEL);
         canvas.text(font, word, bx + 4, by + 3, WgaTheme.GOLD_BRIGHT);
      }
   }

   /** Resets state for a new world / progress session so Gackle can visit again. */
   void reset() {
      this.rolled = false;
      this.present = false;
      this.clickedAt = 0L;
      this.hopAt = 0L;
      this.gone = false;
      this.lastVisible = false;
   }

   /** Called on VoxyOverlay when a ring completes: either moves/switches pose or squawks "GACKLE!!" and leaves for good. */
   void onRingCompleted() {
      Config.GackleMode mode = Config.GACKLE_MODE.get();
      if (mode == Config.GackleMode.OFF) {
         this.present = false;
         return;
      }

      if (this.visible() && this.clickedAt == 0L) {
         if (RNG.nextBoolean()) {
            // Hop to a new spot and swap head pose.
            this.spot = (this.spot + 1 + RNG.nextInt(2)) % 3;
            this.pose = this.pose == Pose.HEAD_24_SIDE ? Pose.HEAD_16 : Pose.HEAD_24_SIDE;
            this.hopAt = System.nanoTime();
         } else {
            // Squawk "GACKLE!!" and fly away (does not return until a new world/session).
            this.clickedAt = System.nanoTime();
            this.lastVisible = false;
            Canvas.squawk();
         }
      }
   }

   /** Subtle non-blocking peek for the in-game VoxyOverlay panel (reacts when rings complete). */
   void drawOverlayPeek(Canvas canvas, Font font, int panelX, int panelY, int panelW, int panelH, boolean topCorner, int screenW, int screenH) {
      if (!this.visible()) {
         return;
      }

      boolean leaving = this.clickedAt != 0L;
      int size = leaving ? 30 : this.pose == Pose.HEAD_24_SIDE ? 28 : 24;
      Canvas.Texture tex = leaving ? SQUAWK_32_SIDE : this.pose == Pose.HEAD_24_SIDE ? HEAD_24_SIDE : HEAD_16;
      int texSize = leaving ? 128 : this.pose == Pose.HEAD_24_SIDE ? 96 : 64;
      int px = this.spot == 0 ? panelX + 6 : this.spot == 1 ? panelX + Math.max(6, (panelW - size) / 2) : panelX + Math.max(6, panelW - size - 6);
      // In bottom corners peek over the top edge; in top corners tuck beside the bottom edge so he never clips off-screen.
      int py = topCorner ? panelY + panelH - 2 : panelY - size + 3;
      boolean flip = px < panelX + panelW / 2;

      int drawX = px;
      int drawY = py;
      float alpha = 1.0F;
      boolean showBubble = false;
      if (leaving) {
         long elapsed = System.nanoTime() - this.clickedAt;
         showBubble = elapsed < BUBBLE_NANOS;
         if (elapsed >= SQUAWK_NANOS) {
            double p = Math.min(1.0, (double)(elapsed - SQUAWK_NANOS) / LEAVE_NANOS);
            double ease = p * p;
            int dir = flip ? 1 : -1;
            drawX = px + (int)Math.round(dir * ease * 48.0);
            drawY = py + (int)Math.round((topCorner ? 1 : -1) * Math.sin(p * Math.PI * 0.65) * 32.0);
            alpha = (float)(1.0 - ease);
            if (p >= 1.0) {
               this.gone = true;
               return;
            }
         } else {
            double hop = Math.sin((double)elapsed / SQUAWK_NANOS * Math.PI);
            drawY = py + (int)Math.round((topCorner ? 1 : -1) * hop * 5.0);
         }
      } else if (this.hopAt != 0L) {
         long hopElapsed = System.nanoTime() - this.hopAt;
         if (hopElapsed < 220_000_000L) {
            double hop = Math.sin((double)hopElapsed / 220_000_000.0 * Math.PI);
            drawY = py + (int)Math.round((topCorner ? 1 : -1) * hop * 5.0);
         } else {
            this.hopAt = 0L;
         }
      }

      canvas.alpha(alpha);
      if (topCorner && !leaving) {
         canvas.pushTurn(drawX + size / 2, drawY + size / 2, (float)Math.PI);
         try {
            canvas.texture(tex, -size / 2, -size / 2, size, size, texSize, texSize, !flip);
         } finally {
            canvas.popScale();
         }
      } else {
         canvas.texture(tex, drawX, drawY, size, size, texSize, texSize, flip);
      }

      canvas.alpha(1.0F);
      if (showBubble) {
         String word = "GACKLE!!";
         int bw = font.width(word) + 8;
         int bh = 13;
         int bx = flip ? px + size - 2 : px - bw + 2;
         if (bx + bw > screenW - 4) {
            bx = px - bw + 2;
         } else if (bx < 4) {
            bx = px + size - 2;
         }

         bx = Math.max(4, Math.min(screenW - bw - 4, bx));
         int by = topCorner ? py + size + 2 : py - 10;
         if (by < 4) {
            by = py + size + 2;
         }

         by = Math.max(4, Math.min(screenH - bh - 4, by));
         canvas.card(bx, by, bw, bh, WgaTheme.GOLD, WgaTheme.PANEL);
         canvas.text(font, word, bx + 4, by + 3, WgaTheme.GOLD_BRIGHT);
      }
   }

   /** Handles a left-click at GUI coordinates; returns true if Gackle was clicked. */
   boolean click(double mouseX, double mouseY) {
      if (!this.lastVisible || this.clickedAt != 0L || this.gone) {
         return false;
      }

      if (mouseX >= this.lastX && mouseX <= this.lastX + this.lastSize && mouseY >= this.lastY && mouseY <= this.lastY + this.lastSize) {
         this.clickedAt = System.nanoTime();
         this.lastVisible = false;
         Canvas.squawk();
         return true;
      }

      return false;
   }
}
