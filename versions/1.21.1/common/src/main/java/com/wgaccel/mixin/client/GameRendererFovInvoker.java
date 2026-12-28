package com.wgaccel.mixin.client;

import net.minecraft.client.Camera;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** The field of view the world is drawn with, whatever other mods made of it (zoom mods). */
@Mixin(GameRenderer.class)
public interface GameRendererFovInvoker {
   @Invoker("getFov")
   double wgaccel$getFov(Camera camera, float partialTick, boolean useFovSetting);
}
