/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.it.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.openmetadata.service.jdbi3.UnitOfWork;

/**
 * Fails a test during which the server called another system while a unit of work held workflow
 * locks. The count is the whole server's, so only a class that runs alone can use it.
 */
public final class NoOutsideCallsUnderLock implements BeforeEachCallback, AfterEachCallback {
  private SimpleMeterRegistry meters;

  @Override
  public void beforeEach(ExtensionContext context) {
    meters = new SimpleMeterRegistry();
    Metrics.addRegistry(meters);
  }

  @Override
  public void afterEach(ExtensionContext context) {
    Metrics.removeRegistry(meters);
    assertEquals(0, count(), "calls to another system made while holding workflow locks");
  }

  public double count() {
    return meters.find(UnitOfWork.OUTSIDE_CALLS_UNDER_LOCK).counters().stream()
        .mapToDouble(Counter::count)
        .sum();
  }
}
