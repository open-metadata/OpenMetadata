package org.openmetadata.it.tests.alerts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.openmetadata.it.tests.alerts.WebhookSecretsMigrationIT.deleteMarkersOf;
import static org.openmetadata.it.tests.alerts.WebhookSecretsMigrationIT.dialect;
import static org.openmetadata.it.tests.alerts.WebhookSecretsMigrationIT.legacyProfile;
import static org.openmetadata.it.tests.alerts.WebhookSecretsMigrationIT.openedProfileValue;
import static org.openmetadata.it.tests.alerts.WebhookSecretsMigrationIT.runProfileStep;
import static org.openmetadata.it.tests.alerts.WebhookSecretsMigrationIT.stepVersion;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.AccessControlDAOs.TeamDAO;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/**
 * The 2.1.0 webhook secrets migration step that stops part way leaves nothing behind.
 *
 * <p>Serial: it stores a team change event the step cannot read in the shared change event table.
 * An alert of another test that matches team events reads it too, cannot evaluate it and records
 * it as a failed event; nothing keeps the event away from those alerts.
 */
@Tag(TestLane.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class WebhookSecretsMigrationStoppedStepIT {

  /**
   * A step that stops part way leaves every row as it was and records nothing, so the next run
   * starts from what releases before 2.1 stored. Here it stops on a stored change event it cannot
   * read, after it has rewritten the team rows.
   */
  @Test
  void aStepThatStopsPartWayLeavesNothingBehind(TestNamespace ns) {
    String endpoint = "https://hooks.example.com/" + ns.shortPrefix();
    Team team =
        SdkClients.adminClient()
            .teams()
            .create(
                new CreateTeam()
                    .withName(ns.prefix("stopped_team"))
                    .withTeamType(CreateTeam.TeamType.GROUP));
    TeamDAO dao = Entity.getCollectionDAO().teamDAO();
    Team stored =
        JsonUtils.readValue(dao.findById(dao.getTableName(), team.getId(), ""), Team.class);
    dao.update(stored.withProfile(legacyProfile(endpoint, ns.prefix("secret"))));
    EntityRepository.invalidateCacheForEntity(
        Entity.TEAM, team.getId(), team.getFullyQualifiedName());
    String rowBefore = dao.findById(dao.getTableName(), team.getId(), "");
    UUID unreadable = insertChangeEvent(Entity.TEAM, "{\"endpoint\": \"" + endpoint);

    try {
      assertThrows(RuntimeException.class, () -> runProfileStep(stepVersion(ns)));
      assertEquals(rowBefore, dao.findById(dao.getTableName(), team.getId(), ""));
      makeReadable(unreadable);
      runProfileStep(stepVersion(ns));
    } finally {
      makeReadable(unreadable);
      deleteMarkersOf(stepVersion(ns));
    }

    JsonNode row = JsonUtils.readTree(dao.findById(dao.getTableName(), team.getId(), ""));
    assertEquals(endpoint, openedProfileValue(row, "/endpoint"));
  }

  // A change event as releases before 2.1 stored it, carrying {@code entity} as written: inserted
  // directly, since the event DAO of 2.1 masks every event it stores.
  private static UUID insertChangeEvent(String entityType, String entity) {
    UUID id = UUID.randomUUID();
    String json =
        JsonUtils.pojoToJson(
            new ChangeEvent()
                .withId(id)
                .withEventType(EventType.ENTITY_UPDATED)
                .withEntityType(entityType)
                .withEntityId(UUID.randomUUID())
                .withUserName("admin")
                .withTimestamp(System.currentTimeMillis())
                .withEntity(entity));
    String sql =
        dialect() == ConnectionType.MYSQL
            ? "INSERT INTO change_event (json) VALUES (:json)"
            : "INSERT INTO change_event (json) VALUES (:json::jsonb)";
    TestSuiteBootstrap.getJdbi()
        .useHandle(handle -> handle.createUpdate(sql).bind("json", json).execute());
    return id;
  }

  // Rewritten in place, never deleted: a deleted row leaves a hole in the change event offsets, and
  // every consumer on the server stops at a hole for its grace period before it steps over it.
  private static void makeReadable(UUID eventId) {
    String sql =
        dialect() == ConnectionType.MYSQL
            ? "UPDATE change_event SET json = JSON_SET(json, '$.entity', '{}')"
                + " WHERE json ->> '$.id' = :id"
            : "UPDATE change_event SET json = jsonb_set(json, '{entity}', '\"{}\"'::jsonb)"
                + " WHERE json ->> 'id' = :id";
    TestSuiteBootstrap.getJdbi()
        .useHandle(handle -> handle.createUpdate(sql).bind("id", eventId.toString()).execute());
  }
}
