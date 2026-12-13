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

  private static OptionalLong maxTaskTime(PipelineStatus status, Function<Status, Long> extractor) {
    return listOrEmpty(status.getTaskStatus()).stream()
        .map(extractor)
        .filter(PipelineStatusUtils::isSet)
        .mapToLong(Long::longValue)
        .max();
  }

  private static boolean isSet(Long time) {
    return time != null && time > 0;
  }
}
