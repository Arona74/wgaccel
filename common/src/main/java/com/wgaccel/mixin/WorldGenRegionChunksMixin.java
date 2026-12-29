package com.wgaccel.mixin;

import com.wgaccel.gen.RegionChunks;
import com.wgaccel.gen.RegionExtras;
import com.wgaccel.gen.RegionHeights;
import com.wgaccel.gen.RegionSections;
import com.wgaccel.platform.Mc;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.status.ChunkStep;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The features step's region chunks kept once found ({@link RegionChunks}). The region's block reads, writes and
 * heights reach getChunk(x, z, status, load) through LevelReader's default getChunk(x, z, status): this overrides that
 * one, so no allocation per call (it was a @WrapMethod on the four-argument one, whose every call to the game's lookup
 * boxed its arguments into an Object[]: 13% of Lithos's time, 28 Oct 2026 profile). Direct four-argument callers go the
 * game's way. Each lookup is still a few field reads, billions of times (8% of all CPU samples in a Conquest profile,
 * 28 Oct 2026), so the region decides once whether it keeps chunks (a features region), compares every 256th lookup by
 * its own counter, and hands the last chunk that can no longer change out of two fields before the table.
 *
 * <p>Priority 900: Mixin lets another mod inject into a method this one merged (the getHeight overwrite) only when that
 * mod's priority is higher. Exotic Worlds 1.5.5 wraps the chunk's getHeight call in it (priority 1000); at an equal
 * priority its mixin failed on every chunk and world creation hung (30 Nov 2026).
 */
@Mixin(value = WorldGenRegion.class, priority = 900)
public abstract class WorldGenRegionChunksMixin implements RegionExtras {
   @Shadow
   @Final
   private ChunkStep generatingStep;
   @Shadow
   @Final
   private ChunkAccess center;
   @Unique
   private RegionChunks.Entry[] wgaccel$chunks;
   @Unique
   private RegionHeights.Table wgaccel$heights;
   @Unique
   private Object wgaccel$extra;
   /** A features region (set as the region is made): only those keep chunks and heights. */
   @Unique
   private boolean wgaccel$features;
   /** Lookups and height reads so far, to compare every 256th. */
   @Unique
   private int wgaccel$calls;
   @Unique
   private int wgaccel$heightCalls;
   /** The last kept chunk that can no longer change, and its position. */
   @Unique
   private ChunkAccess wgaccel$last;
   @Unique
   private int wgaccel$lastX;
   @Unique
   private int wgaccel$lastZ;
   /** fastRegionSections: the centre chunk's sections (null when off), its position, the section index of y = 0. */
   @Unique
   private LevelChunkSection[] wgaccel$sections;
   @Unique
   private int wgaccel$centerX;
   @Unique
   private int wgaccel$centerZ;
   @Unique
   private int wgaccel$sectionOffset;
   /** Section reads so far, to compare every 256th. */
   @Unique
   private int wgaccel$sectionReads;

   /** The centre's rocks are written straight into its sections (0: not looked yet whether they can be, 1: yes, 2: no). */
   @Unique
   private int wgaccel$rocks;
   @Unique
   private int wgaccel$rockWrites;

   /** One rock for another in the centre chunk ({@link com.wgaccel.gen.RockWrites}). */
   @Inject(method = "setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)Z", at = @At("HEAD"), cancellable = true, require = 0)
   private void wgaccel$rock(BlockPos pos, BlockState state, int flags, int limit, CallbackInfoReturnable<Boolean> info) {
      LevelChunkSection[] sections = this.wgaccel$sections;
      if (sections == null || this.wgaccel$rocks == 2 || pos.getX() >> 4 != this.wgaccel$centerX || pos.getZ() >> 4 != this.wgaccel$centerZ) {
         return;
      }

      if (this.wgaccel$rocks == 0) {
         this.wgaccel$rocks = com.wgaccel.gen.DirectReads.of(this) && com.wgaccel.gen.RockWrites.on() && com.wgaccel.gen.RockWrites.ready(this.center) ? 1 : 2;
         if (this.wgaccel$rocks == 2) {
            return;
         }
      }

      if (com.wgaccel.gen.RockWrites.write((WorldGenRegion)(Object)this, this.center, sections, (pos.getY() >> 4) + this.wgaccel$sectionOffset, pos, state,
         this.wgaccel$rockWrites)) {
         this.wgaccel$rockWrites++;
         info.setReturnValue(true);
      }
   }

