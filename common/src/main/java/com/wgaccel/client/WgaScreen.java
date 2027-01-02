package com.wgaccel.client;

import com.wgaccel.Config;
import com.wgaccel.Setting;
import com.wgaccel.gpu.GpuDevice;
import com.wgaccel.gpu.GpuInventory;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/**
 * The mod's settings screen (Options' WGA button, or the mods list's Config), in pages: listed by group on the left, or as
 * tabs at the top in a small window:
 * <ul>
 * <li>Config: the GPU, Automatic or a manual choice of the API (CUDA, HIP, OpenCL) and the GPU, saved as config
 * gpuBackend and gpuDevice. The GPU is chosen once per game, so a new choice applies after a restart. Then the general
 * settings (preset, Chunky, memory report, the GPU chat line) and the debug info level.</li>
 * <li>GPU improvements and CPU improvements: each improvement with a switch and what it does, its section's switch on
 * top. A switch is saved in config overrides (it wins over the preset); Defaults takes the tab's out.</li>
 * <li>Distant land: what the land past the game's chunks shows, for Voxy and AFAICS. Voxy: its generator and looks (greyed
 * without it). Panel: the progress panel, for both.</li>
 * <li>Advanced: the GPU's checks and tuning in groups ({@link Advanced}), each with the control its value takes.</li>
 * <li>System info: the hardware and the software the mod runs with, which Copy puts on the clipboard.</li>
 * <li>Benchmark: performance tests, to come; its button is greyed for now.</li>
 * </ul>
 * A page's content scrolls between the header and the bottom buttons. The search box, or the Changed button, shows the matching
 * settings of every page instead.
 */
public final class WgaScreen extends CanvasScreen {
   private static final int WHITE = WgaTheme.TEXT;
   private static final int GREY = WgaTheme.MUTED;
   private static final int DARK = 0xFF5E564F;
   private static final int GREEN = WgaTheme.OK;
   private static final int YELLOW = WgaTheme.WARN;
   /** A setting away from its default. */
   private static final int CHANGED = WgaTheme.GOLD_BRIGHT;
   private static final int HEADING = WgaTheme.GOLD;
   private static final int ROW = 26;
   private static final int BOTTOM_GAP = 34;
   private static final int INDENT = 14;
   /** From this width on the pages are listed on the left, this wide. */
   private static final int WIDE = 560;
   private static final int SIDEBAR = 136;
   /** The room a row's control takes. */
   private static final int CONTROL = 78;
   private static final int SCROLL_BAR = 4;
   private static final Canvas.Texture LOGO = new Canvas.Texture("wgaccel", "textures/gui/logo.png");

   enum Tab {
      CONFIG("General", "Config"),
      GPU("Acceleration", "GPU improvements", "GPU"),
      CPU("Acceleration", "CPU improvements", "CPU"),
      ADVANCED("Acceleration", "Advanced"),
      LAND("Distant land", "Distant land"),
      VOXY("Distant land", "Voxy"),
      PANEL("Distant land", "Panel"),
      SYSTEM("Tools", "System info", "System"),
      /** Performance tests run from the screen: shown, not open yet. */
      BENCHMARK("Tools", "Benchmark", "Benchmark", false);

      /** The heading it is listed under. */
      final String group;

      final String title;
      /** Where the titles do not all fit. */
      final String brief;
      /** Whether the tab can be opened (false: its button stays greyed, with a tooltip saying it comes later). */
      final boolean ready;

      Tab(String group, String title) {
         this(group, title, title);
      }

      Tab(String group, String title, String brief) {
         this(group, title, brief, true);
      }

      Tab(String group, String title, String brief, boolean ready) {
         this.group = group;
         this.title = title;
         this.brief = brief;
         this.ready = ready;
      }
   }

   /** The tab last open, kept while the game runs. */
   private static Tab lastTab = Tab.CONFIG;
   /** Whether the Distant land tab shows its seldom needed settings, kept while the game runs. */
   private static boolean more;
   private final Screen parent;
   private Tab tab = lastTab;
   /** How far the content is scrolled as drawn, on its way to where it should be. */
   private double scrollAt;
   private int scrollTo;
   private long scrolledAt;
   /** Where on the scroll bar's handle it is held, or -1. */
   private double held = -1.0;
   private int contentHeight;
   /** The content's lines as laid out, at their y within the content (before scrolling); its boxes and connecting lines. */
   private final List<Text> texts = new ArrayList<>();
   private final List<Badge> badges = new ArrayList<>();
   private final List<Box> boxes = new ArrayList<>();
   private final List<Box> links = new ArrayList<>();
   private final List<Integer> widgetYs = new ArrayList<>();
   /** Whether the widgets were made with the inventory (it is listed in the background at first). */
   private boolean listed;
   private int ticks;
   /** The groups' headings in the list of pages, with their y. */
   private final List<Text> groups = new ArrayList<>();
   private String query = "";
   private boolean onlyChanged;
   /** While the content is the settings that match the search, of every page. */
   private boolean filtering;
   private WgaButton changedButton;
   private WgaButton copyButton;
   private WgaButton defaultsButton;
   private long copiedAt;
   private net.minecraft.client.gui.components.events.GuiEventListener lastFocus;
   private final GackleMascot gackle = new GackleMascot();

   /** A small plate drawn inside the scrolled content. */
   private record Badge(int x, int y, String text, int color, int bg) {
   }

   /** A box of the content: a card with a stripe (accent not 0), or a plain fill of this colour (links). */
   private record Box(int x, int y, int width, int height, int color) {
   }

   private record Text(int x, int y, FormattedCharSequence line, int color) {
   }

   public WgaScreen(Screen parent) {
      super(Component.literal("Worldgen Accelerator"));
      this.parent = parent;
      this.gackle.roll(true, false);
   }

   private boolean wide() {
      return this.width >= WIDE;
   }

   @Override
   protected void init() {
      this.groups.clear();
      this.removeScrolled();
      if (this.wide()) {
         int y = this.top();
         String group = "";
         // The gaps before the groups go first in a low window.
         int all = Tab.values().length * 16 + 4 * 12;
         int gap = Math.max(0, Math.min(8, (this.bottom() - y - all) / 3));
         for (Tab each : Tab.values()) {
            if (!each.group.equals(group)) {
               y += group.isEmpty() ? 0 : gap;
               group = each.group;
               this.groups.add(new Text(12, y + 2, Component.literal(group).getVisualOrderText(), HEADING));
               y += 12;
            }

            this.addRenderableWidget(this.page(each, WgaButton.Style.PAGE, each.title, 6, y, SIDEBAR - 4, 15));
            y += 16;
         }
      } else {
         int tabs = Tab.values().length;
         // As wide as their titles, the short ones in a small window; the room left shared out.
         int gaps = 8 + 2 * (tabs - 1);
         boolean brief = java.util.Arrays.stream(Tab.values()).mapToInt(each -> this.font.width(each.title) + 6).sum() + gaps > this.width;
         int words = java.util.Arrays.stream(Tab.values()).mapToInt(each -> this.font.width(brief ? each.brief : each.title)).sum();
         int pad = Math.max(2, Math.min(24, (this.width - gaps - words) / tabs));
         int x = Math.max(4, (this.width - words - pad * tabs - 2 * (tabs - 1)) / 2);
         for (Tab each : Tab.values()) {
            String title = brief ? each.brief : each.title;
            int width = this.font.width(title) + pad;
            this.addRenderableWidget(this.page(each, WgaButton.Style.TAB, title, x, 24, width, 16));
            x += width + 2;
         }
      }

      // The search, over every page.
      int pill = this.font.width("Changed (99)") + 10;
      int room = this.width - 16 - pill - 4 - this.headerWidth(false) - 12;
      int search = Math.max(50, Math.min(150, room));
      net.minecraft.client.gui.components.EditBox box = new net.minecraft.client.gui.components.EditBox(this.font, this.width - 8 - pill - 4 - search, 5, search, 16,
         Component.literal("Search settings"));
      box.setHint(Component.literal("Search...").withStyle(style -> style.withColor(GREY & 0xFFFFFF)));
      box.setMaxLength(60);
      box.setValue(this.query);
      box.setResponder(text -> {
         if (!text.equals(this.query)) {
            this.query = text;
            this.scrollToTop();
            this.refresh();
         }
      });
      this.addRenderableWidget(box);
      this.changedButton = new WgaButton(WgaButton.Style.PICK, this.width - 8 - pill, 5, pill, 16, Component.literal("Changed"), pressed -> {
         this.onlyChanged = !this.onlyChanged;
         this.scrollToTop();
         this.refresh();
      });
      this.changedButton.setTooltip(Tooltip.create(Component.literal("Only the settings that are not at their default, of every page.")));
      this.addRenderableWidget(this.changedButton);
      this.layout();

      int buttons = this.height - 27;
      int middle = this.wide() ? (SIDEBAR + 4 + this.width) / 2 : this.width / 2;
      Button done = this.plain("Done", middle + 2, buttons, 150, pressed -> this.onClose());
      this.copyButton = null;
      this.defaultsButton = null;
      if (this.tab == Tab.CONFIG || this.tab == Tab.BENCHMARK) {
         done.setX(middle - 75);
      } else if (this.tab == Tab.SYSTEM) {
         this.copyButton = this.plain("Copy", middle - 152, buttons, 150, pressed -> {
            this.minecraft.keyboardHandler.setClipboard(SystemReport.text());
            this.copiedAt = System.nanoTime();
         });
         this.copyButton.setTooltip(Tooltip.create(Component.literal("Puts this information on the clipboard, for a bug report.")));
         this.addRenderableWidget(this.copyButton);
      } else {
         Tab shown = this.tab;
         WgaButton defaults = this.plain("Defaults", middle - 152, buttons, 150, pressed -> {
            this.defaults(shown);
            this.refresh();
         });
         defaults.setTooltip(Tooltip.create(Component.literal(shown == Tab.GPU || shown == Tab.CPU ? "Every improvement of this tab back to the preset's value (Config: preset)."
            : "Every value of this tab back to its default (the preset's, or the config file's).")));
         // Not while the search shows other pages' settings: it is for the open page.
         defaults.active = !this.filtering;
         this.defaultsButton = defaults;
         this.addRenderableWidget(defaults);
      }

      this.addRenderableWidget(done);
   }

