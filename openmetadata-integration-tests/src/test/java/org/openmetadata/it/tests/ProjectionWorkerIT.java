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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.statement.SqlStatements;
import org.jdbi.v3.sqlobject.SqlObjectPlugin;
import org.jdbi.v3.sqlobject.SqlObjects;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.it.tests.EntityCaptureFixture.CaptureDAO;
import org.openmetadata.it.tests.EntityCaptureFixture.CaptureRoot;
import org.openmetadata.schema.api.domains.CreateDomain.DomainType;
import org.openmetadata.schema.entity.data.Chart;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.service.config.ProjectionJournalConfiguration;
import org.openmetadata.service.jdbi3.ClassificationTagDAOs.TagUsageDAO;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipDAO;
import org.openmetadata.service.jdbi3.GovernanceDAOs.DomainDAO;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareAnnotationSqlLocator;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.projection.ProjectionCapture;
import org.openmetadata.service.projection.ProjectionClock;
import org.openmetadata.service.projection.ProjectionDelivery;
import org.openmetadata.service.projection.ProjectionJournal;
import org.openmetadata.service.projection.ProjectionOwnerLookup.Source;
import org.openmetadata.service.projection.ProjectionSources;
import org.openmetadata.service.projection.ProjectionTarget;
import org.openmetadata.service.projection.ProjectionWorker;

/**
 * DAO writes captured by the production installer reach a target through expansion and delivery,
 * without the live search path: a rolled-back write delivers nothing, a failed delivery retries,
 * and delivery that keeps failing is quarantined.
 */
@Execution(ExecutionMode.SAME_THREAD)
class ProjectionWorkerIT {
  private static final String CHART = "chart";
  private static final Map<RdfTestDatabase.Backend, Database> DATABASES =
      new EnumMap<>(RdfTestDatabase.Backend.class);

  @BeforeAll
  static void startDatabases() {
    for (final RdfTestDatabase.Backend backend : RdfTestDatabase.backends().toList()) {
      DATABASES.put(backend, new Database(backend));
    }
  }

  @AfterAll
  static void stopDatabases() {
    DATABASES.values().forEach(database -> database.database.close());
    DATABASES.clear();
  }

