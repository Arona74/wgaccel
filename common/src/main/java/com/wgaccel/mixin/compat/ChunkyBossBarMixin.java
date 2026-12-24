package com.wgaccel.mixin.compat;

import com.wgaccel.gen.ChunkyRate;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/**
 * Chunks per second at the end of Chunky's progress bar title ("minecraft:overworld | 12.34% | 0:01:23 | 123.4 chunks/s").
 * The title's format string is the same in Chunky 1.4.23 to 1.5.66 on both loaders; another one leaves the bar as it is.
 */
@Pseudo
@Mixin(targets = "org.popcraft.chunky.listeners.bossbar.BossBarTaskUpdateListener", remap = false)
public abstract class ChunkyBossBarMixin {
   @ModifyConstant(method = "accept(Lorg/popcraft/chunky/event/task/GenerationTaskUpdateEvent;)V",
      constant = @Constant(stringValue = "%s | %s%% | %s:%s:%s"), remap = false, require = 0)
   private String wgaccel$chunksPerSecond(String format, @Coerce Object event) {
      return format + ChunkyRate.suffix(event);
   }
}