   private WgaButton plain(String text, int x, int y, int width, Button.OnPress press) {
      return new WgaButton(WgaButton.Style.PLAIN, x, y, width, 20, Component.literal(text), press);
   }

   private WgaButton page(Tab each, WgaButton.Style style, String title, int x, int y, int width, int height) {
      boolean useful = each != Tab.VOXY || installed("voxy");
      boolean open = each == this.tab;
      WgaButton button = new WgaButton(style, x, y, width, height, Component.literal(title), pressed -> {
         if (each != this.tab || this.filtering) {
            this.open(each);
         }
      });
      // Greyed are only those that cannot be opened.
      button.selected = open;
      button.active = open || each.ready && useful;
      if (style == WgaButton.Style.PAGE) {
         if (!each.ready) {
            button.tag = "Soon";
            button.tagColor = WgaTheme.MUTED;
            button.tagBg = WgaTheme.SURFACE;
         } else {
            int count = switch (each) {
               case GPU -> Improvements.GPU.size();
               case CPU -> Improvements.CPU.size();
               case ADVANCED -> Advanced.GROUPS.stream().mapToInt(group -> group.entries().size()).sum();
               default -> 0;
            };
            if (count > 0) {
               button.tag = String.valueOf(count);
            }
         }
      }

      if (!each.ready) {
         button.setTooltip(Tooltip.create(Component.literal("Coming in a later version: performance tests run from here.")));
      } else if (!useful) {
         button.setTooltip(Tooltip.create(Component.literal("Voxy is not installed." + (installed("afaics") ? " AFAICS has its own settings: see the Distant land tab." : ""))));
      }

      return button;
   }

   private void defaults(Tab shown) {
      switch (shown) {
         case GPU, CPU -> {
            (shown == Tab.GPU ? Improvements.GPU : Improvements.CPU).forEach(improvement -> improvement.setting().unchoose());
            (shown == Tab.GPU ? Config.GPU_IMPROVEMENTS : Config.CPU_IMPROVEMENTS).set(true);
         }
         case ADVANCED -> Advanced.GROUPS.forEach(group -> group.entries().forEach(entry -> reset(entry.setting())));
         case LAND -> {
            LAND_SETTINGS.forEach(WgaScreen::reset);
            LAND_MORE.forEach(WgaScreen::reset);
         }
         case VOXY -> VOXY_SETTINGS.forEach(WgaScreen::reset);
         case PANEL -> PANEL_SETTINGS.forEach(WgaScreen::reset);
         default -> {
         }
      }
   }

   /** The content of the open page, or of the search, made again where it is scrolled to. */
   private void layout() {
      this.texts.clear();
      this.badges.clear();
      this.boxes.clear();
      this.links.clear();
      this.widgetYs.clear();
      this.listed = GpuInventory.get() != null;
      this.filtering = this.onlyChanged || !this.query.isBlank();
      List<Placed> widgets = new ArrayList<>();
      this.contentHeight = this.filtering ? this.results(widgets) : this.content(this.tab, widgets);
      for (Placed placed : widgets) {
         this.widgetYs.add(placed.y());
         this.addScrolled(placed.widget());
      }

      if (this.defaultsButton != null) {
         this.defaultsButton.active = !this.filtering;
      }

      int count = changedCount();
      this.changedButton.setMessage(Component.literal(count == 0 ? "Changed" : "Changed (" + count + ")"));
      this.changedButton.selected = this.onlyChanged;
      this.changedButton.active = count > 0 || this.onlyChanged;
      int most = Math.max(0, this.contentHeight - this.visible());
      this.scrollTo = Math.max(0, Math.min(this.scrollTo, most));
      this.scrollAt = Math.max(0.0, Math.min(this.scrollAt, most));
      this.move();
   }

   private int content(Tab tab, List<Placed> widgets) {
      return switch (tab) {
         case CONFIG -> this.config(widgets);
         case GPU -> this.improvements(widgets, Config.GPU_IMPROVEMENTS, "All GPU improvements",
            "Off: the GPU is never used; the CPU improvements still apply.", Improvements.GPU);
         case CPU -> this.improvements(widgets, Config.CPU_IMPROVEMENTS, "All CPU improvements",
            "Off: none of the improvements below; the GPU ones still apply.", Improvements.CPU);
         case LAND -> this.land(widgets);
         case VOXY -> this.voxy(widgets);
         case PANEL -> this.panel(widgets);
         case ADVANCED -> this.advanced(widgets);
         case SYSTEM -> this.system();
         case BENCHMARK -> this.text(Component.literal("Coming in a later version."), this.left(), 0, this.full(), GREY);
      };
   }

   /** The matching settings of every page, each page's under its name. */
   private int results(List<Placed> widgets) {
      int y = 0;
      for (Tab each : Tab.values()) {
         if (each == Tab.SYSTEM || each == Tab.BENCHMARK || each == Tab.VOXY && !installed("voxy")) {
            continue;
         }

         int firstText = this.texts.size();
         int firstBadge = this.badges.size();
         int firstBox = this.boxes.size();
         int firstLink = this.links.size();
         int firstWidget = widgets.size();
         int height = this.content(each, widgets);
         if (widgets.size() == firstWidget) {
            continue;
         }

         int down = y + 16;
         for (int i = firstText; i < this.texts.size(); i++) {
            Text text = this.texts.get(i);
            this.texts.set(i, new Text(text.x(), text.y() + down, text.line(), text.color()));
         }

         for (int i = firstBadge; i < this.badges.size(); i++) {
            Badge badge = this.badges.get(i);
            this.badges.set(i, new Badge(badge.x(), badge.y() + down, badge.text(), badge.color(), badge.bg()));
         }

         for (int i = firstBox; i < this.boxes.size(); i++) {
            Box box = this.boxes.get(i);
            this.boxes.set(i, new Box(box.x(), box.y() + down, box.width(), box.height(), box.color()));
         }

         for (int i = firstLink; i < this.links.size(); i++) {
            Box link = this.links.get(i);
            this.links.set(i, new Box(link.x(), link.y() + down, link.width(), link.height(), link.color()));
         }

         for (int i = firstWidget; i < widgets.size(); i++) {
            widgets.set(i, new Placed(widgets.get(i).widget(), widgets.get(i).y() + down));
         }

         this.texts.add(new Text(this.left(), y + 2, Component.literal(each.title).getVisualOrderText(), HEADING));
         y = down + height + 4;
      }

      return y > 0 ? y : this.text(Component.literal(this.query.isBlank() ? "Every setting is at its default." : "No setting matches \"" + this.query.trim() + "\""
         + (this.onlyChanged ? " among the changed ones." : ".")), this.left(), 0, this.full(), GREY);
   }

   /** Whether the search (every word of it, in the name, the text or the config key) and Changed keep this setting. */
   private boolean kept(Setting<?> setting, String name, String description) {
      if (!this.filtering) {
         return true;
      }

      if (this.onlyChanged && !changed(setting)) {
         return false;
      }

      String all = (name + " " + description + " " + setting.key()).toLowerCase(Locale.ROOT);
      return java.util.Arrays.stream(this.query.trim().toLowerCase(Locale.ROOT).split("\\s+")).allMatch(all::contains);
   }

   private static int changedCount() {
      java.util.Set<Setting<?>> settings = new java.util.HashSet<>(List.of(Config.CHUNKY_MAX_WORKING_COUNT, Config.MEMORY_REPORT, Config.GPU_TESTED_WARNING));
      Improvements.GPU.forEach(each -> settings.add(each.setting()));
      Improvements.CPU.forEach(each -> settings.add(each.setting()));
      Advanced.GROUPS.forEach(group -> group.entries().forEach(entry -> settings.add(entry.setting())));
      settings.addAll(LAND_SETTINGS);
      settings.addAll(LAND_MORE);
      settings.addAll(PANEL_SETTINGS);
      if (installed("voxy")) {
         settings.addAll(VOXY_SETTINGS);
      }

      return (int)settings.stream().filter(WgaScreen::changed).count();
   }

   /** The content made again (a value changed), the rest of the screen and the keyboard's place kept. */
   private void refresh() {
      int size = this.scrolled.size();
      int focused = this.scrolled.indexOf(this.getFocused());
      this.removeScrolled();
      this.layout();
      if (focused >= 0 && size == this.scrolled.size()) {
         this.setFocused(this.scrolled.get(focused));
         this.lastFocus = this.getFocused();
      }
   }

   private record Placed(AbstractWidget widget, int y) {
   }

