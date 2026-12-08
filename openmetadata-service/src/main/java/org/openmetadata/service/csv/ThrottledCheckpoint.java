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

package org.openmetadata.service.csv;

import java.time.Duration;
import java.util.function.LongSupplier;

/**
 * Runs a job's cancellation check at most once per interval. An import or an export calls its
 * checkpoint once per row, and each check reads the job's row, so a 77,000-row import paid a
 * database round trip per row; checked once a second, a cancel still stops the job within a
 * second. The first call always checks. Not thread-safe: one job's rows run on one thread.
 * ADR:2026-12-08-a-csv-job-starts-when-queued-and-waits-only-on-its-own-work
 */
final class ThrottledCheckpoint {
  static final Duration INTERVAL = Duration.ofSeconds(1);

  private final Runnable check;
  private final LongSupplier nanoTime;
  private final long intervalNanos;
  private boolean checked;
  private long nextCheckNanos;

  ThrottledCheckpoint(Runnable check) {
    this(check, System::nanoTime, INTERVAL);
  }

  ThrottledCheckpoint(Runnable check, LongSupplier nanoTime, Duration interval) {
    this.check = check;
    this.nanoTime = nanoTime;
    this.intervalNanos = interval.toNanos();
  }

  void run() {
    long now = nanoTime.getAsLong();
    if (!checked || now - nextCheckNanos >= 0) {
      checked = true;
      nextCheckNanos = now + intervalNanos;
      check.run();
    }
  }
}
