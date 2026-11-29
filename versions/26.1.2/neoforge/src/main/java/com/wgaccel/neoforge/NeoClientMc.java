package com.wgaccel.neoforge;

import com.wgaccel.client.RemoteLodClient;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import net.neoforged.neoforge.client.network.event.RegisterClientPayloadHandlersEvent;

/** NeoForge's client calls whose form differs between Minecraft versions (client only): 26.1's. */
final class NeoClientMc {
   private NeoClientMc() {
   }

   /** The Voxy LOD channel's game side: its own handler (26.1 registers the game's handlers apart). */
   static void registerLod(IEventBus modBus) {
      NeoLodNet.toClient = RemoteLodClient::receive;
      modBus.addListener((RegisterClientPayloadHandlersEvent event) -> event.register(NeoLodNet.LodPayload.TYPE,
         (payload, context) -> RemoteLodClient.receive(payload.data())));
   }

   static void sendToServer(CustomPacketPayload payload) {
      ClientPacketDistributor.sendToServer(payload);
   }
}
