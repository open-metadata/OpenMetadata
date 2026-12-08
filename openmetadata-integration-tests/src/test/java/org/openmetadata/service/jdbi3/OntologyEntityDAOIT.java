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

import static java.util.Comparator.comparing;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.ontology.OntologyTestDatabase.migrate;
import static org.openmetadata.it.tests.ontology.OntologyTestDatabase.migrateRepositoryTables;
import static org.openmetadata.it.tests.ontology.OntologyTestDatabase.withDatabase;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.statement.SqlLogger;
import org.jdbi.v3.core.statement.StatementContext;
import org.jdbi.v3.core.statement.UnableToExecuteStatementException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.util.JdbiDecoratorStack;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.StatementScopes;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.governance.CreateWorkflowDefinition;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.OntologyRelease;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.OntologyConceptType;
import org.openmetadata.schema.type.OntologyLiteral;
import org.openmetadata.schema.type.OntologyPackInstallation;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.type.RelationshipCharacteristic;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskResolution;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.exception.PreconditionFailedException;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

@ExtendWith(TestNamespaceExtension.class)
class OntologyEntityDAOIT {
  private static final URI NAMESPACE = URI.create("https://example.org/sales/");

  @Test
  void migrationResetsOnlyUnreleasedGlossaryAxioms() {
    ConnectionType dialect = ScratchDatabase.dialect();
    withDatabase(
        handle -> {
          migrateRepositoryTables(handle, dialect);
          final var axiomId = UUID.randomUUID();
          final var glossaryId = UUID.randomUUID();
          String legacy =
              """
              {"id":"%s","name":"legacy","glossary":{"id":"%s"},
               "axiomType":"SubClassOf","entityStatus":"Draft","updatedAt":1,
               "updatedBy":"admin","deleted":false}
              """
                  .formatted(axiomId, glossaryId);
          handle
              .createUpdate(
                  "INSERT INTO ontology_axiom_entity (fqnHash, json) VALUES (:hash, "
                      + (dialect == ConnectionType.POSTGRES ? "CAST(:json AS JSONB)" : ":json")
                      + ")")
              .bind("hash", "legacy-axiom")
              .bind("json", legacy)
              .execute();
          handle
              .createUpdate(
                  "INSERT INTO entity_relationship (fromId, toId, fromEntity, toEntity, relation) VALUES (:parent, :child, 'glossary', 'ontologyAxiom', 0)")
              .bind("parent", glossaryId.toString())
              .bind("child", axiomId.toString())
              .execute();
          handle
              .createUpdate(
                  "INSERT INTO entity_extension (id, extension, jsonSchema, json) VALUES (:id, 'ontologyAxiom.version.0.1', 'ontologyAxiom', "
                      + (dialect == ConnectionType.POSTGRES ? "CAST(:json AS JSONB)" : ":json")
                      + ")")
              .bind("id", axiomId.toString())
              .bind("json", legacy)
              .execute();
          migrate(handle, dialect);
          assertEquals(
              0,
              handle
                  .createQuery("SELECT COUNT(*) FROM entity_relationship WHERE fromId = :id")
                  .bind("id", glossaryId.toString())
                  .mapTo(Integer.class)
                  .one());
          assertEquals(
              0,
              handle
                  .createQuery("SELECT COUNT(*) FROM entity_extension WHERE id = :id")
                  .bind("id", axiomId.toString())
                  .mapTo(Integer.class)
                  .one());
          assertEquals(
              0,
              handle
                  .createQuery("SELECT COUNT(*) FROM ontology_axiom_entity")
                  .mapTo(Integer.class)
                  .one());
          Ontology ontology = ontology();
          handle
              .attach(CollectionDAO.class)
              .ontologyEntityDAO()
              .insert(ontology, ontology.getFullyQualifiedName());
          handle
              .createUpdate(
                  "INSERT INTO ontology_axiom_entity (fqnHash, json) VALUES (:hash, "
                      + (dialect == ConnectionType.POSTGRES ? "CAST(:json AS JSONB)" : ":json")
                      + ")")
              .bind("hash", "native-axiom")
              .bind("json", legacy.replace("glossary", "ontology"))
              .execute();
          migrate(handle, dialect);
          assertEquals(
              ontology,
              handle
                  .attach(CollectionDAO.class)
                  .ontologyEntityDAO()
                  .findEntityById(ontology.getId()));
          assertEquals(
              1,
              handle
                  .createQuery("SELECT COUNT(*) FROM ontology_axiom_entity")
                  .mapTo(Integer.class)
                  .one());
          String listingIndexes =
              "('ontology_concept_listing_index', 'ontology_property_listing_index', 'ontology_axiom_listing_index')";
          String indexQuery =
              dialect == ConnectionType.MYSQL
                  ? "SELECT COUNT(DISTINCT index_name) FROM information_schema.statistics WHERE table_schema = DATABASE() AND index_name IN "
                  : "SELECT COUNT(*) FROM pg_indexes WHERE schemaname = current_schema() AND indexname IN ";
          assertEquals(
              3, handle.createQuery(indexQuery + listingIndexes).mapTo(Integer.class).one());
        });
  }

