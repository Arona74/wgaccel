package com.wgaccel.mixin;

import com.wgaccel.gen.JigsawLists;
import java.util.List;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Holds the template's rotated jigsaw lists ({@link JigsawLists}), dropped whenever its blocks are replaced. */
@Mixin(StructureTemplate.class)
public abstract class StructureTemplateMixin implements JigsawLists.Template {
   @Unique
   private volatile List<?>[] wgaccel$jigsaws;
   @Unique
   private volatile byte wgaccel$samePriority;

   @Override
   public List<?>[] wgaccel$jigsaws() {
      return this.wgaccel$jigsaws;
   }

   @Override
   public void wgaccel$jigsaws(List<?>[] lists) {
      this.wgaccel$jigsaws = lists;
   }

   @Override
   public byte wgaccel$samePriority() {
      return this.wgaccel$samePriority;
   }

   @Override
   public void wgaccel$samePriority(byte same) {
      this.wgaccel$samePriority = same;
   }

   /** A tree's outline (and a structure piece's): its faces from one pass over its box ({@link com.wgaccel.gen.TreeShapes}). */
   @org.spongepowered.asm.mixin.injection.Redirect(
      method = "updateShapeAtEdge(Lnet/minecraft/world/level/LevelAccessor;ILnet/minecraft/world/phys/shapes/DiscreteVoxelShape;III)V",
      at = @At(value = "INVOKE",
         target = "Lnet/minecraft/world/phys/shapes/DiscreteVoxelShape;forAllFaces(Lnet/minecraft/world/phys/shapes/DiscreteVoxelShape$IntFaceConsumer;)V"),
      require = 0)
   private static void wgaccel$faces(net.minecraft.world.phys.shapes.DiscreteVoxelShape shape,
         net.minecraft.world.phys.shapes.DiscreteVoxelShape.IntFaceConsumer to) {
      com.wgaccel.gen.TreeShapes.faces(shape, to);
   }

   // Both clear the palettes and make new ones (a template read from its file, or saved by a structure block).
   @Inject(method = {"load", "fillFromWorld"}, at = @At("HEAD"))
   private void wgaccel$replaced(CallbackInfo info) {
      this.wgaccel$jigsaws = null;
      this.wgaccel$samePriority = 0;
   }
}
