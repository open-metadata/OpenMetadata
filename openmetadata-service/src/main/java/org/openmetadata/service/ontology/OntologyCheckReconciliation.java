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

package org.openmetadata.service.ontology;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The decision of the reconcile that keeps the tests of shape checks in step with the active
 * release and the table bindings (ADR:2026-12-01-a-shape-check-reaches-its-table-as-a-proposed-test).
 * It is a function from what the compile says, what test cases exist and what suggestion tasks
 * exist to the list of writes that bring them in line. It reads and writes nothing, so a second
 * run over the state that the first one wrote is an empty list.
 */
final class OntologyCheckReconciliation {
  /** What closes an open task whose check no longer appears. */
  static final String NO_LONGER_CHECKED = "The shape no longer asks for this check";

  /** What closes an open task whose check already has a test. */
  static final String ALREADY_TESTED = "A test of this check exists";

  /** What closes a second open task of one check. */
  static final String ANOTHER_OPEN = "Another open suggestion proposes this check";

  private OntologyCheckReconciliation() {}

  /** One table binding a check was built from. */
  record Binding(UUID conceptId, UUID assetId, long revision) {}

  /** One check the compile of a class produced. */
  record Wanted(String identity, String digest, List<Binding> readBindings) {}

  /** What the compile of one class answered. */
  sealed interface Compiled permits Checks, Refused {}

  /** The compile answered with these checks, none included. */
  record Checks(List<Wanted> checks) implements Compiled {}

  /** The compile refused, so nothing can be said about the class. */
  record Refused(String reason) implements Compiled {}

  /** Whether a test case is live, and who deleted it when it is not. */
  enum TestState {
    LIVE,
    DELETED_BY_PERSON,
    DELETED_BY_RECONCILE
  }

  /** A test case that was generated from a check. */
  record Held(
      UUID id,
      UUID classId,
      String name,
      String identity,
      String digest,
      List<Binding> readBindings,
      TestState state) {
    boolean live() {
      return state == TestState.LIVE;
    }
  }

  /** Where a suggestion task of a check stands. */
  enum TaskState {
    OPEN,
    REJECTED,
    APPROVED,
    OTHER
  }

  /**
   * A suggestion task that proposes a check. {@code testName} is the name of the test the proposal
   * creates, which is how an approved task finds the test it made.
   */
  record Proposed(
      UUID id,
      UUID classId,
      String identity,
      String digest,
      List<Binding> readBindings,
      TaskState state,
      String testName) {}

  /** One write the reconcile makes. */
  sealed interface Write
      permits UpdateTest, DeleteTest, RestoreTest, ReplaceTask, CancelTask, CreateTask {}

  record UpdateTest(UUID testId, UUID classId, String identity) implements Write {}

  record DeleteTest(UUID testId) implements Write {}

  record RestoreTest(UUID testId) implements Write {}

  record ReplaceTask(UUID taskId, UUID classId, String identity) implements Write {}

  record CancelTask(UUID taskId, String reason) implements Write {}

  record CreateTask(UUID classId, String identity) implements Write {}

  /**
   * The writes that bring the tests and the tasks of each class in line with its checks. A class
   * whose compile was refused is left as it is, and so are the tests and tasks of a class that is
   * not named.
   */
  static List<Write> decide(
      final Map<UUID, Compiled> classes, final List<Held> tests, final List<Proposed> tasks) {
    final List<Write> writes = new ArrayList<>();
    classes.forEach(
        (classId, compiled) -> {
          if (compiled instanceof Checks checks) {
            writes.addAll(
                decide(classId, checks.checks(), of(tests, classId), ofTasks(tasks, classId)));
          }
        });
    return List.copyOf(writes);
  }

  private static List<Held> of(final List<Held> tests, final UUID classId) {
    return tests.stream().filter(test -> classId.equals(test.classId())).toList();
  }

  private static List<Proposed> ofTasks(final List<Proposed> tasks, final UUID classId) {
    return tasks.stream().filter(task -> classId.equals(task.classId())).toList();
  }

  private static List<Write> decide(
      final UUID classId,
      final List<Wanted> checks,
      final List<Held> tests,
      final List<Proposed> tasks) {
    final List<Write> writes = new ArrayList<>();
    final Set<String> wanted = new HashSet<>();
    final Set<UUID> claimed = new HashSet<>();
    for (final Wanted check : checks) {
      if (wanted.add(check.identity())) {
        writes.addAll(forCheck(classId, check, tests, tasks, claimed));
      }
    }
    tests.stream()
        .filter(test -> test.live() && !wanted.contains(test.identity()))
        .forEach(test -> writes.add(new DeleteTest(test.id())));
    tasks.stream()
        .filter(task -> task.state() == TaskState.OPEN && !claimed.contains(task.id()))
        .forEach(task -> writes.add(new CancelTask(task.id(), reasonFor(task, wanted, tests))));
    return writes;
  }