   private void open(Tab tab) {
      this.tab = tab;
      lastTab = tab;
      this.query = "";
      this.onlyChanged = false;
      this.scrollToTop();
      this.rebuildWidgets();
   }

   // The Config tab.

   private int config(List<Placed> widgets) {
      int left = this.left();
      int x = this.textLeft();
      int y = 0;
      // GPU off: the choice below is still saved, but nothing uses it (a yellow line, so it is not taken for in use).
      if (this.filtering) {
         return this.generalRows(widgets, 0);
      }

      boolean off = (Config.GPU_MODE.get() == Config.GpuMode.OFF || !Config.GPU_IMPROVEMENTS.get()) && GpuDevice.chosenName == null;
      GpuInventory.Inventory inventory = GpuInventory.get();
      String pending = pending(inventory);
      String apiTag = GpuDevice.chosenName != null ? com.wgaccel.gpu.GpuBackend.name() : null;
      String rightTag = pending != null ? "Restart" : apiTag;
      int rightColor = pending != null ? YELLOW : WgaTheme.JADE;
      int rightBg = pending != null ? WgaTheme.mix(WgaTheme.BG, YELLOW, 0.22) : WgaTheme.JADE_SOFT;
      String bannerText = pending != null ? inUse() + "  " + pending : inUse();
      y += this.banner(bannerText, y, off || pending != null ? YELLOW : WgaTheme.JADE, rightTag, rightColor, rightBg) + 4;
      if (pending == null) {
         String note = GpuDevice.chosenName == null ? "A choice is used from the first world you open (no restart needed yet)."
            : "The GPU is chosen once per game: a new choice applies after restarting the game.";
         y += this.text(Component.literal(note), left, y, this.full(), GREY) + 6;
      } else {
         y += 4;
      }
      if (inventory == null) {
         y += this.text(Component.literal("Looking for GPUs..."), left, y, this.full(), GREY);
         return this.general(widgets, y + 12);
      }

      boolean automatic = automaticChosen();
      GpuInventory.Device first = firstUsable(inventory);
      Button auto = this.pick("Automatic", automatic, true, () -> this.choose(Config.GpuBackendChoice.AUTO, -1), left, 100);
      auto.setTooltip(Tooltip.create(Component.literal("Let the mod choose: OpenCL, through the GPU driver's own compiler, on a separate card first, then the"
         + " one with the most compute units (Intel integrated graphics and GPUs under 8 compute units only when chosen by hand). On Linux with ROCm installed: HIP, on an AMD GPU but RDNA 1."
         + " Otherwise CUDA and HIP are used only when chosen under Manual.")));
      Button manual = this.pick("Manual", !automatic, first != null, () -> this.chooseManually(inventory, first), left + 99, 100);
      manual.setTooltip(Tooltip.create(Component.literal(first == null ? "No GPU on this PC can run the mod's GPU parts." : "Choose the API and the GPU below.")));
      widgets.add(new Placed(auto, y));
      widgets.add(new Placed(manual, y));
      y += 24;
      y += this.text(Component.literal(automatic ? "Automatic: " + automaticText(inventory) : "Manual: the API and the GPU chosen below."), left, y,
         this.full(), automatic ? GREEN : GREY) + 10;

      // The manual choice: grey and locked while Automatic is chosen.
      String api = automatic ? null : chosenBackend();
      y += this.text(Component.literal("API (the compiler the GPU code goes through)"), left, y, this.full(), automatic ? DARK : WHITE) + 2;
      int apiX = left;
      for (String backend : List.of("CUDA", "HIP", "OpenCL")) {
         GpuInventory.Device best = best(inventory, backend);
         Button button = this.pick(backend, backend.equalsIgnoreCase(api), !automatic && best != null, () -> this.choose(choice(backend), best.index()), apiX, 76);
         button.setTooltip(Tooltip.create(Component.literal(apiText(backend) + (best == null ? " No GPU of this PC through it." : ""))));
         widgets.add(new Placed(button, y));
         apiX += 75;
      }

      y += 28;
      y += this.text(Component.literal("GPU"), left, y, this.full(), automatic ? DARK : WHITE) + 2;
      for (GpuInventory.Adapter adapter : inventory.adapters()) {
         GpuInventory.Device device = api == null ? adapter.device() : adapter.devices().stream().filter(each -> each.backend().equalsIgnoreCase(api)).findFirst()
            .orElse(null);
         boolean selected = !automatic && device != null && chosen(device);
         Button button = this.pick(selected ? "Selected" : device == null ? "-" : "Use", selected, !automatic && device != null,
            () -> this.choose(choice(device.backend()), device.index()), left, 60);
         button.setTooltip(Tooltip.create(Component.literal(device != null ? "Use this GPU (after a restart of the game)."
            : adapter.devices().isEmpty() ? unusable(adapter) : "Not through " + api + ": choose " + adapter.device().backend() + " above.")));
         widgets.add(new Placed(button, y));
         int color = automatic ? DARK : selected ? GREEN : device == null ? GREY : WHITE;
         this.texts.add(new Text(x, y + 1, Component.literal(this.fit(adapter.name() + (inUse(device) ? "  (in use)" : ""))).getVisualOrderText(), color));
         y += Math.max(ROW, 11 + this.text(Component.literal(details(adapter, device)), x, y + 11, this.room(), automatic ? DARK : device == null ? YELLOW : GREY) + 6);
      }

      if (!inventory.problems().isEmpty()) {
         y += 4 + this.text(Component.literal("Listing problems: " + String.join("; ", inventory.problems())), left, y + 4, this.full(), YELLOW);
      }

      return this.general(widgets, y + 12);
   }

   /** The Config tab's general settings (preset, Chunky, memory report, the GPU chat line), then the debug info level. */
   private int general(List<Placed> widgets, int y) {
      int left = this.left();
      y += this.heading("General", y);
      y += this.text(Component.literal("Preset: which values the improvements take. AUTO is CLIENT in the game and SERVER on a dedicated server (the"
         + " measured best for each); CUSTOM takes every value as written in the config file. Switches made in these tabs win over it."), left, y,
         this.full(), GREY) + 2;
      Config.Preset preset = Config.PRESET.get();
      int buttonX = left;
      for (Config.Preset each : Config.Preset.values()) {
         Button button = this.pick(each.name(), each == preset, true, () -> {
            Config.PRESET.set(each);
            Config.PRESET.save();
            Setting.invalidate();
            this.refresh();
         }, buttonX, 76);
         button.setTooltip(Tooltip.create(Component.literal("Config preset")));
         widgets.add(new Placed(button, y));
         buttonX += 75;
      }

      y = this.generalRows(widgets, y + 26);
      return this.debugInfoLevel(widgets, y + 8);
   }

   private int generalRows(List<Placed> widgets, int y) {
      y += this.setting(widgets, Config.CHUNKY_MAX_WORKING_COUNT, "Chunky chunks in flight",
         "How many chunks Chunky keeps in flight while pregenerating. 0: automatic, from the memory and the world's height; -1: Chunky's own setting."
            + " Applies to the next pregeneration.", y);
      y += this.setting(widgets, Config.MEMORY_REPORT, "Memory report",
         "For a bug report about memory: while the memory is above 80% of its maximum, once a minute (8 times at most per world), the log gets"
            + " what still fills it (a pause of about a second each time).", y);
      y += this.setting(widgets, Config.GPU_TESTED_WARNING, "GPU chat line", "A chat line naming the GPU and the API in use when you join a world.", y);
      return y;
   }

   // The Distant land, Voxy and Panel tabs: each its settings (its Defaults button resets them) and its rows.

   /** Seldom needed: folded under More. */
   private static final List<Setting<?>> LAND_MORE = List.of(
      Config.VOXY_TERRAIN_COST_LIMIT, Config.VOXY_HEIGHT_DITHER, Config.VOXY_STEP_SIDES, Config.VOXY_LITHOS_STRATA, Config.VOXY_LITHOS_LAYERED_STONE,
      Config.VOXY_LITHOS_CLIFF_STONE, Config.VOXY_LITHOS_GROUND_COVER, Config.VOXY_LITHOS_VEGETATION_FILL);

   /** What the land shows, for Voxy and AFAICS ({@code AfaicsLand.SETTINGS}). */
   private static final List<Setting<?>> LAND_SETTINGS = List.of(
      Config.VOXY_TREES, Config.VOXY_PLANTS, Config.VOXY_TERRAIN_FEATURES, Config.VOXY_SKY_ISLANDS, Config.VOXY_STRUCTURES, Config.VOXY_SNOW_DEPTH, Config.VOXY_ARONA_LAYERS,
      Config.VOXY_LITHOS, Config.VOXY_ARBOREA_FORESTS, Config.VOXY_CPU);

   /** For Voxy only. */
   private static final List<Setting<?>> VOXY_SETTINGS = List.of(
      Config.VOXY_GENERATOR, Config.VOXY_RINGS, Config.VOXY_COARSE_FAR, Config.VOXY_HORIZON, Config.VOXY_HORIZON_FINE, Config.VOXY_SPYGLASS,
      Config.VOXY_PERFORMANCE, Config.VOXY_THREADS, Config.VOXY_PAUSE_ABOVE_MSPT, Config.VOXY_HAZE, Config.VOXY_CURVATURE, Config.VOXY_SMOOTH,
      Config.VOXY_KEEP_SNOW, Config.VOXY_VIEW_LEGEND_SIDE, Config.VOXY_REAL_CHUNKS, Config.VOXY_REAL_CHUNKS_RADIUS, Config.VOXY_WITH_VWG,
      Config.VOXY_VWG_TASKS, Config.VOXY_VWG_AFTER_RADIUS);

