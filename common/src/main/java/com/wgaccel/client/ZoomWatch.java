package com.wgaccel.client;

import com.wgaccel.Config;
import com.wgaccel.WorldgenAccelerator;
import com.wgaccel.gen.VoxyAuto;
import net.minecraft.client.Minecraft;

/**
 * voxySpyglass with zoom mods (WI Zoom, Ok Zoomer...): told by the view itself, much narrower than the field of view set in
 * the options, so none of them is asked. Singleplayer: the LODs are made by the game's own server.
 */
final class ZoomWatch {
   /**
    * Zoomed when the view is at most this share of the option's: WI Zoom starts at a third, Ok Zoomer at a quarter, the
    * spyglass is a tenth; a drawn bow under slowness and water stays over it.
    */
   private static final double ZOOMED = 0.4;
   private static boolean failed;
   private static boolean said;

   private ZoomWatch() {
   }

   static void tick(Minecraft minecraft) {
      boolean zoomed = false;
      if (!failed && minecraft.player != null && minecraft.level != null && minecraft.hasSingleplayerServer() && Config.VOXY_SPYGLASS.get()) {
         try {
            zoomed = ViewAngle.now(minecraft) <= minecraft.options.fov().get() * ZOOMED;
         } catch (RuntimeException | LinkageError failure) {
            failed = true;
            WorldgenAccelerator.LOG.warn("WGA Voxy LOD generator: the field of view could not be read; only a spyglass counts, not a zoom mod", failure);
         }
      }

      if (zoomed && !said && !minecraft.player.isScoping()) {
         said = true;
         WorldgenAccelerator.LOG.info("WGA Voxy LOD generator: a zoom without a spyglass: it counts as one (voxySpyglass; said once)");
      }

      VoxyAuto.zooming = zoomed ? minecraft.player.getUUID() : null;
   }
}
