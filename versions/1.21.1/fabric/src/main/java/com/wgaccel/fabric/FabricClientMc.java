package com.wgaccel.fabric;

import com.wgaccel.client.RemoteLodClient;
import com.wgaccel.platform.LodNet;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;

/** The game's side of Fabric API's calls whose form differs between Minecraft versions: 1.21.1's. */
final class FabricClientMc {
   private FabricClientMc() {
   }

   /** The Voxy LOD channel's client side (PROTOTYPE): what arrives to RemoteLodClient, the join, leave and tick. */
   static void registerLodClient() {
      if (!FabricMc.lodChannel) {
         return;
      }

      ClientPlayNetworking.registerGlobalReceiver(FabricMc.LodPayload.TYPE, (payload, context) -> RemoteLodClient.receive(payload.data()));
      LodNet.toServer(data -> {
         if (!ClientPlayNetworking.canSend(FabricMc.LodPayload.TYPE)) {
            return false;
         }

         ClientPlayNetworking.send(new FabricMc.LodPayload(data));
         return true;
      });
      ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> RemoteLodClient.onJoin());
      ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> RemoteLodClient.onLeave());
      ClientTickEvents.END_CLIENT_TICK.register(client -> RemoteLodClient.tick());
   }
}