   /** The progress panel, for both. */
   private static final List<Setting<?>> PANEL_SETTINGS = List.of(
      Config.VOXY_PROGRESS, Config.VOXY_OVERLAY_CORNER, Config.VOXY_OVERLAY_COMPACT, Config.VOXY_OVERLAY_SCALE, Config.VOXY_OVERLAY_CIRCLES,
      Config.VOXY_OVERLAY_VIEW_STRIP, Config.VOXY_OVERLAY_RING_SCALE, Config.VOXY_OVERLAY_HIDE_WHEN_DONE);

   private static boolean installed(String mod) {
      return com.wgaccel.platform.Platform.get().isModLoaded(mod);
   }

   private int heading(String title, int y) {
      if (this.filtering) {
         return 0;
      }

      this.links.add(new Box(this.left() + this.font.width(title) + 6, y + 4, Math.max(0, this.full() - this.font.width(title) - 6), 1, WgaTheme.BORDER));
      return this.text(Component.literal(title), this.left(), y, this.full(), HEADING) + 4;
   }

   /** A page's own text and the gap after it: left out of a search's results. */
   private int note(Component text, int x, int y, int width, int color, int gap) {
      return this.filtering ? 0 : this.text(text, x, y, width, color) + gap;
   }

   private int gap(int gap) {
      return this.filtering ? 0 : gap;
   }

   /** A text in a box with a stripe in its colour and optional right-side badge; returns its height. */
   private int banner(String text, int y, int color, String badgeText, int badgeColor, int badgeBg) {
      int badgeRoom = badgeText == null ? 0 : this.font.width(badgeText) + 14;
      int height = this.text(Component.literal(text), this.left() + 9, y + 5, this.full() - 16 - badgeRoom, color == YELLOW ? YELLOW : WHITE);
      int total = height + 8;
      this.boxes.add(new Box(this.left(), y, this.full(), total, color));
      if (badgeText != null) {
         int tw = this.font.width(badgeText) + 7;
         this.badges.add(new Badge(this.left() + this.full() - tw - 6, y + (total - 8) / 2, badgeText, badgeColor, badgeBg));
      }

      return total;
   }

   private static boolean changed(Setting<?> setting) {
      return setting.normal() == null ? !java.util.Objects.equals(setting.chosen(), setting.fileDefault()) : setting.overriddenNow();
   }

   private int land(List<Placed> widgets) {
      int left = this.left();
      int y = 0;
      boolean voxy = installed("voxy");
      boolean afaics = installed("afaics");
      y += this.note(Component.literal("What the land beyond the game's own chunks shows, made on the GPU instead of generated chunks, for Voxy and for AFAICS."
         + " Overworld only; chunks already generated show as they are."), left, y, this.full(), GREY, 2);
      if (voxy) {
         y += this.note(Component.literal("Changes count for land made from now on: /wgaccel lod voxy reset makes it again."), left, y, this.full(), GREY, 2);
      } else if (afaics) {
         y += this.note(Component.literal("Changes count from the next time you open the world: AFAICS then makes its land again. NEAR, FAR and ALL are the same for it, but Trees at NEAR leaves out the far forests."), left, y, this.full(), GREY, 2);
      } else {
         y += this.note(Component.literal("Neither Voxy nor AFAICS is installed: these settings do nothing in this game until one is."), left, y, this.full(), YELLOW, 2);
      }

      y += this.gap(4);
      if (!this.filtering && !voxy && afaics && AfaicsProgress.settingsPage()) {
         Button page = this.plain("AFAICS settings...", left, 0, 130, pressed -> AfaicsProgress.openSettings());
         page.setTooltip(Tooltip.create(Component.literal("How far its land goes, its quality, haze and world curve.")));
         widgets.add(new Placed(page, y));
         y += ROW;
      }

      y += this.setting(widgets, Config.VOXY_TREES, "Trees",
         "Each biome's own trees and huge mushrooms, shaped as the game grows them, about as many as it makes. ALL: every ring; FAR: all but the outermost ring (blocks of leaves there when there is a horizon); NEAR: the full-detail rings; OFF.", y);
      y += this.setting(widgets, Config.VOXY_PLANTS, "Plants",
         "Each biome's own plants (flowers, grass, bushes, Conquest's ground cover), run as the game places them, into the empty cells over the"
            + " ground. FAR: all rings but the outermost; ALL: every ring (far rings once per sample).", y);
      y += this.setting(widgets, Config.VOXY_TERRAIN_FEATURES, "Terrain features",
         "Ice spikes, icebergs, mossy boulders, desert wells, mods' snow cover such as Still Life's (each biome's own, run as the game places them). FAR: all rings but the"
            + " outermost; ALL: every ring.", y);
      if (installed("skylands")) {
         y += this.setting(widgets, Config.VOXY_SKY_ISLANDS, "Sky islands (Sky Lands)",
            "Sky Lands: Reimagined's floating islands, made by the mod's own code. FAR: all rings but the outermost; ALL: every ring; NEAR: the full-detail rings.", y);
      }

      y += this.setting(widgets, Config.VOXY_STRUCTURES, "Structures (in progress)",
         "Villages, temples, outposts and ruins in the LODs: found from the seed and placed by their own code (underground ones left out)."
            + " Full-detail rings for now.", y);
      y += this.setting(widgets, Config.VOXY_SNOW_DEPTH, "Deep snow (FreeTerraForged)",
         "FreeTerraForged's smoothed snow: 1 to 8 layers or a snow block from its terrain's height, instead of one layer; small plants under deep snow covered. Cheap."
            + " FAR: all rings but the outermost; ALL: every ring.", y);

      if (installed("aronalayers")) {
         y += this.setting(widgets, Config.VOXY_ARONA_LAYERS, "AronaLayers layers",
            "AronaLayers' layers on the LODs' ground, placed by AronaLayers itself (needs its LayersApi version 2). With Layer Supported LOD they"
               + " show at their real height. FAR: all rings but the outermost; ALL: every ring.", y);
      }

      if (installed("lithos")) {
         y += this.setting(widgets, Config.VOXY_LITHOS, "Lithos rock",
            "Lithos's own rock strata, cliff stone and ground cover on the LODs' ground (its features run as they are; slow: about 3 times"
               + " slower near rings). FAR: all rings but the outermost; ALL: every ring (far rings one run per sample).", y);
      }

      if (installed("conquest-of-arborea")) {
         y += this.setting(widgets, Config.VOXY_ARBOREA_FORESTS, "Arborea forests",
            "Conquest of Arborea's own forests (its tree feature run as it is), with Trees on.", y);
      }

      y += this.setting(widgets, Config.VOXY_CPU, "CPU mode",
         "The LODs made on the CPU by the game's own steps (real ground and surface blocks), several times slower than the GPU. AUTO: when the"
            + " GPU cannot make them (no GPU; Intel graphics, whose GPU surface is off); ALWAYS; OFF: the GPU only (bare ground without its surface).", y);
      y += this.gap(6);
      long changed = LAND_MORE.stream().filter(WgaScreen::changed).count();
      if (!this.filtering) {
         widgets.add(new Placed(this.plain((more ? "Less" : "More...") + (changed > 0 ? " (" + changed + " changed)" : ""), left, 0, 130, pressed -> {
            more = !more;
            this.refresh();
         }), y));
         y += ROW;
         if (!more) {
            return y;
         }
      }

      y += this.setting(widgets, Config.VOXY_TERRAIN_COST_LIMIT, "Terrain feature cost limit (ms)",
         "A terrain feature costing more than this a chunk is left out (Still Life's cliff rock costs about 20 ms). 0: no limit.", y);
      y += this.setting(widgets, Config.VOXY_HEIGHT_DITHER, "Height dither",
         "Against moire far away: a random +-1 block on each column's height breaks regular steps. FAR: the interpolated rings; ALL: every ring (AFAICS: ALL only).", y);
      y += this.setting(widgets, Config.VOXY_STEP_SIDES, "Step sides like the surface",
         "Against moire far away: the side of each step shows the surface block (grass, snow) instead of dirt.", y);
      if (installed("lithos")) {
         y += this.setting(widgets, Config.VOXY_LITHOS_STRATA, "Lithos: Strata",
            "Lithos's rock layers. No top block changes, only the sides of steps and slopes; its costliest feature (about 20 ms a chunk).", y);
         y += this.setting(widgets, Config.VOXY_LITHOS_LAYERED_STONE, "Lithos: Layered stone",
            "Lithos's stone bands, mostly under the surface the LODs show (about 5 ms a chunk).", y);
         y += this.setting(widgets, Config.VOXY_LITHOS_CLIFF_STONE, "Lithos: Cliff stone", "Lithos's stone on steep ground.", y);
         y += this.setting(widgets, Config.VOXY_LITHOS_GROUND_COVER, "Lithos: Ground cover",
            "Lithos's surface blocks and what lies on them.", y);
         y += this.setting(widgets, Config.VOXY_LITHOS_VEGETATION_FILL, "Lithos: Vegetation fill", "The plants Lithos adds.", y);
      }

      return y;
   }

