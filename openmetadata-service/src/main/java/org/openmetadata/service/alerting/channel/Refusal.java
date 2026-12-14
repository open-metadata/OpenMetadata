/*
 *  Copyright 2026 Collate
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

package org.openmetadata.service.alerting.channel;

import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Optional;

/** A target that refused a send with 429 or 503, with the wait it asked for when it named one. */
public record Refusal(int status, Optional<Duration> retryAfter) {

  /**
   * The refusal a target answered with {@code status}: {@code retryAfterHeader} is its
   * Retry-After, in seconds or as an HTTP date, or null.
   */
  public static Refusal of(int status, String retryAfterHeader) {
    return new Refusal(status, waitOf(retryAfterHeader));
  }

  private static Optional<Duration> waitOf(String retryAfter) {
    Optional<Duration> wait = Optional.empty();
    if (retryAfter != null && !retryAfter.isBlank()) {
      String value = retryAfter.trim();
      try {
        wait = Optional.of(Duration.ofSeconds(Math.max(0, Long.parseLong(value))));
      } catch (NumberFormatException notSeconds) {
        wait = untilDate(value);
      }
    }
    return wait;
  }

  private static Optional<Duration> untilDate(String date) {
    Optional<Duration> wait = Optional.empty();
    try {
      Instant at = ZonedDateTime.parse(date, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
      Duration left = Duration.between(Instant.now(), at);
      wait = Optional.of(left.isNegative() ? Duration.ZERO : left);
    } catch (DateTimeParseException unreadable) {
      // A Retry-After nobody can read asks for no particular wait.
    }
    return wait;
  }
}
