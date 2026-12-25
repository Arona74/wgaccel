package com.wgaccel.mixin.ftf;

import com.wgaccel.platform.Platform;
import java.util.List;
import java.util.Set;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/** Applies the FreeTerraForged mixins only when FreeTerraForged is installed. */
public final class FtfMixinPlugin implements IMixinConfigPlugin {
   private boolean present;
   /** FreeTerraForged 1.0.0024 or later (its continents' PlateUpliftBridge, which ContinentCoastMixin reads). */
   private boolean continents24;
   /** FreeTerraForged 1.0.0026 or later (UpliftRiverCarver.updateValleyMask's new arguments and CliffRelaxationGrid). */
   private boolean rivers26;
   /** FreeTerraForged 1.0.0027 or later (UpliftRiverCarver maxZone4RadiusSq + mountain fadeout: RiverSkip27Mixin). */
   private boolean rivers27;
   /** FreeTerraForged 1.0.0039 or later (Voronoi rivers: UpliftRiverCarver is not reached, and gone in 1.0.0052). */
   private boolean rivers39;
   /** FreeTerraForged 1.0.0036 or later (DeterministicParameterIndex in the underground layout: UndergroundSearchMixin). */
   private boolean index36;
   /** FreeTerraForged 1.0.0060 or later (its own fill and surface loops: FastDoFillMixin, FastBuildSurfaceMixin). */
   private boolean loops60;
   /** FreeTerraForged 1.0.0062 or later (its surface loop gone, a column at a time in the game's: FastSurfaceColumnMixin). */
   private boolean columns62;

   @Override
   public void onLoad(String mixinPackage) {
      try {
         this.present = Platform.get().isModLoaded("freeterraforged");
         this.continents24 = this.present && Platform.get().modAtLeast("freeterraforged", "1.0.0024");
         this.rivers26 = this.present && Platform.get().modAtLeast("freeterraforged", "1.0.0026");
         this.rivers27 = this.present && Platform.get().modAtLeast("freeterraforged", "1.0.0027");
         this.rivers39 = this.present && Platform.get().modAtLeast("freeterraforged", "1.0.0039");
         this.index36 = this.present && Platform.get().modAtLeast("freeterraforged", "1.0.0036");
         this.loops60 = this.present && Platform.get().modAtLeast("freeterraforged", "1.0.0060");
         this.columns62 = this.present && Platform.get().modAtLeast("freeterraforged", "1.0.0062");
      } catch (RuntimeException | LinkageError failure) {
         this.present = false;
      }
   }

   @Override
   public String getRefMapperConfig() {
      return null;
   }

   @Override
   public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
      if (mixinClassName.endsWith(".CliffRelaxationGridMixin") && !this.rivers26) return false;
      if ((mixinClassName.endsWith(".FastDoFillMixin") || mixinClassName.endsWith(".FastBuildSurfaceMixin")) && !this.loops60) return false;
      if (mixinClassName.endsWith(".FastBuildSurfaceMixin") && this.columns62 || mixinClassName.endsWith(".FastSurfaceColumnMixin") && !this.columns62) return false;
      if (mixinClassName.endsWith(".UndergroundSearchMixin") && !this.index36) return false;
      if (mixinClassName.endsWith(".ContinentCoastMixin") && !this.continents24) {
         return false;
      }

      if (mixinClassName.endsWith(".RiverSkipMixin") && this.rivers26
            || mixinClassName.endsWith(".RiverSkip26Mixin") && (!this.rivers26 || this.rivers27)
            || mixinClassName.endsWith(".RiverSkip27Mixin") && (!this.rivers27 || this.rivers39)) {
         return false;
      }

      return this.present && !com.wgaccel.Conflicts.openCl();
   }

   @Override
   public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
   }

   @Override
   public List<String> getMixins() {
      return null;
   }

   @Override
   public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
   }

   @Override
   public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
   }
}
