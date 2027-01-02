package com.wgaccel.fabric;

import net.fabricmc.api.ClientModInitializer;

/** Fabric's game-side entry point: the Voxy LOD channel's client side (PROTOTYPE). */
public final class WorldgenAcceleratorFabricClient implements ClientModInitializer {
   @Override
   public void onInitializeClient() {
      com.wgaccel.client.SodiumIntegration.register();
      FabricClientMc.registerLodClient();
   }
}