  @Test
  void migrationPreservesTermChangeSetsWhileResettingLegacyAxiomOperations() {
    ConnectionType dialect = ScratchDatabase.dialect();
    withDatabase(
        handle -> {
          migrateRepositoryTables(handle, dialect);
          final String jsonValue =
              dialect == ConnectionType.POSTGRES ? "CAST(:json AS JSONB)" : ":json";
          final var glossaryId = UUID.randomUUID().toString();
          for (String operation :
              List.of("UPSERT_AXIOM", "DELETE_AXIOM", "UPSERT_TERM", "NATIVE_UPSERT_AXIOM")) {
            final String id = UUID.randomUUID().toString();
            final boolean nativeDraft = operation.startsWith("NATIVE_");
            final String json =
                """
                {"id":"%s","name":"%s",%s"state":"DRAFT","updatedAt":1,
                 "updatedBy":"admin","deleted":false,"operations":[{"operationType":"%s"}]}
                """
                    .formatted(
                        id,
                        operation,
                        nativeDraft ? "\"ontology\":{\"id\":\"" + glossaryId + "\"}," : "",
                        operation.replace("NATIVE_", ""));
            handle
                .createUpdate(
                    "INSERT INTO ontology_change_set_entity (fqnHash, json) VALUES (:hash, "
                        + jsonValue
                        + ")")
                .bind("hash", operation)
                .bind("json", json)
                .execute();
            handle
                .createUpdate(
                    "INSERT INTO entity_relationship (fromId, toId, fromEntity, toEntity, relation) VALUES (:parent, :child, :parentType, 'ontologyChangeSet', 0)")
                .bind("parent", glossaryId)
                .bind("child", id)
                .bind("parentType", nativeDraft ? "ontology" : "glossary")
                .execute();
            handle
                .createUpdate(
                    "INSERT INTO entity_extension (id, extension, jsonSchema, json) VALUES (:id, 'ontologyChangeSet.version.0.1', 'ontologyChangeSet', "
                        + jsonValue
                        + ")")
                .bind("id", id)
                .bind("json", json)
                .execute();
          }
          migrate(handle, dialect);
          migrate(handle, dialect);
          assertEquals(
              List.of("NATIVE_UPSERT_AXIOM", "UPSERT_TERM"),
              handle
                  .createQuery("SELECT name FROM ontology_change_set_entity ORDER BY name")
                  .mapTo(String.class)
                  .list());
          assertEquals(
              2,
              handle
                  .createQuery("SELECT COUNT(*) FROM entity_relationship WHERE fromId = :id")
                  .bind("id", glossaryId)
                  .mapTo(Integer.class)
                  .one());
          assertEquals(
              2,
              handle
                  .createQuery(
                      "SELECT COUNT(*) FROM entity_extension WHERE jsonSchema = 'ontologyChangeSet'")
                  .mapTo(Integer.class)
                  .one());
        });
  }

  @Test
  void storesIndependentEntitiesThroughStandardDaos(TestNamespace ns) {
    ConnectionType dialect = ScratchDatabase.dialect();
    withDatabase(handle -> assertStorageContract(handle, dialect));
    assertRepositoryContract(ns);
  }

