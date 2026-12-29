package com.wgaccel.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.datafixers.DataFixer;
import com.wgaccel.gen.FixedTemplates;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Structure files of older game versions, converted once and kept on disk ({@link FixedTemplates}). */
@Mixin(StructureTemplateManager.class)
public abstract class StructureFilesMixin {
   @WrapOperation(method = "readStructure(Lnet/minecraft/nbt/CompoundTag;)Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplate;",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/util/datafix/DataFixTypes;updateToCurrentVersion(Lcom/mojang/datafixers/DataFixer;Lnet/minecraft/nbt/CompoundTag;I)Lnet/minecraft/nbt/CompoundTag;"))
   private CompoundTag wgaccel$fixed(DataFixTypes type, DataFixer fixer, CompoundTag structure, int version, Operation<CompoundTag> original) {
      return version >= net.minecraft.SharedConstants.getCurrentVersion().getDataVersion().getVersion() ? original.call(type, fixer, structure, version)
         : FixedTemplates.fix(structure, version, () -> original.call(type, fixer, structure, version));
   }
}
