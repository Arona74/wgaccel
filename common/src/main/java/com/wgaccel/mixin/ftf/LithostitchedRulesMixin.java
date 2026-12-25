package com.wgaccel.mixin.ftf;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.wgaccel.gen.RuleFilter;
import etcodehome.freeterraforged.world.worldgen.lithostitched.LithostitchedInjectionBridge;
import java.util.Iterator;
import java.util.List;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/**
 * FreeTerraForged's Lithostitched replacement rules, only those aimed at the cell's biome ({@link RuleFilter}). The
 * lambda's loops over List: forces, dispatches, partials (the biome), partials again (the base biome), full (the biome).
 */
@Pseudo
@Mixin(targets = "etcodehome.freeterraforged.world.worldgen.lithostitched.LithostitchedCapabilityProvider")
public abstract class LithostitchedRulesMixin {
   @WrapOperation(method = "lambda$selectionDecoration$15", require = 0, at = {
      @At(value = "INVOKE", target = "Ljava/util/List;iterator()Ljava/util/Iterator;", ordinal = 2),
      @At(value = "INVOKE", target = "Ljava/util/List;iterator()Ljava/util/Iterator;", ordinal = 4)})
   private static Iterator<?> wgaccel$biomeRules(List<?> rules, Operation<Iterator<?>> original, @Local(ordinal = 0) Holder<Biome> biome) {
      return RuleFilter.on() ? RuleFilter.iterator(rules, biome, rule -> wgaccel$aimed(rule, biome)) : original.call(rules);
   }

   @WrapOperation(method = "lambda$selectionDecoration$15", require = 0,
      at = @At(value = "INVOKE", target = "Ljava/util/List;iterator()Ljava/util/Iterator;", ordinal = 3))
   private static Iterator<?> wgaccel$baseRules(List<?> rules, Operation<Iterator<?>> original, @Local(ordinal = 1) Holder<Biome> base) {
      return RuleFilter.on() ? RuleFilter.iterator(rules, base, rule -> wgaccel$aimed(rule, base)) : original.call(rules);
   }

   @org.spongepowered.asm.mixin.Unique
   private static boolean wgaccel$aimed(Object rule, Holder<Biome> biome) {
      return ((LithostitchedInjectionBridge.CapturedInjector)rule).targets().contains(biome);
   }
}
