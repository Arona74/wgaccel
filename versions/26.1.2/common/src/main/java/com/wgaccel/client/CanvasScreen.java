package com.wgaccel.client;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** A screen that draws on a {@link Canvas}, after the usual background and widgets. */
public abstract class CanvasScreen extends Screen {
   /** In the scrolled part, in the order added. */
   protected final java.util.List<AbstractWidget> scrolled = new java.util.ArrayList<>();

   protected CanvasScreen(Component title) {
      super(title);
   }

   @Override
   public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
      super.extractBackground(graphics, mouseX, mouseY, partialTick);
      this.drawBackground(new Canvas(graphics));
   }

   @Override
   public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
      Canvas canvas = new Canvas(graphics);
      this.beforeWidgets(canvas);
      super.extractRenderState(graphics, mouseX, mouseY, partialTick);
      graphics.enableScissor(0, this.clipTop(), this.width, this.clipBottom());
      for (AbstractWidget widget : this.scrolled) {
         if (widget.getY() < this.clipBottom() && widget.getY() + widget.getHeight() > this.clipTop()) {
            widget.extractRenderState(graphics, mouseX, mouseY, partialTick);
         }
      }

      graphics.disableScissor();
      this.draw(canvas, mouseX, mouseY, partialTick);
   }

   @Override
   public boolean mouseClicked(net.minecraft.client.input.MouseButtonEvent event, boolean doubled) {
      if (event.button() == 0 && this.pressed(event.x(), event.y())) {
         return true;
      }

      this.showScrolled(event.y() >= this.clipTop() && event.y() < this.clipBottom());
      try {
         return super.mouseClicked(event, doubled);
      } finally {
         this.showScrolled(true);
      }
   }

   @Override
   public boolean mouseDragged(net.minecraft.client.input.MouseButtonEvent event, double dragX, double dragY) {
      return event.button() == 0 && this.dragged(event.x(), event.y()) || super.mouseDragged(event, dragX, dragY);
   }

   @Override
   public boolean mouseReleased(net.minecraft.client.input.MouseButtonEvent event) {
      if (event.button() == 0) {
         this.released();
      }

      return super.mouseReleased(event);
   }

   /** For one click: the scrolled widgets out of reach where they are clipped. */
   private void showScrolled(boolean shown) {
      for (AbstractWidget widget : this.scrolled) {
         widget.visible = shown;
      }
   }

   /** A widget of the scrolled part: drawn and clicked only between {@link #clipTop} and {@link #clipBottom}. */
   protected void addScrolled(AbstractWidget widget) {
      this.addWidget(widget);
      this.scrolled.add(widget);
   }

   protected void removeScrolled() {
      for (AbstractWidget widget : this.scrolled) {
         this.removeWidget(widget);
      }

      this.scrolled.clear();
   }

   protected int clipTop() {
      return 0;
   }

   protected int clipBottom() {
      return this.height;
   }

   /** Before the widgets are drawn: the moment to move them. */
   protected void beforeWidgets(Canvas canvas) {
   }

   /** The left button pressed here; true: taken (a drag starts), the widgets do not get it. */
   protected boolean pressed(double x, double y) {
      return false;
   }

   /** The mouse moved with the left button down; true: taken. */
   protected boolean dragged(double x, double y) {
      return false;
   }

   protected void released() {
   }

   /** Over the usual background, under the widgets. */
   protected void drawBackground(Canvas canvas) {
   }

   /** Over the widgets. */
   protected void draw(Canvas canvas, int mouseX, int mouseY, float partialTick) {
   }
}
