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
package org.openmetadata.service.resources.lineage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.lineage.openlineage.EventType;
import org.openmetadata.schema.api.lineage.openlineage.OpenLineageInputDataset;
import org.openmetadata.schema.api.lineage.openlineage.OpenLineageJob;
import org.openmetadata.schema.api.lineage.openlineage.OpenLineageOutputDataset;
import org.openmetadata.schema.api.lineage.openlineage.OpenLineageResponse;
import org.openmetadata.schema.api.lineage.openlineage.OpenLineageRun;
import org.openmetadata.schema.api.lineage.openlineage.OpenLineageRunEvent;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.SystemRepository;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.resources.settings.SettingsCache;
import org.openmetadata.service.security.Authorizer;

/**
 * Which failures of a single event are the caller's. Only an unparseable {@code eventTime} is a 400:
 * {@link IllegalArgumentException} is also what unrelated server code throws, and answering that
 * with a 400 would blame the producer and leave no line in the server log (#33028).
 */
class OpenLineageResourceTest {
  private static final String VALID_EVENT_TIME = "2026-09-08T08:29:49.711594+00:00";

  private EntityRepository<Pipeline> pipelines;
  private SecurityContext producer;
  private OpenLineageResource resource;

  @BeforeEach
  void setUp() {
    registered(Table.class, Entity.TABLE);
    pipelines = registered(Pipeline.class, Entity.PIPELINE);
    // It holds no OpenLineage settings, so the resource uses its defaults.
    Entity.setSystemRepository(mock(SystemRepository.class));
    producer = mock(SecurityContext.class);
    when(producer.getUserPrincipal()).thenReturn(() -> "openlineage-producer");
    resource = new OpenLineageResource(mock(Authorizer.class), mock(Limits.class));
  }

  @AfterEach
  void tearDown() {
    SettingsCache.cleanUp();
    Entity.setSystemRepository(null);
    Entity.cleanup();
  }

  @Test
  void aServerFaultThatIsAnIllegalArgumentStaysA500() {
    when(pipelines.getReferenceByName(any(), any()))
        .thenThrow(new NumberFormatException("For input string: \"oops\""));

    final Response response = resource.postLineage(producer, completeEvent(VALID_EVENT_TIME));

    assertFailure(response, Response.Status.INTERNAL_SERVER_ERROR, "For input string: \"oops\"");
  }

  @Test
  void anUnparseableEventTimeIsA400NamingTheValue() {
    final String withoutOffset = "2026-09-08T08:29:49";

    final Response response = resource.postLineage(producer, completeEvent(withoutOffset));

    assertFailure(response, Response.Status.BAD_REQUEST, withoutOffset);
  }

  private static void assertFailure(
      final Response response, final Response.Status status, final String messagePart) {
    final OpenLineageResponse body = (OpenLineageResponse) response.getEntity();
    assertEquals(status.getStatusCode(), response.getStatus(), body.getMessage());
    assertEquals(OpenLineageResponse.Status.FAILURE, body.getStatus());
    assertTrue(body.getMessage().contains(messagePart), body.getMessage());
  }

  @SuppressWarnings("unchecked")
  private static <T extends EntityInterface<?>> EntityRepository<T> registered(
      final Class<T> clazz, final String type) {
    final EntityRepository<T> repository = mock(EntityRepository.class);
    Entity.registerEntity(clazz, type, repository);
    return repository;
  }

  private static OpenLineageRunEvent completeEvent(final String eventTime) {
    return new OpenLineageRunEvent()
        .withEventTime(eventTime)
        .withEventType(EventType.COMPLETE)
        .withRun(new OpenLineageRun().withRunId(UUID.randomUUID()))
        .withJob(new OpenLineageJob().withNamespace("airflow").withName("orders_job"))
        .withInputs(
            List.of(new OpenLineageInputDataset().withNamespace("ns").withName("shop.raw_orders")))
        .withOutputs(
            List.of(new OpenLineageOutputDataset().withNamespace("ns").withName("shop.orders")));
  }
}
