/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskReviewVote;
import org.openmetadata.schema.type.TaskReviewVoteDecision;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.PreconditionFailedException;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.RequestEntityCache;

class TaskRepositoryRecordReviewVotesTest {

  private static final String TABLE_NAME = "task_entity";
  private static final String NAME_HASH_COLUMN = "nameHash";
  private static final String STAGE_REVIEW = "review";
  private static final String VOTER_ALICE = "alice";
  private static final String VOTER_BOB = "bob";
  private static final double VERSION_ONE = 0.1;
  private static final double VERSION_TWO = 0.2;
  private static final double VERSION_THREE = 0.3;

  private CollectionDAO.TaskDAO taskDAO;
  private AtomicReference<Task> committed;
  private AtomicInteger writeAttempts;
  private AtomicBoolean conflictNextWrite;
  private AtomicBoolean alwaysConflict;
  private AtomicBoolean sideEffectingStorage;
  private OptimisticTaskRepository repository;

  @BeforeEach
  void setUp() {
    final CollectionDAO daoCollection = mock(CollectionDAO.class);
    taskDAO = mock(CollectionDAO.TaskDAO.class);
    when(daoCollection.taskDAO()).thenReturn(taskDAO);
    when(daoCollection.relationshipDAO())
        .thenReturn(mock(CollectionDAO.EntityRelationshipDAO.class));
    when(daoCollection.tagUsageDAO()).thenReturn(mock(CollectionDAO.TagUsageDAO.class));
    when(taskDAO.getTableName()).thenReturn(TABLE_NAME);
    when(taskDAO.getNameHashColumn()).thenReturn(NAME_HASH_COLUMN);
    Entity.setCollectionDAO(daoCollection);
    Entity.setEntityRelationshipRepository(mock(EntityRelationshipRepository.class));

    committed = new AtomicReference<>();
    writeAttempts = new AtomicInteger();
    conflictNextWrite = new AtomicBoolean();
    alwaysConflict = new AtomicBoolean();
    sideEffectingStorage = new AtomicBoolean();
    repository = new OptimisticTaskRepository();
  }

  @AfterEach
  void tearDown() {
    RequestEntityCache.clear();
    EntityRepository.CACHE_WITH_ID.invalidateAll();
    EntityRepository.CACHE_WITH_NAME.invalidateAll();
    Entity.cleanup();
  }

  @Test
  void recordReviewVotesIgnoresStaleRequestCacheEntry() {
    final UUID taskId = UUID.randomUUID();
    seedCommitted(task(taskId, VERSION_ONE, List.of()));
    repository.get(null, taskId, repository.getFields("*"));
    committed.set(task(taskId, VERSION_TWO, List.of()));

    final Task result =
        repository.recordReviewVotes(taskId, List.of(vote(VOTER_ALICE)), VOTER_ALICE);

    assertEquals(1, writeAttempts.get());
    assertEquals(1, result.getReviewVotes().size());
    assertEquals(VOTER_ALICE, result.getReviewVotes().getFirst().getVoter().getName());
  }

  @Test
  void recordReviewVotesRetriesWithFreshReadAfterConflict() {
    final UUID taskId = UUID.randomUUID();
    seedCommitted(task(taskId, VERSION_TWO, List.of()));
    conflictNextWrite.set(true);

    final Task result =
        repository.recordReviewVotes(taskId, List.of(vote(VOTER_ALICE)), VOTER_ALICE);

    assertEquals(2, writeAttempts.get());
    assertEquals(2, result.getReviewVotes().size());
    assertEquals(VOTER_BOB, result.getReviewVotes().get(0).getVoter().getName());
    assertEquals(VOTER_ALICE, result.getReviewVotes().get(1).getVoter().getName());
  }

  @Test
  void recordReviewVotesRethrowsAfterMaxConflictAttempts() {
    final UUID taskId = UUID.randomUUID();
    seedCommitted(task(taskId, VERSION_ONE, List.of()));
    alwaysConflict.set(true);

    assertThrows(
        PreconditionFailedException.class,
        () -> repository.recordReviewVotes(taskId, List.of(vote(VOTER_ALICE)), VOTER_ALICE));
    assertEquals(3, writeAttempts.get());
  }

