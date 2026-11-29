package com.wgaccel.neoforge;

import com.wgaccel.WorldgenAccelerator;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/** NeoForge's calls whose form differs between Minecraft versions (see platform/Mc): 1.21.1's. */
final class NeoMc {
   private NeoMc() {
   }

   /** Client or dedicated server. */
   static Dist dist() {
      return FMLEnvironment.dist;
   }

   /** A payload type of ours. */
   static <T extends CustomPacketPayload> CustomPacketPayload.Type<T> payloadType(String path) {
      return new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath(WorldgenAccelerator.MOD_ID, path));
   }

   /** The Voxy LOD channel's payload registered: one handler both ways, the server's and the game's told apart by who sent it. */
   static void registerLod(PayloadRegistrar registrar) {
      registrar.playBidirectional(NeoLodNet.LodPayload.TYPE, NeoLodNet.LodPayload.CODEC, (payload, context) -> NeoLodNet.received(context, payload.data()));
   }
}
