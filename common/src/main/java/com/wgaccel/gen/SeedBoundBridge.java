package com.wgaccel.gen;

import com.wgaccel.WorldgenAccelerator;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Proxy;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;

/**
 * SeedBound (NeoForge 1.21.1), when installed: in its SPLIT and ISOLATED levels every placement's random comes from the
 * seed and its place in the placement tree, not from what the chunk's earlier placements drew, so the game's own tree
 * spots and each tree's random can be worked out without a world ({@code com.seedbound.api.FeatureWalk}). Found by
 * reflection: nothing changes without it (Fabric, other versions, SeedBound absent or the level in its VANILLA mode).
 */
public final class SeedBoundBridge {
   /**
    * A feature the walk reached: where, and the random the game places it with (new XoroshiroRandomSource(key), not drawn
    * from yet: key replays it).
    */
   interface Leaf {
      void at(ConfiguredFeature<?, ?> feature, BlockPos pos, RandomSource random, long key);
   }

   private static final MethodHandle MODE_OF;
   private static final MethodHandle SPLIT;
   private static final MethodHandle DECORATION;
   private static final Class<?> LEAF;
   private static final MethodHandle FTF;
   private static final MethodHandle FOR_WORLD_GEN;

   static {
      MethodHandle forWorldGen = null;
      MethodHandle modeOf = null;
      MethodHandle split = null;
      MethodHandle decoration = null;
      Class<?> leaf = null;
      MethodHandle ftf = null;
      try {
         ClassLoader loader = SeedBoundBridge.class.getClassLoader();
         Class<?> modes = Class.forName("com.seedbound.Modes", false, loader);
         Class<?> mode = Class.forName("com.seedbound.Mode", false, loader);
         Class<?> walk = Class.forName("com.seedbound.api.FeatureWalk", false, loader);
         leaf = Class.forName("com.seedbound.api.FeatureWalk$Leaf", false, loader);
         MethodHandles.Lookup lookup = MethodHandles.publicLookup();
         modeOf = lookup.findStatic(modes, "of", MethodType.methodType(mode, ResourceKey.class));
         split = lookup.findVirtual(mode, "split", MethodType.methodType(boolean.class));
         forWorldGen = lookup.findStatic(modes, "forWorldGen", MethodType.methodType(mode, net.minecraft.world.level.LevelAccessor.class));
         decoration = lookup.findStatic(walk, "decoration", MethodType.methodType(void.class, long.class, int.class, PlacedFeature.class,
            int.class, int.class, int.class, int.class, PlacementContext.class, leaf));
         try {
            ftf = lookup.findStatic(walk, "freeTerraForged", MethodType.methodType(boolean.class));
         } catch (NoSuchMethodException older) {
            ftf = null;
         }
         WorldgenAccelerator.LOG.info("WGA Voxy LOD trees: SeedBound found; in its split levels trees go to the game's own spots");
      } catch (ClassNotFoundException absent) {
         modeOf = null;
      } catch (ReflectiveOperationException | LinkageError | RuntimeException odd) {
         WorldgenAccelerator.LOG.warn("WGA Voxy LOD trees: SeedBound is there but its API is not as expected; its levels get the usual trees", odd);
         modeOf = null;
      }

      MODE_OF = modeOf;
      SPLIT = modeOf == null ? null : split;
      DECORATION = modeOf == null ? null : decoration;
      LEAF = modeOf == null ? null : leaf;
      FTF = modeOf == null ? null : ftf;
      FOR_WORLD_GEN = modeOf == null ? null : forWorldGen;
   }

   /**
    * Whether SeedBound places this placement itself (split randomness): wgaccel's own placement path must then leave it
    * to the game's, or the chunk is placed with the shared random the LOD trees no longer predict.
    */
   public static boolean placesSplit(net.minecraft.world.level.LevelAccessor level) {
      if (FOR_WORLD_GEN == null) {
         return false;
      }

      try {
         return (boolean)SPLIT.invoke(FOR_WORLD_GEN.invoke(level));
      } catch (Throwable failure) {
         return false;
      }
   }

   private SeedBoundBridge() {
   }

   /** Whether level decorates with SeedBound's split randomness (its spots can then be worked out exactly). */
   static boolean split(ServerLevel level) {
      if (MODE_OF == null) {
         return false;
      }

      try {
         return (boolean)SPLIT.invoke(MODE_OF.invoke((ResourceKey<Level>)level.dimension()));
      } catch (Throwable failure) {
         return false;
      }
   }

   /** Whether SeedBound's walk follows FreeTerraForged's placements (its Poisson spots, weighted pick). */
   static boolean freeTerraForged() {
      if (FTF == null) {
         return false;
      }

      try {
         return (boolean)FTF.invoke();
      } catch (Throwable failure) {
         return false;
      }
   }

   /**
    * Walks placed as chunk (cx, cz)'s decoration starts it (index: its index in the step across all biomes, as the game
    * seeds it), handing each feature it reaches (trees, not the selectors above them) to leaf. False when it failed.
    */
   static boolean decoration(ServerLevel level, PlacedFeature placed, int index, int step, int cx, int cz, PlacementContext context, Leaf leaf) {
      if (DECORATION == null) {
         return false;
      }

      Object proxy = Proxy.newProxyInstance(LEAF.getClassLoader(), new Class<?>[]{LEAF}, (self, method, args) -> {
         switch (method.getName()) {
            case "at" -> {
               leaf.at((ConfiguredFeature<?, ?>)args[0], (BlockPos)args[1], (RandomSource)args[2], (Long)args[3]);
               return null;
            }
            case "hashCode" -> {
               return System.identityHashCode(self);
            }
            case "equals" -> {
               return self == args[0];
            }
            case "toString" -> {
               return "WGA leaf";
            }
            default -> {
               return null;
            }
         }
      });
      try {
         DECORATION.invoke(level.getSeed(), com.wgaccel.platform.Mc.minY(level), placed, index, step, cx, cz, context, proxy);
         return true;
      } catch (Throwable failure) {
         return false;
      }
   }
}
