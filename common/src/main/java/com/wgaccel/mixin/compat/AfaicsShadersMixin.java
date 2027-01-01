package com.wgaccel.mixin.compat;

import com.wgaccel.client.AfaicsView;
import org.joml.Matrix4fc;
import org.joml.Vector3fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The LOD view ({@link com.wgaccel.gen.LodView}) in AFAICS's programs: made with the tint in their vertex stage, or, should
 * that fail, as AFAICS has them; its uniform and texture are set with theirs.
 */
@Pseudo
@Mixin(targets = "com.afaics.render.Shaders", remap = false)
public abstract class AfaicsShadersMixin {
   @Shadow(remap = false)
   public static int link(String name, String vertex, String control, String evaluation, String geometry, String fragment) {
      throw new AssertionError();
   }

   @Inject(method = "link", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
   private static void wgaccel$lodView(String name, String vertex, String control, String evaluation, String geometry, String fragment, CallbackInfoReturnable<Integer> info) {
      // (The patched one comes by here again.)
      String patched = vertex != null && vertex.contains("void wgaTint()") ? null : AfaicsView.patch(vertex);
      if (patched != null) {
         try {
            int program = link(name, patched, control, evaluation, geometry, fragment);
            AfaicsView.linked(program);
            info.setReturnValue(program);
         } catch (RuntimeException failure) {
            AfaicsView.notLinked(failure);
         }
      }
   }

   @Inject(method = "input", at = @At("TAIL"), remap = false, require = 0)
   private static void wgaccel$lodViewOn(int program, Vector3fc sun, Matrix4fc projection, float x, float y, float z, CallbackInfo info) {
      AfaicsView.bind(program);
   }
}
