package com.wgaccel.platform;

import net.minecraft.server.level.ServerPlayer;

/**
 * The server-to-client Voxy LOD channel ("wgaccel:lod", PROTOTYPE): one payload of bytes each way, registered by the
 * loader (Fabric 1.21.1 so far), which sets the senders here and passes what arrives to {@link com.wgaccel.gen.RemoteLods}
 * (server) and {@link com.wgaccel.client.RemoteLodClient} (client). Without a loader registration both senders stay
 * null and the feature is off.
 */
public final class LodNet {
   /** Bytes to one player. */
   public interface ToPlayer {
      void send(ServerPlayer player, byte[] data);
   }

   /** Bytes to the server (false when the server has not registered the channel: no mod, or an older one). */
   public interface ToServer {
      boolean send(byte[] data);
   }

   private static volatile ToPlayer toPlayer;
   private static volatile ToServer toServer;

   private LodNet() {
   }

   public static void toPlayer(ToPlayer sender) {
      toPlayer = sender;
   }

   public static void toServer(ToServer sender) {
      toServer = sender;
   }

   public static boolean serverSide() {
      return toPlayer != null;
   }

   public static void send(ServerPlayer player, byte[] data) {
      ToPlayer sender = toPlayer;
      if (sender != null) {
         sender.send(player, data);
      }
   }

   public static boolean sendToServer(byte[] data) {
      ToServer sender = toServer;
      return sender != null && sender.send(data);
   }
}
