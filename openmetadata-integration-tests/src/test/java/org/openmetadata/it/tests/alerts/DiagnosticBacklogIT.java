package org.openmetadata.it.tests.alerts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.it.util.TestTags;
import org.openmetadata.schema.api.events.EventSubscriptionDiagnosticInfo;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.alerting.AlertDiagnostics;

/**
 * An alert's diagnostics count its whole backlog, not one page of it. The count of every unread
 * change event includes the events every other test on the server writes, so it is exact only
 * while nothing else writes to the stream.
 */
@Tag(TestTags.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class DiagnosticBacklogIT {

  // The count of relevant unprocessed events is the exact backlog, not the size of one
  // limit-bounded page. The sibling EventsRecord counts the same way; see
  // AlertDiagnostics.eventsRecord. Covers the AlertDiagnostics call and the public REST contract.
  @Test
  void diagnosticInfoCountsAllRelevantUnprocessedBeyondThePage(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      EventSubscription alert =
          AlertFixtures.tableAlert(
              ns,
              "diagnostic_count",
              null,
              List.of(AlertFixtures.external(WEBHOOK, receiver.url("/webhook"))));
      QuietAlert.settle(alert);
      int limit = 1;
      FixtureEvents.insert(FixtureEvents.tableEvents().subList(0, 2)); // two table events

      EventSubscriptionDiagnosticInfo diagnostics =
          AlertDiagnostics.diagnosticInfo(alert.getId(), limit, 0, false);

      assertEquals(
          2L,
          diagnostics.getRelevantUnprocessedEventsCount(),
          "relevantUnprocessedEventsCount is the exact backlog, not capped at the page limit");
      assertEquals(2L, diagnostics.getTotalUnprocessedEventsCount());
      assertEquals(limit, diagnostics.getRelevantUnprocessedEventsList().size());
      assertFalse(diagnostics.getHasProcessedAllEvents());

      // The public REST contract returns the same exact count, not a page-capped value.
      String body =
          SdkClients.adminClient()
              .getHttpClient()
              .executeForString(
                  HttpMethod.GET,
                  "/v1/events/subscriptions/id/" + alert.getId() + "/diagnosticInfo?limit=" + limit,
                  null,
                  RequestOptions.builder().build());
      JsonNode answer = JsonUtils.readTree(body);
      assertEquals(
          2L,
          answer.get("relevantUnprocessedEventsCount").asLong(),
          "the REST endpoint reports the exact backlog, not the page limit");
      assertEquals(limit, answer.path("relevantUnprocessedEventsList").size());

      // listCountOnly=true returns the exact count with a null list, as the schema describes.
      String countOnly =
          SdkClients.adminClient()
              .getHttpClient()
              .executeForString(
                  HttpMethod.GET,
                  "/v1/events/subscriptions/id/"
                      + alert.getId()
                      + "/diagnosticInfo?limit="
                      + limit
                      + "&listCountOnly=true",
                  null,
                  RequestOptions.builder().build());
      JsonNode countOnlyAnswer = JsonUtils.readTree(countOnly);
      assertEquals(2L, countOnlyAnswer.get("relevantUnprocessedEventsCount").asLong());
      JsonNode countOnlyList = countOnlyAnswer.path("relevantUnprocessedEventsList");
      assertTrue(
          countOnlyList.isMissingNode() || countOnlyList.isNull() || countOnlyList.isEmpty(),
          "listCountOnly=true returns no list content, just the exact count");
    }
  }
}