   @Override
   public Object wgaccel$extra() {
      return this.wgaccel$extra;
   }

   @Override
   public void wgaccel$extra(Object extra) {
      this.wgaccel$extra = extra;
   }

   @Inject(method = "<init>", at = @At("TAIL"), require = 0)
   private void wgaccel$made(CallbackInfo info) {
      if (this.generatingStep.targetStatus() == ChunkStatus.FEATURES) {
         this.wgaccel$features = true;
         if (RegionSections.on() && RegionSections.fits(this.center)) {
            ChunkPos pos = this.center.getPos();
            this.wgaccel$centerX = Mc.x(pos);
            this.wgaccel$centerZ = Mc.z(pos);
            this.wgaccel$sectionOffset = this.center.getSectionIndex(0);
            this.wgaccel$sections = this.center.getSections();
         }

         Mc.featuresStart((WorldGenRegion)(Object)this);
      }
   }

   @Shadow
   public abstract ChunkAccess getChunk(int x, int z, ChunkStatus status, boolean load);

   public ChunkAccess getChunk(int x, int z, ChunkStatus status) {
      return this.wgaccel$chunk(x, z, status);
   }

   /**
    * The same from getChunk(x, z) (every block read and write), for Fabric on 1.21.1: there the game runs with
    * intermediary names, and the plain method above (not remapped: it is no injector) does not override LevelReader's,
    * so the region's lookups all went the game's way (7 Nov 2026 WWOO profile: WorldGenRegion.getChunk with C2ME's
    * holder lookups, 8% of all CPU). A redirect's target is remapped; on 26.1.2 and NeoForge both lead here.
    */
   @org.spongepowered.asm.mixin.injection.Redirect(method = "getChunk(II)Lnet/minecraft/world/level/chunk/ChunkAccess;", at = @At(value = "INVOKE",
      target = "Lnet/minecraft/server/level/WorldGenRegion;getChunk(IILnet/minecraft/world/level/chunk/status/ChunkStatus;)Lnet/minecraft/world/level/chunk/ChunkAccess;"),
      require = 0)
   private ChunkAccess wgaccel$chunkOf(WorldGenRegion self, int x, int z, ChunkStatus status) {
      return this.wgaccel$chunk(x, z, status);
   }

   @Unique
   private ChunkAccess wgaccel$chunk(int x, int z, ChunkStatus status) {
      if (!this.wgaccel$features || status != ChunkStatus.EMPTY || !RegionChunks.on()) {
         return this.getChunk(x, z, status, true);
      }

      boolean compared = (++this.wgaccel$calls & 255) == 0;
      if (x == this.wgaccel$centerX && z == this.wgaccel$centerZ && this.wgaccel$sections != null) {
         // The region's own chunk: its step is generating it, so it cannot be finished or swapped meanwhile.
         return compared ? RegionChunks.verify(this.center, this.getChunk(x, z, status, true), x, z, this) : this.center;
      }

      ChunkAccess last = this.wgaccel$last;
      if (last != null && x == this.wgaccel$lastX && z == this.wgaccel$lastZ) {
         return compared ? RegionChunks.verify(last, this.getChunk(x, z, status, true), x, z, this) : last;
      }

      RegionChunks.Entry[] table = this.wgaccel$chunks;
      if (table == null) {
         table = this.wgaccel$chunks = RegionChunks.table();
      }

      RegionChunks.Entry entry = RegionChunks.kept(table, x, z);
      if (entry != null) {
         if (entry.stable()) {
            this.wgaccel$last = entry.chunk();
            this.wgaccel$lastX = x;
            this.wgaccel$lastZ = z;
         }

         return compared ? RegionChunks.verify(entry.chunk(), this.getChunk(x, z, status, true), x, z, this) : entry.chunk();
      }

      return RegionChunks.keep(table, x, z, this.getChunk(x, z, status, true));
   }

