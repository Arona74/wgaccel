package com.wgaccel.neoforge;

import com.wgaccel.gen.RemoteLods;
import com.wgaccel.platform.LodNet;
import java.util.function.Consumer;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * The Voxy LOD channel on NeoForge (PROTOTYPE, platform/LodNet): "wgaccel:lod", one payload of bytes each way, optional
 * (a game or server without the mod still connects). What the server is sent goes to {@link RemoteLods}, what the game
 * is sent to {@link #toClient} (set by the client's setup, ClientSetup).
 */
final class NeoLodNet {
   private NeoLodNet() {
   }

   /** The payload: bytes, each way. */
   record LodPayload(byte[] data) implements CustomPacketPayload {
      static final Type<LodPayload> TYPE = NeoMc.payloadType("lod");
      static final StreamCodec<FriendlyByteBuf, LodPayload> CODEC = StreamCodec.of((buf, payload) -> buf.writeByteArray(payload.data()),
         buf -> new LodPayload(buf.readByteArray(2 << 20)));

      @Override
      public Type<? extends CustomPacketPayload> type() {
         return TYPE;
      }
   }

   /** The game's receiver (RemoteLodClient.receive, set on the client only). */
   static volatile Consumer<byte[]> toClient;
   /** The channel registered (the client's side needs it). */
   static volatile boolean registered;

   static void register(IEventBus modBus) {
      registered = true;
      modBus.addListener((RegisterPayloadHandlersEvent event) -> NeoMc.registerLod(event.registrar("1").optional()));
      LodNet.toPlayer((player, data) -> PacketDistributor.sendToPlayer(player, new LodPayload(data)));
   }

   /** A payload arrived (the game's thread): from a player to the server's LODs, from the server to the game's. */
   static void received(IPayloadContext context, byte[] data) {
      if (context.player() instanceof ServerPlayer player) {
         RemoteLods.receive(player, data);
      } else {
         Consumer<byte[]> client = toClient;
         if (client != null) {
            client.accept(data);
         }
      }
   }
}
