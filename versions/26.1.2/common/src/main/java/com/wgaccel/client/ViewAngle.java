package com.wgaccel.client;

import net.minecraft.client.Minecraft;

/** The field of view the world is drawn with now (degrees), zoom mods' included: the camera's on 26.1. */
final class ViewAngle {
   private ViewAngle() {
   }

   static double now(Minecraft minecraft) {
      return minecraft.gameRenderer.getMainCamera().getFov();
   }

   /** The colour the sky fades to at the horizon now (red, green, blue; null: not known yet). */
   static float[] fogColour(Minecraft minecraft) {
      net.minecraft.client.renderer.fog.FogData fog = minecraft.gameRenderer.getGameRenderState().levelRenderState.cameraRenderState.fogData;
      return fog == null || fog.color == null ? null : new float[]{fog.color.x, fog.color.y, fog.color.z};
   }

   static double cameraY(net.minecraft.client.Camera camera) {
      return camera.position().y;
   }
}
