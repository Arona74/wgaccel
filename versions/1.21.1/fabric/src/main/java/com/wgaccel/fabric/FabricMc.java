package com.wgaccel.fabric;

import com.wgaccel.WorldgenAccelerator;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;

/** Fabric API's calls whose form differs between Minecraft versions (see platform/Mc): 1.21.1's. */
final class FabricMc {
   /** Chunk-load listener phases around every other mod's (NeoForge's priorities HIGHEST and LOWEST). */
   private static final ResourceLocation FIRST = ResourceLocation.fromNamespaceAndPath(WorldgenAccelerator.MOD_ID, "first");
   private static final ResourceLocation LAST = ResourceLocation.fromNamespaceAndPath(WorldgenAccelerator.MOD_ID, "last");

   private FabricMc() {
   }

   static void onLevelLoad(Consumer<ServerLevel> listener) {
      ServerWorldEvents.LOAD.register((server, level) -> listener.accept(level));
   }

   /** first before every other mod's chunk-load listener, last after them. */
   static void onChunkLoad(Consumer<ServerLevel> first, Consumer<ServerLevel> last) {
      ServerChunkEvents.CHUNK_LOAD.addPhaseOrdering(FIRST, Event.DEFAULT_PHASE);
      ServerChunkEvents.CHUNK_LOAD.addPhaseOrdering(Event.DEFAULT_PHASE, LAST);
      ServerChunkEvents.CHUNK_LOAD.register(FIRST, (level, chunk) -> first.accept(level));
      ServerChunkEvents.CHUNK_LOAD.register(LAST, (level, chunk) -> last.accept(level));
   }

   /** The Voxy LOD channel's payload (PROTOTYPE, platform/LodNet): bytes, each way. */
   record LodPayload(byte[] data) implements net.minecraft.network.protocol.common.custom.CustomPacketPayload {
      static final Type<LodPayload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(WorldgenAccelerator.MOD_ID, "lod"));
      static final net.minecraft.network.codec.StreamCodec<net.minecraft.network.FriendlyByteBuf, LodPayload> CODEC = net.minecraft.network.codec.StreamCodec.of(
         (buf, payload) -> buf.writeByteArray(payload.data()), buf -> new LodPayload(buf.readByteArray(2 << 20)));

      @Override
      public Type<? extends net.minecraft.network.protocol.common.custom.CustomPacketPayload> type() {
         return TYPE;
      }
   }

   /** Whether the main entry point registered the channel (the client's side needs it). */
   static volatile boolean lodChannel;

   /** The channel registered both ways; the server's side passed to RemoteLods. */
   static void registerLodChannel() {
      lodChannel = true;
      net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry.playC2S().register(LodPayload.TYPE, LodPayload.CODEC);
      net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry.playS2C().register(LodPayload.TYPE, LodPayload.CODEC);
      net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.registerGlobalReceiver(LodPayload.TYPE,
         (payload, context) -> com.wgaccel.gen.RemoteLods.receive(context.player(), payload.data()));
      com.wgaccel.platform.LodNet.toPlayer((player, data) -> net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(player, new LodPayload(data)));
   }
}
