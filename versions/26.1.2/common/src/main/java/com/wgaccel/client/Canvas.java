package com.wgaccel.client;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;

/**
 * What the mod's screens draw with, over the version's own drawing class (GuiGraphics on 1.21.1,
 * GuiGraphicsExtractor on 26.1). Text in a colour without alpha is drawn opaque, as 1.21.1 always did (26.1 would
 * leave it invisible).
 */
public final class Canvas extends CanvasShapes {
   private final GuiGraphicsExtractor graphics;

   public Canvas(GuiGraphicsExtractor graphics) {
      this.graphics = graphics;
   }

   @Override
   public void fill(int x0, int y0, int x1, int y1, int color) {
      this.graphics.fill(x0, y0, x1, y1, this.tint(color));
   }

   @Override
   public void fillGradientDown(int x0, int y0, int x1, int y1, int top, int bottom) {
      this.graphics.fillGradient(x0, y0, x1, y1, this.tint(top), this.tint(bottom));
   }

   @Override
   public void fillGradient(int x0, int y0, int x1, int y1, int left, int right) {
      // The game's gradients go down: this one turned a quarter.
      this.graphics.pose().pushMatrix();
      this.graphics.pose().translate((float)x0, (float)y1);
      this.graphics.pose().rotate((float)(-Math.PI / 2.0));
      this.graphics.fillGradient(0, 0, y1 - y0, x1 - x0, this.tint(left), this.tint(right));
      this.graphics.pose().popMatrix();
   }

   @Override
   public void text(Font font, String text, int x, int y, int color) {
      int tint = this.textTint(color);
      if (tint != 0) {
         this.graphics.text(font, text, x, y, tint);
      }
   }

   public void text(Font font, Component text, int x, int y, int color) {
      int tint = this.textTint(color);
      if (tint != 0) {
         this.graphics.text(font, text, x, y, tint);
      }
   }

   public void text(Font font, FormattedCharSequence text, int x, int y, int color) {
      int tint = this.textTint(color);
      if (tint != 0) {
         this.graphics.text(font, text, x, y, tint);
      }
   }

   public void centeredText(Font font, String text, int x, int y, int color) {
      this.centeredText(font, text, x, y, color, true);
   }

   public void centeredText(Font font, String text, int x, int y, int color, boolean shadow) {
      int tint = this.textTint(color);
      if (tint != 0) {
         this.graphics.text(font, text, x - font.width(text) / 2, y, tint, shadow);
      }
   }

   public void centeredText(Font font, Component text, int x, int y, int color) {
      int tint = this.textTint(color);
      if (tint != 0) {
         this.graphics.centeredText(font, text, x, y, tint);
      }
   }

   /** The game's GUI scale: screen pixels per GUI pixel. */
   public int guiScale() {
      return Math.max(1, net.minecraft.client.Minecraft.getInstance().getWindow().getGuiScale());
   }

   /** What is drawn until {@link #popScale} is scaled by this (from the GUI's origin). */
   public void pushScale(float scale) {
      this.graphics.pose().pushMatrix();
      this.graphics.pose().scale(scale, scale);
   }

   public void popScale() {
      this.graphics.pose().popMatrix();
   }

   /** What is drawn until {@link #popScale} is turned by this (radians, clockwise) around x, y, which becomes the origin. */
   public void pushTurn(int x, int y, float angle) {
      this.graphics.pose().pushMatrix();
      this.graphics.pose().translate((float)x, (float)y);
      this.graphics.pose().rotate(angle);
   }

   /** Draws only inside this rectangle until {@link #endScissor}. */
   public void scissor(int x0, int y0, int x1, int y1) {
      this.graphics.enableScissor(x0, y0, x1, y1);
   }

   public void endScissor() {
      this.graphics.disableScissor();
   }

   public void outline(int x, int y, int width, int height, int color) {
      this.graphics.outline(x, y, width, height, this.tint(color));
   }

