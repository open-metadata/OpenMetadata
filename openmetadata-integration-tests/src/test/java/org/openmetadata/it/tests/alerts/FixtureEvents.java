package org.openmetadata.it.tests.alerts;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

/** Literal change events, so a fixture never changes because a generated class gained a default. */
final class FixtureEvents {

  private static final Path TABLE_EVENTS =
      Path.of("src", "test", "resources", "alerts", "table-events.json");

  private FixtureEvents() {}

  /** A table created, the same table described again, and a topic created. */
  static List<String> tableEvents() {
    List<String> events = new ArrayList<>();
    try {
      for (JsonNode event : JsonUtils.readTree(Files.readString(TABLE_EVENTS))) {
        events.add(event.toString());
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return events;
  }

  /**
   * The fixture events with ids of their own, each named {@code tableFqn}: an alert filtered to
   * that table still reads the topic event, and only the alert's source drops it.
   */
  static List<String> ownTableEvents(String tableFqn) {
    return tableEvents().stream().map(event -> ownEvent(event, tableFqn)).toList();
  }

  /** Stores the events, and returns an offset at or past the last of them. */
  static long insert(List<String> events) {
    events.forEach(event -> Entity.getCollectionDAO().changeEventDAO().insert(event));
    return AlertFixtures.latestOffset();
  }

  /**
   * The event with an id of its own, dated now, about the table {@code tableFqn}. Other tests store
   * the same fixtures, so a test that counts what its alert sent, or filters by table, uses its own.
   */
  static String ownEvent(String event, String tableFqn) {
    ObjectNode node = (ObjectNode) JsonUtils.readTree(event);
    ObjectNode entity = (ObjectNode) JsonUtils.readTree(node.get("entity").asText());
    entity.put("fullyQualifiedName", tableFqn);
    node.put("id", UUID.randomUUID().toString());
    node.put("timestamp", System.currentTimeMillis());
    node.put("entityFullyQualifiedName", tableFqn);
    node.put("entity", entity.toString());
    return node.toString();
  }

  static String idOf(String event) {
    return JsonUtils.readTree(event).get("id").asText();
  }
}
