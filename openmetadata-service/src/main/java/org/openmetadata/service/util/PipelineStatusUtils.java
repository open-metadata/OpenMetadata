/*
 *  Copyright 2021 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.util;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.util.OptionalLong;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.LongStream;
import org.openmetadata.schema.entity.data.PipelineStatus;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineStatusType;
import org.openmetadata.schema.type.Status;

public final class PipelineStatusUtils {

  private static final Set<PipelineStatusType> TERMINAL_STATES =
      Set.of(
          PipelineStatusType.SUCCESS,
          PipelineStatusType.FAILED,
          PipelineStatusType.STOPPED,
          PipelineStatusType.PARTIAL_SUCCESS);

  private PipelineStatusUtils() {}

  public static boolean isTerminalState(PipelineStatusType state) {
    return state != null && TERMINAL_STATES.contains(state);
  }

  /**
   * Wall-clock time the execution finished, from the run's or its tasks' start and end times; empty
   * when none is set. {@code PipelineStatus.timestamp} is not read: it is a connector-defined
   * execution key, such as Airflow's logical date.
   */
  public static OptionalLong effectiveExecutionTime(PipelineStatus status) {
    final OptionalLong executionTime;
    if (isSet(status.getEndTime())) {
      executionTime = OptionalLong.of(status.getEndTime());
    } else {
      final OptionalLong taskEnd = maxTaskTime(status, Status::getEndTime);
      executionTime = taskEnd.isPresent() ? taskEnd : maxTaskTime(status, Status::getStartTime);
    }
    return executionTime;
  }

  /**
   * Sets {@code startTime} to the earliest task start when the client did not send one, so a stored
   * execution carries its wall-clock start whenever any of its tasks started. It never falls back to
   * {@code timestamp}: that is a key, not a time
   * (ADR:2026-12-10-pipeline-runs-are-ordered-by-their-start-time).
   */
  public static PipelineStatus withStartTime(PipelineStatus status) {
    if (!isSet(status.getStartTime())) {
      final OptionalLong taskStart = minTaskTime(status, Status::getStartTime);
      status.setStartTime(taskStart.isPresent() ? taskStart.getAsLong() : null);
    }
    return status;
  }

  /**
   * The time executions are ordered, ranged and bucketed by: {@code startTime}, else {@code
   * timestamp}. The database's {@code runStartTime} column computes the same value.
   */
  public static long runStartTime(PipelineStatus status) {
    return isSet(status.getStartTime()) ? status.getStartTime() : status.getTimestamp();
  }

  private static OptionalLong maxTaskTime(PipelineStatus status, Function<Status, Long> extractor) {
    return taskTimes(status, extractor).max();
  }

  private static OptionalLong minTaskTime(PipelineStatus status, Function<Status, Long> extractor) {
    return taskTimes(status, extractor).min();
  }

  private static LongStream taskTimes(PipelineStatus status, Function<Status, Long> extractor) {
    return listOrEmpty(status.getTaskStatus()).stream()
        .map(extractor)
        .filter(PipelineStatusUtils::isSet)
        .mapToLong(Long::longValue);
  }

  private static boolean isSet(Long time) {
    return time != null && time > 0;
  }
}
