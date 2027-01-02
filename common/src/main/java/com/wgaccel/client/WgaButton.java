package com.wgaccel.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;

/** The settings screen's buttons, in the mod's colours ({@link WgaTheme}): one class, drawn by what it is for. */
final class WgaButton extends CanvasButton {
   enum Style {
      /** Done, Defaults, More... */
      PLAIN,
      /** One of several choices side by side; the chosen one is lit. */
      PICK,
      /** A switch with ON, OFF or CHECK beside it. */
      SWITCH,
      /** A value that changes to the next one when pressed. */
      CYCLE,
      /** A page of the screen, in the list on the left. */
      PAGE,
      /** The same in a small window: in a row at the top. */
      TAB
   }

   private final Style style;
   boolean selected;
   /** SWITCH: on; CYCLE: the value is not OFF. */
   boolean on;
   /** PLAIN: a check mark before the text. */
   boolean checked;
   /** PAGE: optional count or short tag shown right-aligned. */
   String tag;
   int tagColor = WgaTheme.MUTED;
   int tagBg;

   WgaButton(Style style, int x, int y, int width, int height, Component message, OnPress press) {
      super(x, y, width, height, message, press, DEFAULT_NARRATION);
      this.style = style;
   }

   @Override
   protected void draw(Canvas canvas, int mouseX, int mouseY, float partialTick) {
      Font font = Minecraft.getInstance().font;
      int x = this.getX();
      int y = this.getY();
      int w = this.getWidth();
      int h = this.getHeight();
      boolean lit = this.active && this.isHoveredOrFocused();
      int middle = y + (h - 8) / 2;
      switch (this.style) {
         case SWITCH -> {
            String value = this.getMessage().getString();
            boolean check = value.equals("CHECK");
            int track = !this.active ? WgaTheme.SURFACE : check ? WgaTheme.mix(WgaTheme.BG, WgaTheme.WARN, 0.55) : this.on ? WgaTheme.mix(WgaTheme.BG, WgaTheme.JADE, 0.65) : WgaTheme.SURFACE;
            int top = y + (h - 12) / 2;
            canvas.fill(x + 1, top + 1, x + 25, top + 11, track);
            canvas.frame(x, top, 26, 12, lit ? WgaTheme.GOLD : this.on && this.active ? check ? WgaTheme.WARN : WgaTheme.JADE : WgaTheme.BORDER);
            int knob = this.on ? x + 14 : x + 2;
            canvas.fill(knob, top + 2, knob + 10, top + 10, this.active ? this.on ? WgaTheme.TEXT : WgaTheme.MUTED : WgaTheme.BORDER);
            canvas.text(font, value, x + 31, middle, !this.active ? dark() : check ? WgaTheme.WARN : this.on ? WgaTheme.JADE : WgaTheme.ERR);
         }
         case PAGE -> {
            if (this.selected || lit) {
               canvas.fill(x, y, x + w, y + h, this.selected ? WgaTheme.SURFACE : WgaTheme.faded(WgaTheme.SURFACE, 0.6));
            }

            if (this.selected) {
               canvas.fill(x, y, x + 2, y + h, WgaTheme.GOLD);
            }

            int rightRoom = 0;
            if (this.tag != null && !this.tag.isEmpty()) {
               if (this.tagBg != 0) {
                  int tw = font.width(this.tag) + 7;
                  rightRoom = tw + 4;
                  canvas.badge(font, this.tag, x + w - tw - 4, middle, this.tagColor, this.tagBg);
               } else {
                  int tw = font.width(this.tag);
                  rightRoom = tw + 6;
                  canvas.text(font, this.tag, x + w - tw - 6, middle, this.selected ? WgaTheme.GOLD : this.tagColor);
               }
            }

            canvas.text(font, cut(font, w - 12 - rightRoom), x + 8, middle, !this.active ? dark() : this.selected ? WgaTheme.GOLD_BRIGHT : lit ? WgaTheme.TEXT : WgaTheme.MUTED);
         }
         case TAB -> {
            canvas.fill(x, y, x + w, y + h, this.selected ? WgaTheme.SURFACE : WgaTheme.PANEL);
            canvas.fill(x, y + h - (this.selected ? 2 : 1), x + w, y + h, this.selected ? WgaTheme.GOLD : lit ? WgaTheme.GOLD_DEEP : WgaTheme.BORDER);
            this.middleText(canvas, font, middle - 1, !this.active ? dark() : this.selected ? WgaTheme.GOLD_BRIGHT : lit ? WgaTheme.TEXT : WgaTheme.MUTED);
         }
         default -> {
            boolean chosen = this.style == Style.PICK && this.selected;
            canvas.fill(x, y, x + w, y + h, chosen ? WgaTheme.GOLD : lit ? WgaTheme.mix(WgaTheme.SURFACE, WgaTheme.BORDER, 0.6) : WgaTheme.SURFACE);
            canvas.outline(x, y, w, h, chosen || lit ? WgaTheme.GOLD : WgaTheme.BORDER);
            int color = !this.active ? dark() : chosen ? WgaTheme.BG : this.style == Style.CYCLE ? this.on ? WgaTheme.JADE : WgaTheme.ERR : WgaTheme.TEXT;
            if (this.checked) {
               int text = font.width(this.getMessage());
               int from = x + (w - text - 11) / 2;
               canvas.check(from, middle, WgaTheme.OK);
               canvas.text(font, this.getMessage(), from + 11, middle, WgaTheme.OK);
            } else {
               this.middleText(canvas, font, middle, color, !chosen);
            }
         }
      }
   }

   private static int dark() {
      return WgaTheme.mix(WgaTheme.BORDER, WgaTheme.MUTED, 0.4);
   }

   private void middleText(Canvas canvas, Font font, int y, int color) {
      this.middleText(canvas, font, y, color, true);
   }

   private void middleText(Canvas canvas, Font font, int y, int color, boolean shadow) {
      canvas.centeredText(font, cut(font, this.getWidth() - 4), this.getX() + this.getWidth() / 2, y, color, shadow);
   }

   private String cut(Font font, int room) {
      String text = this.getMessage().getString();
      return font.width(text) <= room ? text : font.plainSubstrByWidth(text, Math.max(0, room - font.width("..."))) + "...";
   }
}
