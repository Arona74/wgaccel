package com.wgaccel.ftf;

import com.wgaccel.Config;
import com.wgaccel.WorldgenAccelerator;
import com.wgaccel.gen.TileNoise;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import java.lang.reflect.Field;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;

/**
 * FreeTerraForged's climate noises on the GPU (config ftfClimateGpu, with the raw chunk blocks' GPU populators). For
 * every column ClimateModule.apply warps the column ({@code x + warpX(x, z) * warpStrength}), scales it by the biome
 * frequency and samples four noises there: the macro biome, moisture, temperature and erosion, each with two
 * warpPerlin layers (about 2.7% of all CPU in a 14 Dec 2026 profile, r1000). Each is written as one tree of
 * FreeTerraForged's own nodes, Warp(Frequency(noise, biomeFreq), DomainWarp(warpX, warpZ, warpStrength)), the same
 * float operations at the raw column, and made with the block's populators at every column ({@link
 * com.wgaccel.gpu.TileNoiseGpu}). In the real pass, ClimateModule's own call for the column being made (not its edge
 * call at shifted coordinates, nor anyone else's) takes the four values; every 64th column is worked out by
 * FreeTerraForged too and compared bit for bit, and a difference turns this off.
 * <p>
 * From FreeTerraForged 1.0.0079 the first noise is the weirdness variant (no macro biome, no biome regions and no edge
 * call): the warps are only there for the four noises, so a column that has those from the GPU skips the warps too.
 * <p>
 * From FreeTerraForged 1.0.0083 the column is warped twice, by a wide noise and a fine one ({@link ClimateWarp}), and the fine
 * one also moves the climate a little at biome edges: it stays FreeTerraForged's own call, only the wide one is skipped (with
 * a warp scale of 38 or less both are one noise, and nothing is skipped).
 */
public final class FtfClimateGpu {
   private static final int CHECK_EVERY = 64;

   /**
    * 1.0.0083's warp of the column: x + warpX * strength + fineX * fineStrength, added in that order. A node of ours for
    * {@link com.wgaccel.gpu.NoiseCodegen} only (it reads records by their components' names).
    */
   record ClimateWarp(Noise input, Noise warpX, Noise warpZ, float strength, Noise fineX, Noise fineZ, float fineStrength) {
   }

   private static final class State {
      Object module;
      Noise[] noises;
      final float[] values = new float[4];
      boolean have;
      boolean checking;
      int checked;
      long columns;
      int used;
   }

   private static final ThreadLocal<State> STATE = ThreadLocal.withInitial(State::new);
   /**
    * Per ClimateModule: its four noises (macro biome or weirdness variant, moisture, temperature, erosion or null), then its two
    * warps where nothing else uses them (else null), once its rows are on the GPU.
    */
   private static final Map<Object, Noise[]> NOISES = Collections.synchronizedMap(new IdentityHashMap<>());
   private static volatile Object lastModule;
   private static volatile Noise[] lastNoises;
   /** Made while a program is built: the module's noises, until {@link #ready}. */
   private static final Map<Object, Noise[]> PENDING = Collections.synchronizedMap(new IdentityHashMap<>());
   private static final LongAdder USED = new LongAdder();
   private static final LongAdder CHECKED = new LongAdder();
   private static volatile boolean off;
   private static volatile String why = "";

   private FtfClimateGpu() {
   }

   public static boolean on() {
      return !off && Config.FTF_CLIMATE_GPU.getAsBoolean() && TileNoise.on();
   }

   /** The module's four rows for the GPU (erosion a constant 0 where the module has none: then it stays the CPU's). */
   public static Object[] rows(Object module) throws ReflectiveOperationException {
      float biomeFreq = field(module, "biomeFreq").getFloat(module);
      // 1.0.0083 and later: two warps, the fine one only where the wide one's scale is over 38 blocks.
      boolean split = noise(module, "fineWarpX") != null;
      boolean fine = split && flag(module, "separateFineWarp");
      float warpStrength = field(module, split ? "macroWarpStrength" : "warpStrength").getFloat(module);
      Noise warpX = (Noise)field(module, "warpX").get(module);
      Noise warpZ = (Noise)field(module, "warpZ").get(module);
      Noise variant = noise(module, "weirdnessVariant");
      Noise erosion = noise(module, "erosion");
      // Whether the (wide) warps only move the point the four noises are asked at.
      boolean onlyWarps = variant != null && erosion != null && (!split || fine);
      Noise[] noises = {variant != null ? variant : (Noise)field(module, "macroBiomeNoise").get(module), (Noise)field(module, "moisture").get(module),
         (Noise)field(module, "temperature").get(module), erosion, onlyWarps ? warpX : null, onlyWarps ? warpZ : null};
      // DomainWarp's own constructor with the warps as they are (Domains.domain would map them to -0.5..0.5 first).
      Class<?> type = Class.forName("etcodehome.freeterraforged.world.worldgen.noise.domain.DomainWarp");
      java.lang.reflect.Constructor<?> make = type.getDeclaredConstructor(Noise.class, Noise.class, Noise.class, Noise.class, Noise.class);
      make.setAccessible(true);
      Object domain = make.newInstance(warpX, warpZ, warpX, warpZ, Noises.constant(warpStrength));
      // 1.0.0052's equator and radial bands are sampled at the column itself (x * biomeFreq), without the biome warp.
      boolean[] unwarped = {false, flag(module, "moistureUnwarped"), flag(module, "temperatureUnwarped"), flag(module, "erosionUnwarped")};
      Object[] rows = new Object[4];
      for (int k = 0; k < 4; k++) {
         if (noises[k] == null) {
            rows[k] = Noises.zero();
            continue;
         }

         Noise scaled = Noises.frequency(noises[k], biomeFreq, biomeFreq);
         rows[k] = unwarped[k] ? scaled
            : fine ? new ClimateWarp(scaled, warpX, warpZ, warpStrength, noise(module, "fineWarpX"), noise(module, "fineWarpZ"), field(module, "fineWarpStrength").getFloat(module))
            : Noises.warp(scaled, (etcodehome.freeterraforged.world.worldgen.noise.domain.Domain)domain);
      }

      PENDING.put(module, noises);
      return rows;
   }

