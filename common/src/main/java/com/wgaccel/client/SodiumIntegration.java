package com.wgaccel.client;

import com.wgaccel.WorldgenAccelerator;
import com.wgaccel.platform.Platform;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Registers Worldgen Accelerator as a native mod entry inside Sodium's Video Settings screen (0.8+) via
 * {@code ConfigManager.registerConfigEntryPoint} using a runtime proxy — zero compile-time or hard dependency on Sodium.
 */
public final class SodiumIntegration {
   private static final String MANAGER = "net.caffeinemc.mods.sodium.client.config.ConfigManager";
   private static final String ENTRY_POINT = "net.caffeinemc.mods.sodium.api.config.ConfigEntryPoint";
   private static final String API = "net.caffeinemc.mods.sodium.api.config.structure.";
   private static final Canvas.Texture LOGO = new Canvas.Texture("wgaccel", "textures/gui/logo.png");
   private static boolean registered;

   private SodiumIntegration() {
   }

   public static void register() {
      if (registered || !Platform.get().isModLoaded("sodium")) {
         return;
      }

      registered = true;
      try {
         ClassLoader loader = SodiumIntegration.class.getClassLoader();
         Class<?> manager = Class.forName(MANAGER, false, loader);
         Class<?> entryPoint = Class.forName(ENTRY_POINT, false, loader);
         Object proxy = Proxy.newProxyInstance(loader, new Class<?>[] {entryPoint}, (self, method, args) -> {
            String name = method.getName();
            if (name.equals("registerConfigLate") && args != null && args.length == 1) {
               try {
                  build(loader, args[0]);
               } catch (Throwable failure) {
                  WorldgenAccelerator.LOG.warn("WGA: could not populate Sodium settings entry", failure);
               }

               return null;
            }

            if (name.equals("toString")) {
               return "WgaSodiumConfigEntryPoint";
            }

            if (name.equals("hashCode")) {
               return System.identityHashCode(self);
            }

            if (name.equals("equals")) {
               return self == (args != null && args.length == 1 ? args[0] : null);
            }

            return null;
         });
         Supplier<Object> supplier = () -> proxy;
         Method register = manager.getMethod("registerConfigEntryPoint", Supplier.class, String.class);
         register.invoke(null, supplier, WorldgenAccelerator.MOD_ID);
         WorldgenAccelerator.LOG.info("WGA: registered native Sodium settings entry");
      } catch (ClassNotFoundException | NoSuchMethodException older) {
         // Older Sodium without the 0.8 Config API: skip silently.
      } catch (Throwable failure) {
         WorldgenAccelerator.LOG.warn("WGA: could not register Sodium settings entry", failure);
      }
   }

   private static void build(ClassLoader loader, Object builder) throws ReflectiveOperationException {
      // Look up every method on Sodium's exported API interfaces, never on non-exported *Impl classes (JPMS on NeoForge).
      Class<?> configBuilderApi = Class.forName(API + "ConfigBuilder", false, loader);
      Class<?> modOptionsApi = Class.forName(API + "ModOptionsBuilder", false, loader);
      Class<?> colorThemeApi = Class.forName(API + "ColorThemeBuilder", false, loader);
      Class<?> externalPageApi = Class.forName(API + "ExternalPageBuilder", false, loader);
      Class<?> pageApi = Class.forName(API + "PageBuilder", false, loader);

      String version = Platform.get().modVersion(WorldgenAccelerator.MOD_ID);
      Object mod = configBuilderApi.getMethod("registerModOptions", String.class, String.class, String.class)
         .invoke(builder, WorldgenAccelerator.MOD_ID, "Worldgen Accelerator", version == null ? "" : version);

      // Full-color logo icon in Sodium's sidebar.
      Object logoId = LOGO.rawId();
      modOptionsApi.getMethod("setNonTintedIcon", logoId.getClass()).invoke(mod, logoId);

      // Forged gold accent theme matching WgaTheme.GOLD.
      Object theme = configBuilderApi.getMethod("createColorTheme").invoke(builder);
      colorThemeApi.getMethod("setBaseThemeRGB", int.class).invoke(theme, WgaTheme.GOLD & 0xFFFFFF);
      modOptionsApi.getMethod("setColorTheme", colorThemeApi).invoke(mod, theme);

      // Native external page that opens WgaScreen and returns cleanly to Sodium on close.
      Object page = configBuilderApi.getMethod("createExternalPage").invoke(builder);
      externalPageApi.getMethod("setName", Component.class).invoke(page, Component.literal("Settings"));
      Consumer<Screen> opener = parent -> Minecraft.getInstance().setScreen(new WgaScreen(parent));
      externalPageApi.getMethod("setScreenConsumer", Consumer.class).invoke(page, opener);
      modOptionsApi.getMethod("addPage", pageApi).invoke(mod, page);
   }
}
