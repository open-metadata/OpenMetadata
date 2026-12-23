package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.statement.Update;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.ScratchTables;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.v210.FirstTimeUserMigration;

/**
 * Exercises the 2.1.0 backfill that marks users who signed in or were active before the upgrade as
 * no longer first-time users.
 *
 * <p>The backfill rewrites every user_entity row that qualifies, so it runs on a scratch database
 * holding the server's definition of user_entity. Each test creates its users through the API,
 * copies their stored rows in and puts them in the pre-2.1.0 shape there.
 */
@ExtendWith(TestNamespaceExtension.class)
class FirstTimeUserMigrationIT {

  private static final String FIELD = "isFirstTimeUser";
  private static final String USER_ENTITY = "user_entity";

  @Test
  void backfillMarksUsersWithALoginOrActivityTime(TestNamespace ns) {
    UUID loggedIn = createUser(ns, "loggedin");
    UUID activeOnly = createUser(ns, "activeonly");

    withPreUpgradeCopiesOf(
        List.of(loggedIn, activeOnly),
        handle -> {
          setField(handle, loggedIn, "lastLoginTime", "100");
          setField(handle, activeOnly, "lastActivityTime", "200");

          runBackfill(handle);

          assertEquals("false", readField(handle, loggedIn));
          assertEquals(
              "false",
              readField(handle, activeOnly),
              "SSO and token users set only lastActivityTime");
        });
  }

  @Test
  void backfillLeavesNewAndAlreadyFlaggedUsersAloneAndIsIdempotent(TestNamespace ns) {
    UUID neverSignedIn = createUser(ns, "never");
    UUID alreadyFlagged = createUser(ns, "flagged");

    withPreUpgradeCopiesOf(
        List.of(neverSignedIn, alreadyFlagged),
        handle -> {
          setField(handle, neverSignedIn, "lastLoginTime", null);
          setField(handle, neverSignedIn, "lastActivityTime", null);
          setField(handle, alreadyFlagged, "lastLoginTime", "500");
          setField(handle, alreadyFlagged, FIELD, "true");

          runBackfill(handle);
          runBackfill(handle);

          assertNull(
              readField(handle, neverSignedIn),
              "a user who never signed in stays a first-time user");
          assertEquals(
              "true", readField(handle, alreadyFlagged), "an existing value is left alone");
        });
  }

  /**
   * Runs {@code body} on a scratch database holding copies of these users' stored rows, as they
   * were stored before 2.1.0, without the flag.
   */
  private void withPreUpgradeCopiesOf(List<UUID> users, Consumer<Handle> body) {
    ScratchDatabase.withDatabase(
        handle -> {
          ScratchTables.create(handle, USER_ENTITY);
          ScratchTables.copyRows(
              handle, USER_ENTITY, "id", users.stream().map(UUID::toString).toList());
          users.forEach(id -> setField(handle, id, FIELD, null));
          body.accept(handle);
        });
  }

  private UUID createUser(TestNamespace ns, String prefix) {
    String name =
        (prefix + ns.uniqueShortId()).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    User user =
        SdkClients.adminClient()
            .users()
            .create(new CreateUser().withName(name).withEmail(name + "@test.openmetadata.org"));
    return user.getId();
  }

  private void runBackfill(Handle handle) {
    FirstTimeUserMigration.backfillFirstTimeUser(handle, dialect());
  }

  /** Writes a JSON literal straight into the stored row; {@code null} removes the field. */
  private void setField(Handle handle, UUID id, String field, String jsonValue) {
    String sql =
        switch (dialect()) {
          case MYSQL -> jsonValue == null
              ? "UPDATE user_entity SET json = JSON_REMOVE(json, '$." + field + "') WHERE id = :id"
              : "UPDATE user_entity SET json = JSON_SET(json, '$."
                  + field
                  + "', CAST(:value AS JSON)) WHERE id = :id";
          case POSTGRES -> jsonValue == null
              ? "UPDATE user_entity SET json = json - '" + field + "' WHERE id = :id"
              : "UPDATE user_entity SET json = jsonb_set(json, '{"
                  + field
                  + "}', CAST(:value AS jsonb)) WHERE id = :id";
        };
    Update update = handle.createUpdate(sql).bind("id", id.toString());
    if (jsonValue != null) {
      update.bind("value", jsonValue);
    }
    update.execute();
  }

  private String readField(Handle handle, UUID id) {
    String projection =
        dialect() == ConnectionType.MYSQL
            ? "JSON_UNQUOTE(JSON_EXTRACT(json, '$." + FIELD + "'))"
            : "json ->> '" + FIELD + "'";
    String raw =
        handle
            .createQuery("SELECT " + projection + " FROM user_entity WHERE id = :id")
            .bind("id", id.toString())
            .mapTo(String.class)
            .findOne()
            .orElse(null);
    return "null".equals(raw) ? null : raw;
  }

  private ConnectionType dialect() {
    return "mysql".equalsIgnoreCase(System.getProperty("databaseType", "postgres"))
        ? ConnectionType.MYSQL
        : ConnectionType.POSTGRES;
  }
}
