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

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Map;
import java.util.Set;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.config.ProjectionJournalConfiguration;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

class ProjectionWorkerGaugesTest {
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

  @AfterEach
  void closeRegistry() {
    meters.close();
  }

  @Test
  void aWorkerStartedAfterAnotherStoppedOwnsTheHealthGauges() throws InterruptedException {
    final ProjectionWorker first = worker();
    assertNull(pendingEntities(), "a worker that has not started reports nothing");

    first.start();
    final Gauge firstGauge = pendingEntities();
    assertNotNull(firstGauge);
    first.stop();
    assertNull(pendingEntities(), "a stopped worker leaves no gauge holding its values");

    final ProjectionWorker second = worker();
    second.start();
    try {
      assertNotSame(firstGauge, pendingEntities());
    } finally {
      second.stop();
    }
  }

  private Gauge pendingEntities() {
    return meters.find("om_projection_pending_entities").tag("target", "SEARCH").gauge();
  }

  private ProjectionWorker worker() {
    return new ProjectionWorker(
        mock(Jdbi.class),
        ConnectionType.POSTGRES,
        new ProjectionClock(),
        new ProjectionJournalConfiguration(),
        Set.of(ProjectionTarget.SEARCH),
        mock(ProjectionExpander.class),
        mock(ProjectionWorkStore.class),
        Map.of(),
        mock(ProjectionJournalRetention.class),
        meters);
  }
}
