package com.wgaccel.client;

/**
 * The colours of everything the mod draws (docs/design-spec.md): dark warm cards, gold for the brand and what is being made,
 * jade for the GPU, the horizon and switches, OK for what is done, and orange and red only for pauses, warnings and errors.
 */
public final class WgaTheme {
   public static final int BG = 0xFF12100F;
   public static final int PANEL = 0xE61A1614;
   /** PANEL over the game (the LOD panel, the LOD view's legend). */
   public static final int PANEL_HUD = 0xD41A1614;
   public static final int SURFACE = 0xFF231E1B;
   public static final int BORDER = 0xFF362E29;
   public static final int GOLD = 0xFFEAB951;
   public static final int GOLD_BRIGHT = 0xFFFFDC7A;
   public static final int GOLD_DEEP = 0xFFA67622;
   public static final int JADE = 0xFF3EC78A;
   public static final int JADE_SOFT = 0xFF1B3B2E;
   /** Done, checked, on. */
   public static final int OK = 0xFF4CC9F0;
   public static final int INFO = OK;
   public static final int WARN = 0xFFF5A524;
   public static final int ERR = 0xFFE5484D;
   public static final int TEXT = 0xFFEAE5DF;
   public static final int MUTED = 0xFF9A8F86;
   public static final int OUTLINE = 0xFF0B0A09;
   /** A bar's rail over the game. */
   public static final int RAIL_HUD = 0x28FFFFFF;

   private WgaTheme() {
   }

   /** From one colour to the other, each of its four parts. */
   public static int mix(int from, int to, double part) {
      double t = Math.max(0.0, Math.min(1.0, part));
      int out = 0;
      for (int shift = 0; shift < 32; shift += 8) {
         int a = from >>> shift & 255;
         int b = to >>> shift & 255;
         out |= (int)Math.round(a + (b - a) * t) << shift;
      }

      return out;
   }

   /** The colour with its opacity multiplied. */
   public static int faded(int color, double part) {
      return (int)Math.round((color >>> 24) * Math.max(0.0, Math.min(1.0, part))) << 24 | color & 0xFFFFFF;
   }

   /** A CPU or GPU use's colour: jade, orange from 80%, red from 95%; grey when not known. */
   public static int usage(double percent) {
      return percent < 0 ? MUTED : percent >= 95 ? ERR : percent >= 80 ? WARN : JADE;
   }
}
