package org.openmetadata.service.apps.bundles.insights.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.apps.bundles.insights.search.DataAssetsRetentionPlanner.BackingIndex;
import org.openmetadata.service.apps.bundles.insights.search.DataAssetsRetentionPlanner.Plan;

class DataAssetsRetentionPlannerTest {

  private static final long NOW = 1_800_000_000_000L;
  private static final long DAY = TimeUnit.DAYS.toMillis(1);
  private static final long MB = 1024L * 1024;
  private static final long GB = 1024 * MB;
  private static final String WRITE = ".ds-di-data-assets-table-000003";

  @Test
  void aSealedIndexWhoseNewestDocumentIsPastRetentionIsDeleted() {
    Plan plan =
        DataAssetsRetentionPlanner.plan(
            List.of(
                sealed(".ds-di-data-assets-table-000001", 1000, 0, NOW - 91 * DAY),
                sealed(".ds-di-data-assets-table-000002", 1000, 0, NOW - 89 * DAY),
                write(10, MB, NOW - DAY)),
            WRITE,
            NOW,
            90);

    assertEquals(List.of(".ds-di-data-assets-table-000001"), plan.delete());
    assertFalse(plan.rollover());
  }

  @Test
  void theWriteIndexIsNeverDeletedHoweverOldOrEmpty() {
    Plan plan =
        DataAssetsRetentionPlanner.plan(
            List.of(new BackingIndex(WRITE, 0, 0, 0, NOW - 400 * DAY, null)), WRITE, NOW, 90);

    assertTrue(plan.delete().isEmpty());
  }

  @Test
  void aLegacySingleIndexStreamIsRolledOverSoItsExpiredDataCanBeDropped() {
    Plan plan =
        DataAssetsRetentionPlanner.plan(
            List.of(write(5_000_000, 40 * GB, NOW - 400 * DAY)), WRITE, NOW, 90);

    assertTrue(plan.rollover());
  }

  @Test
  void aSmallOrYoungWriteIndexIsNotRolledOver() {
    assertFalse(
        DataAssetsRetentionPlanner.plan(
                List.of(write(10_000, 100 * MB, NOW - 60 * DAY)), WRITE, NOW, 90)
            .rollover());
    assertFalse(
        DataAssetsRetentionPlanner.plan(
                List.of(write(10_000, 2 * GB, NOW - 10 * DAY)), WRITE, NOW, 90)
            .rollover());
    assertTrue(
        DataAssetsRetentionPlanner.plan(
                List.of(write(10_000, 2 * GB, NOW - 23 * DAY)), WRITE, NOW, 90)
            .rollover());
  }

  @Test
  void aShorterRetentionDropsMoreOnTheNextRun() {
    List<BackingIndex> indexes =
        List.of(
            sealed(".ds-di-data-assets-table-000001", 1000, 0, NOW - 60 * DAY),
            write(10, MB, NOW - DAY));

    assertTrue(DataAssetsRetentionPlanner.plan(indexes, WRITE, NOW, 90).delete().isEmpty());
    assertEquals(
        List.of(".ds-di-data-assets-table-000001"),
        DataAssetsRetentionPlanner.plan(indexes, WRITE, NOW, 30).delete());
  }

  @Test
  void noRetentionDeletesNothingByAgeButStillDropsEmptySealedIndexes() {
    Plan plan =
        DataAssetsRetentionPlanner.plan(
            List.of(
                sealed(".ds-di-data-assets-table-000001", 1000, 0, NOW - 900 * DAY),
                new BackingIndex(".ds-di-data-assets-table-000002", 0, 40, MB, NOW - DAY, null),
                write(10, MB, NOW - DAY)),
            WRITE,
            NOW,
            0);

    assertEquals(List.of(".ds-di-data-assets-table-000002"), plan.delete());
  }

  @Test
  void aKeptSealedIndexIsExpungedOnceAQuarterOfItIsDeletedDocuments() {
    Plan plan =
        DataAssetsRetentionPlanner.plan(
            List.of(
                sealed(".ds-di-data-assets-table-000001", 750, 250, NOW - 10 * DAY),
                sealed(".ds-di-data-assets-table-000002", 800, 199, NOW - 5 * DAY),
                write(10, MB, NOW - DAY)),
            WRITE,
            NOW,
            90);

    assertEquals(List.of(".ds-di-data-assets-table-000001"), plan.expunge());
    assertTrue(plan.delete().isEmpty());
  }

  private static BackingIndex sealed(String name, long docs, long deleted, long newest) {
    return new BackingIndex(name, docs, deleted, 100 * MB, newest - DAY, newest);
  }

  private static BackingIndex write(long docs, long primaryBytes, long createdAt) {
    return new BackingIndex(WRITE, docs, 0, primaryBytes, createdAt, NOW);
  }
}
