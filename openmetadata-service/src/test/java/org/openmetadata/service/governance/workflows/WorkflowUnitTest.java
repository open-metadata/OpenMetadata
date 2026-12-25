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

package org.openmetadata.service.governance.workflows;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.TaskStateConflictException;
import org.openmetadata.service.governance.workflows.WorkflowUnit.TaskUnit;
import org.openmetadata.service.jdbi3.UnitOfWork;
import org.openmetadata.service.resources.feeds.MessageParser.EntityLink;

class WorkflowUnitTest {
  private static final UUID TASK = UUID.fromString("00000000-0000-0000-0000-000000000011");
  private static final UUID TERM = UUID.fromString("00000000-0000-0000-0000-00000000000b");

  private final RecordingRows rows = new RecordingRows();
  private final FakeUnits units = new FakeUnits();
  private final WorkflowUnit workflowUnit = new WorkflowUnit(units, rows);

  @Test
  void aTaskLockOutsideAUnitOpensOneAndLocksTheSubjectBeforeTheTask() {
    storedTask(TaskEntityStatus.Open);

    boolean ran = workflowUnit.task(TASK, null).ifUndecided(task -> {});

    assertTrue(ran);
    assertEquals(1, units.opened, "a request's task lock is bounded by the unit's lock wait");
    assertEquals(
        List.of("lock glossaryTerm [%s]".formatted(TERM), "lock task [%s]".formatted(TASK)),
        rows.statements);
  }

  @Test
  void aTaskLockInsideAUnitJoinsIt() {
    storedTask(TaskEntityStatus.Open);
    units.open = RecordingRows.unitHolding();

    workflowUnit.task(TASK, null).ifUndecided(task -> {});

    assertEquals(0, units.opened);
  }

  @Test
  void aDecidedTaskKeepsItsDecision() {
    storedTask(TaskEntityStatus.Approved);
    List<Task> closed = new ArrayList<>();

    assertFalse(workflowUnit.task(TASK, null).ifUndecided(closed::add));
    assertTrue(closed.isEmpty());
  }

  @Test
  void anUndecidedTaskIsHandedOverAsCommittedNow() {
    Task stored = storedTask(TaskEntityStatus.InProgress);
    List<Task> closed = new ArrayList<>();

    workflowUnit.task(TASK, null).ifUndecided(closed::add);

    assertEquals(List.of(stored), closed);
  }

  @Test
  void aResolutionWorksOnTheTaskAsTheCallerReadIt() {
    storedTask(TaskEntityStatus.Approved);
    Task asRead = task(TaskEntityStatus.Approved).withDescription("with its relations");

    Task resolved = workflowUnit.task(TASK, asRead).requireUndecided(task -> task);

    assertSame(asRead, resolved, "an approved data access task still takes its grant decision");
  }

  @Test
  void aResolutionOfATaskCancelledSinceItWasReadIsRefused() {
    storedTask(TaskEntityStatus.Cancelled);
    Task asRead = task(TaskEntityStatus.Open);

    assertThrows(
        TaskStateConflictException.class,
        () -> workflowUnit.task(TASK, asRead).requireUndecided(task -> task));
  }

  @Test
  void aResolutionOfATaskMovedOnSinceItWasReadIsRefused() {
    storedTask(TaskEntityStatus.Granted);
    Task asRead = task(TaskEntityStatus.Approved);

    assertThrows(
        TaskStateConflictException.class,
        () -> workflowUnit.task(TASK, asRead).requireUndecided(task -> task));
  }

  @Test
  void aCloseTheResolutionAsksForSkipsTheTaskItDecided() {
    Task stored = storedTask(TaskEntityStatus.Open);
    List<Task> closed = new ArrayList<>();

    workflowUnit
        .task(TASK, task(TaskEntityStatus.Open))
        .requireUndecided(
            resolving -> {
              assertFalse(workflowUnit.task(TASK, null).ifUndecided(closed::add));
              stored.setStatus(TaskEntityStatus.Approved);
              return resolving;
            });

    assertTrue(closed.isEmpty(), "the entity change never cancels the task resolving it");
  }

  @Test
  void aCloseTheResolutionAsksForRunsWhenItLeavesTheTaskOpen() {
    storedTask(TaskEntityStatus.Open);
    List<Task> closed = new ArrayList<>();

    workflowUnit
        .task(TASK, task(TaskEntityStatus.Open))
        .requireUndecided(
            resolving -> {
              workflowUnit.task(TASK, null).ifUndecided(closed::add);
              assertTrue(closed.isEmpty(), "not while the resolution runs");
              return resolving;
            });

    assertEquals(1, closed.size(), "a vote that left the task open lets the close through");
  }

  @Test
  void aFailedResolutionDropsTheClosesItDeferred() {
    storedTask(TaskEntityStatus.Open);
    List<Task> closed = new ArrayList<>();
    TaskUnit resolution = workflowUnit.task(TASK, task(TaskEntityStatus.Open));

    assertThrows(
        IllegalStateException.class,
        () ->
            resolution.requireUndecided(
                resolving -> {
                  workflowUnit.task(TASK, null).ifUndecided(closed::add);
                  throw new IllegalStateException("the resolution failed");
                }));
    workflowUnit.task(TASK, null).ifUndecided(closed::add);

    assertEquals(1, closed.size(), "only the close asked after the failure ran");
  }

