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

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.awaitility.Awaitility;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.tasks.CreateTask;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.type.TaskResolution;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.testcontainers.containers.JdbcDatabaseContainer;

/**
 * Reproduces the MySQL REPEATABLE READ staleness in {@link TaskAssigneeCleanup}: the locked
 * read-modify-write takes the task's {@code FOR UPDATE} row lock but, before the fix, hydrated the
 * {@code ASSIGNED_TO} edges from the transaction's stale consistent-read snapshot. A concurrent
 * assignee edit that commits while the cleanup waits on the row lock is then invisible to the
 * handover decision (and the {@code update} diff), so an open task can end up with zero assignees and
 * no owner handover.
 *
 * <p>The test freezes the cleanup on the task row lock, commits an assignee-edge delete on another
 * connection, then releases the lock so the cleanup completes against the new edge state. Under the
 * bug (MySQL) the stale snapshot still reports the removed assignee, suppressing handover and
 * leaving the task unassigned; under the fix the locking edge read sees the committed delete and
 * hands the task to the asset's owners. Postgres (READ COMMITTED) never reproduces the staleness, so
 * the test passes there regardless.
 */
// The lock probe sees every session's waits, so the class runs in the serial global-state lane.
@Tag(TestLane.SERIAL)
@Execution(ExecutionMode.SAME_THREAD)
@ExtendWith(TestNamespaceExtension.class)
@Slf4j
class TaskAssigneeCleanupConcurrentEdgeEditIT {

  private static final Duration BLOCKED_WITHIN = Duration.ofSeconds(90);
  private static final Duration COMPLETE_WITHIN = Duration.ofMinutes(3);
  private static final String MYSQL_LOCK_WAITS =
      """
      SELECT DISTINCT w.REQUESTING_ENGINE_TRANSACTION_ID, l.OBJECT_NAME AS waiting
      FROM performance_schema.data_lock_waits w
      JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID = w.REQUESTING_ENGINE_LOCK_ID""";
  private static final String POSTGRES_LOCK_WAITS =
      """
      SELECT query AS waiting FROM pg_stat_activity
      WHERE wait_event_type = 'Lock' AND datname = current_database()""";
  private static final String DELETE_ASSIGNED_TO_EDGE =
      """
      DELETE FROM entity_relationship
      WHERE fromId = :fromId AND toId = :toId
      AND fromEntity = :fromEntity AND toEntity = :toEntity AND relation = :relation""";

  private static ExecutorService requests;
  private static Jdbi lockProbe;

  @BeforeAll
  static void setUp() {
    requests = Executors.newCachedThreadPool();
    lockProbe = lockProbe();
  }

  @AfterAll
  static void tearDown() {
    requests.shutdownNow();
  }

  @Test
  void concurrentAssigneeEditCommittedBeforeTheRowLock_isSeenByTheHandoverDecision(TestNamespace ns)
      throws Exception {
    User owner = createUser(ns, "owner");
    User deletedUser = createUser(ns, "delu");
    User survivingAssignee = createUser(ns, "survu");
    Glossary glossary = createGlossaryOwnedBy(ns, owner);
    Task task =
        createTask(
            ns,
            glossary,
            List.of(
                deletedUser.getFullyQualifiedName(), survivingAssignee.getFullyQualifiedName()));

    // Freeze the cleanup at findJsonByIdForUpdate(task) by holding the task_entity row FOR UPDATE.
    Handle holder = holdRow("task_entity", task.getId().toString());
    CompletableFuture<?> hardDelete;
    try {
      hardDelete = async(() -> hardDeleteUser(deletedUser.getId()));
      // The cleanup has reached the row lock: its RR snapshot is already anchored with both
      // assignees.
      awaitBlocked(hardDelete, 1, List.of("task_entity"));
      // A concurrent assignee edit commits before the cleanup gets the lock: remove the survivor's
      // ASSIGNED_TO edge directly (only the edge row, so it does not block on the task_entity
      // lock).
      deleteAssignedToEdge(survivingAssignee.getId(), task.getId());
    } finally {
      release(holder);
    }
    hardDelete.get(COMPLETE_WITHIN.toSeconds(), TimeUnit.SECONDS);

    Task after =
        SdkClients.adminClient()
            .tasks()
            .get(task.getId().toString(), TaskRepository.FIELD_ASSIGNEES);
    assertEquals(TaskEntityStatus.Open, after.getStatus(), "the task must stay open");
    assertFalse(Boolean.TRUE.equals(after.getDeleted()), "the task must stay live");
    assertEquals(
        List.of(owner.getId()),
        extractIds(after.getAssignees()),
        "the only live assignee (the survivor) was concurrently removed, so the task must be "
            + "handed to the asset's owners, not left with zero assignees");
  }

