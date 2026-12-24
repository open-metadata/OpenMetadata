package org.openmetadata.service.lineage.analysis;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.openmetadata.schema.api.lineage.OverviewGroup;

/**
 * Which groups each asset belongs to. An overview goes through every asset and edge there is, so
 * groups are numbers here, kept by the key of the asset.
 */
final class OverviewGrouping {
  static final int[] NO_GROUP = {};

  private final List<OverviewGroup> groups = new ArrayList<>();
  private final Map<String, Integer> numbers = new HashMap<>();
  private int[][] groupsOf = new int[1024][];

  /** The number of the group with this key, adding it if it is new. */
  int numberOf(final OverviewGroup group) {
    return numbers.computeIfAbsent(
        group.getKey(),
        key -> {
          groups.add(group.withAssets(0));
          return groups.size() - 1;
        });
  }

  void put(final int nodeKey, final int... numbersOfGroups) {
    putGroup(nodeKey, numbersOfGroups);
    for (final int number : numbersOfGroups) {
      groups.get(number).setAssets(groups.get(number).getAssets() + 1);
    }
  }

  /** As {@link #put}, for a node that is the group itself and not an asset in it. */
  void putGroup(final int nodeKey, final int... numbersOfGroups) {
    if (numbersOfGroups.length > 0) {
      if (nodeKey >= groupsOf.length) {
        groupsOf = Arrays.copyOf(groupsOf, Math.max(nodeKey + 1, groupsOf.length * 2));
      }
      groupsOf[nodeKey] = numbersOfGroups;
    }
  }

  int[] of(final int nodeKey) {
    return nodeKey >= groupsOf.length || groupsOf[nodeKey] == null ? NO_GROUP : groupsOf[nodeKey];
  }

  List<OverviewGroup> groups() {
    return groups;
  }
}