   /** fastRegionSections: a block of the centre chunk read from its sections (ProtoChunk.getBlockState's answer). */
   @org.spongepowered.asm.mixin.injection.Redirect(method = "getBlockState", at = @At(value = "INVOKE",
      target = "Lnet/minecraft/world/level/chunk/ChunkAccess;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"),
      require = 0)
   private BlockState wgaccel$blockOf(ChunkAccess chunk, BlockPos pos) {
      LevelChunkSection[] sections = this.wgaccel$sections;
      if (chunk != this.center || sections == null || RegionSections.off()) {
         return chunk.getBlockState(pos);
      }

      BlockState state = RegionSections.block(sections, (pos.getY() >> 4) + this.wgaccel$sectionOffset, pos);
      return (++this.wgaccel$sectionReads & 255) == 0 ? RegionSections.verify(state, chunk.getBlockState(pos), pos) : state;
   }

   /** fastRegionSections: a fluid of the centre chunk read from its sections (ProtoChunk.getFluidState's answer). */
   @org.spongepowered.asm.mixin.injection.Redirect(method = "getFluidState", at = @At(value = "INVOKE",
      target = "Lnet/minecraft/world/level/chunk/ChunkAccess;getFluidState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/material/FluidState;"),
      require = 0)
   private FluidState wgaccel$fluidOf(ChunkAccess chunk, BlockPos pos) {
      LevelChunkSection[] sections = this.wgaccel$sections;
      if (chunk != this.center || sections == null || RegionSections.off()) {
         return chunk.getFluidState(pos);
      }

      FluidState state = RegionSections.fluid(sections, (pos.getY() >> 4) + this.wgaccel$sectionOffset, pos);
      return (++this.wgaccel$sectionReads & 255) == 0 ? RegionSections.verify(state, chunk.getFluidState(pos), pos) : state;
   }

   /**
    * The features step's worldgen heights kept once read ({@link RegionHeights}), then the region's own answer as in
    * Minecraft (the chunk's height + 1). An overwrite: until 0.61.7 a cancellable inject at its head, which made a
    * CallbackInfoReturnable and boxed the height at every call (1 Nov 2026 Conquest profile: getHeight 5% of all samples,
    * most of it that); a redirect of the chunk's height in it still looked the chunk up first (as costly). No other mod
    * of the Conquest or FreeTerraForged packs changes this method.
    *
    * @author wgaccel
    * @reason kept heights without an object per call
    */
   @Overwrite
   public int getHeight(Heightmap.Types type, int x, int z) {
      RegionHeights.Table table = this.wgaccel$heights;
      if (table == null && this.wgaccel$features && RegionHeights.on()) {
         ChunkPos pos = this.center.getPos();
         table = this.wgaccel$heights = RegionHeights.table(Mc.x(pos), Mc.z(pos), this.generatingStep.directDependencies().size() - 1);
      }

      int[] heights = table == null || RegionHeights.off() ? null : RegionHeights.heights(table, type, x, z);
      int i = heights == null ? -1 : RegionHeights.index(x, z);
      int kept = i < 0 ? 0 : heights[i];
      if (i >= 0 && RegionHeights.known(kept) && (++this.wgaccel$heightCalls & 255) != 0) {
         return kept;
      }

      int real = ((WorldGenRegion)(Object)this).getChunk(SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(z)).getHeight(type, x & 15, z & 15) + 1;
      if (i >= 0) {
         if (RegionHeights.known(kept)) {
            return RegionHeights.verify(kept, real, type, x, z);
         }

         heights[i] = real;
      }

      return real;
   }
}
