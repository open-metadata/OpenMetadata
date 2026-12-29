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

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.openmetadata.it.tests.MetricMigrationSqlFixture.currentConnectionType;
import static org.openmetadata.it.tests.MetricMigrationSqlFixture.readMigrationScripts;

import java.net.URI;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.ScratchTables;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.mcp.auth.AccessToken;
import org.openmetadata.mcp.auth.RefreshToken;
import org.openmetadata.mcp.server.auth.repository.OAuthAuthorizationCodeRepository;
import org.openmetadata.mcp.server.auth.repository.OAuthTokenRepository;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.teams.User;

/**
 * The 2.1.0 migration ends the MCP grants of users that no longer exist or are deleted. Runs the
 * shipped statements twice to prove they touch only those grants, match a grant stored under
 * another casing of a live user's name, and change nothing the second time.
 *
 * <p>The statements touch every grant on the server, so they run on a scratch database holding a
 * copy of this test's grants and users, never on the shared tables other tests' grants live in.
 */
class McpGrantMigrationIT {
  private static final long IN_A_DAY = 86_400_000L;

  private static final String USER_TABLE = "user_entity";
  private static final List<String> GRANT_TABLES =
      List.of("oauth_authorization_codes", "oauth_access_tokens", "oauth_refresh_tokens");
  // Counted per client, one client per seeded user: user_name compares case-insensitively on
  // MySQL, so counting by name would also count the grant seeded under the other casing.
  private static final List<String> LIVE_GRANT_COUNTS =
      List.of(
          "SELECT COUNT(*) FROM oauth_authorization_codes WHERE client_id = :client",
          "SELECT COUNT(*) FROM oauth_access_tokens WHERE client_id = :client",
          "SELECT COUNT(*) FROM oauth_refresh_tokens WHERE client_id = :client AND revoked = FALSE");

  @Test
  void grantsOfMissingAndDeletedUsersEndAndLiveUsersKeepTheirs() throws Exception {
    List<String> statements =
        readMigrationScripts(currentConnectionType()).postStatements().stream()
            .filter(statement -> statement.contains("oauth_"))
            .toList();
    assertEquals(3, statements.size(), "the migration carries one statement per grant table");
    User live = null;
    User deleted = null;
    try {
      live = createUser();
      deleted = createUser();
      SdkClients.adminClient().users().delete(deleted.getId().toString());
      runOverSeededGrants(statements, live.getName(), deleted.getName());
    } finally {
      hardDeleteIfCreated(live);
      hardDeleteIfCreated(deleted);
    }
  }

  private static void runOverSeededGrants(
      List<String> statements, String liveName, String deletedName) {
    String missingName = "mcp_gone_" + UUID.randomUUID();
    String liveOtherCasing = liveName.toUpperCase(Locale.ROOT);
    Map<String, String> clientByUser = new LinkedHashMap<>();
    for (String user : List.of(missingName, deletedName, liveName, liveOtherCasing)) {
      clientByUser.put(user, "mcp-grant-migration-" + UUID.randomUUID());
    }
    TestSuiteBootstrap.getJdbi()
        .useHandle(
            handle -> {
              try {
                clientByUser.forEach(
                    (user, clientId) -> {
                      handle.execute("INSERT INTO oauth_clients (client_id) VALUES (?)", clientId);
                      seedGrant(clientId, user);
                    });
                ScratchDatabase.withDatabase(
                    scratch -> {
                      copyGrantsAndUsers(
                          scratch, clientByUser.values(), List.of(liveName, deletedName));
                      statements.forEach(scratch::execute);
                      statements.forEach(scratch::execute);

                      assertGrants(scratch, clientByUser.get(missingName), 0);
                      assertGrants(scratch, clientByUser.get(deletedName), 0);
                      assertGrants(scratch, clientByUser.get(liveName), 1);
                      assertGrants(scratch, clientByUser.get(liveOtherCasing), 1);
                    });
              } finally {
                clientByUser
                    .values()
                    .forEach(
                        clientId ->
                            handle.execute(
                                "DELETE FROM oauth_clients WHERE client_id = ?", clientId));
              }
            });
  }

  private static void copyGrantsAndUsers(
      Handle scratch, Collection<String> clientIds, List<String> users) {
    ScratchTables.create(scratch, USER_TABLE);
    ScratchTables.create(scratch, GRANT_TABLES.toArray(String[]::new));
    ScratchTables.copyRows(scratch, USER_TABLE, "name", users);
    GRANT_TABLES.forEach(
        table -> ScratchTables.copyRows(scratch, table, "client_id", List.copyOf(clientIds)));
  }

  private static void assertGrants(Handle scratch, String clientId, int expected) {
    for (String query : LIVE_GRANT_COUNTS) {
      assertEquals(
          expected,
          scratch.createQuery(query).bind("client", clientId).mapTo(Integer.class).one(),
          query + " for " + clientId);
    }
  }

  private static void seedGrant(String clientId, String userName) {
    long expiresAt = System.currentTimeMillis() + IN_A_DAY;
    new OAuthAuthorizationCodeRepository()
        .store(
            UUID.randomUUID().toString(),
            clientId,
            userName,
            "codeChallenge-123456789012345678901234567890123456789012",
            "S256",
            URI.create("http://127.0.0.1:9090/callback"),
            List.of("openid"),
            expiresAt);
    OAuthTokenRepository tokens = new OAuthTokenRepository();
    tokens.storeRefreshToken(
        new RefreshToken(UUID.randomUUID().toString(), clientId, List.of(), expiresAt),
        clientId,
        userName,
        List.of());
    tokens.storeAccessToken(
        new AccessToken(UUID.randomUUID().toString(), clientId, List.of(), expiresAt),
        clientId,
        userName,
        List.of());
  }

  private static User createUser() {
    String name = "mcp_grant_migration_" + UUID.randomUUID().toString().substring(0, 8);
    return SdkClients.adminClient()
        .users()
        .create(new CreateUser().withName(name).withEmail(name + "@example.com"));
  }

  private static void hardDeleteIfCreated(User user) {
    if (user != null) {
      SdkClients.adminClient()
          .users()
          .delete(user.getId().toString(), Map.of("hardDelete", "true"));
    }
  }
}
