package com.wgaccel.cudacheck;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The programs {@link CompileProbe} compiles, from sources the mod wrote to logs/wgaccel: folder with old.cu and new.cu (the
 * tile noise before and after its equal functions were merged), fill.cu and surface.cu; written as OpenCL C to the output
 * folder, new.cu also cut into 2, 4 and 8 programs (each with whole terrain types and only the functions they need).
 */
public final class CompileProbeData {
   private static final Pattern FUNCTION = Pattern.compile("(?m)^__device__ __noinline__ float (\\w+)\\([^)]*\\) \\{\\n.*?^\\}\\n", Pattern.DOTALL);
   private static final Pattern ARRAY = Pattern.compile("(?m)^__device__ const float (a\\d+)\\[\\d+\\] = \\{.*?^\\};\\n", Pattern.DOTALL);
   private static final Pattern CASE = Pattern.compile("(?m)^    case (\\d+): v = (.*?); break;\\n");
   private static final Pattern NAME = Pattern.compile("\\b(?:n\\d+|d\\d+[xz]|a\\d+)\\b");

   private CompileProbeData() {
   }

   public static void main(String[] args) throws Exception {
      Path in = Path.of(args[0]);
      Path out = Files.createDirectories(Path.of(args[1]));
      for (String name : List.of("old", "new", "fill", "surface")) {
         Files.writeString(out.resolve(name + ".cl"), translate(Files.readString(in.resolve(name + ".cu"))));
      }

      String source = Files.readString(in.resolve("new.cu"));
      for (int parts : new int[] {2, 4, 8}) {
         List<String> texts = split(source, parts);
         for (int i = 0; i < parts; i++) {
            Files.writeString(out.resolve("split" + parts + "-" + i + ".cl"), translate(texts.get(i)));
         }
      }
   }

   /** As the mod gives it to a card without the generic address space (NVIDIA); every OpenCL 1.2 card takes it. */
   private static String translate(String cuda) throws Exception {
      Method translate = Class.forName("com.wgaccel.gpu.OpenClSource").getDeclaredMethod("translate", String.class, boolean.class, boolean.class);
      translate.setAccessible(true);
      Object translated = translate.invoke(null, cuda, true, false);
      Method text = translated.getClass().getDeclaredMethod("text");
      text.setAccessible(true);
      return (String)text.invoke(translated);
   }

   private static List<String> split(String source, int parts) {
      Map<String, String> bodies = new LinkedHashMap<>();
      for (Pattern pattern : List.of(FUNCTION, ARRAY)) {
         Matcher match = pattern.matcher(source);
         while (match.find()) {
            // FTF's tables and the leaf noises stay in every part.
            if (NAME.matcher(match.group(1)).matches()) {
               bodies.put(match.group(1), match.group());
            }
         }
      }

      List<String> cases = new ArrayList<>();
      Matcher match = CASE.matcher(source);
      while (match.find()) {
         cases.add(match.group());
      }

      // The largest part as small as it gets, the terrain types (four rows each) in their order.
      long low = 0;
      long high = source.length();
      while (low < high) {
         long limit = (low + high) / 2;
         if (cut(cases, bodies, limit).size() <= parts) {
            high = limit;
         } else {
            low = limit + 1;
         }
      }

      List<List<String>> chosen = cut(cases, bodies, low);
      List<String> texts = new ArrayList<>();
      for (int p = 0; p < parts; p++) {
         List<String> mine = p < chosen.size() ? chosen.get(p) : List.of();
         Set<String> needed = needed(mine, bodies);
         String text = source;
         for (Map.Entry<String, String> body : bodies.entrySet()) {
            if (!needed.contains(body.getKey())) {
               text = text.replace(body.getValue(), "");
            }
         }

         Set<String> kept = new LinkedHashSet<>(mine);
         for (String each : cases) {
            if (!kept.contains(each)) {
               text = text.replace(each, "");
            }
         }

         texts.add(text);
         System.out.printf("%d parts, part %d: %d rows, %d functions, %d characters%n", parts, p, mine.size(), needed.size(), text.length());
      }

      return texts;
   }

   private static List<List<String>> cut(List<String> cases, Map<String, String> bodies, long limit) {
      List<List<String>> parts = new ArrayList<>();
      List<String> now = new ArrayList<>();
      for (int i = 0; i < cases.size(); i += 4) {
         List<String> more = new ArrayList<>(now);
         more.addAll(cases.subList(i, Math.min(cases.size(), i + 4)));
         if (!now.isEmpty() && size(more, bodies) > limit) {
            parts.add(now);
            more = new ArrayList<>(cases.subList(i, Math.min(cases.size(), i + 4)));
         }

         now = more;
      }

      parts.add(now);
      return parts;
   }

   private static long size(List<String> cases, Map<String, String> bodies) {
      return needed(cases, bodies).stream().mapToLong(name -> bodies.get(name).length()).sum();
   }

   private static Set<String> needed(List<String> cases, Map<String, String> bodies) {
      Set<String> needed = new LinkedHashSet<>();
      List<String> open = new ArrayList<>(cases);
      Map<String, Boolean> seen = new HashMap<>();
      while (!open.isEmpty()) {
         Matcher names = NAME.matcher(open.remove(open.size() - 1));
         while (names.find()) {
            String name = names.group();
            if (bodies.containsKey(name) && seen.put(name, true) == null) {
               needed.add(name);
               open.add(bodies.get(name).substring(bodies.get(name).indexOf('{')));
            }
         }
      }

      return needed;
   }
}
