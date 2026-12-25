package org.openmetadata.service.lineage.analysis;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.lineage.OverviewGroup;

/** Which groups an asset is in, and how many assets a group has. */
class OverviewGroupingTest {
  private final OverviewGrouping grouping = new OverviewGrouping();

  @Test
  void anAssetInTwoGroups_countsInBoth() {
    final int sales = grouping.numberOf(group("sales"));
    final int finance = grouping.numberOf(group("finance"));
    grouping.put(5_000, sales, finance);
    grouping.put(7, sales);

    assertEquals(2, grouping.groups().get(sales).getAssets());
    assertEquals(1, grouping.groups().get(finance).getAssets());
    assertArrayEquals(new int[] {sales, finance}, grouping.of(5_000));
  }

  @Test
  void anAssetNobodyGrouped_isInNone() {
    assertArrayEquals(new int[0], grouping.of(9_999_999));
  }

  @Test
  void aGroupThatTurnsUpAgain_keepsItsNumber() {
    final int first = grouping.numberOf(group("sales"));
    grouping.numberOf(group("finance"));

    assertEquals(first, grouping.numberOf(group("sales")));
  }

  private static OverviewGroup group(final String key) {
    return new OverviewGroup().withKey(key).withName(key);
  }
}
