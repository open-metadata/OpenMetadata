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

package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.awaitility.Awaitility;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.sqlobject.SqlObjectPlugin;
import org.jdbi.v3.sqlobject.SqlObjects;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareAnnotationSqlLocator;
import org.openmetadata.service.migration.utils.v208.McpGrantUserNameIndexes;
import org.openmetadata.service.migration.utils.v210.McpConsentColumns;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Ends a deleted user's MCP grants on the shipped tables: every grant under the name goes, whatever
 * its casing, and no other user's refresh token is locked meanwhile. On MySQL the revoke once
 * scanned and locked every user's tokens, and a refresh by anyone else deadlocked against it. The
 * deleted user holds many rotated tokens, as one who refreshes often does: against a plain
 * user-name index that made the revoked index the cheaper plan again. The MySQL user-name indexes
 * come from the 2.0.8 Java migration step, run twice to show a rerun is harmless.
 */
@Testcontainers(disabledWithoutDocker = true)
@Execution(ExecutionMode.SAME_THREAD)
class McpGrantRevocationSqlTest {
  private static final String DATABASE = "mcp_grants";
  private static final String PASSWORD = "mcp-grants-test";
  private static final String MYSQL = "mysql";
  private static final String MYSQL_PRODUCT = "MySQL";
  private static final List<String> MIGRATIONS = List.of("1.12.4", "1.13.0", "2.0.7", "2.1.0");
  private static final String CLIENT = "client-1";
  // Grants written before they used the account's own name may hold the provider's spelling.
  private static final String DELETED_USER = "alice";
  private static final String DELETED_USER_AS_STORED = "Alice";
  private static final String OTHER_USER = "bob";
  private static final String REFRESHING_USER = "carol";
  private static final String FIRST_SIGN_IN_USER = "dave";
  private static final String OTHER_CLIENT = "client-2";
  private static final String CLIENT_USER = "erin";
  private static final String CLIENT_USER_AS_STORED = "Erin";
  private static final String BYSTANDER = "frank";
  private static final long NOW = 1_000_000L;
  private static final long LATER = NOW + 600_000L;
  private static final int ROTATED_TOKENS = 50;
  private static final int MORE_USERS = 5;

  @Test
  void deletingAUserEndsOnlyItsGrantsOnMysql() throws IOException {
    try (GenericContainer<?> database =
        new GenericContainer<>("mysql:8.4.13")
            .withEnv("MYSQL_DATABASE", DATABASE)
            .withEnv("MYSQL_ROOT_PASSWORD", PASSWORD)
            .withEnv("MYSQL_ROOT_HOST", "%")
            .withExposedPorts(3306)
            .waitingFor(
                Wait.forSuccessfulCommand(
                    "mysql --protocol=TCP --host=127.0.0.1 --user=root --password="
                        + PASSWORD
                        + " --execute='SELECT 1'"))) {
      database.start();
      String url =
          "jdbc:mysql://%s:%d/%s?allowPublicKeyRetrieval=true&useSSL=false"
              .formatted(database.getHost(), database.getMappedPort(3306), DATABASE);
      Jdbi jdbi = connect(url, "root", "com.mysql.cj.jdbc.Driver", MYSQL);
      assertEquals(3, countUserNameIndexes(jdbi));
      runChecks(jdbi, "SET SESSION innodb_lock_wait_timeout = 2");
    }
  }

  @Test
  void deletingAUserEndsOnlyItsGrantsOnPostgres() throws IOException {
    try (GenericContainer<?> database =
        new GenericContainer<>("postgres:15")
            .withEnv("POSTGRES_DB", DATABASE)
            .withEnv("POSTGRES_PASSWORD", PASSWORD)
            .withExposedPorts(5432)
            .waitingFor(
                Wait.forLogMessage(".*database system is ready to accept connections.*\\n", 2))) {
      database.start();
      String url =
          "jdbc:postgresql://%s:%d/%s"
              .formatted(database.getHost(), database.getMappedPort(5432), DATABASE);
      Jdbi jdbi = connect(url, "postgres", "org.postgresql.Driver", "postgres");
      runChecks(jdbi, "SET lock_timeout = '2s'");
    }
  }