   private int voxy(List<Placed> widgets) {
      int left = this.left();
      int y = 0;
      y += this.note(Component.literal("Voxy's distant terrain, made in rings around you, nearest first; the chunks you really generate replace it."
         + " What it shows (trees, plants...) is in the Distant land tab."), left, y, this.full(), GREY, 6);
      if (com.wgaccel.gen.VoxyAuto.farland()) {
         y += this.note(Component.literal("Farland is installed and draws Voxy's distant land: this generator stays off, whatever is set here."),
            left, y, this.full(), YELLOW, 6);
      }

      y += this.heading("Generator", y);
      y += this.setting(widgets, Config.VOXY_GENERATOR, "Voxy LOD generator", "Makes Voxy's distant terrain around you by itself, as you play.", y);
      y += this.setting(widgets, Config.VOXY_RINGS, "Rings",
         "Nearest first, as radius:stride (radius in chunks; stride the blocks between the columns worked out). 1 is full detail (about 1,000"
            + " chunks/s on an RX 9070 XT); 32-256 is one column every stride/16 chunks, the heights between interpolated (32: about"
            + " 3,000 chunks/s; 64: about 9,000, blotchier blocks). Default: 64:1; 192:32; 512:64.", y);
      y += this.setting(widgets, Config.VOXY_COARSE_FAR, "Coarse far rings (prototype)",
         "The far rings written straight at Voxy's coarse levels (2-block voxels at stride 32, 4 at 64) instead of block by block: much less to"
            + " write and save. New LODs only: use a new world, or delete the world's Voxy folder first.", y);
      y += this.setting(widgets, Config.VOXY_HORIZON, "Horizon (chunks)",
         "With coarse far rings, in FreeTerraForged and Conquest worlds: a very rough land out to here first (blocks of 16, forests as blocks of leaves), then the rings over it."
            + " Conquest: 1,024 at most, in blocks of 8."
            + " As far as Voxy's render distance at most; its slider goes to 4,096 chunks once the game is restarted with both on. 0: off.", y);
      y += this.setting(widgets, Config.VOXY_HORIZON_FINE, "Finer horizon (chunks)",
         "The horizon in blocks of 8 out to here, made first; blocks of 16 only past it. The step down from the rings shows less. 0: off.", y);
      y += this.setting(widgets, Config.VOXY_SPYGLASS, "Spyglass detail",
         "The distant land you look at through a spyglass or a zoom mod is made next, in full detail out to 12,000 blocks, and stays that way.", y);
      y += this.setting(widgets, Config.VOXY_PERFORMANCE, "Performance",
         "How much of the CPU it takes. LOW: an eighth of the threads, low priority; MEDIUM: a quarter; HIGH: half; EXTREME: all but two;"
            + " DYNAMIC: HIGH for the first ring, MEDIUM for the second, LOW after (Voxy World Gen V2 gets more tasks as ours slows). Applies at once.", y);
      y += this.setting(widgets, Config.VOXY_THREADS, "Threads", "How many threads it works on. 0: from the performance setting.", y);
      y += this.setting(widgets, Config.VOXY_PAUSE_ABOVE_MSPT, "Pause above (ms a tick)",
         "It waits while the server's average tick takes longer than this, so the game stays smooth. 0: never waits.", y);
      y += this.gap(6);
      y += this.heading("Visuals", y);
      y += this.setting(widgets, Config.VOXY_HAZE, "Haze (chunks)",
         "Distant land turns bluer, then fades into the sky, as real land does: the distance at which it is all but gone."
            + " Try 2000 with FreeTerraForged, 1500 with Conquest. 0: off. Not with a shader pack. Applies at once.", y);
      y += this.setting(widgets, Config.VOXY_CURVATURE, "World curve (% of Earth's)",
         "Distant land sinks as on a round planet. The real 100 hardly shows: try 2000 with FreeTerraForged, 3000 with Conquest. 0: off. Applies after F3+A. Neo-Voxy has its own.", y);
      y += this.setting(widgets, Config.VOXY_SMOOTH, "Fade far block shadows (%)",
         "Against moire far away: the dark sides and corners of blocks fade with distance, so slopes flicker less; far relief looks flatter."
            + " 0: off. Applies at once. Not with a shader pack.", y);
      y += this.setting(widgets, Config.VOXY_KEEP_SNOW, "Keep thin snow far away",
         "Voxy drops thin snow from its coarser levels, so snowy land turns green far away. On: it stays white, for real chunks too."
            + " Land written from now on only (/wgaccel lod voxy reset for ours).", y);
      y += this.setting(widgets, Config.VOXY_VIEW_LEGEND_SIDE, "LOD view legend", "Which side of the screen the LOD view's legend sits on (/wgaccel lod view).", y);
      y += this.gap(6);
      y += this.heading("Real chunks", y);
      y += this.setting(widgets, Config.VOXY_REAL_CHUNKS, "Real chunks after LODs",
         "When the rings around you are done, generate the real chunks near you with Chunky (needs Chunky); they replace the LODs in Voxy.", y);
      y += this.setting(widgets, Config.VOXY_REAL_CHUNKS_RADIUS, "Real chunks radius", "In chunks around you. 0: the first ring's radius.", y);
      y += this.setting(widgets, Config.VOXY_WITH_VWG, "With Voxy World Gen V2",
         "AFTER: our LODs first, then Voxy World Gen V2 runs and replaces them with real chunks. AVOID: its circle is left to it. IGNORE: no link.", y);
      y += this.setting(widgets, Config.VOXY_VWG_TASKS, "Voxy World Gen V2 tasks", "AFTER: its chunks at once once it runs. 0: its own setting.", y);
      y += this.setting(widgets, Config.VOXY_VWG_AFTER_RADIUS, "Voxy World Gen V2 starts after",
         "AFTER: it starts once our LODs within this many chunks are done (e.g. 128). 0: its own radius.", y);
      return y;
   }

   private int panel(List<Placed> widgets) {
      int left = this.left();
      int y = 0;
      y += this.note(Component.literal("How far the distant land is, while it is being made: Voxy's rings or AFAICS's far land (0.2.2 and later)."), left, y,
         this.full(), GREY, 6);
      if (!installed("voxy") && !installed("afaics")) {
         y += this.note(Component.literal("Neither Voxy nor AFAICS is installed: there is nothing to show until one is."), left, y, this.full(), YELLOW, 6);
      }

      y += this.setting(widgets, Config.VOXY_PROGRESS, "Show progress", "OVERLAY: a panel in a corner of the screen; F3: lines in the debug screen; BOTH; OFF.", y);
      y += this.setting(widgets, Config.VOXY_OVERLAY_CORNER, "Panel corner", "Which corner of the screen the panel sits in.", y);
      y += this.setting(widgets, Config.VOXY_OVERLAY_COMPACT, "Compact panel", "Only the circles, the total chunks/s, the time left (or why it is paused) and the CPU and GPU use, in a small panel.", y);
      y += this.setting(widgets, Config.VOXY_OVERLAY_SCALE, "Panel size",
         "As a GUI scale: each of the panel's pixels is this many screen pixels. 0: half the game's GUI scale (rounded up). Never bigger than"
            + " the game's GUI scale: set it to that for the old size.", y);
      y += this.setting(widgets, Config.VOXY_OVERLAY_CIRCLES, "Ring radar", "Isometric ring radar around you, sized by each ring's limit and filling radially from the inside out.", y);
      y += this.setting(widgets, Config.VOXY_OVERLAY_VIEW_STRIP, "Vertical view strip", "Shows a perspective view strip below the radar (when there is spare height) with the horizon filling a 3-peak mountain silhouette.", y);
      y += this.setting(widgets, Config.VOXY_OVERLAY_RING_SCALE, "Ring radar scale", "AREA: area-proportional; LOG: evenly spread; LINEAR: true world radius; VIEW: camera perspective (atan).", y);
      y += this.setting(widgets, Config.VOXY_OVERLAY_HIDE_WHEN_DONE, "Hide when done", "The panel goes 10 seconds after the rings are done; it comes back when you move on.", y);
      return y;
   }

   // The Advanced tab.

   private int advanced(List<Placed> widgets) {
      int left = this.left();
      int y = 0;
      y += this.note(Component.literal("The GPU's checks and tuning, for tests and benchmarks. The defaults are the measured best and every value gives the"
         + " same world. Most apply from the next world you open; the ones that say so, when the GPU or the game starts."), left, y,
         this.full(), GREY, 8);
      for (Advanced.Group group : Advanced.GROUPS) {
         y += this.heading(group.title(), y);
         for (Advanced.Entry entry : group.entries()) {
            y += this.setting(widgets, entry.setting(), entry.name(), entry.description(), y);
         }

         y += this.gap(6);
      }

      return y;
   }

