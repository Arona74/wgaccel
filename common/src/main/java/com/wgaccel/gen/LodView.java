package com.wgaccel.gen;

/**
 * The LOD view ({@code /wgaccel lod view}): Voxy's terrain tinted by what made each chunk's LOD, drawn by Voxy's own
 * terrain shader (patched, {@link com.wgaccel.client.LodViewRender}), so it shows at once and to the farthest LOD, and
 * nothing is written anywhere. AFAICS's far land is tinted the same way ({@code com.wgaccel.client.AfaicsView}). Singleplayer only (it reads the integrated server's generator, {@link VoxyAuto#paintView}).
 *
 * <p>One byte per chunk: the low 4 bits what made it (0: nothing we know of, not tinted), {@link #CPU} when its tile's
 * columns were made on the CPU (voxyCpu: stripes). This game's CPU tiles only (not kept in the world).
 */
public final class LodView {
   public static final int NONE = 0;
   /** Sent to a player: Voxy took it from the real chunk. */
   public static final int REAL = 1;
   /** Within Voxy World Gen V2's radius (voxyWithVwg): real chunks it makes. */
   public static final int VWG = 2;
   /** voxyPregen: a saved finished chunk written as it is. */
   public static final int SAVED = 3;
   /** Stride 1, 2, 4, 8, 16: codes 5-9; stride 32, 64, 128, 256: codes 10-13. */
   public static final int STRIDE_1 = 5;
   public static final int CPU = 0x80;
   /** The texture's side in chunks, at most (2048 x 2048 = 4 MB; 4096 would be 16 MB). */
   public static final int MAX_SIZE = 2048;

   private static volatile boolean on;
   /** Voxy's terrain shaders took the patch (set from the client, when Voxy builds them). */
   private static volatile boolean patched;

   private LodView() {
   }

   public static boolean on() {
      return on;
   }

   public static void set(boolean value) {
      on = value;
   }

   public static boolean patched() {
      return patched;
   }

   public static void patched(boolean value) {
      patched = value;
   }

   /** The code of a stride (1-256, a power of two). */
   public static int strideCode(int stride) {
      return STRIDE_1 + Integer.numberOfTrailingZeros(stride);
   }
}
