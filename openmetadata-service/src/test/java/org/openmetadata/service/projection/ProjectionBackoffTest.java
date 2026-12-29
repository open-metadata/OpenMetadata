/*
 *  Copyright 2024 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 */

package org.openmetadata.service.projection;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class ProjectionBackoffTest {
  @Test
  void eachWaitIsBetweenHalfAndAllOfItsDoublingCeiling() {
    for (int attempts = 0; attempts < 8; attempts++) {
      final long ceiling = 1000L << attempts;
      for (int sample = 0; sample < 200; sample++) {
        final long wait = ProjectionBackoff.delay(attempts).toMillis();
        assertTrue(wait >= ceiling / 2 && wait <= ceiling, attempts + " attempts waited " + wait);
      }
    }
  }

  @Test
  void anOutageRetriesAtTheCapInsteadOfGivingUp() {
    for (final int attempts : new int[] {9, 20, 64, Integer.MAX_VALUE}) {
      final Duration wait = ProjectionBackoff.delay(attempts);
      assertTrue(wait.compareTo(ProjectionBackoff.CAP) <= 0, attempts + " attempts: " + wait);
      assertTrue(wait.compareTo(ProjectionBackoff.CAP.dividedBy(2)) >= 0, attempts + ": " + wait);
    }
  }

  @Test
  void aNegativeAttemptCountWaitsTheFirstInterval() {
    final long wait = ProjectionBackoff.delay(-3).toMillis();
    assertTrue(wait >= 500 && wait <= 1000, "waited " + wait);
  }
}
