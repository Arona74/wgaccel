package com.wgaccel.neoforge;

import com.wgaccel.client.RemoteLodClient;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.network.PacketDistributor;

/** NeoForge's client calls whose form differs between Minecraft versions (client only): 1.21.1's. */
final class NeoClientMc {
   private NeoClientMc() {
   }

   /** The Voxy LOD channel's game side: what the server sends goes to RemoteLodClient (through the one handler). */
   static void registerLod(IEventBus modBus) {
      NeoLodNet.toClient = RemoteLodClient::receive;
   }

   static void sendToServer(CustomPacketPayload payload) {
      PacketDistributor.sendToServer(payload);
   }
}