  @BeforeEach
  void clearRows() {
    DATABASES.values().forEach(Database::clear);
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void aCommittedWriteIsDeliveredAndARolledBackOneIsNot(final RdfTestDatabase.Backend backend) {
    final Database database = DATABASES.get(backend);
    final Chart committed = chart("committed");
    final Chart rolledBack = chart("rolled_back");
    database.dao().insert(committed, committed.getFullyQualifiedName());
    try {
      database
          .jdbi()
          .onDemand(CaptureRoot.class)
          .useTransaction(
              root -> {
                root.charts().insert(rolledBack, rolledBack.getFullyQualifiedName());
                throw new IllegalStateException("roll back");
              });
    } catch (IllegalStateException expected) {
      // The transaction is meant to roll back.
    }

    final Recorder recorder = database.drain(10);

    assertEquals(Set.of(CHART + ":" + committed.getId()), recorder.delivered());
    assertEquals(0, database.pendingWork());
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void aTagUsageDeliversTheEntityItNames(final RdfTestDatabase.Backend backend) {
    final Database database = DATABASES.get(backend);
    final Chart tagged = chart("tagged");
    final Chart untagged = chart("untagged");
    database.seed(tagged, untagged);

    database
        .jdbi()
        .onDemand(TagUsageDAO.class)
        .applyTag(0, "Tier.Tier1", "Tier.Tier1", tagged.getFullyQualifiedName(), 0, 1, null, null);

    assertEquals(Set.of(CHART + ":" + tagged.getId()), database.drain(10).delivered());
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void aRelationshipDeliversBothEndpoints(final RdfTestDatabase.Backend backend) {
    final Database database = DATABASES.get(backend);
    final UUID dashboard = UUID.randomUUID();
    final UUID chart = UUID.randomUUID();

    database
        .jdbi()
        .onDemand(EntityRelationshipDAO.class)
        .insert(dashboard, chart, "dashboard", CHART, 0);

    assertEquals(
        Set.of("dashboard:" + dashboard, CHART + ":" + chart), database.drain(10).delivered());
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void aPrefixRenameDeliversEveryEntityUnderThePrefix(final RdfTestDatabase.Backend backend) {
    final Database database = DATABASES.get(backend);
    final Chart first = chart("first");
    final Chart second = chart("second");
    final Chart outside = new Chart().withId(UUID.randomUUID()).withName("outside");
    outside.withFullyQualifiedName("other.outside").withVersion(0.1);
    database.seed(first, second, outside);

    database.dao().updateFqn("service", "renamed");

    assertEquals(
        Set.of(CHART + ":" + first.getId(), CHART + ":" + second.getId()),
        database.drain(10).delivered());
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void renamingADomainDeliversTheAssetsInIt(final RdfTestDatabase.Backend backend) {
    final Database database = DATABASES.get(backend);
    final Chart inDomain = chart("in_domain");
    final Chart elsewhere = chart("elsewhere");
    database.seed(inDomain, elsewhere);
    final Domain domain = domain("Sales");
    final DomainDAO domains = database.jdbi().onDemand(DomainDAO.class);
    domains.insert(domain, domain.getFullyQualifiedName());
    database
        .jdbi()
        .onDemand(EntityRelationshipDAO.class)
        .insert(domain.getId(), inDomain.getId(), "domain", CHART, Relationship.HAS.ordinal());
    database.drain(10);

    domain.withName("Revenue").withFullyQualifiedName("Revenue");
    domains.update(domain);

    assertEquals(
        Set.of("domain:" + domain.getId(), CHART + ":" + inDomain.getId()),
        database.drain(10).delivered());
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void aFailedDeliveryRetriesUntilTheTargetAcceptsIt(final RdfTestDatabase.Backend backend) {
    final Database database = DATABASES.get(backend);
    final Chart chart = chart("retried");
    final Recorder recorder = new Recorder();
    recorder.failing.add(chart.getId());
    final ProjectionWorker worker = database.worker(recorder, 10);
    database.dao().insert(chart, chart.getFullyQualifiedName());

    drain(worker);

    assertEquals(1, database.pendingWork());
    assertEquals(1, database.attempts(chart.getId()));
    assertTrue(database.lastError(chart.getId()).contains("rejected"));

    recorder.failing.clear();
    database.elapseBackoff();
    drain(worker);

    assertEquals(0, database.pendingWork());
    assertEquals(2, recorder.calls(chart.getId()));
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void deliveryThatKeepsFailingIsQuarantinedAndStillRetried(final RdfTestDatabase.Backend backend) {
    final Database database = DATABASES.get(backend);
    final Chart chart = chart("quarantined");
    final Recorder recorder = new Recorder();
    recorder.failing.add(chart.getId());
    final ProjectionWorker worker = database.worker(recorder, 2);
    database.dao().insert(chart, chart.getFullyQualifiedName());

    drain(worker);
    assertFalse(database.uncertain(chart.getId()));
    database.elapseBackoff();
    drain(worker);

    assertTrue(database.uncertain(chart.getId()));
    assertEquals(1, database.pendingWork());

    recorder.failing.clear();
    database.elapseBackoff();
    drain(worker);

    assertEquals(0, database.pendingWork());
  }

  private static void drain(final ProjectionWorker worker) {
    for (int pass = 0; pass < 20 && worker.runPass(); pass++) {
      // Each pass expands or delivers at least one row until nothing is left.
    }
  }

  private static Domain domain(final String name) {
    return new Domain()
        .withId(UUID.randomUUID())
        .withName(name)
        .withFullyQualifiedName(name)
        .withDomainType(DomainType.AGGREGATE)
        .withDescription("domain")
        .withUpdatedAt(System.currentTimeMillis())
        .withUpdatedBy("admin")
        .withVersion(0.1);
  }

  private static Chart chart(final String name) {
    return new Chart()
        .withId(UUID.randomUUID())
        .withName(name)
        .withFullyQualifiedName("service." + name)
        .withVersion(0.1);
  }

  private static final class Database {
    private final RdfTestDatabase database;
    private final ConnectionType dialect;
    private final ProjectionJournal journal;
    private final ProjectionClock clock = new ProjectionClock();

    Database(final RdfTestDatabase.Backend backend) {
      database = new RdfTestDatabase(backend);
      database.applyProjectionMigrations();
      dialect = ConnectionType.valueOf(backend.name());
      final Jdbi jdbi = database.jdbi();
      jdbi.installPlugin(new SqlObjectPlugin());
      jdbi.getConfig(SqlObjects.class)
          .setSqlLocator(
              new ConnectionAwareAnnotationSqlLocator(
                  dialect == ConnectionType.MYSQL
                      ? "com.mysql.cj.jdbc.Driver"
                      : "org.postgresql.Driver"));
      jdbi.getConfig(SqlStatements.class).setUnusedBindingAllowed(true);
      for (final String table : List.of("entity_relationship", "tag_usage", "domain_entity")) {
        ProjectionTestSchema.create(jdbi, backend, table);
      }
      createChartTable();
      journal =
          ProjectionCapture.install(jdbi, dialect, Set.of(ProjectionTarget.SEARCH), true, clock);
      clock.synchronize(jdbi, dialect);
    }

    Jdbi jdbi() {
      return database.jdbi();
    }

    CaptureDAO dao() {
      return jdbi().onDemand(CaptureDAO.class);
    }

    ProjectionWorker worker(final Recorder recorder, final int maxDeliveryAttempts) {
      final ProjectionJournalConfiguration config = new ProjectionJournalConfiguration();
      config.setMaxDeliveryAttempts(maxDeliveryAttempts);
      return ProjectionWorker.create(
          jdbi(),
          dialect,
          clock,
          journal,
          config,
          ProjectionSources.fixed(
              List.of(new Source(CHART, "projection_test_entity", "fqnHash", false))),
          Map.of(ProjectionTarget.SEARCH, recorder));
    }

    Recorder drain(final int maxDeliveryAttempts) {
      final Recorder recorder = new Recorder();
      ProjectionWorkerIT.drain(worker(recorder, maxDeliveryAttempts));
      return recorder;
    }

    /** Rows that already exist before the test, with no facts left to expand. */
    void seed(final Chart... charts) {
      for (final Chart chart : charts) {
        dao().insert(chart, chart.getFullyQualifiedName());
      }
      jdbi()
          .useHandle(
              handle -> {
                handle.execute("DELETE FROM metadata_projection_consumer");
                handle.execute("DELETE FROM metadata_projection_mutation");
              });
    }

    long pendingWork() {
      return count("SELECT COUNT(*) FROM metadata_projection_work WHERE pending = TRUE");
    }

    int attempts(final UUID id) {
      return (int) count("SELECT attempts FROM metadata_projection_work WHERE entityId = ?", id);
    }

    boolean uncertain(final UUID id) {
      return jdbi()
          .withHandle(
              handle ->
                  handle
                      .createQuery(
                          "SELECT uncertain FROM metadata_projection_work WHERE entityId = ?")
                      .bind(0, id.toString())
                      .mapTo(Boolean.class)
                      .one());
    }

    String lastError(final UUID id) {
      return jdbi()
          .withHandle(
              handle ->
                  handle
                      .createQuery(
                          "SELECT lastError FROM metadata_projection_work WHERE entityId = ?")
                      .bind(0, id.toString())
                      .mapTo(String.class)
                      .one());
    }

    void elapseBackoff() {
      jdbi()
          .useHandle(
              handle -> handle.execute("UPDATE metadata_projection_work SET nextAttemptAt = 0"));
    }

    void clear() {
      jdbi()
          .useHandle(
              handle -> {
                for (final String table :
                    List.of(
                        "metadata_projection_relationship",
                        "metadata_projection_tag_usage",
                        "metadata_projection_field_relationship",
                        "metadata_projection_extension",
                        "metadata_projection_consumer",
                        "metadata_projection_mutation",
                        "metadata_projection_work",
                        "projection_test_entity",
                        "tag_usage",
                        "domain_entity",
                        "entity_relationship")) {
                  handle.execute("DELETE FROM " + table);
                }
              });
    }

    private long count(final String sql, final Object... arguments) {
      return jdbi()
          .withHandle(
              handle -> {
                final var query = handle.createQuery(sql);
                for (int index = 0; index < arguments.length; index++) {
                  query.bind(index, String.valueOf(arguments[index]));
                }
                return query.mapTo(Long.class).one();
              });
    }

    private void createChartTable() {
      final boolean mysql = dialect == ConnectionType.MYSQL;
      final String identifier = mysql ? "JSON_UNQUOTE(JSON_EXTRACT(json, '$.id'))" : "json->>'id'";
      jdbi()
          .useHandle(
              handle ->
                  handle.execute(
                      "CREATE TABLE projection_test_entity (json "
                          + (mysql ? "JSON" : "JSONB")
                          + " NOT NULL, id VARCHAR(36) GENERATED ALWAYS AS ("
                          + identifier
                          + ") STORED PRIMARY KEY, fqnHash VARCHAR(768) NOT NULL)"));
    }
  }

  /** Records what reaches the target and rejects the ids it is told to. */
  private static final class Recorder implements ProjectionDelivery {
    private final List<String> calls = new CopyOnWriteArrayList<>();
    private final Set<UUID> failing = ConcurrentHashMap.newKeySet();

    @Override
    public ProjectionTarget target() {
      return ProjectionTarget.SEARCH;
    }

    @Override
    public Set<UUID> deliver(final String entityType, final List<UUID> ids) {
      ids.forEach(id -> calls.add(entityType + ":" + id));
      return ids.stream().filter(failing::contains).collect(Collectors.toSet());
    }

    Set<String> delivered() {
      return Set.copyOf(calls);
    }

    long calls(final UUID id) {
      return calls.stream().filter(call -> call.endsWith(":" + id)).count();
    }
  }
}
