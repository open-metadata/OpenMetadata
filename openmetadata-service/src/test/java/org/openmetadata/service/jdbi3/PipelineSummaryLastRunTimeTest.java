package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.PipelineStatus;
import org.openmetadata.schema.type.Status;
import org.openmetadata.schema.type.StatusType;

class PipelineSummaryLastRunTimeTest {

  private static final long LOGICAL_DATE = 1_700_000_000_000L;
  private static final long RUN_START = 1_700_500_000_000L;
  private static final long RUN_END = 1_700_600_000_000L;

  private static PipelineStatus status(List<Status> tasks) {
    return new PipelineStatus()
        .withTimestamp(LOGICAL_DATE)
        .withExecutionStatus(StatusType.Successful)
        .withTaskStatus(tasks);
  }

  private static Status task(Long startTime, Long endTime) {
    return new Status()
        .withName("task")
        .withExecutionStatus(StatusType.Successful)
        .withStartTime(startTime)
        .withEndTime(endTime);
  }

  @Test
  void usesRunEndTimeOverLogicalTimestamp() {
    PipelineStatus status = status(List.of(task(RUN_START, RUN_START + 1))).withEndTime(RUN_END);

    assertEquals(RUN_END, PipelineRepository.lastRunTime(status));
  }

  @Test
  void usesLatestTaskEndTimeWhenRunEndTimeMissing() {
    PipelineStatus status = status(List.of(task(RUN_START, RUN_END), task(RUN_START, RUN_START)));

    assertEquals(RUN_END, PipelineRepository.lastRunTime(status));
  }

  @Test
  void usesLatestTaskStartTimeWhenNoEndTimes() {
    PipelineStatus status = status(List.of(task(RUN_START, null), task(RUN_START + 5, null)));

    assertEquals(RUN_START + 5, PipelineRepository.lastRunTime(status));
  }

  @Test
  void ignoresUnfinishedTaskEndTimes() {
    PipelineStatus status = status(List.of(task(RUN_START, -1L), task(RUN_START + 5, -1L)));

    assertEquals(RUN_START + 5, PipelineRepository.lastRunTime(status));
  }

  @Test
  void usesRunStartTimeOfQueuedRunOverLogicalTimestamp() {
    PipelineStatus status = status(List.of()).withStartTime(RUN_START);

    assertEquals(RUN_START, PipelineRepository.lastRunTime(status));
  }

  @Test
  void fallsBackToTimestampWhenAllWallClockTimesUnset() {
    PipelineStatus status = status(List.of(task(-1L, -1L))).withEndTime(-1L);

    assertEquals(LOGICAL_DATE, PipelineRepository.lastRunTime(status));
  }

  @Test
  void fallsBackToTimestampWhenNoWallClockTimes() {
    PipelineStatus status = status(List.of());

    assertEquals(LOGICAL_DATE, PipelineRepository.lastRunTime(status));
  }
}