  @Test
  void statusApprovalCleanupPreservesACompetingDecision(TestNamespace ns) throws Exception {
    final User reviewer = createUser(ns, "reviewer");
    final Glossary glossary = createGlossaryOwnedBy(ns, reviewer);
    final Task task =
        SdkClients.adminClient()
            .tasks()
            .create(
                new CreateTask()
                    .withName(ns.prefix("status_review"))
                    .withCategory(TaskCategory.Approval)
                    .withType(TaskEntityType.GlossaryApproval)
                    .withAbout("<#E::glossary::%s>".formatted(glossary.getFullyQualifiedName()))
                    .withAssignees(List.of(reviewer.getFullyQualifiedName())));
    final TaskResolution decision =
        new TaskResolution()
            .withType(TaskResolutionType.Approved)
            .withResolvedBy(reviewer.getEntityReference())
            .withResolvedAt(System.currentTimeMillis())
            .withComment("Approved by the reviewer");
    final TaskRepository tasks = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
    final CompletableFuture<?> cleanup =
        tasks.executeInTransaction(
            () -> {
              tasks.resolveTask(task, decision, reviewer.getName());
              // Cleanup can still see Open until the reviewer's transaction releases the row lock.
              final var competing =
                  async(
                      () ->
                          tasks.closeApprovalTasksForEntity(
                              glossary.getEntityReference(), "admin", "Approved the glossary"));
              awaitBlocked(competing, 1, List.of("task_entity"));
              return competing;
            });
    cleanup.get(COMPLETE_WITHIN.toSeconds(), TimeUnit.SECONDS);

    final Task stored = SdkClients.adminClient().tasks().get(task.getId().toString());
    assertEquals(TaskEntityStatus.Approved, stored.getStatus());
    assertEquals(decision.getComment(), stored.getResolution().getComment());
    assertEquals(reviewer.getId(), stored.getResolution().getResolvedBy().getId());
  }

  @Test
  void keepsAnAssigneeCreatedAfterTheDeleteSnapshot(TestNamespace ns) throws Exception {
    User owner = createUser(ns, "owner");
    User deletedUser = createUser(ns, "delu");
    Glossary glossary = createGlossaryOwnedBy(ns, owner);
    Task task = createTask(ns, glossary, List.of(deletedUser.getFullyQualifiedName()));

    Handle writer = holdRow("task_entity", task.getId().toString());
    CompletableFuture<?> hardDelete;
    User newAssignee;
    try {
      hardDelete = async(() -> hardDeleteUser(deletedUser.getId()));
      awaitBlocked(hardDelete, 1, List.of("task_entity"));
      newAssignee = createUser(ns, "newu");
      insertAssignedToEdge(writer, newAssignee.getId(), task.getId());
      writer.commit();
    } finally {
      release(writer);
    }
    hardDelete.get(COMPLETE_WITHIN.toSeconds(), TimeUnit.SECONDS);

    Task after =
        SdkClients.adminClient()
            .tasks()
            .get(task.getId().toString(), TaskRepository.FIELD_ASSIGNEES);
    assertEquals(List.of(newAssignee.getId()), extractIds(after.getAssignees()));
  }

  private User createUser(TestNamespace ns, String label) {
    String name = label + ns.uniqueShortId();
    CreateUser create = new CreateUser().withName(name).withEmail(name + "@test.om.org");
    return ns.trackRoot(Entity.USER, SdkClients.adminClient().users().create(create));
  }

  private Glossary createGlossaryOwnedBy(TestNamespace ns, User owner) {
    CreateGlossary create =
        new CreateGlossary()
            .withName(ns.shortPrefix("edtc") + ns.uniqueShortId())
            .withDescription("Glossary owned for the task assignee cleanup concurrency test")
            .withOwners(List.of(owner.getEntityReference()));
    return ns.trackRoot(Entity.GLOSSARY, SdkClients.adminClient().glossaries().create(create));
  }

