package com.wgaccel.mixin.compat;

import com.farcr.nomansland.common.world.NoiseFieldFiller;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.wgaccel.Config;
import com.wgaccel.gen.FastCheck;
import java.util.BitSet;
import net.minecraft.util.Mth;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/**
 * No Man's Land 1.6.2's InterpolatedNoiseField.fill (its ore veins' three noise fields, every chunk) fills each run of
 * missing layers [start, end), then goes on from start + 1, still in the run: it fills [start + 1, end), [start + 2,
 * end) and so on, about n * n / 2 layers for n (30 of the veins' 37 ms a chunk in FreeTerraForged's 768-block world).
 * Its fillers are noises, the same value at the same place whatever the order, so filling each run once leaves the same
 * field (config {@code fastLayerPlacement}, the CPU fixes of other mods' features). No Man's Land 1.6.5 fixed this itself.
 *
 * retrieve interpolates the field at every block of a vein's columns, three fields a block (22% of the surface step in
 * FreeTerraForged with many biome mods): Mth.lerp3, two horizontal interpolations of a layer of cells and one between
 * them. A column's blocks between two layers share the horizontal ones, so each is worked out once per column here: the
 * same operations in the same order, the same doubles. Every 1024th value of a field is compared with the mod's.
 */
@Pseudo
@Mixin(targets = "com.farcr.nomansland.common.world.InterpolatedNoiseField")
public abstract class InterpolatedNoiseFieldMixin {
   @Unique
   private static final FastCheck wgaccel$CHECK = new FastCheck("fast No Man's Land vein noise", 1024);
   @Shadow
   @Final
   public int xzCellScale;
   @Shadow
   @Final
   public int xzCellMask;
   @Shadow
   @Final
   public int xzCellCount;
   @Shadow
   @Final
   public int xzCellStride;
   @Shadow
   @Final
   public int yCellMask;
   @Shadow
   @Final
   double invXZCellSize;
   @Shadow
   @Final
   double invYCellSize;
   @Shadow
   @Final
   public double[] field;
   /** The column in work (a field is made and read by one thread, for one chunk) and its layers worked out so far. */
   @Unique
   private int wgaccel$column = -1;
   @Unique
   private double[] wgaccel$layers;
   @Unique
   private int[] wgaccel$made;
   /** The column's mark in wgaccel$made: another column needs no clearing. */
   @Unique
   private int wgaccel$mark;
   @Unique
   private int wgaccel$turn;
   @Shadow
   @Final
   public int yCellScale;
   @Shadow
   @Final
   public int yCellCount;
   @Shadow
   @Final
   BitSet filledLayers;
   @Shadow
   @Final
   BitSet fillMask;

   @Shadow
   public abstract void fillInternal(int startCellY, int endCellY, int minX, int minY, int minZ, NoiseFieldFiller filler);

   @WrapMethod(method = "fill")
   private void wgaccel$fillOnce(int startY, int endY, int minX, int minY, int minZ, NoiseFieldFiller filler, Operation<Void> original) {
      this.wgaccel$column = -1;
      if (!Config.FAST_LAYER_PLACEMENT.getAsBoolean()) {
         original.call(startY, endY, minX, minY, minZ, filler);
         return;
      }

      this.fillMask.clear();
      this.fillMask.set(Math.max(0, startY >> this.yCellScale), Math.min(this.yCellCount - 1, endY >> this.yCellScale) + 1);
      this.fillMask.andNot(this.filledLayers);
      for (int start = this.fillMask.nextSetBit(0); start >= 0; ) {
         int end = this.fillMask.nextClearBit(start);
         this.fillInternal(start, end - 1, minX, minY, minZ, filler);
         start = this.fillMask.nextSetBit(end);
      }

      this.filledLayers.or(this.fillMask);
   }

   @WrapMethod(method = "retrieve")
   private double wgaccel$byLayer(int x, int y, int z, Operation<Double> original) {
      if (!wgaccel$CHECK.on() || !Config.FAST_LAYER_PLACEMENT.getAsBoolean()) {
         return original.call(x, y, z);
      }

      int column = z << 16 | x;
      if (column != this.wgaccel$column) {
         if (this.wgaccel$layers == null) {
            this.wgaccel$layers = new double[this.yCellCount];
            this.wgaccel$made = new int[this.yCellCount];
         }

         this.wgaccel$column = column;
         this.wgaccel$mark++;
      }

      int cell = y >> this.yCellScale;
      int local = y & this.yCellMask;
      double low = this.wgaccel$layer(cell, x, z);
      double value = Mth.lerp(local * this.invYCellSize, low, local == 0 ? low : this.wgaccel$layer(cell + 1, x, z));
      if ((++this.wgaccel$turn & 1023) == 0) {
         double real = original.call(x, y, z);
         wgaccel$CHECK.same(Double.doubleToRawLongBits(value) == Double.doubleToRawLongBits(real), true, y);
         return real;
      }

      return value;
   }

   /** The field's layer of cells at this column: Mth.lerp3's horizontal half. */
   @Unique
   private double wgaccel$layer(int cell, int x, int z) {
      if (this.wgaccel$made[cell] == this.wgaccel$mark) {
         return this.wgaccel$layers[cell];
      }

      int localX = x & this.xzCellMask;
      int localZ = z & this.xzCellMask;
      int nextX = localX == 0 ? 0 : 1;
      int nextZ = localZ == 0 ? 0 : this.xzCellCount;
      int at = (x >> this.xzCellScale) + (z >> this.xzCellScale) * this.xzCellCount + cell * this.xzCellStride;
      double value = Mth.lerp2(localX * this.invXZCellSize, localZ * this.invXZCellSize, this.field[at], this.field[at + nextX], this.field[at + nextZ],
         this.field[at + nextX + nextZ]);
      this.wgaccel$layers[cell] = value;
      this.wgaccel$made[cell] = this.wgaccel$mark;
      return value;
   }
}