  @Test
  void pagesInstalledOntologiesPastNonInstalledAndHiddenRows(TestNamespace ns) {
    ConnectionType dialect = ScratchDatabase.dialect();
    withDatabase(
        handle -> {
          migrate(handle, dialect);
          final var dao = handle.attach(CollectionDAO.class).ontologyEntityDAO();
          final List<UUID> ids =
              List.of(
                  UUID.fromString("00000000-0000-0000-0000-000000000001"),
                  UUID.fromString("00000000-0000-0000-0000-000000000002"),
                  UUID.fromString("00000000-0000-0000-0000-000000000004"),
                  UUID.fromString("00000000-0000-0000-0000-000000000005"));
          for (int index = 1; index <= 5; index++) {
            final String name = "Page" + index;
            final Ontology ontology =
                ontology()
                    .withId(UUID.fromString("00000000-0000-0000-0000-00000000000" + index))
                    .withName(name)
                    .withFullyQualifiedName(name)
                    .withIri(URI.create("https://example.org/" + name))
                    .withDeleted(false)
                    .withInstalledPacks(
                        index == 3
                            ? null
                            : List.of(
                                new OntologyPackInstallation()
                                    .withPackId("fibo")
                                    .withVersion("1.0")
                                    .withModules(List.of())
                                    .withInstalledAt(1L)
                                    .withInstalledBy("admin")));
            dao.insert(ontology, ontology.getFullyQualifiedName());
          }

          final List<String> first = dao.listJsonWithInstalledPacks(2, "");
          assertEquals(
              ids.subList(0, 2),
              first.stream()
                  .map(json -> JsonUtils.readValue(json, Ontology.class).getId())
                  .toList());
          final List<String> second = dao.listJsonWithInstalledPacks(2, ids.get(1).toString());
          assertEquals(
              ids.subList(2, 4),
              second.stream()
                  .map(json -> JsonUtils.readValue(json, Ontology.class).getId())
                  .toList());
          assertTrue(dao.listJsonWithInstalledPacks(2, ids.get(3).toString()).isEmpty());
        });
    assertInstalledPagesSkipHiddenRows(ns);
  }

  /**
   * The repository pages past rows its filter hides, on the server's database. The filter hides
   * every row but the test's own visible ones, so the installed ontologies of other tests are hidden
   * rows too. The ids are sorted as text, the order the query pages them in; {@link UUID#compareTo}
   * compares signed numbers and disagrees whenever the ids straddle the sign bit.
   */
  private static void assertInstalledPagesSkipHiddenRows(TestNamespace ns) {
    final var dao = Entity.getCollectionDAO().ontologyEntityDAO();
    final List<UUID> ids =
        Stream.generate(UUID::randomUUID).limit(5).sorted(comparing(UUID::toString)).toList();
    final String pack = ns.prefix("pack");
    try {
      for (int index = 0; index < ids.size(); index++) {
        final String name = ns.prefix("page" + index);
        final Ontology ontology =
            ontology(name)
                .withId(ids.get(index))
                .withDeleted(false)
                .withInstalledPacks(
                    index == 2
                        ? null
                        : List.of(
                            new OntologyPackInstallation()
                                .withPackId(pack)
                                .withVersion("1.0")
                                .withModules(List.of())
                                .withInstalledAt(1L)
                                .withInstalledBy("admin")));
        dao.insert(ontology, ontology.getFullyQualifiedName());
      }
      final Set<UUID> visible = Set.of(ids.get(2), ids.get(3), ids.get(4));
      assertEquals(
          ids.subList(3, 5),
          ((OntologyRepository) Entity.getEntityRepository(Entity.ONTOLOGY))
                  .listWithInstalledPacks(
                      2,
                      page ->
                          page.stream()
                              .filter(ontology -> visible.contains(ontology.getId()))
                              .toList())
                  .stream()
                  .map(Ontology::getId)
                  .toList());
    } finally {
      ids.forEach(id -> dao.delete(id));
    }
  }

  @Test
  void closingTheReviewFixtureRestoresTheTaskRepository(TestNamespace ns) {
    EntityRepository<?> previous = registeredTaskRepository();
    withReviewRepositories(ns, fixture -> assertSame(fixture.tasks(), registeredTaskRepository()));
    assertSame(previous, registeredTaskRepository());
  }

  private static EntityRepository<?> registeredTaskRepository() {
    return Entity.hasEntityRepository(Entity.TASK) ? Entity.getEntityRepository(Entity.TASK) : null;
  }

