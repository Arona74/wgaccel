package com.wgaccel;

import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;

/**
 * A GPU step or check that turns itself off says so in the chat too, not only in the log: twice a whole benchmark ran
 * with the GPU surface off unseen (0.9.48, 0.9.51). Logged at once; posted to the players at the next report (every
 * 10 s), on the server thread.
 */
public final class WgaChat {
   private static final ConcurrentLinkedQueue<String> WAITING = new ConcurrentLinkedQueue<>();

   /** How a chat line's [WGA] is coloured (docs/design-spec.md's palette, written out: the client's classes are not on a server). */
   public enum Kind {
      INFO(0x4CC9F0),
      WARN(0xF5A524),
      /** Something failed or is off now. */
      ERROR(0xE5484D);

      private final int colour;

      Kind(int colour) {
         this.colour = colour;
      }
   }

   private WgaChat() {
   }

   /** A chat line from the mod: [WGA] in the kind's colour, then the text. */
   public static MutableComponent line(Kind kind, String text) {
      return Component.empty().append(Component.literal("[WGA] ").withStyle(style -> style.withColor(kind.colour)))
         .append(Component.literal(text).withStyle(style -> style.withColor(kind == Kind.INFO ? 0x9A8F86 : 0xEAE5DF)));
   }

   /** As LOG.warn(pattern, arguments), and the message to the chat. */
   public static void warnOff(String pattern, Object... arguments) {
      WorldgenAccelerator.LOG.warn(pattern, arguments);
      if (WAITING.size() < 20) {
         WAITING.add(org.slf4j.helpers.MessageFormatter.arrayFormat(pattern, arguments).getMessage());
      }
   }

   /**
    * A GPU part that could not start. On a GPU the mod cannot use at all every part fails for that one reason: only logged
    * then, the join message tells the players once (an Apple M1 Pro had three long exceptions in chat, 30 Dec 2026).
    */
   public static void gpuOff(String what, String why) {
      String unusable = com.wgaccel.gpu.GpuDevice.unusable;
      if (unusable != null) {
         WorldgenAccelerator.LOG.warn("{}: {}", what, unusable);
      } else {
         warnOff("{}: {}", what, why);
      }
   }

   /** From the reporter: the waiting messages to every player. */
   public static void flush() {
      if (WAITING.isEmpty()) {
         return;
      }

      MinecraftServer server = WorldgenAccelerator.server();
      if (server == null || server.getPlayerList().getPlayerCount() == 0) {
         return;
      }

      server.execute(() -> {
         String message;
         while ((message = WAITING.poll()) != null) {
            server.getPlayerList().broadcastSystemMessage(line(Kind.ERROR, message), false);
         }
      });
   }
}
