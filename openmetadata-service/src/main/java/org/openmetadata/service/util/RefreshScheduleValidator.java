/*
 *  Copyright 2026 Collate.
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
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.List;
import java.util.regex.Pattern;
import org.openmetadata.schema.type.RefreshSchedule;
import org.openmetadata.service.exception.BadRequestException;

/**
 * Source refresh schedules carry 24-hour HH:mm times in an IANA zone, so every client computes the
 * next refresh the same way. Bean validation does not cover PATCH, null entries in the list or the
 * items of {@code times}, so repositories call this from {@code prepare()}.
 * ADR:2026-12-21-data-models-carry-source-refresh-schedules
 */
public final class RefreshScheduleValidator {
  private static final Pattern TIME_OF_DAY = Pattern.compile("([01]\\d|2[0-3]):[0-5]\\d");

  private RefreshScheduleValidator() {}

  /** Rejects the first invalid schedule with a 400 and stores each valid zone trimmed. */
  public static void validate(List<RefreshSchedule> schedules) {
    for (final RefreshSchedule schedule : listOrEmpty(schedules)) {
      requirePresent(schedule);
      requireKind(schedule);
      requirePositiveInterval(schedule);
      requireTimesOfDay(schedule);
      schedule.setTimezone(TimezoneUtil.normalize(schedule.getTimezone()));
    }
  }

  private static void requirePresent(RefreshSchedule schedule) {
    if (schedule == null) {
      throw new BadRequestException(
          "A refresh schedule cannot be null. Send each schedule as an object with a kind.");
    }
  }

  private static void requireKind(RefreshSchedule schedule) {
    if (schedule.getKind() == null) {
      throw new BadRequestException(
          "A refresh schedule needs a kind: DataRefresh or CacheRefresh.");
    }
  }

  private static void requirePositiveInterval(RefreshSchedule schedule) {
    final Integer intervalMinutes = schedule.getIntervalMinutes();
    if (intervalMinutes != null && intervalMinutes < 1) {
      throw new BadRequestException(
          String.format(
              "Invalid refresh interval %d. Use a whole number of minutes, 1 or more.",
              intervalMinutes));
    }
  }

  private static void requireTimesOfDay(RefreshSchedule schedule) {
    if (!nullOrEmpty(schedule.getTimes())) {
      for (final String time : schedule.getTimes()) {
        if (time == null || !TIME_OF_DAY.matcher(time).matches()) {
          throw new BadRequestException(
              String.format(
                  "Invalid refresh time '%s'. Use 24-hour HH:mm, such as 02:00 or 14:30.", time));
        }
      }
    }
  }
}
