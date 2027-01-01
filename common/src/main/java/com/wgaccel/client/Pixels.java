package com.wgaccel.client;

/**
 * A small picture drawn in memory (ARGB), then drawn on screen as one texture ({@link Canvas#pixels}): the LOD panel's circles
 * ({@link RingDial}) cost one draw a frame.
 */
public final class Pixels {
   int width;
   int height;
   int[] argb;
   /** Bumped on each new picture: the texture is uploaded again when it differs. */
   int version;
   /** The version's texture for it (Canvas's own), or null. */
   Object handle;

   public Pixels(int width, int height) {
      this.resize(width, height);
   }

   /** A new size (the picture is cleared). */
   void resize(int width, int height) {
      this.width = Math.max(1, width);
      this.height = Math.max(1, height);
      this.argb = new int[this.width * this.height];
      this.version++;
   }

   public int width() {
      return this.width;
   }

   public int height() {
      return this.height;
   }
}
