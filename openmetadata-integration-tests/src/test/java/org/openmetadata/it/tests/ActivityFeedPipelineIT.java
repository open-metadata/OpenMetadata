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
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.ArrayList;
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
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.it.util.TestTags;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.events.Effect;
import org.openmetadata.schema.entity.events.EventFilterRule;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.PrefixCondition;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.type.ActivityEventType;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.ProviderType;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.alerting.matching.AlertMatching;
import org.openmetadata.service.jdbi3.EventSubscriptionRepository;

/**
 * An entity change reaches the activity feed through the ActivityFeedAlert consumer. That shared
 * alert reads every change event the server has, in order, so how soon it reaches this test's
 * event depends on how much earlier tests wrote. Each test therefore runs its own copy of the
 * alert, with the system alert's rules narrowed to the test's table: a new alert starts reading at
 * the latest event, so the only events ahead of the test's change are those written after it was
 * created. ActivityResourceIT covers the activity API with events it inserts directly.
 */
@Tag(TestTags.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class ActivityFeedPipelineIT {
  private static final String SYSTEM_ALERT = "ActivityFeedAlert";
  private static final int POLL_INTERVAL_SECONDS = 1;
  private static final Duration CONSUMER_CATCH_UP = Duration.ofMinutes(1);
  private static final ObjectMapper MAPPER =
      new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

  @Test
  void updatingADescriptionRecordsADescriptionUpdatedActivity(TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Table table = createTable(ns);
    final Table fetched = client.tables().get(table.getId().toString());
    final EventSubscription feed = activityFeedFor(ns, table);
    try {
      client
          .tables()
          .update(
              table.getId().toString(),
              fetched.withDescription("Description from the activity IT " + ns.uniqueShortId()));

      awaitActivity(client, table, ActivityEventType.DESCRIPTION_UPDATED);
    } finally {
      client.eventSubscriptions().delete(feed.getId().toString());
    }
  }

  @Test
  void updatingTagsRecordsATagsUpdatedActivity(TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Table table = createTable(ns);
    final Table fetched = client.tables().get(table.getId().toString(), "tags");
    final EventSubscription feed = activityFeedFor(ns, table);
    try {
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
    } finally {
      client.eventSubscriptions().delete(feed.getId().toString());
    }
  }

  /**
   * A copy of the system alert whose single rule is the system alert's own condition, as the server
   * builds it, limited to one table, so the copy records nothing for any other test's entities.
   * The system alert records the same change later; a second entry on this test's table is harmless.
   */
  private static EventSubscription activityFeedFor(final TestNamespace ns, final Table table) {
    assumeFalse(
        OssTestServer.isExternalMode(), "Creates the alert copy inside the embedded server");
    final EventSubscription system =
        Entity.getEntityByName(Entity.EVENT_SUBSCRIPTION, SYSTEM_ALERT, "", Include.NON_DELETED);
    final EventSubscription copy = JsonUtils.deepCopy(system, EventSubscription.class);
    final String condition =
        String.format(
            "matchAnyEntityId({'%s'}) && (%s)",
            table.getId(),
            AlertMatching.buildCompleteCondition(system.getFilteringRules().getRules()));
    // The server sorts an alert's lists while it stores them, so they must be mutable.
    copy.getFilteringRules()
        .setRules(
            new ArrayList<>(
                List.of(
                    new EventFilterRule()
                        .withName("systemActivityFeedRulesOnThisTable")
                        .withEffect(Effect.INCLUDE)
                        .withPrefixCondition(PrefixCondition.AND)
                        .withCondition(condition))));
    copy.withId(UUID.randomUUID())
        .withName(ns.prefix("activityFeed"))
        .withFullyQualifiedName(null)
        .withDisplayName(null)
        .withProvider(ProviderType.USER)
        .withEnabled(true)
        .withPollInterval(POLL_INTERVAL_SECONDS)
        .withVersion(0.1)
        .withChangeDescription(null)
        .withIncrementalChangeDescription(null)
        .withHref(null)
        .withUpdatedBy("admin")
        .withUpdatedAt(System.currentTimeMillis())
        .withDestinations(
            new ArrayList<>(
                system.getDestinations().stream()
                    .map(
                        destination ->
                            JsonUtils.deepCopy(destination, SubscriptionDestination.class)
                                .withId(UUID.randomUUID()))
                    .toList()));
    return ((EventSubscriptionRepository) Entity.getEntityRepository(Entity.EVENT_SUBSCRIPTION))
        .create(null, copy);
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
