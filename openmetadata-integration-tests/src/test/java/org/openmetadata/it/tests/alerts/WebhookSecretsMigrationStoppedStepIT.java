package org.openmetadata.it.tests.alerts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.openmetadata.it.tests.alerts.WebhookSecretsMigrationIT.TEAMS;
import static org.openmetadata.it.tests.alerts.WebhookSecretsMigrationIT.copyTeam;
import static org.openmetadata.it.tests.alerts.WebhookSecretsMigrationIT.createTeam;
import static org.openmetadata.it.tests.alerts.WebhookSecretsMigrationIT.insertChangeEvent;
import static org.openmetadata.it.tests.alerts.WebhookSecretsMigrationIT.legacyProfile;
import static org.openmetadata.it.tests.alerts.WebhookSecretsMigrationIT.openedProfileValue;
import static org.openmetadata.it.tests.alerts.WebhookSecretsMigrationIT.readJson;
import static org.openmetadata.it.tests.alerts.WebhookSecretsMigrationIT.runProfileStep;
import static org.openmetadata.it.tests.alerts.WebhookSecretsMigrationIT.withMigrationTables;
import static org.openmetadata.it.tests.alerts.WebhookSecretsMigrationIT.writeJson;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

/**
 * The 2.1.0 webhook secrets migration step that stops part way leaves nothing behind. It runs on a
 * scratch database, like {@link WebhookSecretsMigrationIT}, so the change event it cannot read
 * never reaches the server's change event table.
 */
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
    Team team = createTeam(ns, "stopped_team");

    withMigrationTables(
        handle -> {
          Team stored = copyTeam(handle, team);
          writeJson(
              handle,
              TEAMS,
              team.getId(),
              JsonUtils.pojoToJson(
                  stored.withProfile(legacyProfile(endpoint, ns.prefix("secret")))));
          String rowBefore = readJson(handle, TEAMS, team.getId());
          insertChangeEvent(handle, changeEvent("{\"endpoint\": \"" + endpoint));

          assertThrows(RuntimeException.class, () -> runProfileStep(handle));
          assertEquals(rowBefore, readJson(handle, TEAMS, team.getId()));
          handle.execute("DELETE FROM change_event");
          runProfileStep(handle);

          JsonNode row = JsonUtils.readTree(readJson(handle, TEAMS, team.getId()));
          assertEquals(endpoint, openedProfileValue(row, "/endpoint"));
        });
  }

  // A team change event as releases before 2.1 stored it, carrying {@code entity} as written.
  private static String changeEvent(String entity) {
    return JsonUtils.pojoToJson(
        new ChangeEvent()
            .withId(UUID.randomUUID())
            .withEventType(EventType.ENTITY_UPDATED)
            .withEntityType(Entity.TEAM)
            .withEntityId(UUID.randomUUID())
            .withUserName("admin")
            .withTimestamp(System.currentTimeMillis())
            .withEntity(entity));
  }
}
