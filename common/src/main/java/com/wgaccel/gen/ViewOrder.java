package com.wgaccel.gen;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.function.ToIntFunction;

/**
 * The land a player looks at first: what lies behind counts as farther away than it is. The rule follows Farland's
 * (VoxySession.computePriority, MIT: META-INF/licenses/Farland.txt), with a narrower view and more weight behind: with the
 * near ring of 64 chunks its numbers had most of what is behind made before the view was whole.
 */
final class ViewOrder {
   /** Half the angle that counts as in view: 50 degrees to each side (its cosine). */
   private static final double IN_VIEW = 0.64;
   /** Chunks around the player where the direction does not count yet. */
   private static final double AROUND = 8.0;
   /** How much farther a chunk behind counts. */
   private static final double BEHIND = 3.0;
   /** Turned by more than 30 degrees: worth another order (the cosine). */
   private static final double TURNED = Math.cos(Math.toRadians(30.0));

   private ViewOrder() {
   }

   /** Where a yaw looks (degrees, the game's: 0 is south, +z), as (x, z) of length 1. */
   static double[] look(float yaw) {
      double angle = Math.toRadians(yaw);
      return new double[]{-Math.sin(angle), Math.cos(angle)};
   }

   /** The distance (dx, dz) chunks from a player counts as. */
   static double distance(double dx, double dz, double[] look) {
      double distance = Math.sqrt(dx * dx + dz * dz);
      double forward = dx * look[0] + dz * look[1];
      return distance + BEHIND * Math.max(0.0, IN_VIEW * distance - forward - AROUND * (1.0 + IN_VIEW));
   }

   static boolean turned(List<double[]> before, List<double[]> now) {
      if (before.size() != now.size()) {
         return true;
      }

      for (int i = 0; i < now.size(); i++) {
         if (before.get(i)[0] * now.get(i)[0] + before.get(i)[1] * now.get(i)[1] < TURNED) {
            return true;
         }
      }

      return false;
   }

   /** Each group's (0 until groups) items in the order's order. */
   static <T> List<List<T>> sorted(List<T> items, int groups, ToIntFunction<T> group, Comparator<T> order) {
      List<List<T>> sorted = new ArrayList<>();
      for (int g = 0; g < groups; g++) {
         sorted.add(new ArrayList<>());
      }

      for (T item : items) {
         sorted.get(group.applyAsInt(item)).add(item);
      }

      for (List<T> list : sorted) {
         list.sort(order);
      }

      return sorted;
   }

   /**
    * The items for the places left, each place keeping its group (so how the rings take turns stays), the groups' items in
    * their sorted order without the taken ones. The places' and the untaken items must be the same ones.
    */
   static <T> List<T> refill(List<T> places, List<List<T>> sorted, Collection<T> taken, ToIntFunction<T> group) {
      Set<T> gone = new HashSet<>(taken);
      List<Iterator<T>> next = new ArrayList<>();
      for (List<T> list : sorted) {
         next.add(list.iterator());
      }

      List<T> filled = new ArrayList<>(places.size());
      for (T place : places) {
         Iterator<T> items = next.get(group.applyAsInt(place));
         T item = items.next();
         while (gone.contains(item)) {
            item = items.next();
         }

         filled.add(item);
      }

      return filled;
   }
}
