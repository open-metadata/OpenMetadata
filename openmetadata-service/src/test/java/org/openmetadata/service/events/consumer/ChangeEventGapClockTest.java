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

package org.openmetadata.service.events.consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.jdbi3.AccessControlDAOs.ChangeEventDAO.ChangeEventRecord;

class ChangeEventGapClockTest {

  private static final long FIRST_READ = 1_000L;

  @AfterEach
  void forgetGaps() {
    ChangeEventGapClock.clear();
  }

  @Test
  void aGapSeenInAnEarlierBatchIsSkippedOnceItHasBeenOpenLongEnough() {
    ChangeEventGapClock.observe(10, records(11, 12, 14, 15, 17, 18), FIRST_READ);
    long reached = FIRST_READ + AbstractEventConsumer.GAP_RESOLVE_TIMEOUT_MS;

    AbstractEventConsumer.CursorPlan plan =
        AbstractEventConsumer.planCursor(
            15, ChangeEventGapClock.waitSince(15, 0L), records(17, 18), reached);

    assertTrue(plan.skippedGap(), "the gap at 16 was seen a full timeout before it was reached");
    assertEquals(16, plan.offset());
  }

  @Test
  void aGapFirstSeenWhenReachedStillWaitsTheFullTimeout() {
    long reached = FIRST_READ + AbstractEventConsumer.GAP_RESOLVE_TIMEOUT_MS;
    ChangeEventGapClock.observe(15, records(17, 18), reached);

    AbstractEventConsumer.CursorPlan plan =
        AbstractEventConsumer.planCursor(
            15, ChangeEventGapClock.waitSince(15, 0L), records(17, 18), reached);

    assertFalse(plan.skippedGap());
    assertEquals(15, plan.offset());
    assertEquals(reached, plan.pendingGapSince());
  }

  @Test
  void aStoredWaitTakesPrecedenceOverTheFirstSighting() {
    ChangeEventGapClock.observe(10, records(12), FIRST_READ);

    assertEquals(500L, ChangeEventGapClock.waitSince(10, 500L));
    assertEquals(FIRST_READ, ChangeEventGapClock.waitSince(10, 0L));
  }

  @Test
  void anOffsetWithNoGapAfterItHasNoSighting() {
    ChangeEventGapClock.observe(10, records(11, 12, 13), FIRST_READ);

    assertEquals(0L, ChangeEventGapClock.waitSince(12, 0L));
  }

  @Test
  void aLaterSightingDoesNotRestartTheGapsClock() {
    ChangeEventGapClock.observe(10, records(12), FIRST_READ);
    ChangeEventGapClock.observe(10, records(12), FIRST_READ + 20_000L);

    assertEquals(FIRST_READ, ChangeEventGapClock.waitSince(10, 0L));
  }

  private static List<ChangeEventRecord> records(long... offsets) {
    return LongStream.of(offsets).mapToObj(offset -> new ChangeEventRecord(offset, "{}")).toList();
  }
}
