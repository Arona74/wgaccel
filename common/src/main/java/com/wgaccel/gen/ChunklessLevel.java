package com.wgaccel.gen;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Map;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.WorldGenLevel;

/**
 * A level that only knows its server level and has no chunks, for FreeTerraForged's tree chances at a LOD tree's spot
 * ({@link LodTrees}). From 1.0.0068 its elevation chance asks the level for the spot's chunk (for the chunk's own cells) before
 * working the cell out: on the server level, from a LOD thread, that waits for the server thread at every spot.
 */
final class ChunklessLevel {
   private static final Map<Method, String> NAMES = ProxyNames.learn(new Class<?>[]{WorldGenLevel.class},
      learner -> learner.call("getLevel", () -> learner.<WorldGenLevel>as("getLevel").getLevel()));

   private ChunklessLevel() {
   }

   static WorldGenLevel of(ServerLevel level) {
      return (WorldGenLevel)Proxy.newProxyInstance(WorldGenLevel.class.getClassLoader(), new Class<?>[]{WorldGenLevel.class}, (proxy, method, args) ->
         switch (NAMES.getOrDefault(method, method.getName())) {
            case "getLevel" -> level;
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            case "toString" -> "WGA level without chunks";
            default -> ProxyNames.zero(method.getReturnType());
         });
   }
}