  private static String reasonFor(
      final Proposed task, final Set<String> wanted, final List<Held> tests) {
    if (!wanted.contains(task.identity())) {
      return NO_LONGER_CHECKED;
    }
    final boolean tested =
        tests.stream().anyMatch(test -> test.live() && test.identity().equals(task.identity()));
    return tested ? ALREADY_TESTED : ANOTHER_OPEN;
  }

  private static List<Write> forCheck(
      final UUID classId,
      final Wanted check,
      final List<Held> tests,
      final List<Proposed> tasks,
      final Set<UUID> claimed) {
    final List<Held> mine = byId(tests.stream().filter(t -> t.identity().equals(check.identity())));
    final List<Held> live = mine.stream().filter(Held::live).toList();
    if (!live.isEmpty()) {
      return keepOne(classId, check, live);
    }
    final List<Proposed> open =
        tasks.stream()
            .filter(task -> task.identity().equals(check.identity()))
            .filter(task -> task.state() == TaskState.OPEN)
            .toList();
    if (!open.isEmpty()) {
      claimed.add(open.getFirst().id());
      return changed(check, open.getFirst().digest(), open.getFirst().readBindings())
          ? List.of(new ReplaceTask(open.getFirst().id(), classId, check.identity()))
          : List.of();
    }
    final Set<String> personAnswered = answeredByPerson(check, mine, tasks, tests);
    if (personAnswered.contains(check.digest()) || rejectedWith(check, tasks)) {
      return List.of();
    }
    final List<Held> reconcileDeleted =
        mine.stream().filter(test -> test.state() == TestState.DELETED_BY_RECONCILE).toList();
    if (personAnswered.isEmpty() && !reconcileDeleted.isEmpty()) {
      return restore(classId, check, reconcileDeleted.getFirst());
    }
    return List.of(new CreateTask(classId, check.identity()));
  }

  /** Keeps the live test with the lowest id, updates it when it is stale, and deletes the rest. */
  private static List<Write> keepOne(
      final UUID classId, final Wanted check, final List<Held> live) {
    final Held kept = live.getFirst();
    final List<Write> writes = new ArrayList<>();
    if (changed(check, kept.digest(), kept.readBindings())) {
      writes.add(new UpdateTest(kept.id(), classId, check.identity()));
    }
    live.stream().skip(1).forEach(extra -> writes.add(new DeleteTest(extra.id())));
    return writes;
  }

  private static List<Write> restore(final UUID classId, final Wanted check, final Held deleted) {
    final List<Write> writes = new ArrayList<>();
    writes.add(new RestoreTest(deleted.id()));
    if (changed(check, deleted.digest(), deleted.readBindings())) {
      writes.add(new UpdateTest(deleted.id(), classId, check.identity()));
    }
    return writes;
  }

  /** The tests of one identity, lowest id first, so two servers choose the same one. */
  private static List<Held> byId(final java.util.stream.Stream<Held> tests) {
    return tests.sorted(Comparator.comparing(test -> test.id().toString())).toList();
  }

  /**
   * The digests of what a person deleted for this check: a test they soft deleted, and an approved
   * task whose test has no row left, which a hard delete leaves behind.
   */
  private static Set<String> answeredByPerson(
      final Wanted check,
      final List<Held> mine,
      final List<Proposed> tasks,
      final List<Held> allTests) {
    final Set<String> names = new HashSet<>();
    allTests.forEach(test -> names.add(test.name()));
    final Set<String> digests = new HashSet<>();
    mine.stream()
        .filter(test -> test.state() == TestState.DELETED_BY_PERSON)
        .forEach(test -> digests.add(test.digest()));
    tasks.stream()
        .filter(task -> task.identity().equals(check.identity()))
        .filter(task -> task.state() == TaskState.APPROVED && !names.contains(task.testName()))
        .forEach(task -> digests.add(task.digest()));
    return digests;
  }

  /** A person rejected this content. */
  private static boolean rejectedWith(final Wanted check, final List<Proposed> tasks) {
    return tasks.stream()
        .anyMatch(
            task ->
                task.identity().equals(check.identity())
                    && task.state() == TaskState.REJECTED
                    && task.digest().equals(check.digest()));
  }

  private static boolean changed(
      final Wanted check, final String digest, final List<Binding> bindings) {
    return !check.digest().equals(digest) || !sameBindings(check.readBindings(), bindings);
  }

  private static boolean sameBindings(final List<Binding> left, final List<Binding> right) {
    return new HashSet<>(left).equals(new HashSet<>(right));
  }

  /** Keeps the order the classes were named in. */
  static Map<UUID, Compiled> ordered() {
    return new LinkedHashMap<>();
  }
}
