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

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.tests.ActivityResourceIT.ActivityEventList;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.it.util.TestTags;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ActivityEventType;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;

/**
 * An entity change reaches the activity feed through the ActivityFeedAlert consumer, which reads
 * one batch of change events per tick. The parallel lane writes change events faster than that
 * consumer drains them, so this end-to-end check runs in the global-state lane, where the consumer
 * keeps up; ActivityResourceIT covers the activity API with events it inserts directly.
 */
@Tag(TestTags.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class ActivityFeedPipelineIT {
  private static final Duration CONSUMER_CATCH_UP = Duration.ofMinutes(3);
  private static final ObjectMapper MAPPER =
      new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

  @Test
  void updatingADescriptionRecordsADescriptionUpdatedActivity(TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Table table = createTable(ns);
    final Table fetched = client.tables().get(table.getId().toString());

    client
        .tables()
        .update(
            table.getId().toString(),
            fetched.withDescription("Description from the activity IT " + ns.uniqueShortId()));

    awaitActivity(client, table, ActivityEventType.DESCRIPTION_UPDATED);
  }

  @Test
  void updatingTagsRecordsATagsUpdatedActivity(TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Table table = createTable(ns);
    final Table fetched = client.tables().get(table.getId().toString(), "tags");

    client
        .tables()
        .update(
            table.getId().toString(),
            fetched.withTags(
                List.of(
                    new TagLabel()
                        .withTagFQN("PII.Sensitive")
                        .withSource(TagLabel.TagSource.CLASSIFICATION)
                        .withLabelType(TagLabel.LabelType.MANUAL)
                        .withState(TagLabel.State.CONFIRMED))));

    awaitActivity(client, table, ActivityEventType.TAGS_UPDATED);
  }

  private static void awaitActivity(
      final OpenMetadataClient client, final Table table, final ActivityEventType type) {
    Awaitility.await(type + " activity on " + table.getFullyQualifiedName())
        .atMost(CONSUMER_CATCH_UP)
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(
            () ->
                assertTrue(
                    hasActivity(client, table.getId(), type),
                    "the table's activity should record " + type));
  }

  private static Table createTable(TestNamespace ns) {
    final DatabaseSchema schema =
        DatabaseSchemaTestFactory.createSimple(ns, DatabaseServiceTestFactory.createPostgres(ns));
    return TableTestFactory.createWithName(ns, schema.getFullyQualifiedName(), "activity_pipeline");
  }

  private static boolean hasActivity(
      final OpenMetadataClient client, final UUID tableId, final ActivityEventType type)
      throws Exception {
    final String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/activity/entity/table/" + tableId,
                null,
                RequestOptions.builder().queryParam("days", "1").queryParam("limit", "50").build());
    return MAPPER.readValue(response, ActivityEventList.class).getData().stream()
        .anyMatch(
            event -> event.getEventType() == type && tableId.equals(event.getEntity().getId()));
  }
}