  @Test
  void storeWithVersionInvalidatesRequestCacheOnConflict() {
    final UUID taskId = UUID.randomUUID();
    final Task initial = task(taskId, VERSION_ONE, List.of());
    seedCommitted(initial);
    final Fields allFields = repository.getFields("*");
    repository.get(null, taskId, allFields);
    when(taskDAO.updateWithVersion(
            eq(TABLE_NAME), eq(NAME_HASH_COLUMN), any(), any(), any(), any()))
        .thenReturn(0);

    assertThrows(
        PreconditionFailedException.class, () -> repository.store(initial, true, VERSION_ONE));
    assertNull(
        RequestEntityCache.getById(
            Entity.TASK,
            taskId,
            allFields,
            RelationIncludes.fromInclude(Include.NON_DELETED),
            false,
            Task.class));
  }

  @Test
  void lockAndValidateVersionInvalidatesRequestCacheOnConflict() {
    final UUID taskId = UUID.randomUUID();
    final Task initial = task(taskId, VERSION_ONE, List.of());
    seedCommitted(initial);
    final Fields allFields = repository.getFields("*");
    repository.get(null, taskId, allFields);
    sideEffectingStorage.set(true);
    when(taskDAO.findVersionByIdForUpdate(TABLE_NAME, taskId))
        .thenReturn(Double.toString(VERSION_TWO));

    assertThrows(
        PreconditionFailedException.class, () -> repository.store(initial, true, VERSION_ONE));
    assertNull(
        RequestEntityCache.getById(
            Entity.TASK,
            taskId,
            allFields,
            RelationIncludes.fromInclude(Include.NON_DELETED),
            false,
            Task.class));
  }

  private void seedCommitted(final Task task) {
    committed.set(task);
    when(taskDAO.findEntityById(task.getId(), Include.NON_DELETED))
        .thenAnswer(invocation -> JsonUtils.deepCopy(committed.get(), Task.class));
  }

  private static Task task(final UUID id, final double version, final List<TaskReviewVote> votes) {
    return new Task()
        .withId(id)
        .withName("TASK-" + id)
        .withFullyQualifiedName("TASK-" + id)
        .withStatus(TaskEntityStatus.Open)
        .withWorkflowStageId(STAGE_REVIEW)
        .withVersion(version)
        .withReviewVotes(votes);
  }

  private static TaskReviewVote vote(final String voterName) {
    return new TaskReviewVote()
        .withStage(STAGE_REVIEW)
        .withDecision(TaskReviewVoteDecision.Approved)
        .withVoter(new EntityReference().withType(Entity.USER).withName(voterName));
  }

  private final class OptimisticTaskRepository extends TaskRepository {

    @Override
    public void setFields(
        final Task entity, final Fields fields, final RelationIncludes relationIncludes) {}

    @Override
    protected void setInheritedFields(final Task entity, final Fields fields) {}

    @Override
    protected boolean isStoragePreparationSideEffecting() {
      return sideEffectingStorage.get();
    }

    @Override
    Task persistLifecycleChange(final Task original, final Task updated, final String user) {
      writeAttempts.incrementAndGet();
      if (alwaysConflict.get()) {
        throw new PreconditionFailedException("Concurrent update");
      }
      if (conflictNextWrite.compareAndSet(true, false)) {
        committed.set(task(original.getId(), VERSION_THREE, List.of(vote(VOTER_BOB))));
        throw new PreconditionFailedException("Concurrent update");
      }
      final Task current = committed.get();
      if (!original.getVersion().equals(current.getVersion())) {
        throw new PreconditionFailedException("Version mismatch");
      }
      final Task saved = JsonUtils.deepCopy(updated, Task.class);
      saved.setVersion(current.getVersion() + 0.1);
      committed.set(saved);
      return saved;
    }
  }
}
