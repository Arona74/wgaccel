package com.wgaccel.ftf;

import com.wgaccel.WorldgenAccelerator;
import com.wgaccel.gen.LodBuilder;
import etcodehome.freeterraforged.world.worldgen.FTFRandomState;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * FreeTerraForged's glaciers (1.0.0090 and later) in the LOD columns: the land's top is ice only once its generator's surface
 * step is over (glacier.GlacierBlocks), which a stand-in does not have. Its own method is run on the stand-in's chunk (it
 * only writes the ice columns, whole) and those columns are read back. Only for stand-ins with FreeTerraForged's filtered
 * cells: the fast ones ({@link FtfLodCells}) have the land without glaciers, as they have it without erosion.
 */
public final class FtfLodIce {
   public static final LongAdder COLUMNS = new LongAdder();
   private static volatile boolean broken;
   private static volatile Method surface;
   private static volatile Method ice;

   private final ChunkAccess chunk;
   private final GeneratorContext context;

   private FtfLodIce(ChunkAccess chunk, GeneratorContext context) {
      this.chunk = chunk;
      this.context = context;
   }

   /** Lays the glaciers' ice into the stand-in's chunk; null when there is none in it (or no such FreeTerraForged). */
   public static FtfLodIce lay(RandomState random, ChunkAccess chunk) {
      if (!FtfVersion.GLACIERS || broken || chunk == null || !((Object)random instanceof FTFRandomState ftf) || !ftf.isTerraForged()) {
         return null;
      }

      GeneratorContext context = ftf.generatorContext();
      if (context == null) {
         return null;
      }

      try {
         if (ice == null) {
            ClassLoader loader = FTFRandomState.class.getClassLoader();
            String glacier = "etcodehome.freeterraforged.world.worldgen.glacier.";
            surface = Class.forName(glacier + "GlacierBlocks", false, loader).getMethod("surface", ChunkAccess.class, GeneratorContext.class);
            ice = Class.forName(glacier + "Tiles", false, loader).getMethod("ice", GeneratorContext.class, int.class, int.class);
         }

         FtfLodIce made = new FtfLodIce(chunk, context);
         int minX = chunk.getPos().getMinBlockX();
         int minZ = chunk.getPos().getMinBlockZ();
         boolean any = false;
         for (int i = 0; i < 256 && !any; i++) {
            any = made.iced(minX + (i & 15), minZ + (i >> 4));
         }

         if (!any) {
            return null;
         }

         surface.invoke(null, chunk, context);
         return made;
      } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
         off(failure);
         return null;
      }
   }

   private boolean iced(int x, int z) throws ReflectiveOperationException {
      return (Float)ice.invoke(null, this.context, x, z) > 0.0F;
   }

   /** Column c as the glacier leaves it (last of all: FreeTerraForged lays its ice again over what the features put there). */
   public void column(LodBuilder.Column c) {
      if (broken || c.layers == null) {
         return;
      }

      try {
         if (!this.iced(c.x, c.z)) {
            return;
         }
      } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
         off(failure);
         return;
      }

      BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
      int y = this.chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, c.x & 15, c.z & 15);
      BlockState state = this.chunk.getBlockState(at.set(c.x, y, c.z));
      if (state.isAir()) {
         return;
      }

      int snow = 0;
      if (state.is(Blocks.SNOW)) {
         snow = state.getValue(SnowLayerBlock.LAYERS);
         state = this.chunk.getBlockState(at.set(c.x, --y, c.z));
      }

      int top = y;
      BlockState shown = state;
      while (!state.getFluidState().isEmpty()) {
         state = this.chunk.getBlockState(at.set(c.x, --y, c.z));
      }

      for (int k = 0; k < c.layers.length; k++) {
         BlockState block = this.chunk.getBlockState(at.set(c.x, y - k, c.z));
         c.layers[k] = block.isAir() || !block.getFluidState().isEmpty() ? c.below : block;
      }

      c.ground = y;
      c.surface = top;
      c.groundTop = c.layers[0];
      c.top = top == y ? c.layers[0] : shown;
      c.snow = top == y ? snow : 0;
      c.ice = false;
      COLUMNS.increment();
   }

   private static void off(Throwable failure) {
      if (com.wgaccel.util.Interrupts.only(failure)) {
         return;
      }

      broken = true;
      WorldgenAccelerator.LOG.warn("WGA LOD columns: FreeTerraForged's glaciers could not be laid (LODs without their ice): {}", failure.toString());
   }
}