   /**
    * A setting's row with the control its value takes: a switch (true or false), a mode button (cycles its modes), a
    * number box (red while not a number in its range) or a list box under the text (entries separated by ";"). Returns
    * the row's height.
    */
   @SuppressWarnings("unchecked")
   private int setting(List<Placed> widgets, Setting<?> setting, String name, String description, int y) {
      if (!this.kept(setting, name, description)) {
         return 0;
      }

      int left = this.left();
      Object value = setting.chosen();
      boolean changed = changed(setting);
      Tooltip tooltip = Tooltip.create(Component.literal("Config " + setting.key() + (changed ? " (changed from its default)" : "")));
      int nameColor = changed ? CHANGED : WHITE;
      String tag = changed ? "CHANGED" : null;
      if (value instanceof Boolean on) {
         Button toggle = this.toggle(on ? "ON" : "OFF", on, pressed -> {
            apply(setting, !on);
            this.refresh();
         });
         toggle.setTooltip(tooltip);
         widgets.add(new Placed(toggle, y));
      } else if (value instanceof Enum<?> mode) {
         Object[] modes = mode.getDeclaringClass().getEnumConstants();
         Button cycle = this.cycle(mode.name(), Improvements.on(mode), pressed -> {
            apply(setting, modes[(mode.ordinal() + 1) % modes.length]);
            this.refresh();
         });
         cycle.setTooltip(tooltip);
         widgets.add(new Placed(cycle, y));
      } else if (value instanceof Number) {
         net.minecraft.client.gui.components.EditBox box = new net.minecraft.client.gui.components.EditBox(this.font, left + 1, 0, CONTROL - 4, 18, Component.literal(name));
         box.setValue(String.valueOf(value));
         box.setTooltip(tooltip);
         box.setResponder(text -> {
            Object parsed = number(setting, text);
            box.setTextColor(parsed == null ? WgaTheme.ERR : WgaTheme.TEXT);
            if (parsed != null && !parsed.equals(setting.chosen())) {
               apply(setting, parsed);
            }
         });
         widgets.add(new Placed(box, y));
      } else if (value instanceof List<?> list) {
         int height = this.row(name, tag, description, this.textLeft(), y, nameColor, GREY);
         net.minecraft.client.gui.components.EditBox box = new net.minecraft.client.gui.components.EditBox(this.font, this.textLeft(), 0, this.room(), 18,
            Component.literal(name));
         box.setMaxLength(1024);
         box.setValue(String.join("; ", list.stream().map(String::valueOf).toList()));
         box.setTooltip(tooltip);
         box.setResponder(text -> apply(setting, java.util.Arrays.stream(text.split(";")).map(String::trim).filter(each -> !each.isEmpty()).toList()));
         widgets.add(new Placed(box, y + height - 2));
         int total = height + 22;
         this.boxes.add(new Box(left - 4, y - 3, this.full() + 8, total + 1, changed ? WgaTheme.GOLD : 0));
         return total + 4;
      }

      int height = this.row(name, tag, description, this.textLeft(), y, nameColor, GREY);
      this.boxes.add(new Box(left - 4, y - 3, this.full() + 8, height + 1, changed ? WgaTheme.GOLD : 0));
      return height + 4;
   }

   /** The text as a number of the setting's kind within its range, or null. */
   @SuppressWarnings("unchecked")
   private static Object number(Setting<?> setting, String text) {
      try {
         Object like = setting.fileDefault();
         Comparable<Object> parsed = like instanceof Double ? (Comparable<Object>)(Object)Double.valueOf(text.trim())
            : (Comparable<Object>)(Object)Integer.valueOf(text.trim());
         Object min = setting.raw().min();
         Object max = setting.raw().max();
         if (min != null && parsed.compareTo(min) < 0 || max != null && parsed.compareTo(max) > 0) {
            return null;
         }

         return parsed;
      } catch (NumberFormatException notNumber) {
         return null;
      }
   }

   /** A value from the screen: a setting the presets give is chosen (config overrides), one they leave alone is written. */
   @SuppressWarnings("unchecked")
   private static void apply(Setting<?> setting, Object value) {
      if (setting.normal() == null) {
         ((Setting<Object>)setting).set(value);
      } else {
         ((Setting<Object>)setting).choose(value);
      }
   }

   /** Back to its default: the preset's (the screen's choice taken out), or the file's default. */
   @SuppressWarnings("unchecked")
   private static void reset(Setting<?> setting) {
      if (setting.normal() == null) {
         ((Setting<Object>)setting).set(setting.fileDefault());
      } else {
         setting.unchoose();
      }
   }

   /** The Config tab's last part: how much the mod writes to the log (applies at once). */
   private int debugInfoLevel(List<Placed> widgets, int y) {
      int left = this.left();
      y += this.text(Component.literal("Debug info level"), left, y, this.full(), WHITE) + 2;
      Config.DebugInfoLevel current = Config.DEBUG_INFO_LEVEL.get();
      int buttonX = left;
      for (Config.DebugInfoLevel level : Config.DebugInfoLevel.values()) {
         String label = level.name().charAt(0) + level.name().substring(1).toLowerCase(Locale.ROOT);
         Button button = this.pick(label, level == current, true, () -> {
            Config.DEBUG_INFO_LEVEL.set(level);
            this.refresh();
         }, buttonX, 76);
         button.setTooltip(Tooltip.create(Component.literal(switch (level) {
            case VERBOSE -> "Every line the mod logs: for a bug report.";
            case NORMAL -> "Each kind of line the first time and every 10th time after: about ten times fewer lines.";
            case SILENT -> "Warnings and errors only.";
         })));
         widgets.add(new Placed(button, y));
         buttonX += 75;
      }

      y += 24;
      return y + this.text(Component.literal("How much the mod writes to the game's log. Applies at once."), left, y, this.full(), GREY);
   }

   /**
    * A choice's button: the chosen one is lit in gold (pressing it again does nothing), one that
    * can be chosen is a normal button, and one that cannot is greyed out.
    */
   private Button pick(String label, boolean selected, boolean available, Runnable choose, int x, int width) {
      WgaButton button = new WgaButton(WgaButton.Style.PICK, x, 0, width, 18, Component.literal(label), pressed -> {
         if (!selected) {
            choose.run();
         }
      });
      button.selected = selected;
      button.active = selected || available;
      return button;
   }

   private void choose(Config.GpuBackendChoice backend, int device) {
      Config.GPU_BACKEND.set(backend);
      Config.GPU_DEVICE.set(device);
      this.refresh();
   }

   /** Manual from Automatic: starts at the GPU Automatic takes (or the first usable one), its API written out. */
   private void chooseManually(GpuInventory.Inventory inventory, GpuInventory.Device first) {
      GpuInventory.Device device = inventory.automatic() != null ? inventory.automatic() : first;
      if (device != null) {
         this.choose(choice(device.backend()), device.index());
      }
   }

   private static Config.GpuBackendChoice choice(String backend) {
      return Config.GpuBackendChoice.valueOf(backend.toUpperCase(Locale.ROOT));
   }

   private static GpuInventory.Device firstUsable(GpuInventory.Inventory inventory) {
      return inventory.adapters().stream().map(GpuInventory.Adapter::device).filter(java.util.Objects::nonNull).findFirst().orElse(null);
   }

   /** The device the mod would take through this API: the most compute units, a separate card first; null when none. */
   private static GpuInventory.Device best(GpuInventory.Inventory inventory, String backend) {
      GpuInventory.Device best = null;
      long bestScore = -1L;
      for (GpuInventory.Adapter adapter : inventory.adapters()) {
         for (GpuInventory.Device device : adapter.devices()) {
            long score = (device.integrated() ? 0L : 1L << 32) + device.units();
            if (device.backend().equalsIgnoreCase(backend) && score > bestScore) {
               bestScore = score;
               best = device;
            }
         }
      }

      return best;
   }

   private static String apiText(String backend) {
      return switch (backend) {
         case "CUDA" -> "NVIDIA's CUDA, with NVRTC from the CUDA Toolkit: NVIDIA cards (GTX 10xx and newer).";
         case "HIP" -> "AMD's HIP, with hipRTC from the AMD HIP SDK 6.4 or newer: AMD cards on Windows.";
         default -> "OpenCL with shared virtual memory, through the driver's own compiler (no SDK or toolkit to install): Intel graphics, AMD and NVIDIA cards.";
      };
   }

   private static boolean automaticChosen() {
      return Config.GPU_BACKEND.written() == Config.GpuBackendChoice.AUTO && Config.GPU_DEVICE.written() < 0;
   }

   /** The API the manual choice names (with AUTO written, the one Automatic takes). */
   private static String chosenBackend() {
      Config.GpuBackendChoice backend = Config.GPU_BACKEND.written();
      String name = backend == Config.GpuBackendChoice.AUTO ? automaticBackend() : backend.name();
      return name.equals("OPENCL") ? "OpenCL" : name;
   }

   /** Whether the config names this device (with AUTO as the backend, the one AUTO would take for it). */
   private static boolean chosen(GpuInventory.Device device) {
      return device.backend().equalsIgnoreCase(chosenBackend()) && device.index() == Config.GPU_DEVICE.written();
   }

   private static String automaticBackend() {
      GpuInventory.Inventory inventory = GpuInventory.get();
      return inventory == null || inventory.automatic() == null ? "" : inventory.automatic().backend();
   }

   private static String unusable(GpuInventory.Adapter adapter) {
      String vendor = adapter.vendor() == null ? "" : adapter.vendor().toLowerCase(Locale.ROOT);
      if (vendor.contains("intel")) {
         return "OpenCL does not offer this GPU with what the mod needs (double precision, shared virtual memory, OpenCL 2.0 or 3.0): update Intel's graphics driver.";
      }

      return "Neither NVIDIA's CUDA, AMD's HIP nor OpenCL sees this GPU with what the mod needs (driver missing, or AMD's HIP SDK not installed).";
   }

   private static String automaticText(GpuInventory.Inventory inventory) {
      GpuInventory.Device automatic = inventory.automatic();
      if (automatic == null && inventory.adapters().stream().anyMatch(adapter -> adapter.device() != null && adapter.device().integrated())) {
         return "the CPU (Intel integrated graphics are used only when chosen by hand: slower than the CPU on the one tested)";
      }

      return automatic == null ? "no usable GPU found, the CPU improvements only" : automatic.name() + " through " + automatic.backend();
   }

