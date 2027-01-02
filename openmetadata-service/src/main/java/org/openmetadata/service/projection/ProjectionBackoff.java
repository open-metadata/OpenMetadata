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

package org.openmetadata.service.projection;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Capped exponential backoff with jitter. A search or RDF outage keeps work retrying at the cap
 * instead of failing it after a few attempts, and the jitter keeps servers from retrying in step.
 */
final class ProjectionBackoff {
  static final Duration CAP = Duration.ofMinutes(5);

  /** How often quarantined work is retried. */
  static final Duration QUARANTINE = Duration.ofHours(1);

  private static final long BASE_MILLIS = 1000;

  private ProjectionBackoff() {}

  /** The wait before the attempt after {@code attempts} failed ones. */
  static Duration delay(final int attempts) {
    final int exponent = Math.min(Math.max(attempts, 0), 20);
    final long ceiling = Math.min(CAP.toMillis(), BASE_MILLIS << exponent);
    final long jittered = ceiling / 2 + ThreadLocalRandom.current().nextLong(ceiling / 2 + 1);
    return Duration.ofMillis(Math.max(1, jittered));
  }
}
