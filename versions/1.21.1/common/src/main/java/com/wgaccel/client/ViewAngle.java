package com.wgaccel.client;

import com.wgaccel.mixin.client.GameRendererFovInvoker;
import net.minecraft.client.Minecraft;

/** The field of view the world is drawn with now (degrees), zoom mods' included: the game's own getFov on 1.21.1. */
final class ViewAngle {
   private ViewAngle() {
   }

   static double now(Minecraft minecraft) {
      return ((GameRendererFovInvoker)minecraft.gameRenderer).wgaccel$getFov(minecraft.gameRenderer.getMainCamera(), 1.0F, true);
   }

   /** The colour the sky fades to at the horizon now (red, green, blue). */
   static float[] fogColour(Minecraft minecraft) {
      return com.mojang.blaze3d.systems.RenderSystem.getShaderFogColor();
   }

   static double cameraY(net.minecraft.client.Camera camera) {
      return camera.getPosition().y;
   }
}
