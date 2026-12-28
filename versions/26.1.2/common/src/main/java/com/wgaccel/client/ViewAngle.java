package com.wgaccel.client;

import net.minecraft.client.Minecraft;

/** The field of view the world is drawn with now (degrees), zoom mods' included: the camera's on 26.1. */
final class ViewAngle {
   private ViewAngle() {
   }

   static double now(Minecraft minecraft) {
      return minecraft.gameRenderer.getMainCamera().getFov();
   }
}