   /** The module's rows are in a program now. */
   public static void ready(Object module) {
      Noise[] noises = PENDING.remove(module);
      if (noises != null) {
         NOISES.put(module, noises);
      }
   }

   private static boolean flag(Object module, String name) throws IllegalAccessException {
      try {
         return field(module, name).getBoolean(module);
      } catch (NoSuchFieldException older) {
         return false;
      }
   }

   /** The module's noise of this name; null in the versions without it. */
   private static Noise noise(Object module, String name) throws IllegalAccessException {
      try {
         return (Noise)field(module, name).get(module);
      } catch (NoSuchFieldException otherVersion) {
         return null;
      }
   }

   /**
    * ClimateModule.apply starts at (x, z) (sampling the climate or not): its four values from the GPU when this is the
    * block column being made.
    */
   public static void enter(Object module, float x, float z, boolean sampleClimate) {
      State state = STATE.get();
      state.have = false;
      state.checking = false;
      if (!sampleClimate || off) {
         return;
      }

      Noise[] noises = noises(module);
      if (noises == null || !on() || !TileNoise.climate(x, z, state.values)) {
         return;
      }

      state.module = module;
      state.noises = noises;
      if (++state.columns % CHECK_EVERY == 0) {
         state.checking = true;
         state.checked = 0;
      } else {
         state.have = true;
      }
   }

   /** One of ClimateModule.apply's Noise.compute calls. */
   public static float compute(Object module, Noise noise, float x, float z, int seed) {
      State state = STATE.get();
      if (!(state.have || state.checking) || state.module != module || seed != 0) {
         return noise.compute(x, z, seed);
      }

      Noise[] noises = state.noises;
      int k = noise == noises[0] ? 0 : noise == noises[1] ? 1 : noise == noises[2] ? 2 : noise == noises[3] ? 3 : -1;
      if (k < 0) {
         if (state.have && (noise == noises[4] || noise == noises[5])) {
            // Only moves the point the four noises are asked at, and those come from the GPU.
            return 0.0F;
         }

         return noise.compute(x, z, seed);
      }

      if (state.have) {
         if (++state.used >= 4096) {
            USED.add(state.used);
            state.used = 0;
         }

         return state.values[k];
      }

      float own = noise.compute(x, z, seed);
      if (Float.floatToRawIntBits(own) != Float.floatToRawIntBits(state.values[k])) {
         turnOff(String.format(Locale.ROOT, "%s at (%s, %s): FreeTerraForged %s, GPU %s", new String[]{"weirdness variant (macro biome before 1.0.0079)", "moisture", "temperature", "erosion"}[k],
            x, z, own, state.values[k]));
         state.checking = false;
      } else if (++state.checked == (noises[3] == null ? 3 : 4)) {
         CHECKED.increment();
      }

      return own;
   }

   private static Noise[] noises(Object module) {
      if (module == lastModule) {
         return lastNoises;
      }

      Noise[] noises = NOISES.get(module);
      if (noises != null) {
         lastNoises = noises;
         lastModule = module;
      }

      return noises;
   }

   public static String summary() {
      if (USED.sum() == 0L && CHECKED.sum() == 0L && !off) {
         return "";
      }

      return String.format(Locale.ROOT, "; climate from the GPU: about %,d noise values, %,d columns checked%s", USED.sum(), CHECKED.sum(),
         off ? " (off: " + why + ")" : "");
   }

   public static void clearWorld() {
      NOISES.clear();
      PENDING.clear();
      lastModule = null;
      lastNoises = null;
   }

   private static void turnOff(String reason) {
      if (!off) {
         off = true;
         why = reason;
         WorldgenAccelerator.LOG.warn("WGA GPU climate off, FreeTerraForged's climate on the CPU again: {}", reason);
      }
   }

   private static Field field(Object target, String name) throws NoSuchFieldException {
      Field field = target.getClass().getDeclaredField(name);
      field.setAccessible(true);
      return field;
   }
}
