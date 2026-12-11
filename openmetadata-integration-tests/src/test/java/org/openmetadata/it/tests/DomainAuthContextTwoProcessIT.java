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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.awaitility.Awaitility;
import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.ForkedServerNode;
import org.openmetadata.it.bootstrap.ForkedServerNode.Settings;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.auth.PersonalAccessToken;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.testcontainers.containers.Container.ExecResult;

/**
 * A domain deleted through server A, the suite's server, stops a former member reading a new
 * same-named domain's assets on server B, a second server in its own JVM, within seconds. B caches
 * the member's authorization context before the delete, and only the Redis message A publishes
 * after commit drops it there; without that message B serves the old context until its TTL
 * expires.
 */
@Slf4j
@Tag("multi-node")
@ExtendWith(TestNamespaceExtension.class)
@EnabledIf("org.openmetadata.it.bootstrap.TestSuiteBootstrap#isRedisEnabled")
class DomainAuthContextTwoProcessIT {
  private static final Duration DELIVERY = Duration.ofSeconds(5);
  // Lettuce reconnects with an exponential backoff, so a killed subscriber can take a few seconds.
  private static final Duration RESUBSCRIBE = Duration.ofSeconds(30);
  private static final Column COLUMN = new Column().withName("id").withDataType(ColumnDataType.INT);

  private static ForkedServerNode nodeB;

  @BeforeAll
  static void startNodeB() {
    nodeB = ForkedServerNode.start(Settings.DEFAULT);
  }

  @AfterAll
  static void stopNodeB() {
    if (nodeB != null) {
      nodeB.close();
    }
  }