  private Task createTask(TestNamespace ns, Glossary glossary, List<String> assigneeFqns) {
    String about = String.format("<#E::%s::%s>", Entity.GLOSSARY, glossary.getFullyQualifiedName());
    CreateTask create =
        new CreateTask()
            .withName(ns.prefix("conc_edge_task"))
            .withDescription("Task whose assignee edges are edited concurrently with a hard delete")
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.DescriptionUpdate)
            .withAbout(about)
            .withAssignees(assigneeFqns);
    Task created = SdkClients.adminClient().tasks().create(create);
    return SdkClients.adminClient()
        .tasks()
        .get(created.getId().toString(), TaskRepository.FIELD_ASSIGNEES);
  }

  private static void hardDeleteUser(UUID userId) {
    SdkClients.adminClient()
        .users()
        .delete(userId.toString(), Map.of("hardDelete", "true", "recursive", "true"));
  }

  /** Opens a transaction that holds {@code id}'s row in {@code table} until it is released. */
  private static Handle holdRow(String table, String id) {
    Handle handle = TestSuiteBootstrap.getJdbi().open();
    handle.begin();
    handle
        .createQuery("SELECT id FROM %s WHERE id = :id FOR UPDATE".formatted(table))
        .bind("id", id)
        .mapTo(String.class)
        .one();
    return handle;
  }

  private static void release(Handle holder) {
    try (holder) {
      if (holder.isInTransaction()) {
        holder.rollback();
      }
    }
  }

  private static CompletableFuture<?> async(Runnable request) {
    return CompletableFuture.runAsync(request, requests);
  }

  private static void deleteAssignedToEdge(UUID fromId, UUID toId) {
    TestSuiteBootstrap.getJdbi()
        .useHandle(
            h ->
                h.createUpdate(DELETE_ASSIGNED_TO_EDGE)
                    .bind("fromId", fromId.toString())
                    .bind("toId", toId.toString())
                    .bind("fromEntity", Entity.USER)
                    .bind("toEntity", Entity.TASK)
                    .bind("relation", Relationship.ASSIGNED_TO.ordinal())
                    .execute());
  }

  private static void insertAssignedToEdge(Handle writer, UUID fromId, UUID toId) {
    writer
        .createUpdate(
            """
            INSERT INTO entity_relationship (fromId, toId, fromEntity, toEntity, relation)
            VALUES (:fromId, :toId, :fromEntity, :toEntity, :relation)
            """)
        .bind("fromId", fromId.toString())
        .bind("toId", toId.toString())
        .bind("fromEntity", Entity.USER)
        .bind("toEntity", Entity.TASK)
        .bind("relation", Relationship.ASSIGNED_TO.ordinal())
        .execute();
  }

  private static void awaitBlocked(CompletableFuture<?> request, int waiters, List<String> tables) {
    Awaitility.await("request done or %d statements waiting on a row lock".formatted(waiters))
        .pollInterval(Duration.ofMillis(50))
        .atMost(BLOCKED_WITHIN)
        .until(() -> request.isDone() || lockWaiters(tables) >= waiters);
    assertFalse(request.isDone(), "cleanup must wait for the task row lock");
  }

  private static long lockWaiters(List<String> tables) {
    boolean mysql = TestSuiteBootstrap.getConnectionType() == ConnectionType.MYSQL;
    String waiting = mysql ? MYSQL_LOCK_WAITS : POSTGRES_LOCK_WAITS;
    List<String> statements =
        lockProbe.withHandle(
            h -> h.createQuery(waiting).map((row, ctx) -> row.getString("waiting")).list());
    return statements.stream()
        .filter(sql -> sql != null && tables.stream().anyMatch(table -> mentionsTable(sql, table)))
        .count();
  }

  private static boolean mentionsTable(String sql, String table) {
    return Pattern.compile("\\b%s\\b".formatted(table)).matcher(sql).find();
  }

  private static List<UUID> extractIds(List<EntityReference> refs) {
    return refs == null ? List.of() : refs.stream().map(EntityReference::getId).toList();
  }

  /** innodb_trx needs the PROCESS privilege, which the suite's own test user does not have. */
  private static Jdbi lockProbe() {
    Jdbi probe = TestSuiteBootstrap.getJdbi();
    if (TestSuiteBootstrap.getConnectionType() == ConnectionType.MYSQL) {
      JdbcDatabaseContainer<?> mysql =
          (JdbcDatabaseContainer<?>) TestSuiteBootstrap.getDatabaseContainer();
      probe = Jdbi.create(mysql.getJdbcUrl(), "root", mysql.getPassword());
    }
    return probe;
  }
}
