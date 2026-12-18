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

package org.openmetadata.service.search;

import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.InheritedReferenceReconciler.Reconcile;

abstract class InheritedReferenceReconcilerTestFixture {
  static final String FAILING_PARENT = "svc.db.s.b";
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  final AtomicInteger requeued = new AtomicInteger();

  @BeforeEach
  void addMeters() {
    Metrics.addRegistry(meters);
  }

  @AfterEach
  void removeMeters() {
    Metrics.removeRegistry(meters);
  }

  Reconcile change(final String fqn) {
    return new Reconcile(
        Entity.DATABASE, fqn, Set.of(Entity.FIELD_OWNERS), Set.of(), requeued::incrementAndGet);
  }

  static void awaitOrStop(final CountDownLatch latch) throws IOException {
    try {
      latch.await();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new InterruptedIOException("stopped");
    }
  }

  double missed(final String reason) {
    return meters.counter(InheritedReferenceReconciler.MISSED_METRIC, "reason", reason).count();
  }
}
