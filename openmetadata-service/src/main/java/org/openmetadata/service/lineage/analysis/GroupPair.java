package org.openmetadata.service.lineage.analysis;

import java.util.ArrayList;
import java.util.List;

/** Two groups of an overview, by their numbers, of which the second depends on the first. */
record GroupPair(int from, int to) {
  /** Every pair of one of each. Lineage inside one group is left out: none depends on itself. */
  static List<GroupPair> between(final int[] fromGroups, final int[] toGroups) {
    final List<GroupPair> pairs = new ArrayList<>(1);
    for (final int from : fromGroups) {
      for (final int to : toGroups) {
        if (from != to) {
          pairs.add(new GroupPair(from, to));
        }
      }
    }
    return pairs;
  }
}
