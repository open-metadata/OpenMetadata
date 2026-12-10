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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class ThrottledCheckpointTest {
  private final AtomicLong clock = new AtomicLong(1_000L);
  private final AtomicInteger checks = new AtomicInteger();
  private final ThrottledCheckpoint checkpoint =
      new ThrottledCheckpoint(checks::incrementAndGet, clock::get, Duration.ofSeconds(1));

  @Test
  void theFirstCallChecksAndCallsWithinTheIntervalDoNot() {
    for (int row = 0; row < 77_000; row++) {
      checkpoint.run();
    }

    assertEquals(1, checks.get(), "one check for a burst of rows inside one second");
  }

  @Test
  void aCallOnceTheIntervalHasPassedChecksAgain() {
    checkpoint.run();
    clock.addAndGet(Duration.ofMillis(999).toNanos());
    checkpoint.run();
    clock.addAndGet(Duration.ofMillis(1).toNanos());
    checkpoint.run();

    assertEquals(2, checks.get());
  }

  @Test
  void aCancelledJobStillStopsAtTheCheck() {
    ThrottledCheckpoint cancelled =
        new ThrottledCheckpoint(
            () -> {
              throw new CsvJobCancelledException("42");
            },
            clock::get,
            Duration.ofSeconds(1));

    assertThrows(CsvJobCancelledException.class, cancelled::run);
  }
}