  @Test
  void cancellingTheCurrentReviewReturnsTheDefinitionToDraft(TestNamespace ns) {
    withReviewRepositories(
        ns,
        fixture -> {
          Task cancelled = fixture.cancel();
          OntologyRelease definition = fixture.definition();
          assertEquals(TaskEntityStatus.Cancelled, cancelled.getStatus());
          assertEquals(EntityStatus.DRAFT, definition.getEntityStatus());
          assertNull(definition.getReviewTask());
          assertEquals(1L, definition.getReleaseRevision());
          assertEquals("admin", definition.getReviewAuthor());
          Task closedAgain =
              fixture
                  .tasks()
                  .resolveTask(
                      cancelled,
                      new TaskResolution()
                          .withType(TaskResolutionType.Cancelled)
                          .withComment("A repeated cancellation must preserve the first decision"),
                      "admin");
          assertEquals(cancelled.getResolution(), closedAgain.getResolution());
          assertEquals(cancelled.getVersion(), closedAgain.getVersion());
          assertThrows(
              BadRequestException.class,
              () -> fixture.tasks().reopenTaskWithWorkflow(cancelled, "admin"));
          assertEquals(TaskEntityStatus.Cancelled, fixture.storedTask().getStatus());
          assertEquals(EntityStatus.DRAFT, fixture.definition().getEntityStatus());
        });
  }

  @Test
  void cancellingASupersededReviewDoesNotChangeTheNewReview(TestNamespace ns) {
    withReviewRepositories(
        ns,
        fixture -> {
          OntologyRelease newer = fixture.definition().withReviewTask(UUID.randomUUID());
          Entity.getCollectionDAO().ontologyReleaseDAO().update(newer);
          fixture.cancel();
          assertEquals(newer, fixture.definition());
        });
  }

