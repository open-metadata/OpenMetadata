package org.openmetadata.it.platform.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Tag;
import org.openmetadata.it.bootstrap.ForkedServerNode;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/**
 * The audit log writer on two servers, one of them killed while it writes: every change event ends
 * with exactly one audit row. A row commits with the position that passes its event, so a server
 * killed mid turn leaves neither a gap nor a second row once the other server carries on.
 */
@Tag("multi-node")
class AuditLogCrashIT {
  private static final int ROUNDS = 3;
  private static final int EVENTS_PER_ROUND = 200;

  @RepeatedTest(ROUNDS)
  void aServerKilledWhileItWritesTheAuditLogLeavesOneRowPerEvent() {
    List<UUID> written = writtenWhileASecondServerIsKilled();

    Awaitility.await("an audit row for every change event")
        .atMost(Duration.ofMinutes(3))
        .pollInterval(Duration.ofSeconds(2))
        .until(() -> written.stream().allMatch(id -> rowsOf(id) >= 1));
    List<UUID> notOnce = written.stream().filter(id -> rowsOf(id) != 1).toList();
    assertEquals(List.of(), notOnce, "change events without exactly one audit row");
  }

  private static List<UUID> writtenWhileASecondServerIsKilled() {
    ForkedServerNode second = ForkedServerNode.start(ForkedServerNode.Settings.DEFAULT);
    try {
      return insertEvents(EVENTS_PER_ROUND);
    } finally {
      second.kill();
    }
  }

  private static List<UUID> insertEvents(int count) {
    List<UUID> ids = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      UUID id = UUID.randomUUID();
      ChangeEvent event =
          new ChangeEvent()
              .withId(id)
              .withEventType(EventType.ENTITY_UPDATED)
              .withEntityType(Entity.TABLE)
              .withEntityId(UUID.randomUUID())
              .withEntityFullyQualifiedName("crash_service.db.schema.table_" + i)
              .withUserName("admin")
              .withTimestamp(System.currentTimeMillis());
      Entity.getCollectionDAO().changeEventDAO().insert(JsonUtils.pojoToJson(event));
      ids.add(id);
    }
    return ids;
  }

  private static int rowsOf(UUID changeEventId) {
    boolean mysql = TestSuiteBootstrap.getConnectionType() == ConnectionType.MYSQL;
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(
                        mysql
                            ? "SELECT COUNT(*) FROM audit_log_event WHERE change_event_id = :id"
                            : "SELECT COUNT(*) FROM audit_log_event"
                                + " WHERE change_event_id = CAST(:id AS uuid)")
                    .bind("id", changeEventId.toString())
                    .mapTo(Integer.class)
                    .one());
  }
}
