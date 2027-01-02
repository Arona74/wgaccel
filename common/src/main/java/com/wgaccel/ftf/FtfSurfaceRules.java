package com.wgaccel.ftf;

import com.wgaccel.platform.Names;
import etcodehome.freeterraforged.world.worldgen.FTFRandomState;
import java.lang.reflect.Method;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.SurfaceRules;

/** The rule tree FreeTerraForged's surface runs for a world's rules. */
public final class FtfSurfaceRules {
   /** SurfaceRuleSanitizer.DEFAULT_SEA_LEVEL. */
   private static final int SEA_LEVEL = 63;

   private FtfSurfaceRules() {
   }

   /**
    * FastStrataSequenceRule.optimize, as its surface calls it. FreeTerraForged 1.0.0107 and later also take the rules out that
    * cut the land to air from sea level up (SurfaceRuleSanitizer), which depends on the world's sea level.
    */
   public static SurfaceRules.RuleSource optimize(RandomState random, SurfaceRules.RuleSource rules) throws ReflectiveOperationException {
      Class<?> fast = Names.forName("etcodehome.freeterraforged.world.worldgen.surface.rule.FastStrataSequenceRule");
      Method optimize;
      try {
         optimize = fast.getMethod("optimize", SurfaceRules.RuleSource.class, int.class);
      } catch (NoSuchMethodException older) {
         return (SurfaceRules.RuleSource)Names.method(fast, "optimize", SurfaceRules.RuleSource.class).invoke(null, rules);
      }

      int seaLevel = (Object)random instanceof FTFRandomState ftf && ftf.generatorContext() != null && ftf.generatorContext().levels != null
         ? ftf.generatorContext().levels.waterLevel : SEA_LEVEL;
      return (SurfaceRules.RuleSource)optimize.invoke(null, rules, seaLevel);
   }
}