  @Test
  void domainDeletedThroughADeniesFormerMemberOnB(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      String domainName = p + "_dr";
      Domain oldDomain = createDomain(admin, domainName, cleanup);
      DatabaseSchema schema = createSchema(ns, cleanup);
      Table oldTable = createTable(admin, p + "_t_old", schema, oldDomain, cleanup);
      User member = createMember(admin, p + "_former", oldDomain, cleanup);
      String token = CredentialFixtures.loginToken(member);
      awaitBHandledEarlierMessages(member, "after-login", cleanup);
      assertEquals(200, readOnB(oldTable, token), "B caches the member with the old FQN");

      long deleteSent = System.nanoTime();
      admin
          .domains()
          .delete(oldDomain.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
      awaitBHandledEarlierMessages(member, "after-delete", cleanup);
      Duration toApplied = Duration.ofNanos(System.nanoTime() - deleteSent);
      log.info("Domain delete sent on A to invalidation applied on B: {} ms", toApplied.toMillis());
      assertTrue(
          toApplied.compareTo(DELIVERY) <= 0,
          "B applies the delete within " + DELIVERY + " of it being sent, took " + toApplied);

      Domain newDomain = createDomain(admin, domainName, cleanup);
      Table newTable = createTable(admin, p + "_t_new", schema, newDomain, cleanup);
      assertEquals(403, readOnB(newTable, token), "B already dropped the member's old context");
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void domainRenamedThroughAKeepsMemberAccessOnB(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain domain = createDomain(admin, p + "_rn", cleanup);
      Table table = createTable(admin, p + "_t", createSchema(ns, cleanup), domain, cleanup);
      User member = createMember(admin, p + "_renamed", domain, cleanup);
      String token = CredentialFixtures.loginToken(member);
      awaitBHandledEarlierMessages(member, "after-login", cleanup);
      assertEquals(200, readOnB(table, token), "B caches the member with the original FQN");

      Domain renamed = admin.domains().get(domain.getId().toString());
      renamed.setName(p + "_rn_new");
      admin.domains().update(domain.getId().toString(), renamed);
      awaitBHandledEarlierMessages(member, "after-rename", cleanup);

      assertEquals(200, readOnB(table, token), "B reloaded the member with the renamed FQN");
    } finally {
      drain(cleanup);
    }
  }

  /**
   * B misses the delete's message while no server can subscribe, and keeps serving the member's old
   * context. Once B subscribes again it drops every user context, so the member is denied within
   * seconds instead of at the end of the TTL.
   */
  @Test
  void bThatMissedTheDeleteDeniesFormerMemberOnceItResubscribes(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      String domainName = p + "_dm";
      Domain oldDomain = createDomain(admin, domainName, cleanup);
      DatabaseSchema schema = createSchema(ns, cleanup);
      Table oldTable = createTable(admin, p + "_t_old", schema, oldDomain, cleanup);
      User member = createMember(admin, p + "_missed", oldDomain, cleanup);
      String token = CredentialFixtures.loginToken(member);

      Table newTable;
      long restored;
      long subscribedBefore = subscribers();
      Throwable failure = null;
      try {
        redis("redis-cli ACL SETUSER default -subscribe && redis-cli CLIENT KILL TYPE pubsub");
        Awaitility.await("no server is subscribed")
            .atMost(DELIVERY.toMillis(), TimeUnit.MILLISECONDS)
            .until(() -> subscribers() == 0);
        // Cached while B hears nothing, so no earlier message can drop it before the delete.
        assertEquals(200, readOnB(oldTable, token), "B caches the member with the old FQN");
        admin
            .domains()
            .delete(
                oldDomain.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
        Domain newDomain = createDomain(admin, domainName, cleanup);
        newTable = createTable(admin, p + "_t_new", schema, newDomain, cleanup);
        assertEquals(200, readOnB(newTable, token), "B missed the delete and kept the old context");
      } catch (RuntimeException | Error e) {
        failure = e;
        throw e;
      } finally {
        // A refused re-subscribe leaves the connection open but unsubscribed, so drop every
        // client whose last command was a subscribe to make it reconnect and subscribe again.
        redis(
            "redis-cli ACL SETUSER default +subscribe && for id in $(redis-cli CLIENT LIST"
                + " | grep 'cmd=subscribe' | sed 's/^id=\\([0-9]*\\).*/\\1/'); do"
                + " redis-cli CLIENT KILL ID $id; done");
        restored = System.nanoTime();
        awaitResubscribed(subscribedBefore, failure);
      }

      awaitStatusOnB(newTable, token, 403);
      log.info(
          "Subscriptions restored to B denying the missed delete: {} ms",
          Duration.ofNanos(System.nanoTime() - restored).toMillis());
    } finally {
      drain(cleanup);
    }
  }

  // Every server shares this Redis, so later tests need all of them subscribed again. A timeout
  // here is attached to the test's own failure instead of replacing it.
  private static void awaitResubscribed(long expected, Throwable failure) {
    try {
      Awaitility.await("every server subscribed again")
          .atMost(RESUBSCRIBE.toMillis(), TimeUnit.MILLISECONDS)
          .pollInterval(100, TimeUnit.MILLISECONDS)
          .until(() -> subscribers() >= expected);
    } catch (ConditionTimeoutException e) {
      if (failure == null) {
        throw e;
      }
      failure.addSuppressed(e);
    }
  }

  /** The output of one {@code sh -c} script in the Redis container. */
  private static ExecResult redis(String script) {
    try {
      ExecResult result =
          TestSuiteBootstrap.getRedisContainer().execInContainer("sh", "-c", script);
      if (result.getExitCode() != 0) {
        throw new IllegalStateException("redis-cli script failed: " + result.getStderr());
      }
      return result;
    } catch (IOException failure) {
      throw new IllegalStateException("Cannot run redis-cli in the Redis container", failure);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while running redis-cli", interrupted);
    }
  }

  private static long subscribers() {
    String out = redis("redis-cli PUBSUB NUMSUB om:cache:invalidate").getStdout();
    String[] lines = out.trim().split("\\s+");
    return Long.parseLong(lines[lines.length - 1]);
  }

  private static void awaitStatusOnB(Table table, String token, int expected) {
    Awaitility.await("B answers " + expected)
        .atMost(DELIVERY.toMillis(), TimeUnit.MILLISECONDS)
        .pollInterval(100, TimeUnit.MILLISECONDS)
        .untilAsserted(() -> assertEquals(expected, readOnB(table, token)));
  }

  private static User createMember(
      OpenMetadataClient admin, String name, Domain domain, Deque<Runnable> cleanup) {
    Role domainOnlyRole = admin.roles().getByName("DomainOnlyAccessRole");
    User user =
        admin
            .users()
            .create(
                new CreateUser()
                    .withName(name)
                    .withEmail(name + "@test.openmetadata.org")
                    .withDomains(List.of(domain.getFullyQualifiedName()))
                    .withRoles(List.of(domainOnlyRole.getId())));
    cleanup.push(() -> admin.users().delete(user.getId()));
    awaitBHandledEarlierMessages(user, "after-create", cleanup);
    return user;
  }

  /**
   * A publishes on one Redis connection and B handles messages in order, so B counting the nudge
   * that a new token makes A publish means every message A published earlier is handled (e.g. the
   * invalidations from creating the member, or the domain delete's signal).
   */
  private static void awaitBHandledEarlierMessages(
      User user, String barrier, Deque<Runnable> cleanup) {
    double before = nudgesOnB();
    PersonalAccessToken pat = CredentialFixtures.createPat(user, barrier);
    cleanup.push(() -> CredentialFixtures.revokePat(user, pat));
    Awaitility.await("B handled A's earlier messages")
        .atMost(DELIVERY.toMillis(), TimeUnit.MILLISECONDS)
        .pollInterval(100, TimeUnit.MILLISECONDS)
        .until(() -> nudgesOnB() > before);
  }

  private static double nudgesOnB() {
    try {
      return nodeB.metric("om_credential_nudges_total");
    } catch (IllegalStateException noNudgeYet) {
      return 0; // the counter is registered by B's first nudge
    }
  }

  private static int readOnB(Table table, String token) {
    return CredentialFixtures.status(
        nodeB.apiBase().toString(), "/api/v1/tables/" + table.getId(), token);
  }

  private static Domain createDomain(
      OpenMetadataClient admin, String name, Deque<Runnable> cleanup) {
    Domain domain =
        admin
            .domains()
            .create(
                new CreateDomain()
                    .withName(name)
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withDescription("Two-process authorization context test domain"));
    cleanup.push(() -> admin.domains().delete(domain.getId().toString()));
    return domain;
  }

  private static DatabaseSchema createSchema(TestNamespace ns, Deque<Runnable> cleanup) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    cleanup.push(
        () ->
            SdkClients.adminClient()
                .databaseServices()
                .delete(
                    service.getId().toString(), Map.of("recursive", "true", "hardDelete", "true")));
    return DatabaseSchemaTestFactory.createSimple(ns, service);
  }

  private static Table createTable(
      OpenMetadataClient admin,
      String name,
      DatabaseSchema schema,
      Domain domain,
      Deque<Runnable> cleanup) {
    Table table =
        admin
            .tables()
            .create(
                new CreateTable()
                    .withName(name)
                    .withDatabaseSchema(schema.getFullyQualifiedName())
                    .withColumns(List.of(COLUMN))
                    .withDomains(List.of(domain.getFullyQualifiedName())));
    cleanup.push(() -> admin.tables().delete(table.getId()));
    return table;
  }

  private static void drain(Deque<Runnable> cleanup) {
    while (!cleanup.isEmpty()) {
      try {
        cleanup.pop().run();
      } catch (Exception ignored) {
        // Best-effort teardown; each test's names carry its own namespace.
      }
    }
  }
}
