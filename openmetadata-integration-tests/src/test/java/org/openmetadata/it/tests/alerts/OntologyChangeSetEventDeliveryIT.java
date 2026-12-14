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

package org.openmetadata.it.tests.alerts;

import org.openmetadata.it.util.TestTags;
import org.junit.jupiter.api.Tag;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Isolated;
import org.openmetadata.it.tests.OntologyDraftScene;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.events.CreateEventSubscription;
import org.openmetadata.schema.entity.events.AlertType;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;

/**
 * An event reaches every subscriber, destination and the audit log, and the server that stores it
 * cannot know who will read it. So a stored event of a change set holds no operations, in its
 * entity or in the old and new value of a recorded field change, and a subscriber who may not read the draft
 * receives none of its binding. The draft itself still returns its operations to a reader.
 *
 * <p>The server's runtime sends the alert. A change set's name is only known once it is created,
 * after its first event, so the alert cannot be scoped to the test's own draft: it sends every
 * change event on the server while the test runs, and the test reads only the sends about its
 * draft. Isolated, so that alert reaches no other test's events; the test deletes it at the end.
 */
@ExtendWith(TestNamespaceExtension.class)
@Tag(TestTags.SERIAL)
class OntologyChangeSetEventDeliveryIT {
  private static final int ONE_DAY_SECONDS = 86400;
  private static final Duration SENT_WITHIN = Duration.ofMinutes(2);
  private static final Set<String> CREATED_UPDATED_AND_APPLIED =
      Set.of("entityCreated", "entityUpdated", "ontologyChangeSetApplied");

  @Test
  void aWebhookOnEveryResourceReceivesNoOperationsOfADraft(final TestNamespace ns)
      throws Exception {
    final OpenMetadataClient creator = AlertFixtures.alertCreatorClient();
    try (RecordingReceiver receiver = new RecordingReceiver();
        Subscribed subscribed = webhookOnEveryResource(ns, creator, receiver)) {
      final OntologyDraftScene.Built scene = OntologyDraftScene.build(ns);
      OntologyDraftScene.saveAgainAndApply(scene);
      final String draftId = scene.draft().getId().toString();
      awaitEveryKindSent(receiver, draftId);

      final List<JsonNode> events = eventsOf(receiver, draftId);
      assertEquals(
          CREATED_UPDATED_AND_APPLIED,
          new TreeSet<>(events.stream().map(event -> event.path("eventType").asText()).toList()),
          "the draft's events sent to the webhook: " + events);
      assertNoEventHoldsOperations(events, scene);
      assertTrue(
          events.stream().anyMatch(event -> !operationChangesOf(event).isEmpty()),
          "a stored event still names the change of the operations");
      assertTrue(
          OntologyDraftScene.read(scene).contains(scene.table().getId().toString()),
          "the draft returns the table it binds to its reader");
      assertTrue(
          OntologyDraftScene.read(scene).contains(OntologyDraftScene.VALUE),
          "the draft returns its row filter to its reader");
      assertTrue(
          versionsHoldOperations(OntologyDraftScene.versions(scene), scene),
          "every stored version of the draft holds its operations");
    }
  }

  /** The alert the test subscribed, hard deleted once the test is done with it. */
  private record Subscribed(EventSubscription alert) implements AutoCloseable {
    @Override
    public void close() {
      SdkClients.adminClient()
          .eventSubscriptions()
          .delete(alert.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
    }
  }

  private static void awaitEveryKindSent(final RecordingReceiver receiver, final String draftId) {
    Awaitility.await("the draft's created, updated and applied events sent")
        .atMost(SENT_WITHIN)
        .pollInterval(Duration.ofMillis(500))
        .until(
            () ->
                eventsOf(receiver, draftId).stream()
                    .map(event -> event.path("eventType").asText())
                    .toList()
                    .containsAll(CREATED_UPDATED_AND_APPLIED));
  }

  private static void assertNoEventHoldsOperations(
      final List<JsonNode> events, final OntologyDraftScene.Built scene) {
    events.forEach(event -> assertNoOperations(event, scene));
  }

  /** A stored version is the content of the draft, so an earlier one still holds its operations. */
  private static boolean versionsHoldOperations(
      final String versions, final OntologyDraftScene.Built scene) {
    final List<JsonNode> held = new ArrayList<>();
    JsonUtils.readTree(versions).path("versions").forEach(version -> held.add(version));
    return !held.isEmpty()
        && held.stream()
            .map(version -> version.isTextual() ? JsonUtils.readTree(version.asText()) : version)
            .allMatch(
                version ->
                    version.path("operations").size() > 0
                        && version
                            .path("operations")
                            .toString()
                            .contains(scene.table().getId().toString()));
  }

  private static Subscribed webhookOnEveryResource(
      final TestNamespace ns, final OpenMetadataClient creator, final RecordingReceiver receiver) {
    final CreateEventSubscription request =
        new CreateEventSubscription()
            .withName(ns.prefix("draft_events"))
            .withAlertType(AlertType.NOTIFICATION)
            .withResources(List.of("all"))
            .withEnabled(true)
            .withBatchSize(100)
            .withPollInterval(ONE_DAY_SECONDS)
            .withDestinations(List.of(AlertFixtures.external(WEBHOOK, receiver.url("/draft"))));
    return new Subscribed(creator.eventSubscriptions().create(request));
  }

  private static List<JsonNode> eventsOf(final RecordingReceiver receiver, final String draftId) {
    return receiver.received().stream()
        .map(RecordingReceiver.Received::body)
        .filter(body -> body.contains(draftId))
        .map(JsonUtils::readTree)
        .filter(event -> "ontologyChangeSet".equals(event.path("entityType").asText()))
        .toList();
  }

  private static void assertNoOperations(
      final JsonNode event, final OntologyDraftScene.Built scene) {
    final String body = event.toString();
    assertFalse(body.contains(scene.table().getId().toString()), body);
    assertFalse(body.contains(OntologyDraftScene.COLUMN), body);
    assertFalse(body.contains(OntologyDraftScene.VALUE), body);
    final JsonNode entity = event.path("entity");
    final JsonNode held = entity.isTextual() ? JsonUtils.readTree(entity.asText()) : entity;
    assertEquals(scene.draft().getName(), held.path("name").asText(), body);
    assertFalse(held.has("operations"), body);
    for (final JsonNode change : operationChangesOf(event)) {
      assertFalse(change.has("oldValue") || change.has("newValue"), body);
    }
  }

  // The change keeps its name, so an alert on a change of the operations still matches.
  private static List<JsonNode> operationChangesOf(final JsonNode event) {
    final List<JsonNode> changes = new ArrayList<>();
    for (final String kind : List.of("fieldsAdded", "fieldsUpdated", "fieldsDeleted")) {
      event
          .path("changeDescription")
          .path(kind)
          .forEach(
              change -> {
                if ("operations".equals(change.path("name").asText())) {
                  changes.add(change);
                }
              });
    }
    return changes;
  }
}