   /** The adapter's vendor and memory, and this device's API, number and units (or why the mod cannot use the adapter). */
   private static String details(GpuInventory.Adapter adapter, GpuInventory.Device device) {
      StringBuilder text = new StringBuilder(adapter.vendor() == null ? "" : adapter.vendor());
      long memory = adapter.memory() > 0 ? adapter.memory() : device == null ? 0 : device.memory();
      if (memory > 0) {
         text.append(String.format(Locale.ROOT, ", %.1f GB", memory / 1.073741824e9));
      }

      if (device != null) {
         text.append(String.format(Locale.ROOT, " - %s device %d, %d compute units%s", device.backend(), device.index(), device.units(), device.integrated() ? ", integrated" : ""));
      } else if (adapter.devices().isEmpty()) {
         text.append(" - ").append(unusable(adapter));
      } else {
         text.append(" - through ").append(String.join(", ", adapter.devices().stream().map(GpuInventory.Device::backend).toList())).append(" only");
      }

      return text.toString();
   }

   /**
    * The warning when the saved choice is another GPU than the one this game already runs on (it is chosen once per
    * game), else null. Before the GPU has started (the main menu, no world opened yet) the choice still applies.
    */
   private static String pending(GpuInventory.Inventory inventory) {
      if (inventory == null || GpuDevice.chosenName == null) {
         return null;
      }

      GpuInventory.Device wanted = null;
      if (automaticChosen()) {
         wanted = inventory.automatic();
      } else {
         for (GpuInventory.Adapter adapter : inventory.adapters()) {
            for (GpuInventory.Device device : adapter.devices()) {
               if (chosen(device)) {
                  wanted = device;
               }
            }
         }
      }

      if (wanted == null || inUse(wanted)) {
         return null;
      }

      return "Restart the game to switch to " + wanted.name() + " through " + wanted.backend() + ": this game keeps using " + GpuDevice.chosenName + ".";
   }

   /** The GPU the mod uses in this game, if it has started one. */
   private static String inUse() {
      String name = GpuDevice.chosenName;
      if (name == null) {
         return !Config.GPU_IMPROVEMENTS.get() ? "GPU OFF: the GPU improvements are switched off, so no GPU is used, whatever is chosen below."
            + " Turn them on in the GPU improvements tab."
            : Config.GPU_MODE.get() == Config.GpuMode.OFF ? "GPU OFF: gpuMode is OFF, so no GPU is used, whatever is chosen below."
            : "GPU not started yet: it starts with the first world.";
      }

      return "In use in this game: " + name + " (" + com.wgaccel.gpu.GpuBackend.name() + ", " + GpuDevice.reason.split(";")[0] + ")";
   }

   private static boolean inUse(GpuInventory.Device device) {
      return device != null && GpuDevice.chosenName != null && device.name().equals(GpuDevice.chosenName)
         && device.backend().equalsIgnoreCase(com.wgaccel.gpu.GpuBackend.name()) && device.index() == GpuDevice.index();
   }

   // The improvements tabs.

   private int improvements(List<Placed> widgets, Setting<Boolean> master, String masterName, String masterText, List<Improvements.Improvement> list) {
      int left = this.left();
      int y = 0;
      y += this.note(Component.literal("Each one gives the same world block for block, checks itself now and then and turns itself off if a check finds a"
         + " difference. A change applies from the next world you open."), left, y, this.full(), GREY, 8);
      if (master == Config.GPU_IMPROVEMENTS && GpuInventory.get() != null && firstUsable(GpuInventory.get()) == null) {
         y += this.note(Component.literal("No GPU of this PC can run them (see the Config tab): they do nothing here."), left, y, this.full(), YELLOW, 8);
      }

      boolean on = master.get();
      Button all = this.toggle(on ? "ON" : "OFF", on, pressed -> {
         master.set(!on);
         this.refresh();
      });
      all.setTooltip(Tooltip.create(Component.literal("Config " + master.key())));
      if (!this.filtering) {
         widgets.add(new Placed(all, y));
         int height = this.row(masterName, null, masterText, this.textLeft(), y, WHITE, GREY);
         this.boxes.add(new Box(left - 4, y - 3, this.full() + 8, height + 1, on ? WgaTheme.JADE : WgaTheme.BORDER));
         y += height + 8;
      }

      // The line from an improvement down to the last one that needs it: x and from where.
      java.util.Map<Setting<?>, Integer> bottoms = new java.util.HashMap<>();
      for (Improvements.Improvement improvement : list) {
         Setting<?> setting = improvement.setting();
         if (!this.kept(setting, improvement.name(), improvement.description())) {
            continue;
         }

         Object value = setting.chosen();
         boolean needed = improvement.needs() == null || Improvements.on(improvement.needs().chosen());
         int indent = improvement.needs() == null || this.filtering ? 0 : INDENT;
         Button toggle = this.toggle(Improvements.label(value), Improvements.on(value), pressed -> {
            Improvements.choose(setting, Improvements.flipped(setting));
            this.refresh();
         });
         toggle.setX(left + indent);
         toggle.active = on;
         bottoms.put(setting, y + 18);
         Integer above = indent == 0 ? null : bottoms.get(improvement.needs());
         if (above != null) {
            int color = on && needed ? WgaTheme.GOLD_DEEP : WgaTheme.BORDER;
            this.links.add(new Box(left + 4, above, 1, y + 9 - above, color));
            this.links.add(new Box(left + 5, y + 8, indent - 9, 1, color));
            bottoms.put(improvement.needs(), y + 9);
         }

         toggle.setTooltip(Tooltip.create(Component.literal("Config " + setting.key() + (setting.overriddenNow() ? ", switched here (config overrides)" : ""))));
         widgets.add(new Placed(toggle, y));
         boolean overridden = setting.overriddenNow();
         String name = improvement.name()
            + (needed ? "" : "  - needs " + list.stream().filter(each -> each.setting() == improvement.needs()).map(Improvements.Improvement::name).findFirst().orElse("?"));
         boolean bright = on && needed;
         int height = this.row(name, overridden ? "CHANGED" : null, improvement.description(), this.textLeft() + indent, y,
            bright ? (overridden ? CHANGED : WHITE) : DARK, bright ? GREY : DARK);
         this.boxes.add(new Box(left + indent - 4, y - 3, this.full() - indent + 8, height + 1, overridden ? WgaTheme.GOLD : 0));
         y += height + 4;
      }

      return y;
   }

   private WgaButton toggle(String label, boolean on, Button.OnPress press) {
      if (!label.equals("ON") && !label.equals("OFF") && !label.equals("CHECK")) {
         return this.cycle(label, on, press);
      }

      WgaButton button = new WgaButton(WgaButton.Style.SWITCH, this.left(), 0, 62, 18, Component.literal(label), press);
      button.on = on;
      return button;
   }

   /** A mode button: TOP_LEFT as TOP LEFT. */
   private WgaButton cycle(String label, boolean on, Button.OnPress press) {
      WgaButton button = new WgaButton(WgaButton.Style.CYCLE, this.left(), 0, CONTROL, 18, Component.literal(label.replace('_', ' ')), press);
      button.on = on;
      return button;
   }

   /** A row beside its button: the name, optional badge, then the text wrapped under it; returns the row's height. */
   private int row(String name, String badge, String text, int x, int y, int nameColor, int textColor) {
      int room = Math.max(80, this.left() + this.full() - x);
      int badgeRoom = badge == null ? 0 : this.font.width(badge) + 13;
      int nameRoom = Math.max(40, room - badgeRoom);
      String fitted = this.font.width(name) <= nameRoom ? name : this.font.plainSubstrByWidth(name, nameRoom - this.font.width("...")) + "...";
      this.texts.add(new Text(x, y + 1, Component.literal(fitted).getVisualOrderText(), nameColor));
      if (badge != null) {
         this.badges.add(new Badge(x + this.font.width(fitted) + 6, y + 1, badge, WgaTheme.GOLD_BRIGHT, WgaTheme.mix(WgaTheme.BG, WgaTheme.GOLD, 0.24)));
      }

      return Math.max(ROW, 11 + this.text(Component.literal(text), x, y + 11, room, textColor) + 4);
   }

   // The System info tab.

   private int system() {
      int left = this.left();
      int labels = left + Math.min(130, this.full() / 3);
      int room = Math.max(80, left + this.full() - labels);
      int y = 0;
      for (String[] row : SystemReport.rows()) {
         if (row[1] == null) {
            y += y == 0 ? 0 : 8;
            y += this.heading(row[0], y);
         } else {
            this.texts.add(new Text(left, y, Component.literal(row[0]).getVisualOrderText(), GREY));
            y += this.text(Component.literal(row[1]), labels, y, room, WHITE) + 2;
         }
      }

      return y;
   }

   // Laying out and drawing.

   /** Adds the text wrapped to this width at y in the content; returns its height. */
   private int text(Component text, int x, int y, int width, int color) {
      List<FormattedCharSequence> lines = this.font.split(text, Math.max(40, width));
      for (int i = 0; i < lines.size(); i++) {
         this.texts.add(new Text(x, y + 10 * i, lines.get(i), color));
      }

      return 10 * lines.size();
   }

   /** Where the content starts and how wide it is. */
   private int left() {
      return this.wide() ? SIDEBAR + 16 : Math.max(12, this.width / 2 - 230);
   }

   private int full() {
      return Math.max(80, Math.min(480, this.width - this.left() - 18));
   }

