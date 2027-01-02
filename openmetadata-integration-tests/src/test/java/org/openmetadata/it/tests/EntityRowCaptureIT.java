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

import java.time.Clock;
import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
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
import org.openmetadata.schema.entity.teams.Persona;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.service.jdbi3.AccessControlDAOs.PersonaDAO;
import org.openmetadata.service.jdbi3.AccessControlDAOs.UsageDAO;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipDAO;
import org.openmetadata.service.jdbi3.FeedDAOs.TaskDAO;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.StoredBinding;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareAnnotationSqlLocator;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.projection.EntityMutation;
import org.openmetadata.service.projection.ProjectionCapture;
import org.openmetadata.service.projection.ProjectionJournal;
import org.openmetadata.service.projection.ProjectionTarget;
import org.openmetadata.service.projection.RelationshipMutation;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * Writes declared on a DAO's own interface, and writes to tables an entity's projection reads
 * besides its row, record the entities they change in the same transaction.
 */
@Execution(ExecutionMode.SAME_THREAD)
class EntityRowCaptureIT {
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
  void aTaskInsertRecordsTheTaskWithItsName(final RdfTestDatabase.Backend backend) {
    final Database database = DATABASES.get(backend);
    final UUID task = UUID.randomUUID();

    database
        .jdbi()
        .onDemand(TaskDAO.class)
        .insertTask(task.toString(), taskJson(task, "first", UUID.randomUUID()), "first");

    assertEquals(Set.of("task " + task + " UPSERT null->first"), database.entityFacts());
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void aDeleteByPredicateRecordsExactlyTheRowsItRemoved(final RdfTestDatabase.Backend backend) {
    final Database database = DATABASES.get(backend);
    final UUID creator = UUID.randomUUID();
    final UUID removed = UUID.randomUUID();
    final UUID kept = UUID.randomUUID();
    final TaskDAO tasks = database.jdbi().onDemand(TaskDAO.class);
    tasks.insertTask(removed.toString(), taskJson(removed, "removed", creator), "removed");
    tasks.insertTask(kept.toString(), taskJson(kept, "kept", UUID.randomUUID()), "kept");
    database.clearFacts();

    tasks.deleteByCreatorAndType(creator.toString(), "RequestApproval");

    assertEquals(Set.of("task " + removed + " DELETE removed->null"), database.entityFacts());
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void resettingDefaultPersonasRecordsOnlyTheFormerDefaults(final RdfTestDatabase.Backend backend) {
    final Database database = DATABASES.get(backend);
    final PersonaDAO personas = database.jdbi().onDemand(PersonaDAO.class);
    final Persona formerDefault = persona("former", true);
    final Persona newDefault = persona("chosen", true);
    final Persona ordinary = persona("ordinary", false);
    for (final Persona persona : List.of(formerDefault, newDefault, ordinary)) {
      personas.insert(persona, persona.getFullyQualifiedName());
    }
    database.clearFacts();

    personas.unsetOtherDefaultPersonas(newDefault.getId().toString());

    assertEquals(
        Set.of("persona " + formerDefault.getId() + " UPSERT former->former"),
        database.entityFacts());
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void aUsageCountRecordsTheEntityItCounts(final RdfTestDatabase.Backend backend) {
    final Database database = DATABASES.get(backend);
    final UUID table = UUID.randomUUID();

    database.jdbi().onDemand(UsageDAO.class).insertOrUpdateCount("2026-12-29", table, "table", 3);

    assertEquals(Set.of("table " + table + " UPSERT null->null"), database.entityFacts());
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void removingAConceptRecordsEveryAssetItWasBoundTo(final RdfTestDatabase.Backend backend) {
    final Database database = DATABASES.get(backend);
    final OntologyConceptBindingDAO bindings =
        database.jdbi().onDemand(OntologyConceptBindingDAO.class);
    final UUID concept = UUID.randomUUID();
    final UUID table = UUID.randomUUID();
    final UUID dashboard = UUID.randomUUID();
    bindings.upsert(binding(concept, table, "table"));
    bindings.upsert(binding(concept, dashboard, "dashboard"));
    bindings.upsert(binding(UUID.randomUUID(), UUID.randomUUID(), "topic"));
    database.clearFacts();

    bindings.deleteConcept(concept);

    assertEquals(
        Set.of(
            "table " + table + " UPSERT null->null",
            "dashboard " + dashboard + " UPSERT null->null"),
        database.entityFacts());
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void clearingAnApplicationsUsesRecordsTheRemovedRelationships(
      final RdfTestDatabase.Backend backend) {
    final Database database = DATABASES.get(backend);
    final EntityRelationshipDAO relationships =
        database.jdbi().onDemand(EntityRelationshipDAO.class);
    final UUID application = UUID.randomUUID();
    relationships.insert(
        application, UUID.randomUUID(), "aiApplication", "llmModel", Relationship.USES.ordinal());
    database.clearFacts();

    relationships.clearApplicationUses(
        List.of(application.toString()), Relationship.USES.ordinal());

    assertEquals(1, database.factsOf(RelationshipMutation.class));
  }

  private static String taskJson(final UUID id, final String name, final UUID creator) {
    return "{\"id\":\""
        + id
        + "\",\"taskId\":\"TASK-"
        + name
        + "\",\"name\":\""
        + name
        + "\",\"fullyQualifiedName\":\""
        + name
        + "\",\"category\":\"Approval\","
        + "\"type\":\"RequestApproval\",\"status\":\"Open\",\"createdAt\":1,\"updatedAt\":1,"
        + "\"createdById\":\""
        + creator
        + "\"}";
  }

  private static Persona persona(final String name, final boolean isDefault) {
    return new Persona()
        .withId(UUID.randomUUID())
        .withName(name)
        .withFullyQualifiedName(name)
        .withDefault(isDefault)
        .withVersion(0.1)
        .withUpdatedAt(1L)
        .withUpdatedBy("admin");
  }

  private static StoredBinding binding(final UUID concept, final UUID asset, final String type) {
    return new StoredBinding(
        concept.toString(),
        asset.toString(),
        type,
        FullyQualifiedName.buildHash("service." + asset),
        "[]",
        null,
        null,
        null);
  }

  private static final class Database {
    private final RdfTestDatabase database;
    private final ProjectionJournal journal;

    Database(final RdfTestDatabase.Backend backend) {
      database = new RdfTestDatabase(backend);
      database.applyProjectionMigrations();
      final ConnectionType dialect = ConnectionType.valueOf(backend.name());
      final Jdbi jdbi = database.jdbi();
      jdbi.installPlugin(new SqlObjectPlugin());
      jdbi.getConfig(SqlObjects.class)
          .setSqlLocator(
              new ConnectionAwareAnnotationSqlLocator(
                  dialect == ConnectionType.MYSQL
                      ? "com.mysql.cj.jdbc.Driver"
                      : "org.postgresql.Driver"));
      jdbi.getConfig(SqlStatements.class).setUnusedBindingAllowed(true);
      for (final String table :
          List.of(
              "entity_relationship",
              "persona_entity",
              "entity_usage",
              "ontology_concept_binding")) {
        ProjectionTestSchema.create(jdbi, backend, table);
      }
      ProjectionTestSchema.create(jdbi, backend, "task_entity", "2.0.0");
      journal =
          ProjectionCapture.install(
              jdbi, dialect, Set.of(ProjectionTarget.SEARCH), true, Clock.systemUTC());
    }

    Jdbi jdbi() {
      return database.jdbi();
    }

    Set<String> entityFacts() {
      return journal.claim(ProjectionTarget.SEARCH, 100, Duration.ofSeconds(30)).stream()
          .map(ProjectionJournal.Claim::mutation)
          .filter(EntityMutation.class::isInstance)
          .map(EntityMutation.class::cast)
          .map(
              fact ->
                  fact.entityType()
                      + " "
                      + fact.entityId()
                      + " "
                      + fact.operation()
                      + " "
                      + fact.beforeFqn()
                      + "->"
                      + fact.afterFqn())
          .collect(Collectors.toSet());
    }

    long factsOf(final Class<?> kind) {
      return journal.claim(ProjectionTarget.SEARCH, 100, Duration.ofSeconds(30)).stream()
          .filter(claim -> kind.isInstance(claim.mutation()))
          .count();
    }

    void clearFacts() {
      jdbi()
          .useHandle(
              handle -> {
                handle.execute("DELETE FROM metadata_projection_relationship");
                handle.execute("DELETE FROM metadata_projection_consumer");
                handle.execute("DELETE FROM metadata_projection_mutation");
              });
    }

    void clear() {
      clearFacts();
      jdbi()
          .useHandle(
              handle -> {
                for (final String table :
                    List.of(
                        "task_entity",
                        "persona_entity",
                        "entity_usage",
                        "ontology_concept_binding",
                        "entity_relationship")) {
                  handle.execute("DELETE FROM " + table);
                }
              });
    }
  }
}