  private Jdbi connect(String url, String username, String driver, String dialect)
      throws IOException {
    Jdbi jdbi = Jdbi.create(url, username, PASSWORD);
    jdbi.installPlugin(new SqlObjectPlugin());
    jdbi.getConfig(SqlObjects.class).setSqlLocator(new ConnectionAwareAnnotationSqlLocator(driver));
    applyTableMigrations(jdbi, dialect);
    jdbi.useHandle(
        handle -> handle.execute("INSERT INTO oauth_clients (client_id) VALUES (?)", CLIENT));
    return jdbi;
  }

  /** The delete stays open while another user's refresh rotates its token. */
  private void runChecks(Jdbi jdbi, String failLockWaitsAfterTwoSeconds) {
    seedGrant(jdbi, DELETED_USER_AS_STORED);
    seedRotatedTokens(jdbi, DELETED_USER_AS_STORED);
    seedGrant(jdbi, OTHER_USER);
    seedLiveTokensOfMoreUsers(jdbi);
    try (Handle deleting = jdbi.open();
        Handle refreshing = jdbi.open()) {
      deleting.begin();
      deleting.attach(OAuthDAOs.OAuthRefreshTokenDAO.class).revokeAllGrantsOfUser(DELETED_USER);
      refreshing.execute(failLockWaitsAfterTwoSeconds);
      rotateLikeOAuthTokenRepository(refreshing.attach(OAuthDAOs.OAuthRefreshTokenDAO.class));
      deleting.commit();
    }
    assertGrantEnded(jdbi, DELETED_USER_AS_STORED);
    assertGrantKept(jdbi, OTHER_USER);
    assertClientTokenRevocation(jdbi);
    assertRevocationSerializesWithIssuance(jdbi);
    assertUserRevocationWaitsForIssuance(jdbi);
    assertUserRevocationWaitsForFirstSignIn(jdbi);
    assertUserClientRevocation(jdbi);
    assertClientRemoval(jdbi);
  }

  private void assertClientTokenRevocation(Jdbi jdbi) {
    OAuthDAOs.OAuthClientDAO clients = jdbi.onDemand(OAuthDAOs.OAuthClientDAO.class);
    final var before = clients.listClients("", 100, NOW).getFirst();
    assertEquals(1, before.getActiveAccessTokens());
    assertEquals(MORE_USERS + 1, before.getActiveRefreshTokens());
    jdbi.onDemand(OAuthDAOs.OAuthAccessTokenDAO.class)
        .insert("expired", "encrypted", CLIENT, OTHER_USER, "[]", NOW);
    assertEquals(1, clients.listClients("", 100, NOW).getFirst().getActiveAccessTokens());
    assertTrue(clients.revokeGrants(CLIENT));
    assertNotNull(clients.findByClientId(CLIENT));
    assertEquals(0, clients.listClients("", 100, NOW).getFirst().getActiveAccessTokens());
    assertEquals(0, clients.listClients("", 100, NOW).getFirst().getActiveRefreshTokens());
    assertNull(
        jdbi.onDemand(OAuthDAOs.OAuthAuthorizationCodeDAO.class).findByCode("code-" + OTHER_USER));
    assertNull(
        jdbi.onDemand(OAuthDAOs.McpPendingAuthRequestDAO.class)
            .findByAuthRequestId("consent-" + OTHER_USER));
    assertTrue(clients.revokeGrants(CLIENT));
    assertEquals(false, clients.revokeGrants("missing"));
  }