   /** The whole texture (textureWidth x textureHeight) drawn at x, y at width x height. */
   public void texture(Texture texture, int x, int y, int width, int height, int textureWidth, int textureHeight) {
      this.texture(texture, x, y, width, height, textureWidth, textureHeight, false);
   }

   /** Same as above, optionally mirrored horizontally via swapped UVs (avoids negative scale / backface culling). */
   public void texture(Texture texture, int x, int y, int width, int height, int textureWidth, int textureHeight, boolean flipX) {
      int tint = this.tint(0xFFFFFFFF);
      if (flipX) {
         this.graphics.blit(RenderPipelines.GUI_TEXTURED, texture.id, x, y, (float)textureWidth, 0.0F, width, height, -textureWidth, textureHeight,
            textureWidth, textureHeight, tint);
      } else {
         this.graphics.blit(RenderPipelines.GUI_TEXTURED, texture.id, x, y, 0.0F, 0.0F, width, height, textureWidth, textureHeight, textureWidth,
            textureHeight, tint);
      }
   }

   /** Plays a funny gravelly pitched vanilla squawk when Gackle is clicked (zero external audio files). */
   public static void squawk() {
      net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
      if (mc != null && mc.getSoundManager() != null) {
         float pitch = 0.54F + (float)(Math.random() * 0.16);
         mc.getSoundManager().play(net.minecraft.client.resources.sounds.SimpleSoundInstance.forUI(net.minecraft.sounds.SoundEvents.PARROT_AMBIENT, pitch, 0.85F));
      }
   }

   /**
    * A picture drawn in memory, at x, y, one texel per GUI pixel: one texture draw (uploaded again only when the picture
    * changed).
    */
   public void pixels(Pixels pixels, int x, int y) {
      PixelTexture texture = pixels.handle instanceof PixelTexture own ? own : null;
      if (texture == null || texture.width != pixels.width || texture.height != pixels.height) {
         if (texture != null) {
            texture.release();
         }

         texture = new PixelTexture(pixels.width, pixels.height);
         pixels.handle = texture;
      }

      if (texture.version != pixels.version) {
         com.mojang.blaze3d.platform.NativeImage image = texture.texture.getPixels();
         if (image != null) {
            for (int py = 0; py < pixels.height; py++) {
               for (int px = 0; px < pixels.width; px++) {
                  image.setPixel(px, py, pixels.argb[py * pixels.width + px]);
               }
            }

            texture.texture.upload();
         }

         texture.version = pixels.version;
      }

      this.graphics.blit(RenderPipelines.GUI_TEXTURED, texture.id, x, y, 0.0F, 0.0F, pixels.width, pixels.height, pixels.width, pixels.height,
         pixels.width, pixels.height, this.tint(0xFFFFFFFF));
   }

   /** A Pixels' texture (registered under its own id). */
   private static final class PixelTexture {
      private static final java.util.concurrent.atomic.AtomicInteger COUNT = new java.util.concurrent.atomic.AtomicInteger();
      final int width;
      final int height;
      final net.minecraft.client.renderer.texture.DynamicTexture texture;
      final Identifier id;
      int version = -1;

      PixelTexture(int width, int height) {
         this.width = width;
         this.height = height;
         this.texture = new net.minecraft.client.renderer.texture.DynamicTexture(() -> "wgaccel panel picture", width, height, false);
         this.id = Identifier.fromNamespaceAndPath("wgaccel", "dynamic/picture_" + COUNT.incrementAndGet());
         net.minecraft.client.Minecraft.getInstance().getTextureManager().register(this.id, this.texture);
      }

      void release() {
         net.minecraft.client.Minecraft.getInstance().getTextureManager().release(this.id);
      }
   }

   /** A texture in a resource pack (assets/namespace/path). */
   public static final class Texture {
      private final Identifier id;

      public Texture(String namespace, String path) {
         this.id = Identifier.fromNamespaceAndPath(namespace, path);
      }

      public Object rawId() {
         return this.id;
      }
   }
}