  @Test
  void aCloseAskedForByAStepThatWasUndoneIsForgotten() {
    storedTask(TaskEntityStatus.Open);
    units.open = RecordingRows.unitHolding();
    List<Runnable> undos = new ArrayList<>();
    doAnswer(call -> undos.add(call.getArgument(0))).when(units.open).onUndo(any());
    List<Task> closed = new ArrayList<>();

    workflowUnit
        .task(TASK, task(TaskEntityStatus.Open))
        .requireUndecided(
            resolving -> {
              workflowUnit.task(TASK, null).ifUndecided(closed::add);
              undos.forEach(Runnable::run);
              return resolving;
            });

    assertTrue(closed.isEmpty(), "the change that asked for it never happened");
  }

  @Test
  void aLockedTaskIsHandedOverWhateverItsStatus() {
    Task stored = storedTask(TaskEntityStatus.Granted);
    List<Task> handed = new ArrayList<>();

    workflowUnit.task(TASK, null).locked(handed::add);

    assertEquals(List.of(stored), handed, "the caller applies its own rule to a decided task");
  }

  @Test
  void aRunLocksATaskOpenedWhileItWaitedForTheOthers() {
    storedTask(TaskEntityStatus.Open);
    UUID opened = UUID.fromString("00000000-0000-0000-0000-000000000012");
    rows.subjects.put(opened, rows.subjects.get(TASK));
    List<List<UUID>> listings = new ArrayList<>(List.of(List.of(TASK), List.of(TASK, opened)));
    List<List<UUID>> held = new ArrayList<>();

    workflowUnit
        .run(() -> listings.size() > 1 ? listings.remove(0) : listings.get(0))
        .run(held::add);

    assertEquals(List.of(List.of(TASK, opened)), held);
    assertEquals(
        List.of(
            "lock glossaryTerm [%s]".formatted(TERM), "lock task [%s, %s]".formatted(TASK, opened)),
        rows.statements,
        "the new task's subject is already held, so only the tasks are left to lock");
  }

  @Test
  void aRunLocksTheEntityOfATaskOpenedMeanwhileBeforeAnyTask() {
    storedTask(TaskEntityStatus.Open);
    UUID opened = UUID.fromString("00000000-0000-0000-0000-000000000012");
    EntityReference other =
        new EntityReference().withType(Entity.GLOSSARY).withId(UUID.randomUUID());
    rows.subjects.put(opened, other);
    List<List<UUID>> listings = new ArrayList<>(List.of(List.of(TASK), List.of(TASK, opened)));
    List<List<UUID>> held = new ArrayList<>();

    workflowUnit
        .run(() -> listings.size() > 1 ? listings.remove(0) : listings.get(0))
        .run(held::add);

    assertEquals(List.of(List.of(TASK, opened)), held);
    assertEquals(
        List.of(
            "lock glossaryTerm [%s]".formatted(TERM),
            "lock glossary [%s]".formatted(other.getId()),
            "lock task [%s, %s]".formatted(TASK, opened)),
        rows.statements);
  }

  @Test
  void aSubjectIsLockedOnlyInsideAUnit() {
    EntityLink link = new EntityLink(Entity.GLOSSARY_TERM, "glossary.term");

    assertThrows(IllegalStateException.class, () -> workflowUnit.subject(link, "owners"));
    assertTrue(rows.statements.isEmpty());

    units.open = RecordingRows.unitHolding();
    String read = workflowUnit.subject(link, "owners");

    assertEquals("glossary.term", read);
    assertEquals(
        List.of(
            "lock glossaryTerm [%s]".formatted(rows.subjectOf(link).getId()), "read glossary.term"),
        rows.statements);
  }

  @Test
  void aSubjectCanBeLockedWithoutBeingRead() {
    EntityReference subject = new EntityReference().withType(Entity.GLOSSARY_TERM).withId(TERM);
    List<EntityReference> subjects = List.of(subject);

    assertThrows(IllegalStateException.class, () -> workflowUnit.lockSubjects(subjects));
    assertTrue(rows.statements.isEmpty());

    units.open = RecordingRows.unitHolding();
    workflowUnit.lockSubjects(subjects);

    assertEquals(List.of("lock glossaryTerm [%s]".formatted(TERM)), rows.statements);
  }

  @Test
  void aBatchEntityOnItsOwnThreadGetsAUnitOfItsOwn() {
    EntityLink link = new EntityLink(Entity.GLOSSARY_TERM, "glossary.term");
    List<String> written = new ArrayList<>();

    workflowUnit.<String>onSubject(link, "owners", written::add);

    assertEquals(1, units.opened);
    assertEquals(List.of("glossary.term"), written);
    assertEquals(
        List.of(
            "lock glossaryTerm [%s]".formatted(rows.subjectOf(link).getId()), "read glossary.term"),
        rows.statements);
  }

  @Test
  void aBatchEntityRunInsideAUnitGetsASavepointOfIt() {
    EntityLink link = new EntityLink(Entity.GLOSSARY_TERM, "glossary.term");
    UnitOfWork open = RecordingRows.unitHolding();
    List<String> inSavepoint = new ArrayList<>();
    when(open.savepoint(any()))
        .thenAnswer(
            call -> {
              inSavepoint.add("savepoint");
              return call.<Supplier<?>>getArgument(0).get();
            });
    units.open = open;

    workflowUnit.<String>onSubject(link, "owners", inSavepoint::add);

    assertEquals(0, units.opened);
    assertEquals(List.of("savepoint", "glossary.term"), inSavepoint);
  }

  private Task storedTask(TaskEntityStatus status) {
    Task stored = task(status);
    rows.tasks.put(TASK, stored);
    rows.subjects.put(TASK, new EntityReference().withType(Entity.GLOSSARY_TERM).withId(TERM));
    return stored;
  }

  private static Task task(TaskEntityStatus status) {
    return new Task().withId(TASK).withStatus(status);
  }
}