  private void assertRevocationSerializesWithIssuance(Jdbi jdbi) {
    final McpGrantTransaction transaction =
        new McpGrantTransaction(() -> jdbi.onDemand(CollectionDAO.class));
    final OAuthDAOs.OAuthClientDAO clients = jdbi.onDemand(OAuthDAOs.OAuthClientDAO.class);
    final CountDownLatch issued = new CountDownLatch(1);
    final CountDownLatch revokeStarted = new CountDownLatch(1);
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      final var issuing =
          executor.submit(
              () ->
                  transaction.execute(
                      CLIENT,
                      () -> {
                        final var tokens =
                            McpGrantTransaction.resolve(
                                OAuthDAOs::oauthAccessTokenDAO,
                                jdbi.onDemand(OAuthDAOs.OAuthAccessTokenDAO.class));
                        tokens.insert(
                            "concurrent-access", "encrypted", CLIENT, OTHER_USER, "[]", LATER);
                        issued.countDown();
                        assertTrue(revokeStarted.await(5, TimeUnit.SECONDS));
                        return null;
                      }));
      assertTrue(issued.await(5, TimeUnit.SECONDS));
      final var revoking =
          executor.submit(
              () -> {
                revokeStarted.countDown();
                return clients.revokeGrants(CLIENT);
              });
      issuing.get(10, TimeUnit.SECONDS);
      assertTrue(revoking.get(10, TimeUnit.SECONDS));
      assertNull(
          jdbi.onDemand(OAuthDAOs.OAuthAccessTokenDAO.class).findByTokenHash("concurrent-access"));
      transaction.execute(
          CLIENT,
          () -> {
            assertNull(
                McpGrantTransaction.resolve(
                        OAuthDAOs::oauthRefreshTokenDAO,
                        jdbi.onDemand(OAuthDAOs.OAuthRefreshTokenDAO.class))
                    .findByTokenHash("rotated-" + OTHER_USER));
            return null;
          });
    } catch (Exception exception) {
      throw new AssertionError("Grant issuance and revocation must serialize", exception);
    }
  }

  /**
   * An administrator ending a user's grants waits for a refresh of theirs that holds the client,
   * then ends the token it issued too. Without the client lock, PostgreSQL's delete would not see
   * the uncommitted token and it would survive the revoke.
   */
  private void assertUserRevocationWaitsForIssuance(final Jdbi jdbi) {
    final McpGrantTransaction transaction =
        new McpGrantTransaction(() -> jdbi.onDemand(CollectionDAO.class));
    jdbi.onDemand(OAuthDAOs.OAuthRefreshTokenDAO.class)
        .insert("refresh-" + REFRESHING_USER, "encrypted", CLIENT, REFRESHING_USER, "[]", LATER);
    final CountDownLatch issued = new CountDownLatch(1);
    final CountDownLatch revokeWaiting = new CountDownLatch(1);
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      final var issuing =
          executor.submit(
              () ->
                  transaction.execute(
                      CLIENT,
                      () -> {
                        McpGrantTransaction.resolve(
                                OAuthDAOs::oauthAccessTokenDAO,
                                jdbi.onDemand(OAuthDAOs.OAuthAccessTokenDAO.class))
                            .insert(
                                "inflight-" + REFRESHING_USER,
                                "encrypted",
                                CLIENT,
                                REFRESHING_USER,
                                "[]",
                                LATER);
                        issued.countDown();
                        assertTrue(revokeWaiting.await(10, TimeUnit.SECONDS));
                        return null;
                      }));
      assertTrue(issued.await(5, TimeUnit.SECONDS));
      final var revoking = executor.submit(() -> transaction.revokeUser(REFRESHING_USER));
      Awaitility.await("the revoke is waiting or done")
          .atMost(Duration.ofSeconds(5))
          .until(() -> revoking.isDone() || countLockWaits(jdbi) > 0);
      revokeWaiting.countDown();
      issuing.get(10, TimeUnit.SECONDS);
      revoking.get(10, TimeUnit.SECONDS);
    } catch (InterruptedException | ExecutionException | TimeoutException exception) {
      throw new AssertionError(
          "A user's revoke must wait for issuance on their clients", exception);
    }
    assertNull(
        jdbi.onDemand(OAuthDAOs.OAuthAccessTokenDAO.class)
            .findByTokenHash("inflight-" + REFRESHING_USER));
    assertTrue(
        jdbi.onDemand(OAuthDAOs.OAuthRefreshTokenDAO.class)
            .findByTokenHash("refresh-" + REFRESHING_USER)
            .revoked());
  }

  /**
   * A first Basic Auth sign-in has no saved grant, only a pending request with no user, while it
   * writes its code. The revoke must still lock that client, or the code would outlive it.
   */
  private void assertUserRevocationWaitsForFirstSignIn(final Jdbi jdbi) {
    final McpGrantTransaction transaction =
        new McpGrantTransaction(() -> jdbi.onDemand(CollectionDAO.class));
    insertPendingSignIn(jdbi);
    final CountDownLatch written = new CountDownLatch(1);
    final CountDownLatch revokeWaiting = new CountDownLatch(1);
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      final var signingIn =
          executor.submit(
              () ->
                  transaction.execute(
                      CLIENT,
                      () -> {
                        writeFirstCodeLikeBasicAuthLogin(jdbi);
                        written.countDown();
                        assertTrue(revokeWaiting.await(10, TimeUnit.SECONDS));
                        return null;
                      }));
      assertTrue(written.await(5, TimeUnit.SECONDS));
      final var revoking = executor.submit(() -> transaction.revokeUser(FIRST_SIGN_IN_USER));
      Awaitility.await("the revoke is waiting or done")
          .atMost(Duration.ofSeconds(5))
          .until(() -> revoking.isDone() || countLockWaits(jdbi) > 0);
      revokeWaiting.countDown();
      signingIn.get(10, TimeUnit.SECONDS);
      revoking.get(10, TimeUnit.SECONDS);
    } catch (InterruptedException | ExecutionException | TimeoutException exception) {
      throw new AssertionError("A user's revoke must wait for their first sign-in", exception);
    }
    assertNull(
        jdbi.onDemand(OAuthDAOs.OAuthAuthorizationCodeDAO.class)
            .findByCode("code-" + FIRST_SIGN_IN_USER));
  }

  private static void insertPendingSignIn(final Jdbi jdbi) {
    jdbi.onDemand(OAuthDAOs.McpPendingAuthRequestDAO.class)
        .insert(
            "signin-" + FIRST_SIGN_IN_USER,
            CLIENT,
            "challenge",
            "S256",
            "https://client.example/callback",
            null,
            "[\"openid\"]",
            null,
            null,
            null,
            LATER);
  }

  /** As BasicAuthLoginServlet.completeLogin: the code is written and the request deleted. */
  private static void writeFirstCodeLikeBasicAuthLogin(final Jdbi jdbi) {
    McpGrantTransaction.resolve(
            OAuthDAOs::oauthAuthorizationCodeDAO,
            jdbi.onDemand(OAuthDAOs.OAuthAuthorizationCodeDAO.class))
        .insert(
            "code-" + FIRST_SIGN_IN_USER,
            CLIENT,
            FIRST_SIGN_IN_USER,
            "challenge",
            "S256",
            "https://client.example/callback",
            "[\"openid\"]",
            LATER);
    McpGrantTransaction.resolve(
            OAuthDAOs::mcpPendingAuthRequestDAO,
            jdbi.onDemand(OAuthDAOs.McpPendingAuthRequestDAO.class))
        .delete("signin-" + FIRST_SIGN_IN_USER);
  }

  /** Lock waits in this test's database only. Each test runs on its own MySQL or Postgres. */
  private static int countLockWaits(final Jdbi jdbi) throws SQLException {
    return jdbi.withHandle(
        handle -> {
          final boolean isMySql =
              MYSQL_PRODUCT.equals(handle.getConnection().getMetaData().getDatabaseProductName());
          final String query =
              isMySql
                  ? "SELECT COUNT(*) FROM information_schema.innodb_trx t"
                      + " JOIN information_schema.processlist p ON p.id = t.trx_mysql_thread_id"
                      + " WHERE t.trx_state = 'LOCK WAIT' AND p.db = DATABASE()"
                  : "SELECT COUNT(*) FROM pg_stat_activity"
                      + " WHERE datname = current_database() AND wait_event_type = 'Lock'";
          return handle.createQuery(query).mapTo(Integer.class).one();
        });
  }

  /**
   * Ending one user's grant on one client ends it under every stored spelling of the name, codes
   * and waiting consents included, and leaves that user's grant on another client and other users'
   * grants on this one.
   */
  private void assertUserClientRevocation(final Jdbi jdbi) {
    final OAuthDAOs.OAuthAccessTokenDAO access = jdbi.onDemand(OAuthDAOs.OAuthAccessTokenDAO.class);
    final OAuthDAOs.OAuthRefreshTokenDAO refresh =
        jdbi.onDemand(OAuthDAOs.OAuthRefreshTokenDAO.class);
    final McpGrantTransaction transaction =
        new McpGrantTransaction(() -> jdbi.onDemand(CollectionDAO.class));
    jdbi.useHandle(
        handle -> handle.execute("INSERT INTO oauth_clients (client_id) VALUES (?)", OTHER_CLIENT));
    seedGrant(jdbi, CLIENT_USER_AS_STORED);
    access.insert("access-lower-" + CLIENT_USER, "encrypted", CLIENT, CLIENT_USER, "[]", LATER);
    refresh.insert("refresh-lower-" + CLIENT_USER, "encrypted", CLIENT, CLIENT_USER, "[]", LATER);
    access.insert("access-on-other-client", "encrypted", OTHER_CLIENT, CLIENT_USER, "[]", LATER);
    refresh.insert("refresh-on-other-client", "encrypted", OTHER_CLIENT, CLIENT_USER, "[]", LATER);
    seedGrant(jdbi, BYSTANDER);

    transaction.revokeUserOnClient(CLIENT_USER, CLIENT);

    assertGrantEnded(jdbi, CLIENT_USER_AS_STORED);
    assertNull(access.findByTokenHash("access-lower-" + CLIENT_USER));
    assertTrue(refresh.findByTokenHash("refresh-lower-" + CLIENT_USER).revoked());
    assertNotNull(access.findByTokenHash("access-on-other-client"));
    assertFalse(refresh.findByTokenHash("refresh-on-other-client").revoked());
    assertGrantKept(jdbi, BYSTANDER);
    assertThrows(
        IllegalStateException.class, () -> transaction.revokeUserOnClient(CLIENT_USER, "missing"));
    jdbi.onDemand(OAuthDAOs.OAuthClientDAO.class).deleteWithGrants(OTHER_CLIENT);
  }

  private void assertClientRemoval(Jdbi jdbi) {
    OAuthDAOs.OAuthClientDAO clients = jdbi.onDemand(OAuthDAOs.OAuthClientDAO.class);
    clients.insert("unrelated", null, "Unaffected", "[]", "[]", "none", "[]");
    assertEquals(2, clients.listClients("", 100).size());
    assertEquals(2, clients.countClients());
    assertEquals("unrelated", clients.listClients(CLIENT, 100).getFirst().getClientId());
    assertTrue(clients.listClients("", 100).getFirst().getIssuedAt() > 0);
    assertEquals(1, clients.deleteWithGrants(CLIENT));
    assertNull(clients.findByClientId(CLIENT));
    assertThrows(
        IllegalStateException.class,
        () ->
            new McpGrantTransaction(() -> jdbi.onDemand(CollectionDAO.class))
                .execute(
                    CLIENT,
                    () -> {
                      throw new AssertionError("Deleted client must not issue grants");
                    }));
    assertNotNull(clients.findByClientId("unrelated"));
    for (String table :
        List.of(
            "oauth_authorization_codes",
            "oauth_access_tokens",
            "oauth_refresh_tokens",
            "mcp_pending_auth_requests")) {
      final int remaining =
          jdbi.withHandle(
              handle ->
                  handle
                      .createQuery("SELECT COUNT(*) FROM " + table + " WHERE client_id = :client")
                      .bind("client", CLIENT)
                      .mapTo(Integer.class)
                      .one());
      assertEquals(0, remaining);
    }
    assertEquals(0, clients.deleteWithGrants(CLIENT));
  }

  /** The statements of OAuthTokenRepository.rotateRefreshToken, in its order. */
  private void rotateLikeOAuthTokenRepository(OAuthDAOs.OAuthRefreshTokenDAO tokens) {
    assertEquals(1, tokens.revokeAtomic("refresh-" + OTHER_USER));
    tokens.revokeAllForUser(CLIENT, OTHER_USER);
    tokens.insert("rotated-" + OTHER_USER, "encrypted", CLIENT, OTHER_USER, "[]", LATER);
  }

  private void seedGrant(Jdbi jdbi, String userName) {
    jdbi.onDemand(OAuthDAOs.OAuthAuthorizationCodeDAO.class)
        .insert(
            "code-" + userName,
            CLIENT,
            userName,
            "challenge",
            "S256",
            "https://client.example/callback",
            "[\"openid\"]",
            LATER);
    jdbi.onDemand(OAuthDAOs.OAuthAccessTokenDAO.class)
        .insert("access-" + userName, "encrypted", CLIENT, userName, "[]", LATER);
    jdbi.onDemand(OAuthDAOs.OAuthRefreshTokenDAO.class)
        .insert("refresh-" + userName, "encrypted", CLIENT, userName, "[]", LATER);
    OAuthDAOs.McpPendingAuthRequestDAO pending =
        jdbi.onDemand(OAuthDAOs.McpPendingAuthRequestDAO.class);
    pending.insert(
        "consent-" + userName,
        CLIENT,
        "challenge",
        "S256",
        "https://client.example/callback",
        null,
        "[\"openid\"]",
        null,
        null,
        null,
        LATER);
    assertEquals(
        1, pending.storeConsent("consent-" + userName, "hash-" + userName, userName, LATER, NOW));
  }

  /**
   * Stored already revoked, as rotation leaves them once MySQL's purge has run. Revoking each one
   * here would leave index entries purge has not removed yet, and on a table this small MySQL then
   * scans the whole table.
   */
  private void seedRotatedTokens(Jdbi jdbi, String userName) {
    jdbi.useHandle(
        handle -> {
          for (int i = 0; i < ROTATED_TOKENS; i++) {
            handle.execute(
                "INSERT INTO oauth_refresh_tokens (token_hash, refresh_token_encrypted, client_id,"
                    + " user_name, scopes, expires_at, revoked)"
                    + " VALUES (?, 'encrypted', ?, ?, '[]', ?, TRUE)",
                "rotated-" + i + "-" + userName,
                CLIENT,
                userName,
                LATER);
          }
        });
  }

  private void seedLiveTokensOfMoreUsers(Jdbi jdbi) {
    OAuthDAOs.OAuthRefreshTokenDAO tokens = jdbi.onDemand(OAuthDAOs.OAuthRefreshTokenDAO.class);
    for (int i = 0; i < MORE_USERS; i++) {
      tokens.insert("live-" + i, "encrypted", CLIENT, "user-" + i, "[]", LATER);
    }
  }

  private void assertGrantEnded(Jdbi jdbi, String userName) {
    assertNull(
        jdbi.onDemand(OAuthDAOs.OAuthAuthorizationCodeDAO.class).findByCode("code-" + userName));
    assertNull(
        jdbi.onDemand(OAuthDAOs.OAuthAccessTokenDAO.class).findByTokenHash("access-" + userName));
    assertTrue(
        jdbi.onDemand(OAuthDAOs.OAuthRefreshTokenDAO.class)
            .findByTokenHash("refresh-" + userName)
            .revoked());
    assertNull(
        jdbi.onDemand(OAuthDAOs.McpPendingAuthRequestDAO.class)
            .findByAuthRequestId("consent-" + userName));
  }

  private void assertGrantKept(Jdbi jdbi, String userName) {
    assertNotNull(
        jdbi.onDemand(OAuthDAOs.OAuthAuthorizationCodeDAO.class).findByCode("code-" + userName));
    assertNotNull(
        jdbi.onDemand(OAuthDAOs.OAuthAccessTokenDAO.class).findByTokenHash("access-" + userName));
    assertNotNull(
        jdbi.onDemand(OAuthDAOs.McpPendingAuthRequestDAO.class)
            .findByAuthRequestId("consent-" + userName));
  }

  private int countUserNameIndexes(Jdbi jdbi) {
    return jdbi.withHandle(
        handle ->
            handle
                .createQuery(
                    "SELECT COUNT(DISTINCT index_name) FROM information_schema.statistics"
                        + " WHERE table_schema = DATABASE() AND index_name LIKE 'idx%user_name%'")
                .mapTo(Integer.class)
                .one());
  }

  /** Runs the shipped statements that create and alter the grant tables, oldest first. */
  private void applyTableMigrations(Jdbi jdbi, String dialect) throws IOException {
    Path root = OntologyTestDatabase.repositoryRoot();
    for (String version : MIGRATIONS) {
      Path file =
          root.resolve("bootstrap/sql/migrations/native")
              .resolve(version)
              .resolve(dialect)
              .resolve("schemaChanges.sql");
      List<String> statements =
          Arrays.stream(Files.readString(file).split(";"))
              .filter(
                  statement ->
                      statement.contains("oauth_")
                          || statement.contains("mcp_pending_auth_requests"))
              .toList();
      jdbi.useHandle(handle -> statements.forEach(handle::execute));
    }
    if (MYSQL.equals(dialect)) {
      jdbi.useHandle(McpConsentColumns::addOnMySql);
      jdbi.useHandle(McpGrantUserNameIndexes::addOnMySql);
      jdbi.useHandle(McpGrantUserNameIndexes::addOnMySql);
    }
  }
}
