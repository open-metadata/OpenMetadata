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
import static org.openmetadata.it.tests.InheritedFieldPropagationFixture.CHILDREN;
import static org.openmetadata.it.tests.InheritedFieldPropagationFixture.MAPPER;
import static org.openmetadata.it.tests.InheritedFieldPropagationFixture.MAX_TRIALS;
import static org.openmetadata.it.tests.InheritedFieldPropagationFixture.TABLE_INDEX;
import static org.openmetadata.it.tests.InheritedFieldPropagationFixture.assumeTheRaceWasReproduced;
import static org.openmetadata.it.tests.InheritedFieldPropagationFixture.changeWhileChildrenAreWritten;
import static org.openmetadata.it.tests.InheritedFieldPropagationFixture.createSchema;
import static org.openmetadata.it.tests.InheritedFieldPropagationFixture.createTables;
import static org.openmetadata.it.tests.InheritedFieldPropagationFixture.hits;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import lombok.extern.slf4j.Slf4j;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.tests.InheritedFieldPropagationFixture.Trial;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.RbacPreferencesFixture;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.sdk.client.OpenMetadataClient;

/**
 * A domain change whose propagation skipped children on version conflicts is replayed, after which
 * search shows the children to callers of the schema's domain only. Split out of {@code
 * InheritedFieldPropagationConflictIT}; its propagation tasks are found by its own domain's id.
 *
 * <p>Serial: the test turns on the server-wide search RBAC preference, which every other class's
 * searches would see while it is on. It cannot be scoped to this test's callers.
 */
@Slf4j
@Tag(TestLane.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
public class InheritedDomainReplayVisibilityIT {

  @BeforeAll
  static void requireEmbeddedServer() {
    Assumptions.assumeTrue(
        !OssTestServer.isExternalMode(),
        "Reads the embedded server's search documents through its search repository");
  }

  @Test
  void aReplayedDomainChangeShowsTheChildrenOnlyToTheSchemasDomain(TestNamespace ns)
      throws Exception {
    Assumptions.assumeTrue(
        !OssTestServer.isExternalMode(),
        "Signs the callers' tokens with the harness key, which a deployed cluster rejects");
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      List<Domain> domains =
          List.of(
              createDomain(admin, ns, "first", cleanup),
              createDomain(admin, ns, "second", cleanup));
      DatabaseSchema schema = createSchema(admin, ns, domains.getFirst());
      List<String> tables = createTables(admin, ns, schema, CHILDREN);
      List<OpenMetadataClient> callers =
          List.of(
              domainOnlyCaller(admin, ns, domains.getFirst(), "first", cleanup),
              domainOnlyCaller(admin, ns, domains.getLast(), "second", cleanup));
      cleanup.push(
          RbacPreferencesFixture.enforceUntilRestored(
              admin, RbacPreferencesFixture.Surface.SEARCH));

      int current = 0;
      Trial trial = new Trial(0, 0);
      for (int attempt = 0; attempt < MAX_TRIALS && trial.skipped() == 0; attempt++) {
        current = 1 - current;
        Domain domain = domains.get(current);
        trial =
            changeWhileChildrenAreWritten(
                tables,
                schema.withDomains(List.of(domain.getEntityReference())),
                admin,
                domain.getId().toString());
        log.info("Trial {}: the domain propagation skipped {} children", attempt, trial.skipped());
      }
      assumeTheRaceWasReproduced(trial);

      OpenMetadataClient schemasDomain = callers.get(current);
      OpenMetadataClient otherDomain = callers.get(1 - current);
      Set<String> everyChild = Set.copyOf(tables);
      Awaitility.await("the schema's domain finds every child and the other domain none")
          .atMost(Duration.ofSeconds(120))
          .pollInterval(Duration.ofSeconds(2))
          .ignoreExceptions()
          .untilAsserted(
              () -> {
                assertEquals(everyChild, childrenFoundBy(schemasDomain, schema));
                assertEquals(Set.of(), childrenFoundBy(otherDomain, schema));
              });
    } finally {
      drain(cleanup);
    }
  }

  private static Set<String> childrenFoundBy(OpenMetadataClient caller, DatabaseSchema schema)
      throws Exception {
    String filter =
        MAPPER.writeValueAsString(
            Map.of(
                "query", Map.of("term", Map.of("databaseSchema.id", schema.getId().toString()))));
    String response =
        caller.search().query("*").index(TABLE_INDEX).queryFilter(filter).size(500).execute();
    Set<String> ids = new HashSet<>();
    hits(response).forEach(hit -> ids.add(hit.path("_source").path("id").asText()));
    return ids;
  }

  private static Domain createDomain(
      OpenMetadataClient admin, TestNamespace ns, String name, Deque<Runnable> cleanup) {
    Domain domain =
        admin
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix(name))
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withDescription("Propagation replay test domain"));
    cleanup.push(() -> admin.domains().delete(domain.getId().toString()));
    return domain;
  }

  private static OpenMetadataClient domainOnlyCaller(
      OpenMetadataClient admin,
      TestNamespace ns,
      Domain domain,
      String label,
      Deque<Runnable> cleanup) {
    Role domainOnly = admin.roles().getByName("DomainOnlyAccessRole");
    String name = "%s_%s".formatted(ns.shortPrefix(), label);
    String email = name + "@test.openmetadata.org";
    User user =
        admin
            .users()
            .create(
                new CreateUser()
                    .withName(name)
                    .withEmail(email)
                    .withDomains(List.of(domain.getFullyQualifiedName()))
                    .withRoles(List.of(domainOnly.getId())));
    cleanup.push(() -> admin.users().delete(user.getId().toString(), Map.of("hardDelete", "true")));
    return SdkClients.createClient(email, email, new String[] {});
  }

  private static void drain(Deque<Runnable> cleanup) {
    Consumer<Runnable> runQuietly =
        step -> {
          try {
            step.run();
          } catch (RuntimeException e) {
            log.debug("Cleanup step failed: {}", e.getMessage());
          }
        };
    while (!cleanup.isEmpty()) {
      runQuietly.accept(cleanup.pop());
    }
  }
}
