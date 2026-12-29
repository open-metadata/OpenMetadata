package org.openmetadata.it.alerts;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.core.type.TypeReference;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;

/**
 * A bot no rule can refuse reads the change events as they are stored, the ones of a deleted entity
 * included.
 *
 * <p>Serial because "no rule can refuse" is a fact about every team on the server: while any team
 * carries a policy that denies viewing tables, the server checks each event for every bot, and a
 * deleted table's earlier events cannot be checked. Other tests attach such policies, and no filter
 * on this test's own data can leave them out.
 */
@Tag(TestLane.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class ChangeEventUnscopedBotIT {
  private static final Duration EVENTS_RECORDED_WITHIN = Duration.ofSeconds(30);
  private static final Duration POLL = Duration.ofMillis(500);
  private static final Set<EventType> WHOLE_HISTORY =
      Set.of(EventType.ENTITY_CREATED, EventType.ENTITY_UPDATED, EventType.ENTITY_DELETED);

  @Test
  void unscopedBotKeepsEveryEventOfAHardDeletedEntity(final TestNamespace ns) {
    final OpenMetadataClient admin = SdkClients.adminClient();
    final long since = System.currentTimeMillis();
    final Table table =
        TableTestFactory.createSimple(
            ns, DatabaseSchemaTestFactory.createSimple(ns).getFullyQualifiedName());
    admin.tables().update(table.getId(), table.withDescription("updated before delete"));
    admin
        .tables()
        .delete(table.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
    Awaitility.await("admin sees the history of table " + table.getId())
        .atMost(EVENTS_RECORDED_WITHIN)
        .pollInterval(POLL)
        .until(() -> eventTypes(admin, table.getId(), since).equals(WHOLE_HISTORY));

    assertEquals(
        WHOLE_HISTORY,
        eventTypes(SdkClients.ingestionBotClient(), table.getId(), since),
        "a bot no rule can refuse reads the stream as it is");
  }

  private static Set<EventType> eventTypes(
      final OpenMetadataClient client, final UUID tableId, final long since) {
    final Map<String, String> query =
        Map.of(
            "entityCreated", "table",
            "entityUpdated", "table",
            "entityDeleted", "table",
            "timestamp", Long.toString(since),
            "limit", "1000");
    final String json =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/events",
                null,
                RequestOptions.builder().queryParams(query).build());
    final ListResponse<ChangeEvent> events = JsonUtils.readValue(json, new TypeReference<>() {});
    return events.getData().stream()
        .filter(event -> tableId.equals(event.getEntityId()))
        .map(ChangeEvent::getEventType)
        .collect(Collectors.toSet());
  }
}
