package org.openmetadata.service.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.PipelineStatus;
import org.openmetadata.schema.type.Status;
import org.openmetadata.schema.type.StatusType;

class PipelineStatusUtilsTest {
  private static final long LOGICAL_DATE = 1_000L;

  @Test
  void aRunWithoutAStartTimeStartsWhenItsEarliestTaskStarted() {
    PipelineStatus run =
        run(task("load", 9_000L), task("extract", 5_000L), task("queued", null), task("bad", -1L));

    assertEquals(5_000L, PipelineStatusUtils.withStartTime(run).getStartTime());
    assertEquals(5_000L, PipelineStatusUtils.runStartTime(run));
  }

  @Test
  void aStartTimeTheClientSentIsKept() {
    PipelineStatus run = run(task("extract", 5_000L)).withStartTime(4_500L);

    assertEquals(4_500L, PipelineStatusUtils.withStartTime(run).getStartTime());
  }

  @Test
  void aRunNoTaskOfWhichStartedHasNoStartTimeAndRanksByItsKey() {
    PipelineStatus run = run(task("queued", null)).withStartTime(0L);

    assertNull(PipelineStatusUtils.withStartTime(run).getStartTime());
    assertNull(PipelineStatusUtils.withStartTime(run().withTaskStatus(null)).getStartTime());
    assertEquals(LOGICAL_DATE, PipelineStatusUtils.runStartTime(run));
  }

  private static PipelineStatus run(Status... tasks) {
    return new PipelineStatus()
        .withTimestamp(LOGICAL_DATE)
        .withExecutionStatus(StatusType.Successful)
        .withTaskStatus(List.of(tasks));
  }

  private static Status task(String name, Long startTime) {
    return new Status().withName(name).withStartTime(startTime);
  }
}