  @Test
  void cancellationCannotHoldADefinitionWhileWaitingForItsModule(TestNamespace ns) {
    withReviewRepositories(
        ns,
        (handle, fixture) -> {
          CollectionDAO dao = Entity.getCollectionDAO();
          dao.ontologyStateDAO().initialize(fixture.ontologyId());
          try (var executor = Executors.newSingleThreadExecutor();
              var moduleLock = ModuleLockSignal.watch(fixture.ontologyId())) {
            handle.begin();
            handle.attach(CollectionDAO.class).ontologyStateDAO().lock(fixture.ontologyId());
            final CountDownLatch waitingForModule = moduleLock.waiting();
            var cancellation = executor.submit(fixture::cancel);
            try {
              assertTrue(assertDoesNotThrow(() -> waitingForModule.await(10, TimeUnit.SECONDS)));
              assertDoesNotThrow(
                  () ->
                      handle
                          .createQuery(
                              "SELECT json FROM ontology_entity WHERE id = :id FOR UPDATE NOWAIT")
                          .bind("id", fixture.ontologyId().toString())
                          .mapTo(String.class)
                          .one());
            } finally {
              handle.rollback();
            }
            assertEquals(
                TaskEntityStatus.Cancelled,
                assertDoesNotThrow(() -> cancellation.get(10, TimeUnit.SECONDS)).getStatus());
            assertEquals(EntityStatus.DRAFT, fixture.definition().getEntityStatus());
          }
        });
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void reviewLocksSeeEditsAndArchivalCommittedWhileWaiting(boolean archived, TestNamespace ns) {
    final WorkflowDefinition workflow = noOpWorkflow(ns.prefix("review_" + ns.uniqueShortId()));
    try {
      withReviewRepositories(
          ns,
          workflow.getId(),
          (handle, fixture) -> assertReviewLockSeesCommittedChange(handle, fixture, archived));
    } finally {
      SdkClients.adminClient()
          .workflowDefinitions()
          .delete(workflow.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
    }
  }

  /**
   * Its own workflow definition, because a review takes a row lock on the definition its task
   * names; locking a seeded one would hold every other ontology review on the server.
   */
  private static WorkflowDefinition noOpWorkflow(String name) {
    return SdkClients.adminClient()
        .workflowDefinitions()
        .create(
            JsonUtils.readValue(
                """
                {
                  "name": "%s",
                  "description": "Review lock target",
                  "trigger": {"type": "noOp"},
                  "nodes": [
                    {"type": "startEvent", "subType": "startEvent", "name": "start"},
                    {"type": "endEvent", "subType": "endEvent", "name": "end"}
                  ],
                  "edges": [{"from": "start", "to": "end"}]
                }
                """
                    .formatted(name),
                CreateWorkflowDefinition.class));
  }

  private static void assertReviewLockSeesCommittedChange(
      Handle handle, OntologyReviewFixture fixture, boolean archived) {
    final var dao = Entity.getCollectionDAO();
    final var repository =
        (OntologyReleaseRepository) Entity.getEntityRepository(Entity.ONTOLOGY_RELEASE);
    final OntologyRelease changed = fixture.definition().withVersion(0.2).withDeleted(archived);
    dao.ontologyStateDAO().initialize(fixture.ontologyId());
    try (var executor = Executors.newSingleThreadExecutor();
        var moduleLock = ModuleLockSignal.watch(fixture.ontologyId())) {
      handle.begin();
      handle.attach(CollectionDAO.class).ontologyStateDAO().lock(fixture.ontologyId());
      final CountDownLatch waitingForModule = moduleLock.waiting();
      final var review =
          executor.submit(
              () ->
                  repository.executeInTransaction(
                      () -> {
                        repository.lockReviewTarget(fixture.task());
                        return repository.get(
                            null,
                            fixture.task().getAbout().getId(),
                            repository.getFields(""),
                            Include.NON_DELETED,
                            false);
                      }));
      try {
        assertTrue(assertDoesNotThrow(() -> waitingForModule.await(10, TimeUnit.SECONDS)));
        handle.attach(CollectionDAO.class).ontologyReleaseDAO().update(changed);
        handle.commit();
      } finally {
        if (handle.isInTransaction()) {
          handle.rollback();
        }
      }
      if (archived) {
        assertTrue(
            assertThrows(ExecutionException.class, () -> review.get(10, TimeUnit.SECONDS))
                    .getCause()
                instanceof EntityNotFoundException);
      } else {
        assertEquals(
            changed.getVersion(),
            assertDoesNotThrow(() -> review.get(10, TimeUnit.SECONDS)).getVersion());
      }
    }
  }

  /**
   * Counts down when another thread reaches the module lock of the test's ontology. The lock
   * statement binds the ontology id, so a concurrent test's statements never count.
   */
  private record ModuleLockSignal(CountDownLatch waiting, JdbiDecoratorStack.Registration watcher)
      implements AutoCloseable {
    static ModuleLockSignal watch(UUID ontologyId) {
      final var waiting = new CountDownLatch(1);
      final Thread owner = Thread.currentThread();
      final Predicate<StatementContext> ownOntology =
          StatementScopes.boundTo(ontologyId.toString());
      final SqlLogger logger =
          new SqlLogger() {
            @Override
            public void logBeforeExecution(StatementContext context) {
              if (Thread.currentThread() != owner
                  && context.getRenderedSql().contains("ontology_state")
                  && ownOntology.test(context)) {
                waiting.countDown();
              }
            }
          };
      return new ModuleLockSignal(
          waiting, JdbiDecoratorStack.addSqlLogger(Entity.getJdbi(), logger));
    }

    @Override
    public void close() {
      watcher.close();
    }
  }

  private static void withReviewRepositories(
      TestNamespace ns, Consumer<OntologyReviewFixture> assertion) {
    withReviewRepositories(ns, UUID.randomUUID(), (handle, fixture) -> assertion.accept(fixture));
  }

  private static void withReviewRepositories(
      TestNamespace ns, BiConsumer<Handle, OntologyReviewFixture> assertion) {
    withReviewRepositories(ns, UUID.randomUUID(), assertion);
  }

  /** A review of the test's own, on the server's database and through its task repository. */
  private static void withReviewRepositories(
      TestNamespace ns,
      UUID workflowDefinitionId,
      BiConsumer<Handle, OntologyReviewFixture> assertion) {
    try (Handle handle = Entity.getJdbi().open()) {
      assertion.accept(
          handle,
          OntologyReviewFixture.create(
              (TaskRepository) Entity.getEntityRepository(Entity.TASK),
              ns.prefix("review_" + ns.uniqueShortId()),
              workflowDefinitionId));
    }
  }

  private static void assertStorageContract(Handle handle, ConnectionType dialect) {
    migrate(handle, dialect);
    migrate(handle, dialect);
    CollectionDAO dao = handle.attach(CollectionDAO.class);
    Ontology ontology = ontology();
    OntologyConcept concept = concept(ontology);
    OntologyProperty property = property(ontology);
    handle.useTransaction(
        transaction -> {
          dao.ontologyEntityDAO().insert(ontology, ontology.getFullyQualifiedName());
          dao.ontologyConceptDAO().insert(concept, concept.getFullyQualifiedName());
          dao.ontologyPropertyDAO().insert(property, property.getFullyQualifiedName());
        });
    assertEquals(ontology, dao.ontologyEntityDAO().findEntityById(ontology.getId()));
    assertEquals(
        concept, dao.ontologyConceptDAO().findEntityByName(concept.getFullyQualifiedName()));
    assertEquals(property, dao.ontologyPropertyDAO().findEntityById(property.getId()));
    assertRenameAndDelete(dao, concept);
    assertSemanticIdentity(dao, ontology);
    assertUniquenessAndRollback(handle, dao, ontology);
  }

  private static void assertSemanticIdentity(CollectionDAO dao, Ontology ontology) {
    OntologyConcept duplicateConcept =
        concept(ontology).withName("OtherCustomer").withFullyQualifiedName("Sales.OtherCustomer");
    assertThrows(
        UnableToExecuteStatementException.class,
        () ->
            dao.ontologyConceptDAO()
                .insert(duplicateConcept, duplicateConcept.getFullyQualifiedName()));
    OntologyProperty duplicateProperty =
        property(ontology).withName("otherId").withFullyQualifiedName("Sales.otherId");
    assertThrows(
        UnableToExecuteStatementException.class,
        () ->
            dao.ontologyPropertyDAO()
                .insert(duplicateProperty, duplicateProperty.getFullyQualifiedName()));

    Ontology other = ontology().withName("Partners").withFullyQualifiedName("Partners");
    dao.ontologyEntityDAO().insert(other, other.getFullyQualifiedName());
    OntologyConcept imported = concept(other).withFullyQualifiedName("Partners.Customer");
    dao.ontologyConceptDAO().insert(imported, imported.getFullyQualifiedName());
    for (String localName : List.of("customer", "客户")) {
      OntologyConcept distinct =
          concept(ontology)
              .withName(localName)
              .withFullyQualifiedName("Sales." + localName)
              .withIri(NAMESPACE.resolve(localName));
      dao.ontologyConceptDAO().insert(distinct, distinct.getFullyQualifiedName());
      assertEquals(
          distinct.getIri(), dao.ontologyConceptDAO().findEntityById(distinct.getId()).getIri());
    }
  }

  /** The repository contract on the server's database, with an ontology of the test's own. */
  private static void assertRepositoryContract(TestNamespace ns) {
    CollectionDAO dao = Entity.getCollectionDAO();
    OntologyRepository repository =
        (OntologyRepository) Entity.getEntityRepository(Entity.ONTOLOGY);
    Ontology created =
        repository.create(null, ontology(ns.prefix("governedSales")).withVersion(0.1));
    assertNull(created.getEntityStatus());
    assertEquals(1L, dao.ontologyStateDAO().get(created.getId()).getWorkingRevision());
    Ontology original =
        repository.get(null, created.getId(), repository.getFields("owners,reviewers"));
    Ontology edited =
        JsonUtils.deepCopy(original, Ontology.class).withDescription("Reviewed definition");
    repository.update(null, original, edited, "admin");
    assertEquals(2L, dao.ontologyStateDAO().get(created.getId()).getWorkingRevision());
    assertThrows(
        PreconditionFailedException.class,
        () ->
            repository.update(
                null,
                original,
                JsonUtils.deepCopy(original, Ontology.class).withDescription("Stale overwrite"),
                "admin"));
    Ontology current =
        repository.get(null, created.getId(), repository.getFields("owners,reviewers"));
    assertEquals(
        "Reviewed definition",
        dao.ontologyEntityDAO().findEntityById(created.getId()).getDescription());
    assertThrows(
        IllegalStateException.class,
        () ->
            repository.executeInTransaction(
                () -> {
                  Ontology updated =
                      JsonUtils.deepCopy(current, Ontology.class).withDescription("Rolled back");
                  repository.update(null, current, updated, "admin");
                  throw new IllegalStateException("Roll back the approval transaction");
                }));
    assertEquals(
        "Reviewed definition",
        dao.ontologyEntityDAO().findEntityById(created.getId()).getDescription());
    assertPropertyValidation(created);
    assertEquals(2L, dao.ontologyStateDAO().get(created.getId()).getWorkingRevision());
    OntologyConceptRepository concepts =
        (OntologyConceptRepository) Entity.getEntityRepository(Entity.ONTOLOGY_CONCEPT);
    assertThrows(
        BadRequestException.class,
        () -> concepts.validateDefinition(concept(created).withConceptType(null)));
  }

  private static void assertPropertyValidation(Ontology ontology) {
    OntologyPropertyRepository repository =
        (OntologyPropertyRepository) Entity.getEntityRepository(Entity.ONTOLOGY_PROPERTY);
    OntologyProperty property =
        property(ontology)
            .withDomain(null)
            .withRange(null)
            .withDisjointWith(null)
            .withPropertyChain(null);
    assertDoesNotThrow(() -> repository.validateDefinition(property));
    property.withKind(null);
    assertThrows(BadRequestException.class, () -> repository.validateDefinition(property));
    property.withKind(OntologyPropertyKind.DATA).withInverse(NAMESPACE.resolve("inverse"));
    assertThrows(BadRequestException.class, () -> repository.validateDefinition(property));
    property
        .withKind(OntologyPropertyKind.OBJECT)
        .withInverse(null)
        .withDomain(List.of(URI.create("relative")));
    assertThrows(BadRequestException.class, () -> repository.validateDefinition(property));
    property.withDomain(null).withKind(OntologyPropertyKind.ANNOTATION);
    property.withCharacteristics(Set.of(RelationshipCharacteristic.FUNCTIONAL));
    assertThrows(BadRequestException.class, () -> repository.validateDefinition(property));
    property.withKind(OntologyPropertyKind.DATA);
    assertDoesNotThrow(() -> repository.validateDefinition(property));
    property.withCharacteristics(Set.of(RelationshipCharacteristic.TRANSITIVE));
    assertThrows(BadRequestException.class, () -> repository.validateDefinition(property));
    property.withKind(OntologyPropertyKind.OBJECT);
    assertDoesNotThrow(() -> repository.validateDefinition(property));
    property.withPropertyChain(List.of(NAMESPACE.resolve("oneLink")));
    assertThrows(BadRequestException.class, () -> repository.validateDefinition(property));
    property.withPropertyChain(List.of(NAMESPACE.resolve("first"), NAMESPACE.resolve("second")));
    assertDoesNotThrow(() -> repository.validateDefinition(property));
    property
        .withKind(OntologyPropertyKind.ANNOTATION)
        .withPropertyChain(null)
        .withCharacteristics(null)
        .withDisjointWith(List.of(NAMESPACE.resolve("annotation")));
    assertThrows(BadRequestException.class, () -> repository.validateDefinition(property));
    property.withKind(OntologyPropertyKind.DATA).withDisjointWith(null);
    property.withEnumValues(List.of(new OntologyLiteral().withValue("Gold")));
    assertEquals(
        "An enumeration needs at least two allowed values",
        assertThrows(BadRequestException.class, () -> repository.validateDefinition(property))
            .getMessage());
    property.withEnumValues(
        List.of(new OntologyLiteral().withValue("Gold"), new OntologyLiteral().withValue("Gold")));
    assertThrows(BadRequestException.class, () -> repository.validateDefinition(property));
    property.withEnumValues(
        List.of(
            new OntologyLiteral().withValue("Gold"), new OntologyLiteral().withValue("Silver")));
    assertDoesNotThrow(() -> repository.validateDefinition(property));
    property.withEnumValues(
        List.of(
            new OntologyLiteral()
                .withValue("invalid")
                .withDatatypeIri(URI.create("http://www.w3.org/2001/XMLSchema#integer"))));
    assertThrows(BadRequestException.class, () -> repository.validateDefinition(property));
    property.withEnumValues(List.of(new OntologyLiteral()));
    assertThrows(BadRequestException.class, () -> repository.validateDefinition(property));
    property.withEnumValues(List.of()).withUnit(" ");
    assertThrows(BadRequestException.class, () -> repository.validateDefinition(property));
    property
        .withUnit(null)
        .withDomain(List.of(NAMESPACE.resolve("same"), NAMESPACE.resolve("same")));
    assertThrows(BadRequestException.class, () -> repository.validateDefinition(property));
    property.withDomain(null).withReplacedBy(URI.create("relative"));
    assertThrows(BadRequestException.class, () -> repository.validateDefinition(property));
  }

  private static void assertRenameAndDelete(CollectionDAO dao, OntologyConcept concept) {
    String previousName = concept.getFullyQualifiedName();
    URI iri = concept.getIri();
    concept.withName("AccountHolder").withFullyQualifiedName("Sales.AccountHolder");
    dao.ontologyConceptDAO().update(concept);
    assertThrows(
        EntityNotFoundException.class,
        () -> dao.ontologyConceptDAO().findEntityByName(previousName));
    assertEquals(
        iri, dao.ontologyConceptDAO().findEntityByName(concept.getFullyQualifiedName()).getIri());
    concept.setDeleted(true);
    dao.ontologyConceptDAO().update(concept);
    assertThrows(
        EntityNotFoundException.class,
        () -> dao.ontologyConceptDAO().findEntityById(concept.getId()));
    assertEquals(
        concept, dao.ontologyConceptDAO().findEntityById(concept.getId(), Include.DELETED));
  }

  private static void assertUniquenessAndRollback(
      Handle handle, CollectionDAO dao, Ontology ontology) {
    Ontology duplicate = ontology();
    assertThrows(
        UnableToExecuteStatementException.class,
        () -> dao.ontologyEntityDAO().insert(duplicate, duplicate.getFullyQualifiedName()));
    OntologyConcept rolledBack =
        concept(ontology)
            .withName("RolledBack")
            .withFullyQualifiedName("Sales.RolledBack")
            .withIri(NAMESPACE.resolve("RolledBack"));
    assertThrows(
        IllegalStateException.class,
        () ->
            handle.useTransaction(
                transaction -> {
                  dao.ontologyConceptDAO().insert(rolledBack, rolledBack.getFullyQualifiedName());
                  throw new IllegalStateException("Rollback ontology write");
                }));
    assertThrows(
        EntityNotFoundException.class,
        () -> dao.ontologyConceptDAO().findEntityById(rolledBack.getId()));
    OntologyConcept missingContainer = concept(ontology).withOntology(null);
    assertThrows(
        UnableToExecuteStatementException.class,
        () ->
            dao.ontologyConceptDAO()
                .insert(missingContainer, missingContainer.getFullyQualifiedName()));
  }

  private static Ontology ontology() {
    return new Ontology()
        .withId(UUID.randomUUID())
        .withName("Sales")
        .withFullyQualifiedName("Sales")
        .withIri(URI.create("https://example.org/sales"))
        .withNamespace(NAMESPACE)
        .withUpdatedAt(1L)
        .withUpdatedBy("admin");
  }

  private static Ontology ontology(String name) {
    return ontology()
        .withName(name)
        .withFullyQualifiedName(name)
        .withIri(URI.create("https://example.org/" + name))
        .withNamespace(URI.create("https://example.org/" + name + "/"));
  }

  private static EntityReference reference(Ontology ontology) {
    return new EntityReference()
        .withId(ontology.getId())
        .withType("ontology")
        .withName(ontology.getName());
  }

  private static OntologyConcept concept(Ontology ontology) {
    return new OntologyConcept()
        .withId(UUID.randomUUID())
        .withName("Customer")
        .withFullyQualifiedName("Sales.Customer")
        .withOntology(reference(ontology))
        .withIri(NAMESPACE.resolve("Customer"))
        .withConceptType(OntologyConceptType.OWL_CLASS)
        .withUpdatedAt(1L)
        .withUpdatedBy("admin");
  }

  private static OntologyProperty property(Ontology ontology) {
    return new OntologyProperty()
        .withId(UUID.randomUUID())
        .withName("customerId")
        .withFullyQualifiedName("Sales.customerId")
        .withOntology(reference(ontology))
        .withIri(NAMESPACE.resolve("customerId"))
        .withKind(OntologyPropertyKind.DATA)
        .withUpdatedAt(1L)
        .withUpdatedBy("admin");
  }
}
