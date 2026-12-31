package com.wgaccel.cudacheck;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The programs {@link SurfaceProbe} compiles, from a folder with surface-old.cu and surface-new.cu (the surface program before
 * and after its equal rules were merged), new.cu (tile noise) and fill.cu: the surface whole, each kernel alone with only what
 * it needs, and copies with one part made trivial or compiled another way, to see which part takes the driver's time.
 */
public final class SurfaceProbeData {
   private static final Pattern NAME = Pattern.compile("\\b[A-Za-z_]\\w*\\b");
   private static final Pattern DECLARED = Pattern.compile("^(?:extern \"C\" __global__|__device__)[^({=\\[]*?\\b(\\w+)\\s*[(\\[=]");

   private SurfaceProbeData() {
   }

   public static void main(String[] args) throws Exception {
      Path in = Path.of(args[0]);
      Path out = Files.createDirectories(Path.of(args[1]));
      String source = read(in, "surface-new");
      Map<String, String> programs = new LinkedHashMap<>();
      programs.put("old", read(in, "surface-old"));
      programs.put("new", source);
      programs.put("nocheck", only(source, "surfacePrepass", "surfacePrepassWarp", "surfaceBlocks"));
      programs.put("prepass", only(source, "surfacePrepass"));
      programs.put("warp", only(source, "surfacePrepassWarp"));
      String blocks = only(source, "surfaceBlocks");
      programs.put("blocks", blocks);
      programs.put("norules", only(replaced(source, "int r = r\\d+\\(c\\);", "int r = c.biome + c.cold;"), "surfaceBlocks"));
      programs.put("noconditions", bodies(blocks, "q\\d+", name -> "{\n    return c.x == " + name.substring(1) + ";\n}\n"));
      programs.put("nonoise", bodies(blocks, "mc_normal", name -> "{\n    return D[0] * x + P[0] * y + z;\n}\n"));
      programs.put("nodensity", bodies(blocks, "f\\d+", name -> "{\n    return c.x * 0.5 + " + name.substring(1) + ".0;\n}\n"));
      programs.put("noisecalls", replaced(blocks, "(?m)^__device__ double (mc_normal|mc_perlin|mc_improved)\\(", "__device__ __noinline__ double $1("));
      programs.put("helpercalls", replaced(blocks, "(?m)^__device__ (?!__)([^(=\\[;]+\\()", "__device__ __noinline__ $1"));
      programs.put("rulesfree", replaced(blocks, "(?m)^__device__ __noinline__ ((?:int|bool) [rq]\\d+\\()", "__device__ $1"));
      programs.put("tile", read(in, "new"));
      programs.put("fill", read(in, "fill"));
      for (Map.Entry<String, String> program : programs.entrySet()) {
         String text = CompileProbeData.translate(program.getValue());
         // OpenCL C 1.2 has no ctz: AMD's compiler refuses it there.
         text = text.replace("(int)ctz((uint)(x))", "(int)popcount(((uint)(x) & (0u - (uint)(x))) - 1u)");
         Files.writeString(out.resolve(program.getKey() + ".cl"), text);
         System.out.printf("%-14s %d functions and tables, %d characters%n", program.getKey(), items(program.getValue()).stream().filter(item -> name(item) != null).count(),
            program.getValue().length());
      }
   }

   private static String read(Path folder, String name) throws Exception {
      return Files.readString(folder.resolve(name + ".cu")).replace("\r\n", "\n");
   }

   private static String replaced(String source, String pattern, String by) {
      String text = source.replaceAll(pattern, by);
      if (text.equals(source)) {
         throw new IllegalStateException("nothing matches " + pattern);
      }

      return text;
   }

   /** The functions whose whole name matches get this body. */
   private static String bodies(String source, String names, UnaryOperator<String> body) {
      StringBuilder text = new StringBuilder();
      int changed = 0;
      for (String item : items(source)) {
         String name = name(item);
         if (name != null && name.matches(names) && item.contains("(")) {
            item = item.substring(0, item.indexOf('{')) + body.apply(name);
            changed++;
         }

         text.append(item);
      }

      if (changed == 0) {
         throw new IllegalStateException("no function " + names);
      }

      // What only the replaced bodies used goes too.
      return only(text.toString(), "surfaceBlocks");
   }

   /** The source with these kernels and only the functions and tables they reach. */
   private static String only(String source, String... kernels) {
      List<String> items = items(source);
      Map<String, List<String>> named = new LinkedHashMap<>();
      for (String item : items) {
         String name = name(item);
         if (name != null) {
            named.computeIfAbsent(name, key -> new ArrayList<>()).add(item);
         }
      }

      Set<String> needed = new HashSet<>();
      List<String> open = new ArrayList<>(List.of(kernels));
      // Macros, structs and the like stay, and so does what they use.
      for (String item : items) {
         if (name(item) == null) {
            open.addAll(names(item));
         }
      }

      while (!open.isEmpty()) {
         String name = open.remove(open.size() - 1);
         if (named.containsKey(name) && needed.add(name)) {
            named.get(name).forEach(item -> open.addAll(names(item)));
         }
      }

      StringBuilder text = new StringBuilder();
      for (String item : items) {
         String name = name(item);
         if (name == null || needed.contains(name)) {
            text.append(item);
         }
      }

      return text.toString();
   }

   private static List<String> names(String text) {
      List<String> names = new ArrayList<>();
      Matcher match = NAME.matcher(text.replaceAll("//[^\n]*", ""));
      while (match.find()) {
         names.add(match.group());
      }

      return names;
   }

   /** A function's or table's name; null for anything else. */
   private static String name(String item) {
      Matcher match = DECLARED.matcher(item);
      return match.find() ? match.group(1) : null;
   }

   /** The source cut into its functions, tables and structs, and the lines between them. */
   private static List<String> items(String source) {
      List<String> items = new ArrayList<>();
      StringBuilder item = new StringBuilder();
      int depth = 0;
      boolean inside = false;
      for (String line : source.split("(?<=\n)")) {
         if (!inside) {
            inside = line.startsWith("__device__") || line.startsWith("extern \"C\"") || line.startsWith("struct");
         }

         item.append(line);
         String code = line.replaceAll("//[^\n]*", "").stripTrailing();
         depth += (int)code.chars().filter(c -> c == '{').count() - (int)code.chars().filter(c -> c == '}').count();
         if (!inside || depth == 0 && (code.endsWith("}") || code.endsWith(";"))) {
            items.add(item.toString());
            item.setLength(0);
            inside = false;
         }
      }

      items.add(item.toString());
      return items;
   }
}
