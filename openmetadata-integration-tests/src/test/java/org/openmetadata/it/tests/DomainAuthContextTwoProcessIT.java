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

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.ForkedServerNode;
import org.openmetadata.it.bootstrap.ForkedServerNode.Settings;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.sdk.client.OpenMetadataClient;

/**
 * A domain renamed or deleted through server A, the suite's server, changes what a domain member
 * may read on server B, a second server in its own JVM, within seconds. B caches the member's
 * authorization context before the change, and only the Redis message A publishes after commit
 * drops it there; without that message B serves the old context until its TTL expires.
 */
@Tag("multi-node")
@ExtendWith(TestNamespaceExtension.class)
@EnabledIf("org.openmetadata.it.bootstrap.TestSuiteBootstrap#isRedisEnabled")
class DomainAuthContextTwoProcessIT {
  private static final Duration DELIVERY = Duration.ofSeconds(5);
  // Creating the member publishes invalidations of its own, which also drop B's user contexts;
  // B caches the member only after they have arrived, so they cannot stand in for A's message.
  private static final Duration SETTLE = Duration.ofSeconds(2);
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
  void domainRenamedThroughAKeepsMemberAccessOnB(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain domain = createDomain(admin, p + "_d1", cleanup);
      Table table = createTable(admin, p + "_t1", createSchema(ns, cleanup), domain, cleanup);
      String token = memberToken(admin, p + "_member", domain, cleanup);
      assertEquals(200, readOnB(table, token), "B caches the member with the original FQN");

      Domain renamed = admin.domains().get(domain.getId().toString());
      renamed.setName(p + "_d1_renamed");
      admin.domains().update(domain.getId().toString(), renamed);

      awaitStatusOnB(table, token, 200);
    } finally {
      drain(cleanup);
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
      String token = memberToken(admin, p + "_former", oldDomain, cleanup);
      assertEquals(200, readOnB(oldTable, token), "B caches the member with the old FQN");

      admin
          .domains()
          .delete(oldDomain.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
      Domain newDomain = createDomain(admin, domainName, cleanup);
      Table newTable = createTable(admin, p + "_t_new", schema, newDomain, cleanup);

      awaitStatusOnB(newTable, token, 403);
    } finally {
      drain(cleanup);
    }
  }

  private static String memberToken(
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
    Awaitility.await("the member's own invalidations reach B")
        .pollDelay(SETTLE.toMillis(), TimeUnit.MILLISECONDS)
        .until(() -> true);
    return CredentialFixtures.loginToken(user);
  }

  private static int readOnB(Table table, String token) {
    return CredentialFixtures.status(
        nodeB.apiBase().toString(), "/api/v1/tables/" + table.getId(), token);
  }

  private static void awaitStatusOnB(Table table, String token, int expected) {
    Awaitility.await("B answers " + expected + " once A's message arrives")
        .atMost(DELIVERY.toMillis(), TimeUnit.MILLISECONDS)
        .pollInterval(100, TimeUnit.MILLISECONDS)
        .untilAsserted(() -> assertEquals(expected, readOnB(table, token)));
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
