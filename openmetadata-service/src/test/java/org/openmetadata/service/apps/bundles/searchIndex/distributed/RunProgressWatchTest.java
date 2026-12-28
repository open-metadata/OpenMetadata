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

package org.openmetadata.service.apps.bundles.searchIndex.distributed;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class RunProgressWatchTest {

  private static final long STALL = 1_000;
  private static final long NOT_HERE = Long.MIN_VALUE;

  @Test
  void aRunWhoseCountDoesNotMoveForTheWindowHasStalled() {
    RunProgressWatch watch = new RunProgressWatch(STALL);

    assertFalse(watch.stalled(5, NOT_HERE, 0));
    assertFalse(watch.stalled(5, NOT_HERE, STALL));
    assertTrue(watch.stalled(5, NOT_HERE, STALL + 1));
  }

  @Test
  void aCountMovedByAnyServerKeepsTheRunAliveAndEndsAStall() {
    RunProgressWatch watch = new RunProgressWatch(STALL);
    watch.stalled(5, NOT_HERE, 0);
    assertTrue(watch.stalled(5, NOT_HERE, 2 * STALL));

    assertFalse(watch.stalled(6, NOT_HERE, 2 * STALL + 10));
    assertFalse(watch.stalled(6, NOT_HERE, 3 * STALL));
  }

  /**
   * Batches are counted on the partition rows only every few hundred records; a batch done here
   * is progress before the count shows it.
   */
  @Test
  void progressOnThisServerCountsBeforeThePartitionCountShowsIt() {
    RunProgressWatch watch = new RunProgressWatch(STALL);
    watch.stalled(5, NOT_HERE, 0);

    assertFalse(watch.stalled(5, 1_500, 2_000));
    assertTrue(watch.stalled(5, 1_500, 2_501));
  }
}
