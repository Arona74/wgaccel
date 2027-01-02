package com.wgaccel.neoforge;

import com.wgaccel.client.RemoteLodClient;
import com.wgaccel.client.WgaScreen;
import com.wgaccel.platform.LodNet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;

/** Client-only setup, called only on the client (its classes do not exist on a dedicated server). */
public final class ClientSetup {
   private ClientSetup() {
   }

   /** The mods list's Config button opens the settings screen. */
   public static void register(ModContainer container) {
      com.wgaccel.client.SodiumIntegration.register();
      container.registerExtensionPoint(IConfigScreenFactory.class, new IConfigScreenFactory() {
         @Override
         public Screen createScreen(ModContainer mod, Screen parent) {
            return new WgaScreen(parent);
         }
      });
   }

   /** The Voxy LOD channel's game side (PROTOTYPE): what arrives to RemoteLodClient, its sender, the join, leave and tick. */
   public static void registerLodClient(IEventBus modBus) {
      if (!NeoLodNet.registered || modBus == null) {
         return;
      }

      NeoClientMc.registerLod(modBus);
      LodNet.toServer(data -> {
         ClientPacketListener connection = Minecraft.getInstance().getConnection();
         if (connection == null || !connection.hasChannel(NeoLodNet.LodPayload.TYPE)) {
            return false;
         }

         NeoClientMc.sendToServer(new NeoLodNet.LodPayload(data));
         return true;
      });
      NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingIn event) -> RemoteLodClient.onJoin());
      NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut event) -> RemoteLodClient.onLeave());
      NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post event) -> RemoteLodClient.tick());
   }
}