   private int textLeft() {
      return this.left() + CONTROL + 8;
   }

   /** The width left for a row's text. */
   private int room() {
      return Math.max(80, this.left() + this.full() - this.textLeft());
   }

   /** A one-line text cut to the room left, ending in "..." when cut. */
   private String fit(String text) {
      int room = this.room();
      if (this.font.width(text) <= room) {
         return text;
      }

      return this.font.plainSubstrByWidth(text, room - this.font.width("...")) + "...";
   }

   private int top() {
      return this.wide() ? 36 : 52;
   }

   private int bottom() {
      return this.height - BOTTOM_GAP - 4;
   }

   private int visible() {
      return Math.max(0, this.bottom() - this.top());
   }

   @Override
   protected int clipTop() {
      return this.top();
   }

   @Override
   protected int clipBottom() {
      return Math.max(this.top(), this.bottom());
   }

   // Scrolling: the widgets are moved, not made again.

   private void scrollToTop() {
      this.scrollTo = 0;
      this.scrollAt = 0.0;
   }

   private int most() {
      return Math.max(0, this.contentHeight - this.visible());
   }

   /** The widgets where the content is scrolled to. */
   private void move() {
      int at = (int)Math.round(this.scrollAt);
      for (int i = 0; i < this.scrolled.size(); i++) {
         this.scrolled.get(i).setY(this.top() + this.widgetYs.get(i) - at);
      }
   }

   @Override
   protected void beforeWidgets(Canvas canvas) {
      long now = System.nanoTime();
      double seconds = Math.min(0.1, (now - this.scrolledAt) / 1.0e9);
      this.scrolledAt = now;
      if (this.getFocused() != this.lastFocus) {
         this.lastFocus = this.getFocused();
         int index = this.scrolled.indexOf(this.lastFocus);
         if (index >= 0) {
            // Reached with the keyboard: into view.
            int y = this.widgetYs.get(index);
            this.scrollTo = Math.max(0, Math.min(this.most(), Math.max(y + 30 - this.visible(), Math.min(this.scrollTo, y - 4))));
         } else if (this.lastFocus != null && !this.children().contains(this.lastFocus)) {
            // A widget made again since it was pressed.
            this.setFocused(null);
            this.lastFocus = null;
         }
      }

      double left = this.scrollTo - this.scrollAt;
      if (left != 0.0) {
         this.scrollAt = Math.abs(left) < 0.5 ? this.scrollTo : this.scrollAt + left * (1.0 - Math.exp(-18.0 * seconds));
         this.move();
      }

      if (this.copyButton != null) {
         boolean copied = this.copiedAt != 0L && now - this.copiedAt < 2_000_000_000L;
         if (copied != this.copyButton.checked) {
            this.copyButton.checked = copied;
            this.copyButton.setMessage(Component.literal(copied ? "Copied" : "Copy"));
         }
      }
   }

   @Override
   public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
      int next = Math.max(0, Math.min(this.most(), this.scrollTo - (int)Math.round(scrollY * 32)));
      if (next != this.scrollTo) {
         this.scrollTo = next;
         return true;
      }

      return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
   }

   private int barX() {
      return this.width - 8 - SCROLL_BAR;
   }

   private int barHeight() {
      return Math.max(16, this.visible() * this.visible() / Math.max(1, this.contentHeight));
   }

   private int barY() {
      return this.top() + (int)Math.round((this.visible() - this.barHeight()) * this.scrollAt / Math.max(1, this.most()));
   }

   @Override
   protected boolean pressed(double x, double y) {
      if (this.gackle.click(x, y)) {
         return true;
      }

      if (this.most() == 0 || x < this.barX() - 2 || x >= this.width - 5 || y < this.top() || y >= this.bottom()) {
         return false;
      }

      boolean onBar = y >= this.barY() && y < this.barY() + this.barHeight();
      this.held = onBar ? y - this.barY() : this.barHeight() / 2.0;
      return this.dragged(x, y);
   }

   @Override
   protected boolean dragged(double x, double y) {
      if (this.held < 0.0) {
         return false;
      }

      double part = (y - this.held - this.top()) / Math.max(1, this.visible() - this.barHeight());
      this.scrollAt = Math.max(0.0, Math.min(1.0, part)) * this.most();
      this.scrollTo = (int)Math.round(this.scrollAt);
      this.move();
      return true;
   }

   @Override
   protected void released() {
      this.held = -1.0;
   }

   @Override
   public void tick() {
      this.ticks++;
      if (!this.listed && GpuInventory.get() != null) {
         this.refresh();
      } else if (this.tab == Tab.SYSTEM && !this.filtering && this.ticks % 20 == 0) {
         // Once a second: the hardware is asked in the background, and the GPU in use may start meanwhile.
         this.refresh();
      }
   }

   private static String version() {
      String version = com.wgaccel.platform.Platform.get().modVersion(com.wgaccel.WorldgenAccelerator.MOD_ID);
      return version == null ? "" : version;
   }

   /** The header's logo and title, with the version where there is room. */
   private int headerWidth(boolean version) {
      return 8 + 20 + 6 + this.font.width(this.title) + (version ? 6 + this.font.width(version()) : 0);
   }

   /** The usual background, darkened further so the text reads well over the world or the panorama; the cards and the header. */
   @Override
   protected void drawBackground(Canvas canvas) {
      canvas.fill(0, 0, this.width, this.height, 0xB0000000 | WgaTheme.BG & 0xFFFFFF);
      int left = this.wide() ? SIDEBAR + 6 : 4;
      if (this.wide()) {
         canvas.card(4, this.top() - 6, SIDEBAR, this.visible() + 10, 0);
      }

      canvas.card(left, this.top() - 6, this.width - left - 4, this.visible() + 10, 0);
      canvas.texture(LOGO, 8, 3, 20, 20, 20, 20);
      canvas.text(this.font, this.title, 34, 9, WgaTheme.GOLD_BRIGHT);
      int room = this.width - 16 - this.font.width("Changed (99)") - 10 - 4 - 50;
      if (this.headerWidth(true) + 12 < room - (this.wide() ? 100 : 0)) {
         canvas.text(this.font, version(), 34 + this.font.width(this.title) + 6, 9, GREY);
      }

      canvas.scissor(0, this.top(), this.width, this.clipBottom());
      int shift = this.top() - (int)Math.round(this.scrollAt);
      for (Box box : this.boxes) {
         canvas.card(box.x(), shift + box.y(), box.width(), box.height(), box.color(), WgaTheme.SURFACE);
      }

      for (Box link : this.links) {
         canvas.fill(link.x(), shift + link.y(), link.x() + link.width(), shift + link.y() + link.height(), link.color());
      }

      canvas.endScissor();
   }

   @Override
   protected void draw(Canvas canvas, int mouseX, int mouseY, float partialTick) {
      for (Text group : this.groups) {
         canvas.text(this.font, group.line(), group.x(), group.y(), group.color());
      }

      int top = this.top();
      int bottom = this.clipBottom();
      int shift = top - (int)Math.round(this.scrollAt);
      canvas.scissor(0, top, this.width, bottom);
      for (Text text : this.texts) {
         int y = shift + text.y();
         if (y + 10 > top && y < bottom) {
            canvas.text(this.font, text.line(), text.x(), y, text.color());
         }
      }

      for (Badge badge : this.badges) {
         int y = shift + badge.y();
         if (y + 12 > top && y - 2 < bottom) {
            canvas.badge(this.font, badge.text(), badge.x(), y, badge.color(), badge.bg());
         }
      }

      canvas.endScissor();
      int most = this.most();
      if (most > 0 && this.visible() > 0) {
         // The content fades out where more of it follows; a bar at the right to drag.
         int left = this.wide() ? SIDEBAR + 7 : 5;
         int clear = WgaTheme.PANEL & 0xFFFFFF;
         int full = WgaTheme.PANEL | 0xFF000000;
         if (this.scrollAt > 0.5) {
            canvas.fillGradientDown(left, top, this.barX() - 3, top + 10, full, clear);
         }

         if (this.scrollAt < most - 0.5) {
            canvas.fillGradientDown(left, bottom - 10, this.barX() - 3, bottom, clear, full);
         }

         int x = this.barX();
         int y = this.barY();
         boolean lit = this.held >= 0.0 || mouseX >= x - 2 && mouseX < x + SCROLL_BAR + 2 && mouseY >= top && mouseY < bottom;
         canvas.fill(x, top, x + SCROLL_BAR, bottom, WgaTheme.BG);
         canvas.fill(x, y, x + SCROLL_BAR, y + this.barHeight(), lit ? WgaTheme.GOLD_BRIGHT : WgaTheme.GOLD_DEEP);
      }

      // Gackle peeking/perching on a screen corner or card edge.
      this.gackle.ensureRolled(true, false);
      int gx;
      int gy;
      boolean flip;
      if (this.gackle.spot() == 0) {
         gx = this.width - 42;
         gy = this.height - 6;
         flip = false;
      } else if (this.gackle.spot() == 1) {
         gx = this.wide() ? 18 : 10;
         gy = this.clipBottom() + 4;
         flip = true;
      } else {
         gx = this.width - 42;
         gy = this.top() - 4;
         flip = false;
      }

      this.gackle.drawAt(canvas, this.font, gx, gy, flip, this.width, this.height);
   }

   @Override
   public void onClose() {
      this.minecraft.setScreen(this.parent);
   }
}
